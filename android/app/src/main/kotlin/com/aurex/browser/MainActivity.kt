package com.aurex.browser

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.util.Base64
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.media.AudioManager
import android.media.MediaCodecList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.app.PictureInPictureParams
import android.app.PictureInPictureUiState
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.net.Uri
import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.role.RoleManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.graphics.drawable.IconCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

open class MainActivity : FlutterActivity(), PipHostActivity {
    open fun isStandalonePlayerActivity(): Boolean = false
    private var nativeChannel: MethodChannel? = null
    private var initialSharedUrl: String? = null
    private var initialShareDownloadUrl: String? = null
    private var initialWebAppPlay: Map<String, Any>? = null

    private fun extractWebAppPlayMap(intent: Intent?): Map<String, Any>? {
        val url = intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_URL).orEmpty().trim()
        if (!url.startsWith("http", true)) return null
        return mapOf(
            "url" to url,
            "title" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_TITLE).orEmpty().trim(),
            "posMs" to (intent?.getLongExtra(AurexPlayerActivity.EXTRA_PLAY_POS_MS, 0L) ?: 0L),
            "durMs" to (intent?.getLongExtra(AurexPlayerActivity.EXTRA_PLAY_DUR_MS, 0L) ?: 0L),
            "poster" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_POSTER).orEmpty().trim(),
            "returnToWebApp" to (intent?.getBooleanExtra(AurexPlayerActivity.EXTRA_RETURN_TO_WEBAPP, true) ?: true),
            "streamUrl" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_STREAM_URL).orEmpty().trim(),
            "referer" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_REFERER).orEmpty().trim(),
            "ua" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_UA).orEmpty().trim(),
            "cookie" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_COOKIE).orEmpty().trim(),
            "isHls" to (intent?.getBooleanExtra(AurexPlayerActivity.EXTRA_PLAY_IS_HLS, false) ?: false),
            "isDash" to (intent?.getBooleanExtra(AurexPlayerActivity.EXTRA_PLAY_IS_DASH, false) ?: false),
            "subtitlesJson" to intent?.getStringExtra(AurexPlayerActivity.EXTRA_PLAY_SUBTITLES).orEmpty().trim(),
        )
    }
    private val processCreateUptimeMs = SystemClock.uptimeMillis()
    private val ioExecutor = Executors.newFixedThreadPool(4) { r -> Thread(r, "aurex-io").apply { isDaemon = true } }
    private fun runBg(task: () -> Unit) { runCatching { ioExecutor.execute(task) } }
    private var pendingPermCallback: ((Boolean) -> Unit)? = null
    private var ttsEngine: AurexTtsEngine? = null
    private var pendingExportBytes: ByteArray? = null
    private var pendingExportCb: ((Map<String, Any>) -> Unit)? = null
    private var pendingImportCb: ((Map<String, Any>) -> Unit)? = null
    private var pendingFileChooserCb: ValueCallback<Array<Uri>>? = null
    private var pendingWallpaperCb: ((Map<String, Any>) -> Unit)? = null
    private var pendingSubtitleCb: ((Map<String, Any?>) -> Unit)? = null
    private var pendingWebAppIconCb: ((Map<String, Any?>) -> Unit)? = null
    private var pendingWebAppIconId: String = ""
    private var pendingExtInstallCb: ((Map<String, Any?>) -> Unit)? = null
    private var webViewFactory: AurexWebViewFactory? = null
    private var pendingDeleteMediaCb: ((Boolean) -> Unit)? = null
    private var pendingDeleteMediaUri: String = ""
    private var initialOpenMediaHub: Boolean = false
    private var fullscreenContainer: FrameLayout? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    @Volatile private var flutterImmersiveActive: Boolean = false
    @Volatile private var allowProgrammaticLandscape: Boolean = false
    private var immersiveReassertToken: Int = 0
    private var metricsNotifyToken: Int = 0
    private var immersiveLayoutListener: View.OnLayoutChangeListener? = null

    private fun isImmersiveActive(): Boolean = fullscreenContainer != null || flutterImmersiveActive

    private fun clearImmersiveLayoutListener() {
        immersiveLayoutListener?.let { listener ->
            runCatching { window.decorView.removeOnLayoutChangeListener(listener) }
        }
        immersiveLayoutListener = null
    }

    private fun notifyWindowMetricsSettled(reason: String) {
        val token = ++metricsNotifyToken
        val decor = window.decorView
        val emit = Runnable {
            if (token != metricsNotifyToken || isFinishing || isDestroyed) return@Runnable
            Choreographer.getInstance().postFrameCallback {
                if (token != metricsNotifyToken || isFinishing || isDestroyed) return@postFrameCallback
                Choreographer.getInstance().postFrameCallback {
                    if (token != metricsNotifyToken || isFinishing || isDestroyed) return@postFrameCallback
                    val insets = ViewCompat.getRootWindowInsets(decor)
                    val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
                    val topInset = bars?.top ?: 0
                    val bottomInset = bars?.bottom ?: 0
                    val orient = resources.configuration.orientation
                    val isLand = orient == Configuration.ORIENTATION_LANDSCAPE
                    val w = decor.width
                    val h = decor.height
                    val imm = isImmersiveActive()
                    Log.d(
                        "AurexTiming",
                        "[Fullscreen][Native] metrics_settled reason=$reason land=$isLand size=${w}x${h} insets=$topInset/$bottomInset immersive=$imm"
                    )
                    runCatching {
                        nativeChannel?.invokeMethod(
                            "onWindowMetricsSettled",
                            mapOf(
                                "width" to w,
                                "height" to h,
                                "landscape" to isLand,
                                "insetTop" to topInset,
                                "insetBottom" to bottomInset,
                                "immersive" to imm,
                                "reason" to reason
                            )
                        )
                    }
                }
            }
        }
        decor.postOnAnimation(emit)
    }

    private fun reapplyImmersiveWithSettle(reason: String = "immersive") {
        val token = ++immersiveReassertToken
        clearImmersiveLayoutListener()
        AurexSystemBars.applyImmersive(window)
        val decor = window.decorView
        decor.postOnAnimation {
            if (token == immersiveReassertToken && isImmersiveActive() && !isInPipNow()) {
                AurexSystemBars.applyImmersive(window)
                notifyWindowMetricsSettled(reason)
            }
        }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (token != immersiveReassertToken || !isImmersiveActive() || isInPipNow()) {
                    v.removeOnLayoutChangeListener(this)
                    if (immersiveLayoutListener === this) immersiveLayoutListener = null
                    return
                }
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    v.removeOnLayoutChangeListener(this)
                    if (immersiveLayoutListener === this) immersiveLayoutListener = null
                    AurexSystemBars.applyImmersive(window)
                    notifyWindowMetricsSettled("${reason}_layout")
                }
            }
        }
        immersiveLayoutListener = listener
        decor.addOnLayoutChangeListener(listener)
    }
    private fun isInPipNow(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
    @Volatile private var autoPipVideoPlaying: Boolean = false
    @Volatile private var autoPipEnabled: Boolean = true
    @Volatile private var pipTitle: String = ""
    @Volatile private var pipSubtitle: String = ""
    @Volatile private var pipPlaying: Boolean = false
    @Volatile private var pipMuted: Boolean = false
    @Volatile private var pipHasNext: Boolean = false
    @Volatile private var lastPlayingStartAt: Long = 0L
    @Volatile private var pipTrustUntilMs: Long = 0L
    @Volatile private var suppressPipUntilMs: Long = 0L
    @Volatile private var pipEnterRequestedAtMs: Long = 0L
    @Volatile private var pipTransitioningAtMs: Long = 0L
    @Volatile private var pipAudioMode: Boolean = false
    @Volatile private var pipEnteredForCurrentSession: Boolean = false
    @Volatile private var pipEligibleTab: Boolean = false
    @Volatile private var pipHasLiveMiniPip: Boolean = false
    @Volatile private var pipInlineWebPlayerActive: Boolean = false
    @Volatile private var pipAudioOnlyActive: Boolean = false
    @Volatile private var pipDurationSec: Double = 0.0
    @Volatile private var pipPageUrl: String = ""
    private var pipReceiver: BroadcastReceiver? = null
    private val pipHandler by lazy { Handler(Looper.getMainLooper()) }
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var powerReceiver: BroadcastReceiver? = null
    @Volatile private var lastKnownWifi: Boolean? = null
    @Volatile private var lastKnownNetSig: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTrueEdgeToEdge()
        enableHighRefreshRate()
        StartupTimer.markAppStart()
        PerfTier.init(this)
        AurexCrashVault.init(applicationContext)
        Haptics.init(this)
        Haptics.attach(window.decorView)
        AurexScrollCapture.attachToActivity(this)
        registerPipActionReceiver()
        runPendingExitCleanupIfNeeded()
        val standalonePlayer = isStandalonePlayerActivity()
        if (standalonePlayer) {
            initialWebAppPlay = extractWebAppPlayMap(intent)
        }
        val incomingUrl = if (standalonePlayer) null else extractHttpUrl(intent)
        val bypassWebApp = intent?.getBooleanExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, false) == true
        if (!incomingUrl.isNullOrBlank() && !bypassWebApp) {
            val matchedApp = AurexWebAppStore.findMatchingAppForUrl(this, incomingUrl)
            if (matchedApp != null && AurexWebAppStore.launchWebApp(this, matchedApp, incomingUrl)) {
                finish()
                return
            }
        }
        if (intent?.getBooleanExtra("aurex_share_download", false) == true && !incomingUrl.isNullOrBlank()) {
            initialShareDownloadUrl = incomingUrl
        } else {
            initialSharedUrl = incomingUrl
        }
        initialOpenMediaHub = standalonePlayer || isMediaLauncherIntent(intent)
        // Offload SharedPreferences read & AdBlocker warm-up off main thread so Flutter engine boots immediately
        runBg {
            NotifIsland.init(applicationContext)
            AurexAdBlocker.warmUp(applicationContext)
        }
    }

    private fun applyTrueEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.navigationBarDividerColor = Color.TRANSPARENT
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (!isImmersiveActive() && !isInPipNow()) {
            AurexSystemBars.applyNormal(window)
        } else if (isImmersiveActive() && !isInPipNow()) {
            reapplyImmersiveWithSettle()
        }
    }

    override fun onResume() {
        super.onResume()
        AurexCrashVault.setForeground(true)
        pipAudioMode = false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isInPictureInPictureMode) {
            runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to false)) }
        }
        applyTrueEdgeToEdge()
        enableHighRefreshRate()
        PerfTier.refreshSystemMotion(this)
        Haptics.refreshSystemSetting(this)
        Haptics.attach(window.decorView)
        AurexScrollCapture.attachToActivity(this)
        runCatching { webViewFactory?.activeWebView()?.resumeTimers() }
        webViewFactory?.ensureActiveWebViewInteractive()
        refreshSystemPipParams()
    }

    override fun onPause() {
        AurexCrashVault.setForeground(false)
        webViewFactory?.activeWebView()?.markSurfaceHidden()
        val bgWebViews = webViewFactory?.allPlayingWebViews().orEmpty()
        for (wv in bgWebViews) {
            wv.backgroundMediaActive = true
            wv.armBackgroundTransition(5_200L, forcePlaying = true)
        }
        super.onPause()
        // Never call webView.onPause()/pauseTimers() — keep WebViews alive for PiP & background audio!
        tryEnterPipOnLeave(fromPause = true)
        if (bgWebViews.isNotEmpty()) {
            for (wv in bgWebViews) {
                runCatching { wv.onResume(); wv.resumeTimers() }
            }
        }
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        if (intent != null && intent.action != Intent.ACTION_MAIN) {
            suppressAutoPipForInternalLaunch(1_400L)
        }
        super.startActivity(intent, options)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableHighRefreshRate()
            webViewFactory?.ensureActiveWebViewInteractive()
            if (!isImmersiveActive() && !isInPipNow()) {
                applyTrueEdgeToEdge()
            } else if (isImmersiveActive() && !isInPipNow()) {
                reapplyImmersiveWithSettle()
            }
        }
    }

    override fun setRequestedOrientation(requestedOrientation: Int) {
        // Never let any caller (WebView/Flutter/plugin) bypass Android's system Auto-Rotate lock via FULL_SENSOR/SENSOR.
        val normalized = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> requestedOrientation
        }
        val wantsLandscape = normalized == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        if (wantsLandscape && !allowProgrammaticLandscape && fullscreenContainer == null &&
            !flutterImmersiveActive && !ActiveInlinePlayerRegistry.hasActivePlayer()
        ) {
            // Block rogue Chromium ScreenOrientationProviderImpl / webpage screen.orientation.lock()
            // calls from rotating normal browser tabs behind our back.
            return
        }
        super.setRequestedOrientation(normalized)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        webViewFactory?.onConfigurationChanged()
        if (!isImmersiveActive() && !isInPipNow()) {
            applyTrueEdgeToEdge()
            notifyWindowMetricsSettled("config_normal")
        } else if (isImmersiveActive() && !isInPipNow()) {
            reapplyImmersiveWithSettle("config_immersive")
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (!isImmersiveActive() && !isInPipNow()) {
            applyTrueEdgeToEdge()
        } else if (isImmersiveActive() && !isInPipNow() && !isInMultiWindowMode) {
            reapplyImmersiveWithSettle()
        }
    }

    private fun enableHighRefreshRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        runCatching {
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val cur = disp.mode ?: return
            val best = disp.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            val lp = window.attributes
            if (lp.preferredDisplayModeId != best.modeId || lp.preferredRefreshRate != best.refreshRate) {
                lp.preferredDisplayModeId = best.modeId
                lp.preferredRefreshRate = best.refreshRate
                window.attributes = lp
            }
            if (Build.VERSION.SDK_INT >= 35) {
                runCatching {
                    val setReq = View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType)
                    // Pass explicit max refresh rate (e.g. 120f) rather than CATEGORY_HIGH so
                    // Android 15 ARR does not step slow WebView flings down to 60 Hz.
                    setReq.invoke(window.decorView, best.refreshRate)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.decorView.post {
                    runCatching { applySurfaceFrameRate(window.decorView, best.refreshRate) }
                }
            }
        }
    }

    private fun applySurfaceFrameRate(v: View, hz: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (v is android.view.SurfaceView) {
            val s = v.holder?.surface
            if (s != null && s.isValid) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    s.setFrameRate(
                        hz,
                        android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    )
                } else {
                    s.setFrameRate(hz, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                }
            }
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                applySurfaceFrameRate(v.getChildAt(i), hz)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isStandalonePlayerActivity()) {
            extractWebAppPlayMap(intent)?.let { req ->
                initialWebAppPlay = null
                nativeChannel?.invokeMethod("onWebAppPlayRequest", req)
                return
            }
        }
        if (isMediaLauncherIntent(intent)) {
            nativeChannel?.invokeMethod("onOpenMediaHub", emptyMap<String, Any>())
            return
        }
        val u = extractHttpUrl(intent)
        if (!u.isNullOrBlank()) {
            if (intent.getBooleanExtra("aurex_share_download", false)) {
                nativeChannel?.invokeMethod("onShareDownloadUrl", mapOf("url" to u))
                return
            }
            val bypassWebApp = intent.getBooleanExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, false)
            if (!bypassWebApp) {
                val matchedApp = AurexWebAppStore.findMatchingAppForUrl(this, u)
                if (matchedApp != null && AurexWebAppStore.launchWebApp(this, matchedApp, u)) {
                    return
                }
            }
            nativeChannel?.invokeMethod("onOpenExternalUrl", mapOf("url" to u))
        }
    }

    private fun isMediaLauncherIntent(i: Intent?): Boolean {
        val cls = i?.component?.className.orEmpty()
        return cls.endsWith("MediaHubLauncherAlias")
    }

    private fun extractHttpUrl(i: Intent?): String? {
        val d = i?.dataString ?: return null
        return if (d.startsWith("http://", true) || d.startsWith("https://", true)) d else null
    }

    private fun runPendingExitCleanupIfNeeded() {
        runCatching {
            val sp = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
            if (!sp.getBoolean("flutter.clrExitPending", false)) return
            val clearHist = sp.getBoolean("flutter.clrExitHist", false)
            val clearCook = sp.getBoolean("flutter.clrExitCook", false)
            val clearCache = sp.getBoolean("flutter.clrExitCache", false)
            val ed = sp.edit().putBoolean("flutter.clrExitPending", false)
            if (clearHist) {
                ed.remove("flutter.history_v1")
                ed.remove("flutter.online_watch_v1")
                ed.remove("flutter.recentSearches_v1")
            }
            ed.apply()
            if (clearHist || clearCache) {
                runBg {
                    if (clearHist) {
                        runCatching { AurexMediaHub.clearLocalResume(applicationContext, null) }
                    }
                    if (clearCache) {
                        runCatching { cacheDir.deleteRecursively() }
                        runCatching { externalCacheDir?.deleteRecursively() }
                    }
                }
            }
            AurexCrashVault.info("ExitCleanup", "Applied pending exit cleanup (hist=$clearHist, cook=$clearCook, cache=$clearCache)")
            if (clearCook) {
                runCatching { WebStorage.getInstance().deleteAllData() }
                runCatching { WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword() }
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.removeAllCookies { runCatching { cm.flush() } }
                    cm.flush()
                }
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        flutterEngine.platformViewsController.registry.registerViewFactory(
            AurexBridgeContracts.WEBVIEW_VIEW_TYPE,
            AurexWebViewFactory(this, flutterEngine.dartExecutor.binaryMessenger).also {
                webViewFactory = it
                if (!isStandalonePlayerActivity()) {
                    AurexExtensionBackgroundHost.attachWebViewFactory(it)
                }
            }
        )
        flutterEngine.platformViewsController.registry.registerViewFactory(
            AurexBridgeContracts.INLINE_PLAYER_VIEW_TYPE,
            AurexInlinePlayerFactory(flutterEngine.dartExecutor.binaryMessenger)
        )
        flutterEngine.platformViewsController.registry.registerViewFactory(
            AurexBridgeContracts.EXTENSION_POPUP_VIEW_TYPE,
            AurexExtensionPopupFactory(flutterEngine.dartExecutor.binaryMessenger)
        )
        AurexExtensionBackgroundHost.onBadgeChanged = { extId, text, bgColor ->
            runOnUiThread {
                runCatching {
                    nativeChannel?.invokeMethod(
                        "onExtensionBadge",
                        mapOf("extId" to extId, "text" to text, "bgColor" to bgColor)
                    )
                }
            }
        }
        android.os.Looper.myQueue().addIdleHandler {
            runBg {
                AurexExtensionEngine.init(applicationContext)
                AurexExtensionBackgroundHost.syncEnabled(applicationContext)
            }
            AurexExtensionPopupFactory.scheduleWarmSpare(applicationContext)
            false
        }
        ttsEngine = AurexTtsEngine(this) { stateMap ->
            runOnUiThread { runCatching { nativeChannel?.invokeMethod("onTtsState", stateMap) } }
        }
        AurexDownloadService.onNotifAction = { actName ->
            runOnUiThread { runCatching { nativeChannel?.invokeMethod("onDownloadNotifAction", mapOf("action" to actName)) } }
        }
        val webMediaBackend = object : MediaBackend {
            override val sourceType: MediaSourceType = MediaSourceType.WEB
            private fun resolveTarget(): AurexWebView? {
                val hubSnap = AurexCentralMediaHub.currentSnapshot()
                if (hubSnap.sourceType == MediaSourceType.WEB && hubSnap.tabViewId >= 0) {
                    webViewFactory?.exactPlatformWebView(hubSnap.tabViewId)?.getAurexWebView()?.let { return it }
                }
                return webViewFactory?.mediaTargetWebView()
            }
            override fun play() {
                runOnUiThread {
                    val wv = resolveTarget() ?: return@runOnUiThread
                    wv.backgroundMediaActive = true
                    runCatching { wv.onResume(); wv.resumeTimers() }
                    wv.playFromBg()
                }
            }
            override fun pause() {
                runOnUiThread {
                    val wv = resolveTarget()
                    if (wv != null) {
                        wv.isMediaPlaying = false
                        runCatching { wv.onResume(); wv.resumeTimers() }
                        wv.pauseFromBg()
                    }
                    webViewFactory?.allPlayingWebViews()?.forEach { other ->
                        if (other !== wv) {
                            other.isMediaPlaying = false
                            runCatching { other.onResume(); other.resumeTimers() }
                            other.pauseFromBg()
                        }
                    }
                }
            }
            override fun toggle() {
                runOnUiThread {
                    val wv = resolveTarget() ?: return@runOnUiThread
                    if (wv.isMediaPlaying) pause() else play()
                }
            }
            override fun next() {
                runOnUiThread {
                    val wv = resolveTarget() ?: return@runOnUiThread
                    wv.backgroundMediaActive = true
                    runCatching { wv.onResume(); wv.resumeTimers() }
                    wv.armBackgroundTransition(6_000L, forcePlaying = true)
                    wv.playNextFromPip()
                }
            }
            override fun prev() {
                runOnUiThread {
                    val wv = resolveTarget() ?: return@runOnUiThread
                    wv.backgroundMediaActive = true
                    runCatching { wv.onResume(); wv.resumeTimers() }
                    wv.armBackgroundTransition(6_000L, forcePlaying = true)
                    wv.playPrevFromPip()
                }
            }
            override fun seekTo(posMs: Long) {
                runOnUiThread {
                    val wv = resolveTarget() ?: return@runOnUiThread
                    wv.backgroundMediaActive = true
                    runCatching { wv.onResume(); wv.resumeTimers() }
                    wv.seekToFromBg(posMs / 1000.0)
                }
            }
            override fun stop() {
                runOnUiThread { webViewFactory?.pauseAllMedia() }
            }
            override fun pauseOtherInstances(activeTabViewId: Int) {
                runOnUiThread { webViewFactory?.pauseOtherWebViews(activeTabViewId) }
            }
        }
        val exoVideoBackend = object : MediaBackend {
            override val sourceType: MediaSourceType = MediaSourceType.EXO_VIDEO
            override fun play() {
                runOnUiThread { if (ActiveInlinePlayerRegistry.hasActivePlayer()) ActiveInlinePlayerRegistry.play() }
            }
            override fun pause() {
                runOnUiThread { if (ActiveInlinePlayerRegistry.hasActivePlayer()) ActiveInlinePlayerRegistry.pause() }
            }
            override fun toggle() {
                runOnUiThread { if (ActiveInlinePlayerRegistry.hasActivePlayer()) ActiveInlinePlayerRegistry.togglePlayPause() }
            }
            override fun next() {}
            override fun prev() {}
            override fun seekTo(posMs: Long) {
                runOnUiThread { if (ActiveInlinePlayerRegistry.hasActivePlayer()) ActiveInlinePlayerRegistry.seekTo(posMs) }
            }
            override fun stop() {
                runOnUiThread { if (ActiveInlinePlayerRegistry.hasActivePlayer()) ActiveInlinePlayerRegistry.pause() }
            }
        }
        AurexCentralMediaHub.registerBackend(webMediaBackend)
        AurexCentralMediaHub.registerBackend(exoVideoBackend)
        AurexCentralMediaHub.onSnapshotChanged = { snap ->
            runOnUiThread {
                runCatching { nativeChannel?.invokeMethod("onCentralMediaState", snap.toMap()) }
            }
        }
        AurexCentralMediaHub.onActionDispatched = { src, actName ->
            if (src == MediaSourceType.WEB || src == MediaSourceType.EXO_VIDEO) {
                runOnUiThread {
                    runCatching { nativeChannel?.invokeMethod("onBgMediaAction", mapOf("action" to actName)) }
                }
            }
        }
        AurexBackgroundMediaService.onMediaAction = { actName ->
            AurexCentralMediaHub.dispatchCommand(this@MainActivity, actName)
        }
        AurexBackgroundMediaService.onMediaSeek = { posMs ->
            AurexCentralMediaHub.dispatchCommand(this@MainActivity, "seek", posMs)
        }
        AurexAudioEngine.onStateChanged = { stateMap ->
            runOnUiThread { runCatching { nativeChannel?.invokeMethod("onAudioPlayerState", stateMap) } }
        }
        ActiveInlinePlayerRegistry.onStateChanged = {
            runOnUiThread { refreshSystemPipParams() }
        }
        nativeChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, AurexBridgeContracts.NATIVE_CHANNEL).apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "consumeInitialUrl" -> {
                        val u = initialSharedUrl
                        initialSharedUrl = null
                        result.success(u)
                    }
                    "consumeInitialShareDownloadUrl" -> {
                        val u = initialShareDownloadUrl
                        initialShareDownloadUrl = null
                        result.success(u)
                    }
                    "consumeInitialMediaHub" -> {
                        val open = initialOpenMediaHub
                        initialOpenMediaHub = false
                        result.success(open)
                    }
                    "isStandalonePlayer" -> {
                        result.success(isStandalonePlayerActivity())
                    }
                    "consumeInitialWebAppPlay" -> {
                        val req = initialWebAppPlay
                        initialWebAppPlay = null
                        result.success(req)
                    }
                    "returnFromStandalonePlayer" -> {
                        val ok = runCatching {
                            if (isStandalonePlayerActivity()) {
                                moveTaskToBack(true)
                                true
                            } else false
                        }.getOrDefault(false)
                        result.success(ok)
                    }
                    "openAurexPlayerWindow" -> {
                        val ok = runCatching {
                            val i = Intent(this@MainActivity, AurexPlayerActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(i)
                            true
                        }.getOrDefault(false)
                        result.success(ok)
                    }
                    "openUrlInBrowserWindow" -> {
                        val url = call.argument<String>("url").orEmpty().trim()
                        val ok = if (url.startsWith("http", true)) {
                            runCatching {
                                val i = Intent(this@MainActivity, MainActivity::class.java).apply {
                                    action = Intent.ACTION_VIEW
                                    data = Uri.parse(url)
                                    putExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, true)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                                startActivity(i)
                                true
                            }.getOrDefault(false)
                        } else false
                        result.success(ok)
                    }
                    "isMediaLauncherEnabled" -> {
                        val cn = ComponentName(this@MainActivity, "$packageName.MediaHubLauncherAlias")
                        val st = packageManager.getComponentEnabledSetting(cn)
                        result.success(st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                    }
                    "setMediaLauncherEnabled" -> {
                        val enabled = call.argument<Boolean>("enabled") ?: false
                        val ok = runCatching {
                            val cn = ComponentName(this@MainActivity, "$packageName.MediaHubLauncherAlias")
                            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            packageManager.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
                            true
                        }.getOrDefault(false)
                        result.success(ok)
                    }
                    "pickWallpaperImage" -> {
                        pendingWallpaperCb = { res -> runOnUiThread { result.success(res) } }
                        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(Intent.createChooser(intent, "Choose wallpaper"), 9404)
                        }.onFailure { err ->
                            pendingWallpaperCb = null
                            result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                        }
                    }
                    "pickSubtitleFile" -> {
                        suppressAutoPipForInternalLaunch(5_000L)
                        pendingSubtitleCb = { res -> runOnUiThread { runCatching { result.success(res) } } }
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, 9408)
                        }.onFailure { err ->
                            pendingSubtitleCb = null
                            result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                        }
                    }
                    "clearWallpaperImage" -> {
                        runCatching { File(filesDir, "start_wallpaper.jpg").delete() }
                        result.success(true)
                    }
                    "shareText" -> {
                        val txt = call.argument<String>("text").orEmpty()
                        val subject = call.argument<String>("subject").orEmpty()
                        if (txt.isNotBlank()) {
                            val i = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, txt)
                                if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                            }
                            runCatching { startActivity(Intent.createChooser(i, "Share")) }
                        }
                        result.success(null)
                    }
                    "openExternalUrl" -> {
                        val u = call.argument<String>("url").orEmpty()
                        if (u.isNotBlank()) {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                        }
                        result.success(null)
                    }
                    "openFile" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val mime = call.argument<String>("mime") ?: "*/*"
                        val uri: Uri? = if (path.startsWith("content://", ignoreCase = true)) {
                            Uri.parse(path)
                        } else {
                            val f = File(path)
                            if (f.exists()) FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", f) else null
                        }
                        if (uri != null) {
                            runCatching {
                                val i = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, mime)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                startActivity(i)
                            }
                        }
                        result.success(null)
                    }
                    "addHomeShortcut" -> {
                        val url = call.argument<String>("url").orEmpty()
                        val title = call.argument<String>("title").orEmpty().ifBlank { "Web App" }
                        val standalone = call.argument<Boolean>("standalone") ?: true
                        val iconBytes = call.argument<ByteArray>("iconBytes")
                        if (url.startsWith("http", true) && ShortcutManagerCompat.isRequestPinShortcutSupported(this@MainActivity)) {
                            val scId = "ax_${if (standalone) "pwa" else "tab"}_${url.hashCode()}"
                            val sc = if (standalone) {
                                val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                                val app = WebAppConfig(
                                    id = scId,
                                    title = title.take(36),
                                    url = url,
                                    host = AurexWebAppStore.canonicalHost(url),
                                    darkMode = sp.getBoolean("flutter.darkWeb", true),
                                    adblock = sp.getBoolean("flutter.adblock", true),
                                )
                                AurexWebAppStore.upsert(this@MainActivity, app, iconBytes)
                                AurexWebAppStore.buildShortcutInfo(this@MainActivity, app, iconBytes)
                            } else {
                                val launch = Intent(this@MainActivity, MainActivity::class.java).apply {
                                    action = Intent.ACTION_VIEW
                                    data = Uri.parse(url)
                                    putExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, true)
                                }
                                val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
                                val adaptiveIcon = AurexShortcutIcon.buildAdaptiveIcon(iconBytes, title, host)
                                ShortcutInfoCompat.Builder(this@MainActivity, scId)
                                    .setShortLabel(title.take(24))
                                    .setLongLabel(title.take(40))
                                    .setIcon(adaptiveIcon)
                                    .setIntent(launch)
                                    .build()
                            }
                            ShortcutManagerCompat.requestPinShortcut(this@MainActivity, sc, null)
                            result.success(true)
                        } else {
                            result.success(false)
                        }
                    }
                    "getInstalledWebApps" -> {
                        val list = AurexWebAppStore.list(this@MainActivity).map { app ->
                            app.toMap(AurexWebAppStore.loadIconBase64(this@MainActivity, app.id))
                        }
                        result.success(list)
                    }
                    "updateInstalledWebApp" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val existing = AurexWebAppStore.getById(this@MainActivity, id)
                        if (existing == null) {
                            result.success(false)
                        } else {
                            val nextTitle = call.argument<String>("title")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title
                            val updated = existing.copy(
                                title = nextTitle.take(36),
                                darkMode = call.argument<Boolean>("darkMode") ?: existing.darkMode,
                                darkPreset = call.argument<String>("darkPreset")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.darkPreset,
                                darkStrategy = call.argument<String>("darkStrategy")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.darkStrategy,
                                bgPlayback = call.argument<Boolean>("bgPlayback") ?: existing.bgPlayback,
                                pipEnabled = call.argument<Boolean>("pipEnabled") ?: existing.pipEnabled,
                                useAurexPlayer = call.argument<Boolean>("useAurexPlayer") ?: existing.useAurexPlayer,
                                adblock = call.argument<Boolean>("adblock") ?: existing.adblock,
                                pullToRefresh = call.argument<Boolean>("pullToRefresh") ?: existing.pullToRefresh,
                                desktopMode = call.argument<Boolean>("desktopMode") ?: existing.desktopMode,
                                keepScreenOn = call.argument<Boolean>("keepScreenOn") ?: existing.keepScreenOn,
                                edgeToEdge = call.argument<Boolean>("edgeToEdge") ?: existing.edgeToEdge,
                                captureLinks = call.argument<Boolean>("captureLinks") ?: existing.captureLinks,
                                externalInBrowser = call.argument<Boolean>("externalInBrowser") ?: existing.externalInBrowser,
                            )
                            AurexWebAppStore.upsert(this@MainActivity, updated)
                            if (updated.title != existing.title) {
                                AurexWebAppStore.updatePinnedShortcut(this@MainActivity, updated)
                            }
                            result.success(true)
                        }
                    }
                    "deleteInstalledWebApp" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val ok = AurexWebAppStore.delete(this@MainActivity, id)
                        result.success(ok)
                    }
                    "launchInstalledWebApp" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val url = call.argument<String>("url")
                        val app = AurexWebAppStore.getById(this@MainActivity, id)
                        result.success(if (app != null) AurexWebAppStore.launchWebApp(this@MainActivity, app, url) else false)
                    }
                    "pickWebAppIcon" -> {
                        val id = call.argument<String>("id").orEmpty()
                        if (id.isBlank() || AurexWebAppStore.getById(this@MainActivity, id) == null) {
                            result.success(mapOf("ok" to false, "error" to "Web App not found"))
                        } else {
                            pendingWebAppIconId = id
                            pendingWebAppIconCb = { res -> runOnUiThread { result.success(res) } }
                            val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "image/*"
                            }
                            runCatching {
                                @Suppress("DEPRECATION")
                                startActivityForResult(Intent.createChooser(pick, "Choose App Icon"), 9407)
                            }.onFailure { err ->
                                pendingWebAppIconCb = null
                                pendingWebAppIconId = ""
                                result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                            }
                        }
                    }
                    "isDefaultBrowser" -> {
                        val isDef = runCatching {
                            if (Build.VERSION.SDK_INT >= 29) {
                                val rm = getSystemService(RoleManager::class.java)
                                rm?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
                            } else {
                                val ri = packageManager.resolveActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
                                    PackageManager.MATCH_DEFAULT_ONLY
                                )
                                ri?.activityInfo?.packageName == packageName
                            }
                        }.getOrDefault(false)
                        result.success(isDef)
                    }
                    "openDefaultBrowserSettings" -> {
                        runCatching {
                            if (Build.VERSION.SDK_INT >= 29) {
                                val rm = getSystemService(RoleManager::class.java)
                                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && !rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                                    @Suppress("DEPRECATION")
                                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER), 9405)
                                    result.success(true)
                                    return@setMethodCallHandler
                                }
                            }
                            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                            result.success(true)
                        }.onFailure {
                            result.success(false)
                        }
                    }
                    "clearCookiesAndCache" -> {
                        val cookies = call.argument<Boolean>("cookies") ?: false
                        val cache = call.argument<Boolean>("cache") ?: false
                        if (cache) {
                            runBg {
                                runCatching { cacheDir.deleteRecursively() }
                                runCatching { externalCacheDir?.deleteRecursively() }
                            }
                        }
                        if (cookies) {
                            runCatching { WebStorage.getInstance().deleteAllData() }
                            runCatching { WebViewDatabase.getInstance(this@MainActivity).clearHttpAuthUsernamePassword() }
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies {
                                runCatching { cm.flush() }
                                result.success(true)
                            }
                            cm.flush()
                        } else {
                            result.success(true)
                        }
                    }
                    "clearCookiesForHost" -> {
                        val host = call.argument<String>("host").orEmpty().trim().lowercase()
                        if (host.isNotEmpty()) {
                            val cm = CookieManager.getInstance()
                            listOf("https://$host/", "https://www.$host/", "http://$host/").forEach { origin ->
                                val raw = cm.getCookie(origin) ?: return@forEach
                                raw.split(';').forEach { pair ->
                                    val name = pair.substringBefore('=').trim()
                                    if (name.isNotEmpty()) {
                                        cm.setCookie(origin, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                                        cm.setCookie(origin, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.$host; Path=/")
                                    }
                                }
                            }
                            cm.flush()
                        }
                        result.success(true)
                    }
                    "getCookies" -> {
                        val url = call.argument<String>("url").orEmpty().trim()
                        val incognito = call.argument<Boolean>("incognito") ?: false
                        val host = runCatching { Uri.parse(url).host }.getOrNull()
                        val ck = if (!incognito && url.startsWith("http", true) && !AurexAdBlocker.isHandsOffHost(host)) {
                            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
                        } else ""
                        result.success(ck)
                    }
                    "googleSignIn" -> {
                        AurexGoogleAuth.signIn(this@MainActivity) { map ->
                            runOnUiThread { result.success(map) }
                        }
                    }
                    "googleRefreshToken" -> {
                        val email = call.argument<String>("email").orEmpty()
                        runBg {
val tok = AurexGoogleAuth.refreshTokenBlocking(this@MainActivity, email)
                            runOnUiThread { result.success(tok) }
                        }
                    }
                    "googleSignOut" -> {
                        AurexGoogleAuth.signOut(this@MainActivity)
                        result.success(null)
                    }
                    "verifyDeviceAuth" -> {
                        val title = call.argument<String>("title") ?: "Unlock Private Tabs"
                        val subtitle = call.argument<String>("subtitle") ?: "Confirm your screen lock to continue"
                        AurexDeviceAuth.verify(this@MainActivity, title, subtitle) { ok ->
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "ttsStart" -> {
                        val title = call.argument<String>("title").orEmpty()
                        val text = call.argument<String>("text").orEmpty()
                        ttsEngine?.start(title, text)
                        result.success(null)
                    }
                    "ttsToggle" -> {
                        ttsEngine?.togglePlayPause()
                        result.success(null)
                    }
                    "ttsSkip" -> {
                        val delta = call.argument<Int>("delta") ?: 1
                        ttsEngine?.skip(delta)
                        result.success(null)
                    }
                    "ttsSetSpeed" -> {
                        val sp = (call.argument<Double>("speed") ?: 1.0).toFloat()
                        ttsEngine?.setSpeed(sp)
                        result.success(null)
                    }
                    "ttsStop" -> {
                        ttsEngine?.stop()
                        result.success(null)
                    }
                    "isOnWifi" -> {
                        result.success(isCurrentlyOnWifi())
                    }
                    "isCharging" -> {
                        val batteryIntent = runCatching {
                            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        }.getOrNull()
                        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                        val charging = plugged != 0 ||
                            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL
                        result.success(charging)
                    }
                    "updateDownloadNotif" -> {
                        val active = call.argument<Boolean>("active") ?: false
                        if (!active) {
                            AurexDownloadService.stopService(this@MainActivity)
                        } else {
                            val rawItems = call.argument<List<*>>("items") ?: emptyList<Any>()
                            val parsedItems = rawItems.mapNotNull { entry ->
                                val m = entry as? Map<*, *> ?: return@mapNotNull null
                                val id = m["id"]?.toString().orEmpty()
                                if (id.isEmpty()) return@mapNotNull null
                                AurexDownloadService.DownloadNotifItem(
                                    id = id,
                                    title = m["title"]?.toString() ?: "Downloading…",
                                    detail = m["detail"]?.toString() ?: "",
                                    progress = (m["progress"] as? Number)?.toInt() ?: 0,
                                    indeterminate = (m["indeterminate"] as? Boolean) ?: false,
                                    paused = (m["paused"] as? Boolean) ?: false,
                                    thumbUrl = m["thumbUrl"]?.toString() ?: ""
                                )
                            }
                            AurexDownloadService.updateProgress(
                                ctx = this@MainActivity,
                                title = call.argument<String>("title") ?: "Downloading…",
                                detail = call.argument<String>("detail") ?: "",
                                progress = call.argument<Int>("progress") ?: 0,
                                indeterminate = call.argument<Boolean>("indeterminate") ?: false,
                                paused = call.argument<Boolean>("paused") ?: false,
                                thumbUrl = call.argument<String>("thumbUrl") ?: "",
                                items = parsedItems
                            )
                        }
                        result.success(null)
                    }
                    "showDownloadCompleteNotif" -> {
                        AurexDownloadService.showCompleted(
                            ctx = this@MainActivity,
                            id = call.argument<Int>("id") ?: 1,
                            fileName = call.argument<String>("fileName") ?: "Download",
                            filePath = call.argument<String>("filePath") ?: "",
                            mime = call.argument<String>("mime") ?: "*/*",
                            sizeLabel = call.argument<String>("sizeLabel") ?: "",
                            thumbUrl = call.argument<String>("thumbUrl") ?: ""
                        )
                        result.success(null)
                    }
                    "computeSha256" -> {
                        val path = call.argument<String>("path").orEmpty()
                        runBg {
val hex = AurexDownloadService.computeFileSha256(path)
                            runOnUiThread { result.success(hex) }
                        }
                    }
                    "remuxToMp4" -> {
                        val srcPath = call.argument<String>("srcPath").orEmpty()
                        val outPath = call.argument<String>("outPath").orEmpty()
                        runBg {
val ok = AurexDownloadService.remuxToMp4(srcPath, outPath)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "extractAudioToM4a" -> {
                        val srcPath = call.argument<String>("srcPath").orEmpty()
                        val outPath = call.argument<String>("outPath").orEmpty()
                        runBg {
val ok = AurexDownloadService.extractAudioToM4a(srcPath, outPath)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "muxVideoAndAudio" -> {
                        val videoPath = call.argument<String>("videoPath").orEmpty()
                        val audioPath = call.argument<String>("audioPath").orEmpty()
                        val outPath = call.argument<String>("outPath").orEmpty()
                        val exportToPublic = call.argument<Boolean>("exportToPublic") ?: false
                        val displayName = call.argument<String>("displayName").orEmpty()
                        runBg {
                            val res = AurexDownloadService.muxVideoAndAudio(
                                videoPath = videoPath,
                                audioPath = audioPath,
                                outPath = outPath,
                                ctx = if (exportToPublic) this@MainActivity else null,
                                displayName = displayName,
                            )
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "exportMediaToGallery" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val name = call.argument<String>("name").orEmpty()
                        val mime = call.argument<String>("mime").orEmpty()
                        val kind = call.argument<String>("kind").orEmpty()
                        runBg {
                            val res = AurexDownloadService.exportMediaToGallery(this@MainActivity, path, name, mime, kind)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "exportFileToDownloads" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val name = call.argument<String>("name").orEmpty()
                        val mime = call.argument<String>("mime").orEmpty()
                        runBg {
                            val res = AurexDownloadService.exportFileToDownloads(this@MainActivity, path, name, mime)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "deleteExportedFile" -> {
                        val uri = call.argument<String>("uri").orEmpty()
                        runBg {
                            val ok = AurexDownloadService.deleteExportedFile(this@MainActivity, uri)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "requestMediaPermissions" -> {
                        requestOsPermissions(AurexMediaHub.requiredPermissions()) { granted ->
                            runOnUiThread { result.success(granted) }
                        }
                    }
                    "scanLocalMedia" -> {
                        val force = call.argument<Boolean>("force") ?: false
                        runBg {
                            val data = AurexMediaHub.scanAllMedia(this@MainActivity, force)
                            runOnUiThread { result.success(data) }
                        }
                    }
                    "getMediaThumb" -> {
                        val uri = call.argument<String>("uri").orEmpty()
                        val isVideo = call.argument<Boolean>("isVideo") ?: true
                        runBg {
                            val path = AurexMediaHub.getMediaThumbPath(this@MainActivity, uri, isVideo)
                            runOnUiThread { result.success(path) }
                        }
                    }
                    "hasAllFilesAccess" -> {
                        result.success(AurexMediaHub.hasAllFilesAccess())
                    }
                    "openAllFilesAccessSettings" -> {
                        result.success(AurexMediaHub.openAllFilesAccessSettings(this@MainActivity))
                    }
                    "deleteLocalMedia" -> {
                        val uri = call.argument<String>("uri").orEmpty()
                        runBg {
                            val ok = AurexMediaHub.deleteLocalMedia(this@MainActivity, uri)
                            if (ok) {
                                runOnUiThread { result.success(true) }
                            } else if (uri.startsWith("content://", ignoreCase = true) && Build.VERSION.SDK_INT >= 30) {
                                runOnUiThread {
                                    val launched = runCatching {
                                        val pi = MediaStore.createDeleteRequest(contentResolver, listOf(Uri.parse(uri)))
                                        pendingDeleteMediaUri = uri
                                        pendingDeleteMediaCb = { deleted -> runCatching { result.success(deleted) } }
                                        @Suppress("DEPRECATION")
                                        startIntentSenderForResult(pi.intentSender, 9406, null, 0, 0, 0)
                                        true
                                    }.getOrDefault(false)
                                    if (!launched) {
                                        pendingDeleteMediaUri = ""
                                        pendingDeleteMediaCb = null
                                        result.success(false)
                                    }
                                }
                            } else {
                                runOnUiThread { result.success(false) }
                            }
                        }
                    }
                    "shareLocalMedia" -> {
                        val uri = call.argument<String>("uri").orEmpty()
                        val mime = call.argument<String>("mime") ?: "*/*"
                        result.success(AurexMediaHub.shareLocalMedia(this@MainActivity, uri, mime))
                    }
                    "clearLocalResume" -> {
                        val key = call.argument<String>("key")
                        AurexMediaHub.clearLocalResume(this@MainActivity, key)
                        result.success(null)
                    }
                    "vaultList" -> {
                        runBg {
val items = AurexMediaHub.listVaultItems(this@MainActivity)
                            runOnUiThread { result.success(items) }
                        }
                    }
                    "vaultHide" -> {
                        val src = call.argument<String>("source").orEmpty()
                        val title = call.argument<String>("title").orEmpty()
                        val origName = call.argument<String>("originalName").orEmpty()
                        val mime = call.argument<String>("mime").orEmpty()
                        val durMs = (call.argument<Number>("durationMs")?.toLong()) ?: 0L
                        val isVid = call.argument<Boolean>("isVideo") ?: true
                        runBg {
                            val res = AurexMediaHub.hideIntoVault(this@MainActivity, src, title, origName, mime, durMs, isVid)
                            val needsConsent = (res["ok"] == true) && (res["needsDeleteConsent"] == true)
                            if (needsConsent && src.startsWith("content://", ignoreCase = true) && Build.VERSION.SDK_INT >= 30) {
                                runOnUiThread {
                                    val launched = runCatching {
                                        val pi = MediaStore.createDeleteRequest(contentResolver, listOf(Uri.parse(src)))
                                        pendingDeleteMediaUri = src
                                        pendingDeleteMediaCb = { deleted ->
                                            val merged = HashMap(res)
                                            merged["sourceDeleted"] = deleted
                                            runCatching { result.success(merged) }
                                        }
                                        @Suppress("DEPRECATION")
                                        startIntentSenderForResult(pi.intentSender, 9406, null, 0, 0, 0)
                                        true
                                    }.getOrDefault(false)
                                    if (!launched) {
                                        pendingDeleteMediaUri = ""
                                        pendingDeleteMediaCb = null
                                        result.success(res)
                                    }
                                }
                            } else {
                                runOnUiThread { result.success(res) }
                            }
                        }
                    }
                    "vaultExport" -> {
                        val id = call.argument<String>("id").orEmpty()
                        runBg {
val res = AurexMediaHub.exportFromVault(this@MainActivity, id)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "vaultDelete" -> {
                        val id = call.argument<String>("id").orEmpty()
                        runBg {
                            val ok = AurexMediaHub.deleteFromVault(this@MainActivity, id)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "vaultShare" -> {
                        val id = call.argument<String>("id").orEmpty()
                        runBg {
                            val res = AurexMediaHub.shareVaultItem(this@MainActivity, id)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "vaultClearShareCache" -> {
                        runBg { AurexMediaHub.clearVaultShareCache(this@MainActivity) }
                        result.success(null)
                    }
                    "shareFile" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val mime = call.argument<String>("mime") ?: "*/*"
                        val uri: Uri? = if (path.startsWith("content://", ignoreCase = true)) {
                            Uri.parse(path)
                        } else {
                            val f = File(path)
                            if (f.exists()) FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", f) else null
                        }
                        if (uri != null) {
                            runCatching {
                                val i = Intent(Intent.ACTION_SEND).apply {
                                    type = mime
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(Intent.createChooser(i, "Share file"))
                            }
                        }
                        result.success(null)
                    }
                    "installApk" -> {
                        val path = call.argument<String>("path").orEmpty()
                        result.success(AurexFileEngine.installApk(this@MainActivity, path))
                    }
                    "saveEditedImage" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val topFrac = call.argument<Double>("top") ?: 0.0
                        val bottomFrac = call.argument<Double>("bottom") ?: 1.0
                        val toGallery = call.argument<Boolean>("saveToGallery") ?: true
                        val asJpg = call.argument<Boolean>("asJpg") ?: false
                        @Suppress("UNCHECKED_CAST")
                        val strokes = (call.argument<List<Map<String, Any>>>("strokes")) ?: emptyList()
                        runBg {
                            val res = AurexFileEngine.saveEditedImage(this@MainActivity, path, topFrac, bottomFrac, strokes, toGallery, asJpg)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "exportImageToGallery" -> {
                        val path = call.argument<String>("path").orEmpty()
                        val name = call.argument<String>("name").orEmpty().ifBlank { "Aurex_${System.currentTimeMillis()}.png" }
                        runBg {
val ok = AurexFileEngine.exportImageToGallery(this@MainActivity, File(path), name)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "exportLocalBackup" -> {
                        val bytes = call.argument<ByteArray>("bytes")
                        val fileName = call.argument<String>("fileName") ?: "Aurex_Backup.axb"
                        if (bytes == null || bytes.isEmpty()) {
                            result.success(mapOf("ok" to false, "error" to "Empty backup payload"))
                        } else {
                            pendingExportBytes = bytes
                            pendingExportCb = { res -> runOnUiThread { result.success(res) } }
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_TITLE, fileName)
                            }
                            runCatching {
                                @Suppress("DEPRECATION")
                                startActivityForResult(intent, 9401)
                            }.onFailure { err ->
                                pendingExportBytes = null
                                pendingExportCb = null
                                result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                            }
                        }
                    }
                    "importLocalBackup" -> {
                        pendingImportCb = { res -> runOnUiThread { result.success(res) } }
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, 9402)
                        }.onFailure { err ->
                            pendingImportCb = null
                            result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                        }
                    }
                    "crashLogEvent" -> {
                        val level = call.argument<String>("level") ?: "I"
                        val tag = call.argument<String>("tag") ?: "Flutter"
                        val msg = call.argument<String>("msg").orEmpty()
                        when (level) {
                            "F" -> AurexCrashVault.recordFatalCrash(tag, msg)
                            "E" -> AurexCrashVault.error(tag, msg)
                            "W" -> AurexCrashVault.warn(tag, msg)
                            else -> AurexCrashVault.info(tag, msg)
                        }
                        result.success(null)
                    }
                    "crashGetReport" -> {
                        runBg {
val rep = AurexCrashVault.collectReport(this@MainActivity)
                            runOnUiThread { result.success(rep) }
                        }
                    }
                    "crashGetLast" -> {
                        result.success(AurexCrashVault.readLastCrash())
                    }
                    "crashClearLog" -> {
                        AurexCrashVault.clearLog()
                        result.success(null)
                    }
                    "getCacheSizeBytes" -> {
                        result.success(AurexCrashVault.cacheSizeBytes(this@MainActivity))
                    }
                    "getFreeStorageBytes" -> {
                        val reqPath = call.argument<String>("path").orEmpty().trim()
                        val freeBytes = runCatching {
                            var target = if (reqPath.isNotEmpty()) File(reqPath) else filesDir
                            if (!target.exists()) target = target.parentFile ?: filesDir
                            if (!target.exists()) target = filesDir
                            android.os.StatFs(target.absolutePath).availableBytes
                        }.getOrDefault(-1L)
                        result.success(freeBytes)
                    }
                    "getStartupElapsedMs" -> {
                        result.success((SystemClock.uptimeMillis() - processCreateUptimeMs).coerceAtLeast(0L))
                    }
                    "audioPlayQueue" -> {
                        @Suppress("UNCHECKED_CAST")
                        val rawTracks = (call.argument<List<Map<String, Any?>>>("tracks")) ?: emptyList()
                        val startIdx = call.argument<Int>("startIndex") ?: 0
                        val shuffle = call.argument<Boolean>("shuffle") ?: false
                        val startPosMs = (call.argument<Number>("startPositionMs")?.toLong()) ?: 0L
                        val tracks = rawTracks.mapNotNull { m ->
                            val u = (m["uri"] as? String).orEmpty().trim()
                            if (u.isEmpty()) null else AudioQueueTrack(
                                uri = u,
                                title = (m["title"] as? String).orEmpty().ifBlank { "Audio Track" },
                                artist = (m["artist"] as? String).orEmpty(),
                                ua = (m["ua"] as? String).orEmpty(),
                                referer = (m["referer"] as? String).orEmpty(),
                                origin = (m["origin"] as? String).orEmpty(),
                                cookie = (m["cookie"] as? String).orEmpty(),
                                isHls = (m["isHls"] as? Boolean) ?: false,
                                isDash = (m["isDash"] as? Boolean) ?: false
                            )
                        }
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.playQueue(this@MainActivity, tracks, startIdx, shuffle, startPosMs)
                        result.success(null)
                    }
                    "audioToggle" -> {
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.togglePlayPause()
                        result.success(null)
                    }
                    "audioNext" -> {
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.next()
                        result.success(null)
                    }
                    "audioPrevious" -> {
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.previous()
                        result.success(null)
                    }
                    "audioSeekTo" -> {
                        val ms = (call.argument<Number>("positionMs")?.toLong()) ?: 0L
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.seekTo(ms)
                        result.success(null)
                    }
                    "audioJumpTo" -> {
                        AurexCentralMediaHub.clearOptimisticHold()
                        AurexAudioEngine.jumpToIndex(call.argument<Int>("index") ?: 0)
                        result.success(null)
                    }
                    "audioRemoveAt" -> {
                        AurexAudioEngine.removeFromQueue(call.argument<Int>("index") ?: 0)
                        result.success(null)
                    }
                    "audioToggleShuffle" -> {
                        AurexAudioEngine.toggleShuffle()
                        result.success(null)
                    }
                    "audioCycleRepeat" -> {
                        AurexAudioEngine.cycleRepeat()
                        result.success(null)
                    }
                    "audioSetSpeed" -> {
                        val sp = (call.argument<Number>("speed")?.toFloat()) ?: 1.0f
                        AurexAudioEngine.setSpeed(sp)
                        result.success(null)
                    }
                    "audioSetSleepTimer" -> {
                        val mins = call.argument<Int>("minutes") ?: 0
                        val eot = call.argument<Boolean>("endOfTrack") ?: false
                        AurexAudioEngine.setSleepTimer(mins, eot)
                        result.success(null)
                    }
                    "audioSetEqPreset" -> {
                        AurexAudioEngine.setEqPreset(call.argument<Int>("preset") ?: 0)
                        result.success(null)
                    }
                    "audioStop" -> {
                        AurexAudioEngine.stopAndRelease()
                        result.success(null)
                    }
                    "configureDoh" -> {
                        val id = call.argument<Int>("id") ?: 0
                        val custom = call.argument<String>("custom").orEmpty()
                        AurexDns.configure(id, custom)
                        result.success(null)
                    }
                    "testDoh" -> {
                        val id = call.argument<Int>("id") ?: 0
                        val custom = call.argument<String>("custom").orEmpty()
                        runBg {
val res = AurexDns.testProvider(id, custom)
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "setCustomFilterRules" -> {
                        @Suppress("UNCHECKED_CAST")
                        val domains = (call.argument<List<String>>("domains")) ?: emptyList()
                        @Suppress("UNCHECKED_CAST")
                        val keywords = (call.argument<List<String>>("keywords")) ?: emptyList()
                        @Suppress("UNCHECKED_CAST")
                        val cosmetic = (call.argument<List<String>>("cosmetic")) ?: emptyList()
                        AurexAdBlocker.setCustomRules(domains, keywords, cosmetic)
                        result.success(null)
                    }
                    "getFilterListsStatus" -> {
                        AurexAdBlocker.warmUp(applicationContext)
                        result.success(AurexAdBlocker.getFilterListsStatus())
                    }
                    "toggleBuiltinFilterList" -> {
                        val id = call.argument<String>("id").orEmpty().trim()
                        val enabled = call.argument<Boolean>("enabled") ?: true
                        AurexAdBlocker.warmUp(applicationContext)
                        if (id.isNotEmpty()) AurexAdBlocker.toggleBuiltinList(id, enabled)
                        result.success(AurexAdBlocker.getFilterListsStatus())
                    }
                    "setFilterUpdateInterval" -> {
                        val days = call.argument<Int>("days") ?: 2
                        AurexAdBlocker.warmUp(applicationContext)
                        AurexAdBlocker.setUpdateIntervalDays(days)
                        result.success(AurexAdBlocker.getFilterListsStatus())
                    }
                    "refreshNativeFilterLists" -> {
                        val force = call.argument<Boolean>("force") ?: true
                        AurexAdBlocker.warmUp(applicationContext)
                        AurexAdBlocker.refreshLists(force = force) {
                            result.success(AurexAdBlocker.getFilterListsStatus())
                        }
                    }
                    "copyImageToClipboard" -> {
                        val imageUrl = call.argument<String>("url").orEmpty().trim()
                        val referer = call.argument<String>("referer").orEmpty().trim()
                        val incognito = call.argument<Boolean>("incognito") ?: false
                        runBg {
val ok = copyImageUrlToClipboard(imageUrl, referer, incognito)
                            runOnUiThread { result.success(ok) }
                        }
                    }
                    "pruneStaleTempCache" -> {
                        runBg { CacheManager.autoTrimIfNeeded(applicationContext); pruneStaleCacheFiles() }
                        result.success(null)
                    }
                    "setWindowSecure" -> {
                        val secure = call.argument<Boolean>("secure") ?: false
                        runOnUiThread {
                            if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        }
                        result.success(null)
                    }
                    "setKeepScreenOn" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        runOnUiThread {
                            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                        result.success(null)
                    }
                    "getWindowBrightness" -> {
                        val lpB = window.attributes.screenBrightness
                        val out: Double = if (lpB in 0.0f..1.0f) {
                            lpB.toDouble()
                        } else {
                            runCatching {
                                val raw = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                                val maxId = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
                                val maxVal = if (maxId != 0) resources.getInteger(maxId).coerceAtLeast(255) else (if (raw > 255) 4095 else 255)
                                (raw.toDouble() / maxVal.toDouble()).coerceIn(0.02, 1.0)
                            }.getOrDefault(0.5)
                        }
                        result.success(out.coerceIn(0.02, 1.0))
                    }
                    "setWindowBrightness" -> {
                        val value = (call.argument<Number>("value")?.toFloat()) ?: -1f
                        runOnUiThread {
                            val lp = window.attributes
                            lp.screenBrightness = if (value < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else value.coerceIn(0.02f, 1.0f)
                            window.attributes = lp
                        }
                        result.success(null)
                    }
                    "getMediaVolume" -> {
                        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        val max = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                        val cur = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8
                        result.success(cur.toDouble() / max.toDouble())
                    }
                    "setMediaVolume" -> {
                        val frac = (call.argument<Number>("value")?.toDouble() ?: 0.5).coerceIn(0.0, 1.0)
                        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        if (am != null) {
                            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val target = (frac * max).toInt().coerceIn(0, max)
                            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                        }
                        result.success(null)
                    }
                    "clearPrivateWebViewData" -> {
                        runCatching { WebViewDatabase.getInstance(this@MainActivity).clearFormData() }
                        runCatching { WebViewDatabase.getInstance(this@MainActivity).clearHttpAuthUsernamePassword() }
                        result.success(null)
                    }
                    "exitWebFullscreenIfActive" -> {
                        val wasFs = fullscreenContainer != null
                        if (wasFs) exitWebFullscreen()
                        result.success(wasFs)
                    }
                    "setImmersiveSystemBars" -> {
                        val immersive = call.argument<Boolean>("immersive") ?: false
                        runOnUiThread { setImmersiveSystemBars(immersive) }
                        result.success(true)
                    }
                    "setPlayerOrientationPolicy" -> {
                        val allow = call.argument<Boolean>("allowLandscape") ?: false
                        allowProgrammaticLandscape = allow
                        result.success(true)
                    }
                    "ensureNotificationPermission" -> {
                        if (Build.VERSION.SDK_INT >= 33) {
                            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                                this@MainActivity, android.Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                requestOsPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)) { ok ->
                                    runOnUiThread { result.success(ok) }
                                }
                            } else {
                                result.success(true)
                            }
                        } else {
                            result.success(true)
                        }
                    }
                    "enterBrowserPip" -> {
                        result.success(enterBrowserPip())
                    }
                    "exitWithPip" -> {
                        result.success(exitWithPip())
                    }
                    "suppressAutoPipImmediately" -> {
                        suppressAutoPipImmediately()
                        result.success(null)
                    }
                    "prewarmPlayer" -> {
                        SeamlessPlayerHandoff.prewarm(
                            appContext = applicationContext,
                            url = call.argument<String>("url").orEmpty(),
                            audioUrl = call.argument<String>("audioUrl").orEmpty(),
                            ua = call.argument<String>("ua").orEmpty(),
                            referer = call.argument<String>("referer").orEmpty(),
                            origin = call.argument<String>("origin").orEmpty(),
                            cookie = call.argument<String>("cookie").orEmpty(),
                            isHls = call.argument<Boolean>("isHls") ?: false,
                            isDash = call.argument<Boolean>("isDash") ?: false,
                            startPosMs = (call.argument<Number>("startPosMs")?.toLong() ?: 0L).coerceAtLeast(0L)
                        )
                        result.success(null)
                    }
                    "releasePrewarmedPlayer" -> {
                        SeamlessPlayerHandoff.releasePrewarmed()
                        result.success(null)
                    }
                    "clearActiveWebView" -> {
                        webViewFactory?.clearActiveView()
                        if (!pipHasLiveMiniPip) {
                            autoPipVideoPlaying = false
                            pipPlaying = false
                            pipEligibleTab = false
                            pipPageUrl = ""
                            pipDurationSec = 0.0
                            lastPlayingStartAt = 0L
                            refreshSystemPipParams()
                        }
                        result.success(null)
                    }
                    "syncMediaPipState" -> {
                        val playingVideo = call.argument<Boolean>("playingVideo") ?: false
                        autoPipEnabled = call.argument<Boolean>("autoPip") ?: true
                        val bgNotif = call.argument<Boolean>("bgNotif") ?: false
                        val title = call.argument<String>("title").orEmpty()
                        val subtitle = call.argument<String>("subtitle").orEmpty()
                        val playing = call.argument<Boolean>("playing") ?: false
                        val thumbUrl = call.argument<String>("thumbUrl").orEmpty()
                        val hasNextArg = call.argument<Boolean>("hasNext")
                        val eligibleArg = call.argument<Boolean>("eligible")
                        val liveMiniPipArg = call.argument<Boolean>("hasLiveMiniPip")
                        val inlineWebActiveArg = call.argument<Boolean>("inlineWebPlayerActive")
                        val audioOnlyArg = call.argument<Boolean>("audioOnly")
                        val durationSecArg = call.argument<Number>("durationSec")?.toDouble()
                        val positionSecArg = call.argument<Number>("positionSec")?.toDouble()
                        val rateArg = call.argument<Number>("rate")?.toFloat() ?: 1.0f
                        val mediaTabIdArg = call.argument<Number>("mediaTabId")?.toInt()
                        val pageUrlArg = call.argument<String>("pageUrl")
                        val isPrivateArg = call.argument<Boolean>("isPrivate") ?: false
                        if (mediaTabIdArg != null && mediaTabIdArg >= 0) {
                            webViewFactory?.setLastMediaViewId(mediaTabIdArg)
                        }
                        if (eligibleArg != null) pipEligibleTab = eligibleArg
                        if (liveMiniPipArg != null) pipHasLiveMiniPip = liveMiniPipArg
                        if (inlineWebActiveArg != null) pipInlineWebPlayerActive = inlineWebActiveArg
                        if (audioOnlyArg != null) pipAudioOnlyActive = audioOnlyArg
                        if (durationSecArg != null) pipDurationSec = durationSecArg
                        if (pageUrlArg != null) pipPageUrl = pageUrlArg
                        val effPlayingVideo = playingVideo && !pipAudioOnlyActive &&
                            (pipEligibleTab || pipHasLiveMiniPip) && !isNonVideoFeedPage(pipPageUrl)
                        autoPipVideoPlaying = effPlayingVideo
                        pipTitle = title
                        pipSubtitle = subtitle
                        pipPlaying = playing && !pipAudioOnlyActive && (pipEligibleTab || pipHasLiveMiniPip) && !isNonVideoFeedPage(pipPageUrl)
                        if (hasNextArg != null) pipHasNext = hasNextArg
                        if (effPlayingVideo) {
                            if (lastPlayingStartAt == 0L) lastPlayingStartAt = SystemClock.uptimeMillis()
                        } else if (!ActiveInlinePlayerRegistry.isPlaying()) {
                            lastPlayingStartAt = 0L
                        }
                        val posMs = if (positionSecArg != null && positionSecArg.isFinite() && positionSecArg >= 0.0) (positionSecArg * 1000.0).toLong() else -1L
                        val durMs = if (durationSecArg != null && durationSecArg.isFinite() && durationSecArg > 0.0) (durationSecArg * 1000.0).toLong() else -1L
                        val webSource = if (ActiveInlinePlayerRegistry.hasActivePlayer()) MediaSourceType.EXO_VIDEO else MediaSourceType.WEB
                        if (bgNotif && playing) {
                            AurexCentralMediaHub.updateFromSource(
                                ctx = this@MainActivity,
                                sourceType = webSource,
                                sourceId = pageUrlArg.orEmpty(),
                                tabViewId = mediaTabIdArg ?: -1,
                                title = title,
                                artist = subtitle,
                                artworkUrl = thumbUrl,
                                isPlaying = true,
                                positionMs = posMs,
                                durationMs = durMs,
                                rate = rateArg,
                                canNext = hasNextArg ?: true,
                                canPrev = true,
                                isVideo = effPlayingVideo,
                                isPrivate = isPrivateArg,
                                showNotification = true,
                                keepAliveWhenPaused = true
                            )
                        } else if (bgNotif && (AurexCentralMediaHub.activeSourceType() == webSource || AurexBackgroundMediaService.isRunning()) && title.isNotBlank()) {
                            // Keep FGS + notification alive in Paused state so user can resume or track switch never drops background playback
                            AurexCentralMediaHub.updateFromSource(
                                ctx = this@MainActivity,
                                sourceType = webSource,
                                sourceId = pageUrlArg.orEmpty(),
                                tabViewId = mediaTabIdArg ?: -1,
                                title = title,
                                artist = subtitle,
                                artworkUrl = thumbUrl,
                                isPlaying = false,
                                positionMs = posMs,
                                durationMs = durMs,
                                rate = rateArg,
                                canNext = hasNextArg ?: true,
                                canPrev = true,
                                isVideo = effPlayingVideo,
                                isPrivate = isPrivateArg,
                                showNotification = true,
                                keepAliveWhenPaused = true
                            )
                        } else {
                            AurexCentralMediaHub.stopSource(this@MainActivity, webSource)
                        }
                        refreshSystemPipParams()
                        result.success(null)
                    }
                    "centralMediaAction" -> {
                        val act = call.argument<String>("action").orEmpty()
                        if (act.isNotEmpty()) AurexCentralMediaHub.dispatchCommand(this@MainActivity, act)
                        result.success(null)
                    }
                    "centralMediaSeek" -> {
                        val posMs = call.argument<Number>("positionMs")?.toLong() ?: 0L
                        AurexCentralMediaHub.dispatchCommand(this@MainActivity, "seek", posMs)
                        result.success(null)
                    }
                    "centralMediaGetState" -> {
                        result.success(AurexCentralMediaHub.currentSnapshot().toMap())
                    }
                    "fireHaptic" -> {
                        val kind = call.argument<String>("kind").orEmpty()
                        Haptics.fireByName(window.decorView, kind)
                        result.success(null)
                    }
                    "setHapticConfig" -> {
                        Haptics.enabled = call.argument<Boolean>("enabled") ?: true
                        Haptics.applyIntensity(call.argument<Int>("intensity") ?: 3)
                        result.success(null)
                    }
                    "setReducedMotion" -> {
                        val on = call.argument<Boolean>("enabled") ?: false
                        PerfTier.applyReducedMotion(on)
                        result.success(null)
                    }
                    "reportFullyDrawn" -> {
                        StartupTimer.markFirstFrame(this@MainActivity)
                        result.success(null)
                    }
                    "getDeviceTelemetry" -> {
                        val snap = MemoryWatchdog.snapshot(applicationContext)
                        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                        result.success(mapOf(
                            "sdkInt" to Build.VERSION.SDK_INT,
                            "totalRamMb" to snap.totalMb,
                            "availRamMb" to snap.availMb,
                            "appRamMb" to snap.appMb,
                            "lowMemory" to snap.lowMemory,
                            "cpuCores" to Runtime.getRuntime().availableProcessors(),
                            "isLowRamDevice" to (am?.isLowRamDevice == true),
                            "memoryClassMb" to (am?.memoryClass ?: 256),
                            "largeMemoryClassMb" to (am?.largeMemoryClass ?: 512),
                            "systemReducedMotion" to PerfTier.systemReducedMotion,
                            "thermalWarm" to PerfTier.thermalWarm,
                            "powerSaveMode" to PerfTier.powerSaveMode,
                            "netOnline" to NetworkAdvisor.isOnline(applicationContext),
                            "netMetered" to NetworkAdvisor.isMetered(applicationContext),
                            "netDataSaver" to NetworkAdvisor.isDataSaverOn(applicationContext),
                            "netSlow" to NetworkAdvisor.isSlowNetwork(applicationContext),
                            "netDownstreamKbps" to NetworkAdvisor.downstreamKbps(applicationContext),
                            "netTransport" to NetworkAdvisor.transportType(applicationContext),
                            "netLabel" to NetworkAdvisor.statusLabel(applicationContext)
                        ))
                    }
                    "getHardwareDecoderCaps" -> {
                        runBg {
                            val mimes = listOf("video/avc", "video/x-vnd.on2.vp9", "video/av01", "video/hevc")
                            val codecsMap = HashMap<String, List<Int>>()
                            runCatching {
                                val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                                for (mime in mimes) {
                                    var maxLong = 1920
                                    var maxShort = 1080
                                    var maxFps = 60
                                    for (info in infos) {
                                        if (info.isEncoder) continue
                                        if (Build.VERSION.SDK_INT >= 29 && !info.isHardwareAccelerated) continue
                                        val match = info.supportedTypes.firstOrNull { it.equals(mime, true) } ?: continue
                                        val vc = info.getCapabilitiesForType(match).videoCapabilities ?: continue
                                        val w = vc.supportedWidths.upper
                                        val h = vc.supportedHeights.upper
                                        val lo = maxOf(w, h)
                                        val sh = minOf(w, h)
                                        if (lo > maxLong) maxLong = lo
                                        if (sh > maxShort) maxShort = sh
                                        val fps = vc.supportedFrameRates.upper
                                        if (fps > maxFps) maxFps = fps
                                    }
                                    codecsMap[mime] = listOf(maxLong, maxShort, maxFps)
                                }
                            }
                            val res = mapOf(
                                "hw2k" to DeviceCaps.supportsHeight(1440),
                                "hw4k" to DeviceCaps.supportsHeight(2160),
                                "hw8k" to DeviceCaps.supportsHeight(4320),
                                "codecs" to codecsMap
                            )
                            runOnUiThread { result.success(res) }
                        }
                    }
                    "setDynamicIsland" -> {
                        val on = call.argument<Boolean>("enabled") ?: true
                        NotifIsland.enabled = on
                        result.success(null)
                    }
                    "getNotifIslandStatus" -> {
                        val notifGranted = if (Build.VERSION.SDK_INT >= 33) {
                            androidx.core.content.ContextCompat.checkSelfPermission(
                                this@MainActivity, android.Manifest.permission.POST_NOTIFICATIONS
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        } else true
                        result.success(mapOf(
                            "osLabel" to NotifIsland.osIslandLabel,
                            "supportsLiveUpdates" to NotifIsland.supportsAndroid16LiveUpdates,
                            "supportsSystemIsland" to NotifIsland.supportsSystemIsland,
                            "canPostLiveUpdates" to NotifIsland.canPostLiveUpdates(this@MainActivity),
                            "notifGranted" to notifGranted,
                            "sdkInt" to Build.VERSION.SDK_INT,
                            "enabled" to NotifIsland.enabled
                        ))
                    }
                    "openLiveUpdatesSettings" -> {
                        NotifIsland.openLiveUpdatesSettings(this@MainActivity)
                        result.success(null)
                    }
                    "openDownloadsFolder" -> {
                        result.success(openDownloadsFolder(this@MainActivity))
                    }
                    "rescuePageStreams" -> {
                        val targetUrl = call.argument<String>("url").orEmpty()
                        val timeoutMs = (call.argument<Number>("timeoutMs")?.toLong() ?: 7500L).coerceIn(3000L, 12000L)
                        val isYt = call.argument<Boolean>("isYouTube") ?: false
                        AurexStreamRescue.rescue(this@MainActivity, targetUrl, timeoutMs, isYt) { payload ->
                            runOnUiThread { runCatching { result.success(payload) } }
                        }
                    }
                    "extList" -> {
                        result.success(AurexExtensionEngine.listExtensions(applicationContext))
                    }
                    "extToggle" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val enabled = call.argument<Boolean>("enabled") ?: true
                        val ok = AurexExtensionEngine.toggleExtension(applicationContext, id, enabled)
                        AurexExtensionBackgroundHost.syncEnabled(applicationContext)
                        result.success(ok)
                    }
                    "extSetPinned" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val pinned = call.argument<Boolean>("pinned") ?: true
                        result.success(AurexExtensionEngine.setPinned(applicationContext, id, pinned))
                    }
                    "extSetAllowInIncognito" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val allow = call.argument<Boolean>("allow") ?: false
                        result.success(AurexExtensionEngine.setAllowInIncognito(applicationContext, id, allow))
                    }
                    "extSetSitePaused" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val host = call.argument<String>("host").orEmpty()
                        val paused = call.argument<Boolean>("paused") ?: false
                        result.success(AurexExtensionEngine.setSitePaused(applicationContext, id, host, paused))
                    }
                    "extRemove" -> {
                        val id = call.argument<String>("id").orEmpty()
                        val ok = AurexExtensionEngine.removeExtension(applicationContext, id)
                        AurexExtensionBackgroundHost.stopExtension(id)
                        result.success(ok)
                    }
                    "extBuildManualRunScript" -> {
                        val id = call.argument<String>("id").orEmpty()
                        result.success(AurexExtensionEngine.buildManualRunScript(applicationContext, id) ?: "")
                    }
                    "extInstallFromStore" -> {
                        val input = call.argument<String>("input").orEmpty()
                        runBg {
                            val res = AurexExtensionEngine.installFromChromeWebStore(applicationContext, input)
                            if (res["ok"] == true) AurexExtensionBackgroundHost.syncEnabled(applicationContext)
                            runOnUiThread { runCatching { result.success(res) } }
                        }
                    }
                    "extInstallFromCrxUrl" -> {
                        val url = call.argument<String>("url").orEmpty()
                        val fileName = call.argument<String>("fileName")
                        runBg {
                            val res = AurexExtensionEngine.installFromCrxUrl(applicationContext, url, fileName)
                            if (res["ok"] == true) AurexExtensionBackgroundHost.syncEnabled(applicationContext)
                            runOnUiThread { runCatching { result.success(res) } }
                        }
                    }
                    "extUpdateAll" -> {
                        runBg {
                            val res = AurexExtensionEngine.updateAllStoreExtensions(applicationContext)
                            AurexExtensionBackgroundHost.syncEnabled(applicationContext)
                            runOnUiThread { runCatching { result.success(res) } }
                        }
                    }
                    "extReloadBackground" -> {
                        val id = call.argument<String>("id").orEmpty()
                        result.success(AurexExtensionBackgroundHost.reloadExtension(applicationContext, id))
                    }
                    "extClearStorage" -> {
                        val id = call.argument<String>("id").orEmpty()
                        result.success(AurexExtensionEngine.clearAllStorage(applicationContext, id))
                    }
                    "extUpdateOne" -> {
                        val id = call.argument<String>("id").orEmpty()
                        runBg {
                            val res = AurexExtensionEngine.updateStoreExtension(applicationContext, id)
                            if (res["ok"] == true) AurexExtensionBackgroundHost.reloadExtension(applicationContext, id)
                            runOnUiThread { runCatching { result.success(res) } }
                        }
                    }
                    "extReorder" -> {
                        @Suppress("UNCHECKED_CAST")
                        val ids = call.argument<List<String>>("orderedIds") ?: call.argument<List<String>>("ids") ?: emptyList()
                        result.success(AurexExtensionEngine.reorderExtensions(applicationContext, ids))
                    }
                    "extGetLogs" -> {
                        val id = call.argument<String>("id").orEmpty()
                        result.success(AurexExtensionEngine.getExtLogs(id))
                    }
                    "extClearLogs" -> {
                        val id = call.argument<String>("id").orEmpty()
                        AurexExtensionEngine.clearExtLogs(id)
                        result.success(true)
                    }
                    "extListContextMenus" -> {
                        val ctx = call.argument<String>("context") ?: "link"
                        result.success(AurexExtensionBackgroundHost.listContextMenus(ctx))
                    }
                    "extTriggerContextMenu" -> {
                        val extId = call.argument<String>("extId").orEmpty()
                        val menuId = call.argument<String>("menuId").orEmpty()
                        val linkUrl = call.argument<String>("linkUrl").orEmpty()
                        val srcUrl = call.argument<String>("srcUrl").orEmpty()
                        val pageUrl = call.argument<String>("pageUrl").orEmpty()
                        val selectionText = call.argument<String>("selectionText").orEmpty()
                        AurexExtensionBackgroundHost.dispatchContextMenuClick(extId, menuId, linkUrl, srcUrl, pageUrl, selectionText)
                        result.success(true)
                    }
                    "extPickAndInstallFile" -> {
                        pendingExtInstallCb = { res -> runOnUiThread { runCatching { result.success(res) } } }
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, 9405)
                        }.onFailure { err ->
                            pendingExtInstallCb = null
                            result.success(mapOf("ok" to false, "error" to (err.message ?: "Picker failed")))
                        }
                    }
                    "getRustCoreStatus" -> {
                        result.success(mapOf(
                            "available" to AurexRustCore.isAvailable,
                            "version" to AurexRustCore.version(),
                            "platform" to "android-jni"
                        ))
                    }
                    "syncDistractionCss" -> {
                        val host = call.argument<String>("host").orEmpty()
                        val incognito = call.argument<Boolean>("incognito") ?: false
                        val css = call.argument<String>("css").orEmpty()
                        AurexDistractionCache.setHostCss(applicationContext, host, incognito, css)
                        result.success(null)
                    }
                    "syncAllDistractionCss" -> {
                        @Suppress("UNCHECKED_CAST")
                        val rawMap = call.argument<Map<String, String>>("map") ?: emptyMap()
                        AurexDistractionCache.replaceAllNormal(applicationContext, rawMap)
                        result.success(null)
                    }
                    "clearDistractionCss" -> {
                        val incognitoOnly = call.argument<Boolean>("incognitoOnly") ?: false
                        AurexDistractionCache.clear(applicationContext, incognitoOnly)
                        result.success(null)
                    }
                    "exitApp" -> {
                        finish()
                        result.success(null)
                    }
                    else -> result.notImplemented()
                }
            }
        }
        registerDownloadOsObservers()
    }

    private fun isCurrentlyOnWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        return if (Build.VERSION.SDK_INT >= 23 && cm != null) {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        } else true
    }

    private fun emitWifiStateIfChanged() {
        NetworkAdvisor.invalidateCache()
        val onWifi = isCurrentlyOnWifi()
        val online = NetworkAdvisor.isOnline(applicationContext)
        val metered = NetworkAdvisor.isMetered(applicationContext)
        val dataSaver = NetworkAdvisor.isDataSaverOn(applicationContext)
        val slow = NetworkAdvisor.isSlowNetwork(applicationContext)
        val downKbps = NetworkAdvisor.downstreamKbps(applicationContext)
        val transport = NetworkAdvisor.transportType(applicationContext)
        val label = NetworkAdvisor.statusLabel(applicationContext)
        val bwBucket = when {
            downKbps <= 0 -> 0
            downKbps < 1_500 -> 1
            downKbps < 8_000 -> 2
            downKbps < 35_000 -> 3
            downKbps < 120_000 -> 4
            else -> 5
        }
        val sig = "$onWifi|$online|$metered|$dataSaver|$slow|$transport|$bwBucket"
        if (lastKnownWifi == onWifi && lastKnownNetSig == sig) return
        lastKnownWifi = onWifi
        lastKnownNetSig = sig
        val payload = mapOf(
            "onWifi" to onWifi,
            "netOnline" to online,
            "netMetered" to metered,
            "netDataSaver" to dataSaver,
            "netSlow" to slow,
            "netDownstreamKbps" to downKbps,
            "netTransport" to transport,
            "netLabel" to label
        )
        runOnUiThread {
            runCatching { nativeChannel?.invokeMethod("onNetworkStateChanged", payload) }
        }
    }

    private fun registerDownloadOsObservers() {
        unregisterDownloadOsObservers()
        lastKnownWifi = isCurrentlyOnWifi()
        lastKnownNetSig = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = emitWifiStateIfChanged()
                override fun onLost(network: Network) = emitWifiStateIfChanged()
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = emitWifiStateIfChanged()
            }
            if (Build.VERSION.SDK_INT >= 24) {
                cm.registerDefaultNetworkCallback(cb)
            } else {
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(req, cb)
            }
            networkCallback = cb
        }
        runCatching {
            val rx = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_POWER_CONNECTED -> runOnUiThread {
                            runCatching { nativeChannel?.invokeMethod("onPowerStateChanged", mapOf("charging" to true)) }
                        }
                        Intent.ACTION_POWER_DISCONNECTED -> runOnUiThread {
                            runCatching { nativeChannel?.invokeMethod("onPowerStateChanged", mapOf("charging" to false)) }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                rx,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            powerReceiver = rx
        }
    }

    private fun unregisterDownloadOsObservers() {
        networkCallback?.let { cb ->
            runCatching {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        powerReceiver?.let { rx ->
            runCatching { unregisterReceiver(rx) }
        }
        powerReceiver = null
    }

    fun launchFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams?
    ): Boolean {
        pendingFileChooserCb?.onReceiveValue(null)
        pendingFileChooserCb = callback
        return runCatching {
            val allowMultiple = params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
            val accept = params?.acceptTypes?.filter { it.isNotBlank() }.orEmpty()
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (accept.size == 1 && accept.first().contains('/')) accept.first() else "*/*"
                if (accept.size > 1) {
                    val mimes = accept.filter { it.contains('/') }.toTypedArray()
                    if (mimes.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, mimes)
                }
                if (allowMultiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(Intent.createChooser(intent, "Choose file"), 9403)
            true
        }.getOrElse {
            pendingFileChooserCb = null
            callback.onReceiveValue(null)
            false
        }
    }

    fun requestOsPermissions(perms: Array<String>, onResult: (Boolean) -> Unit) {
        pendingPermCallback = onResult
        ActivityCompat.requestPermissions(this, perms, 9201)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 9201) {
            val cb = pendingPermCallback
            pendingPermCallback = null
            cb?.invoke(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun setImmersiveSystemBars(immersive: Boolean) {
        flutterImmersiveActive = immersive
        if (immersive) {
            reapplyImmersiveWithSettle("flutter_immersive")
        } else {
            immersiveReassertToken++
            clearImmersiveLayoutListener()
            AurexSystemBars.applyNormal(window)
            applyTrueEdgeToEdge()
            // Re-assert on next animation frame and notify Flutter once insets/layout settle
            window.decorView.postOnAnimation {
                if (!isImmersiveActive() && !isInPipNow()) {
                    AurexSystemBars.applyNormal(window)
                    notifyWindowMetricsSettled("flutter_normal")
                }
            }
        }
    }

    fun enterWebFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        exitWebFullscreen()
        applyTrueEdgeToEdge()
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        (window.decorView as? ViewGroup)?.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        fullscreenContainer = container
        fullscreenCallback = callback
        allowProgrammaticLandscape = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        reapplyImmersiveWithSettle("native_web_fullscreen_enter")
        runCatching { nativeChannel?.invokeMethod("onNativeFullscreenChanged", mapOf("active" to true)) }
    }

    fun exitWebFullscreen() {
        val hadContainer = fullscreenContainer != null
        val c = fullscreenContainer
        fullscreenContainer = null
        if (c != null) {
            (c.parent as? ViewGroup)?.removeView(c)
        }
        val cb = fullscreenCallback
        fullscreenCallback = null
        runCatching { cb?.onCustomViewHidden() }
        allowProgrammaticLandscape = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        immersiveReassertToken++
        clearImmersiveLayoutListener()
        AurexSystemBars.applyNormal(window)
        applyTrueEdgeToEdge()
        if (hadContainer) {
            notifyWindowMetricsSettled("native_web_fullscreen_exit")
            runCatching { nativeChannel?.invokeMethod("onNativeFullscreenChanged", mapOf("active" to false)) }
        }
    }

    private fun suppressAutoPipForInternalLaunch(durationMs: Long = 1_400L) {
        suppressPipUntilMs = SystemClock.uptimeMillis() + durationMs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isFinishing && !isDestroyed) {
            runCatching { setPictureInPictureParams(buildPipParams(allowAutoEnter = false)) }
        }
    }


    private fun isNonVideoFeedPage(url: String): Boolean {
        if (url.isBlank()) return false
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val h = u.host?.lowercase().orEmpty()
        if (h == "music.youtube.com") return false
        if (h != "youtube.com" && h != "m.youtube.com" && h != "www.youtube.com" && !h.endsWith(".youtube.com")) return false
        val p = (u.path ?: "/").lowercase()
        return !(p.startsWith("/watch") || p.startsWith("/shorts") || p.startsWith("/live") || p.startsWith("/embed") || p.startsWith("/clip"))
    }

    private fun hasActiveVideoForPip(allowPausedExo: Boolean = false): Boolean {
        if (pipAudioMode) return false
        if (ActiveInlinePlayerRegistry.hasActivePlayer()) {
            return ActiveInlinePlayerRegistry.isPipAllowed() &&
                (allowPausedExo || ActiveInlinePlayerRegistry.isPlaying())
        }
        if (pipAudioOnlyActive) return false
        if (pipHasLiveMiniPip && autoPipVideoPlaying) return true
        if (!pipEligibleTab) return false
        if (isNonVideoFeedPage(pipPageUrl)) return false
        // Strictly require visibly rendered playing video; audio-only playback must never trigger System PiP.
        return autoPipVideoPlaying
    }

    private fun registerPipActionReceiver() {
        if (pipReceiver != null) return
        val filter = IntentFilter().apply {
            addAction(AurexHostBridge.ACTION_PIP_AUDIO)
            addAction(AurexHostBridge.ACTION_PIP_PLAY_PAUSE)
            addAction(AurexHostBridge.ACTION_PIP_NEXT)
        }
        val recv = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                if (!PipSupport.acceptTap(action)) return
                when (action) {
                    AurexHostBridge.ACTION_PIP_PLAY_PAUSE -> {
                        val nextPlaying = !pipPlaying
                        pipPlaying = nextPlaying
                        val cmd = if (nextPlaying) "play" else "pause"
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(this@MainActivity, cmd)
                        } else if (ActiveInlinePlayerRegistry.hasActivePlayer()) {
                            ActiveInlinePlayerRegistry.togglePlayPause()
                        } else {
                            val wv = webViewFactory?.mediaTargetWebView()
                            wv?.let { runCatching { it.onResume(); it.resumeTimers() } }
                            if (nextPlaying) wv?.playFromBg() else webViewFactory?.pauseAllMedia()
                        }
                        runCatching { nativeChannel?.invokeMethod("onPipAction", mapOf("action" to "play_pause", "playing" to nextPlaying)) }
                        PipSupport.resetSent()
                        refreshSystemPipParams()
                        pipHandler.postDelayed({ refreshSystemPipParams() }, 420L)
                    }
                    AurexHostBridge.ACTION_PIP_NEXT -> {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(this@MainActivity, "next")
                        } else {
                            val wv = webViewFactory?.mediaTargetWebView()
                            wv?.let { runCatching { it.onResume(); it.resumeTimers() } }
                            wv?.armBackgroundTransition(6_000L, forcePlaying = true)
                            wv?.playNextFromPip()
                        }
                        runCatching { nativeChannel?.invokeMethod("onPipAction", mapOf("action" to "next")) }
                        pipHandler.postDelayed({ refreshSystemPipParams() }, 1_050L)
                    }
                    AurexHostBridge.ACTION_PIP_AUDIO -> {
                        pipAudioMode = true
                        suppressAutoPipForInternalLaunch(2_200L)
                        val wv = webViewFactory?.mediaTargetWebView()
                        wv?.pipLowPower = true
                        wv?.backgroundMediaActive = true
                        wv?.armBackgroundTransition(5_200L, forcePlaying = true)
                        runCatching { nativeChannel?.invokeMethod("onPipAction", mapOf("action" to "audio")) }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
                            runCatching { moveTaskToBack(true) }
                            pipHandler.postDelayed({
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
                                    runCatching {
                                        startActivity(Intent(Intent.ACTION_MAIN).apply {
                                            addCategory(Intent.CATEGORY_HOME)
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        })
                                    }
                                }
                            }, 450L)
                        }
                    }
                }
            }
        }
        pipReceiver = recv
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(recv, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(recv, filter)
            }
        }
    }

    private fun canTriggerAutoPipNow(fromPause: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return false
        val hasExo = ActiveInlinePlayerRegistry.hasActivePlayer()
        if ((!autoPipEnabled && !hasExo) || pipAudioMode) return false
        if (!hasExo && pipAudioOnlyActive) return false
        val now = SystemClock.uptimeMillis()
        if (now < suppressPipUntilMs) return false
        if (fromPause && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) return false
        if (!PipSupport.isScreenInteractiveAndUnlocked(this)) return false
        if (webViewFactory?.isActiveIncognito() == true && !ActiveInlinePlayerRegistry.hasActivePlayer()) return false
        if (!hasActiveVideoForPip()) return false
        if (now < pipTrustUntilMs || ActiveInlinePlayerRegistry.isPlaying() || pipDurationSec >= 5.0) return true
        val startedAt = lastPlayingStartAt
        return startedAt > 0L && (now - startedAt) >= 600L
    }

    private fun tryEnterPipOnLeave(fromPause: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) return false
        val now = SystemClock.uptimeMillis()
        if (now - pipEnterRequestedAtMs < 900L || now - pipTransitioningAtMs < 1_200L) return false
        if (!canTriggerAutoPipNow(fromPause = fromPause)) return false
        return enterBrowserPip()
    }

    private fun buildPipParams(allowAutoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val hasExo = ActiveInlinePlayerRegistry.hasActivePlayer()
        val wv = webViewFactory?.pipTargetWebView()
        val w: Int
        val h: Int
        val playing: Boolean
        val muted: Boolean
        val hasNext: Boolean
        var sourceRect: Rect? = null
        if (hasExo) {
            w = ActiveInlinePlayerRegistry.videoWidth()
            h = ActiveInlinePlayerRegistry.videoHeight()
            playing = ActiveInlinePlayerRegistry.isPlaying() || pipPlaying
            muted = ActiveInlinePlayerRegistry.isMuted() || pipMuted
            hasNext = pipHasNext
            sourceRect = ActiveInlinePlayerRegistry.videoRectInWindow()
        } else {
            val rect = wv?.videoRectInWindow
            val viewH = wv?.height ?: 0
            val isStretchedPortrait = rect != null && viewH > 0 &&
                rect.height() > rect.width() &&
                rect.height() >= (viewH * 0.7f).toInt()
            if (rect != null && rect.width() >= 40 && rect.height() >= 40 && !isStretchedPortrait) {
                w = rect.width()
                h = rect.height()
                sourceRect = rect
            } else {
                w = 16
                h = 9
            }
            playing = pipPlaying || (wv?.isMediaPlaying == true)
            muted = PipSupport.mutedOr((wv?.isMediaMuted == true) || pipMuted)
            hasNext = PipSupport.hasNextOr((wv?.hasNextMedia == true) || pipHasNext)
        }
        builder.setAspectRatio(PipSupport.aspect(w, h))
        val decorW = window.decorView.width
        val decorH = window.decorView.height
        if (sourceRect != null &&
            sourceRect.left >= 0 && sourceRect.top >= 0 &&
            sourceRect.width() >= 40 && sourceRect.height() >= 40 &&
            (decorW <= 0 || sourceRect.right <= decorW) &&
            (decorH <= 0 || sourceRect.bottom <= decorH)
        ) {
            runCatching { builder.setSourceRectHint(sourceRect) }
        }
        builder.setActions(PipSupport.buildActions(this, playing, muted, hasNext))
        PipSupport.applyMeta(
            builder,
            (if (hasExo) ActiveInlinePlayerRegistry.title().ifBlank { pipTitle } else pipTitle).ifBlank { wv?.title },
            pipSubtitle
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(allowAutoEnter && canTriggerAutoPipNow(fromPause = false))
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun refreshSystemPipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return
        runCatching { setPictureInPictureParams(buildPipParams(allowAutoEnter = true)) }
    }

    override fun enterBrowserPip(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing || isDestroyed) return false
        if (webViewFactory?.isActiveIncognito() == true && !ActiveInlinePlayerRegistry.hasActivePlayer()) return false
        if (!hasActiveVideoForPip(allowPausedExo = true)) return false
        pipEnterRequestedAtMs = SystemClock.uptimeMillis()
        return runCatching {
            val wv = webViewFactory?.pipTargetWebView()
            if (!ActiveInlinePlayerRegistry.hasActivePlayer()) {
                wv?.armBackgroundTransition(5_200L, forcePlaying = true)
                wv?.prepareForPip()
                runCatching { wv?.evaluateJavascript("try{if(window.__lqPip)window.__lqPip.enter(true);}catch(e){}", null) }
            }
            runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to true)) }
            PipSupport.resetSent()
            val entered = enterPictureInPictureMode(buildPipParams(allowAutoEnter = false))
            if (!entered) {
                if (!ActiveInlinePlayerRegistry.hasActivePlayer() && !pipHasLiveMiniPip && !pipInlineWebPlayerActive) {
                    runCatching { wv?.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null) }
                }
                runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to false)) }
            }
            entered
        }.getOrElse {
            if (!ActiveInlinePlayerRegistry.hasActivePlayer() && !pipHasLiveMiniPip && !pipInlineWebPlayerActive) {
                runCatching { webViewFactory?.activeWebView()?.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null) }
            }
            runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to false)) }
            false
        }
    }

    override fun exitWithPip(): Boolean {
        if (!canTriggerAutoPipNow(fromPause = false)) return false
        return enterBrowserPip()
    }

    override fun suppressAutoPipImmediately() {
        autoPipVideoPlaying = false
        pipPlaying = false
        lastPlayingStartAt = 0L
        suppressAutoPipForInternalLaunch(1_400L)
    }

    override fun syncPipFromBridge(playing: Boolean, muted: Boolean, hasNext: Boolean) {
        pipMuted = muted
        pipHasNext = hasNext
        val allow = playing && !muted && !pipAudioOnlyActive && !pipAudioMode &&
            (pipEligibleTab || pipHasLiveMiniPip) && !isNonVideoFeedPage(pipPageUrl)
        pipPlaying = allow
        if (allow) {
            autoPipVideoPlaying = true
            if (lastPlayingStartAt == 0L) lastPlayingStartAt = SystemClock.uptimeMillis()
        } else if (!ActiveInlinePlayerRegistry.isPlaying()) {
            autoPipVideoPlaying = false
            lastPlayingStartAt = 0L
        }
        runOnUiThread { refreshSystemPipParams() }
    }

    override fun onPictureInPictureRequested(): Boolean {
        if (tryEnterPipOnLeave(fromPause = false)) return true
        return super.onPictureInPictureRequested()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        tryEnterPipOnLeave(fromPause = false)
    }

    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        val transitioning = if (Build.VERSION.SDK_INT >= 35) {
            runCatching { pipState.isTransitioningToPip }.getOrDefault(false)
        } else {
            false
        }
        val inPipNow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (transitioning && hasActiveVideoForPip()) {
            pipTransitioningAtMs = SystemClock.uptimeMillis()
            runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to true)) }
            if (!ActiveInlinePlayerRegistry.hasActivePlayer()) {
                val wv = webViewFactory?.pipTargetWebView()
                wv?.armBackgroundTransition(5_200L, forcePlaying = true)
                wv?.prepareForPip()
                runCatching { wv?.evaluateJavascript("try{if(window.__lqPip)window.__lqPip.enter(true);}catch(e){}", null) }
            }
        } else if (!inPipNow) {
            runCatching { nativeChannel?.invokeMethod("onPipEntering", mapOf("entering" to false)) }
            if (!ActiveInlinePlayerRegistry.hasActivePlayer() && !pipHasLiveMiniPip && !pipInlineWebPlayerActive) {
                runCatching { webViewFactory?.activeWebView()?.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null) }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val wv = webViewFactory?.pipTargetWebView()
        if (isInPictureInPictureMode) {
            // Hard safety guard: never allow a plain webpage (with no active video) to float in System PiP!
            if (!hasActiveVideoForPip(allowPausedExo = true) && !pipEnteredForCurrentSession) {
                runCatching { moveTaskToBack(true) }
                return
            }
            if (fullscreenContainer != null) exitWebFullscreen()
            pipEnteredForCurrentSession = true
            pipAudioMode = false
            PipSupport.resetSent()
            wv?.pipLowPower = true
            wv?.armBackgroundTransition(5_200L, forcePlaying = true)
            wv?.prepareForPip()
            if (!ActiveInlinePlayerRegistry.hasActivePlayer()) {
                runCatching { wv?.evaluateJavascript("try{if(window.__lqPip){window.__lqPip.enter(true);window.__lqPip.resume&&window.__lqPip.resume();}}catch(e){}", null) }
                for (delayMs in longArrayOf(180L, 480L, 1_050L)) {
                    pipHandler.postDelayed({
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode && pipPlaying) {
                            runCatching { wv?.evaluateJavascript("try{if(window.__lqPip&&window.__lqPip.resume)window.__lqPip.resume();}catch(e){}", null) }
                        }
                    }, delayMs)
                }
                for (delayMs in longArrayOf(600L, 1_800L)) {
                    pipHandler.postDelayed({
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode && pipPlaying) {
                            runCatching { wv?.evaluateJavascript("try{if(window.__lqPip&&window.__lqPip.revive)window.__lqPip.revive();}catch(e){}", null) }
                        }
                    }, delayMs)
                }
            }
            refreshSystemPipParams()
            nativeChannel?.invokeMethod("onPipModeChanged", mapOf("inPip" to true, "closed" to false))
        } else {
            val closedByX = pipEnteredForCurrentSession && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !pipAudioMode
            pipEnteredForCurrentSession = false
            wv?.pipLowPower = pipAudioMode
            if (closedByX) {
                if (ActiveInlinePlayerRegistry.isPlaying()) {
                    ActiveInlinePlayerRegistry.togglePlayPause()
                }
                webViewFactory?.pauseAllMedia()
            } else if (!pipAudioMode) {
                val now = SystemClock.uptimeMillis()
                pipTrustUntilMs = now + 4_500L
                if (pipPlaying || autoPipVideoPlaying) {
                    lastPlayingStartAt = now - 600L
                }
                ActiveInlinePlayerRegistry.requestRelayoutForPip()
                wv?.onReturnFromPip(keepTransition = pipPlaying || autoPipVideoPlaying)
                webViewFactory?.activeWebView()?.ensureSurfaceRendered(forceRebind = true)
            }
            if (closedByX || (!ActiveInlinePlayerRegistry.hasActivePlayer() && !pipInlineWebPlayerActive)) {
                flutterImmersiveActive = false
            }
            if (!isImmersiveActive()) {
                applyTrueEdgeToEdge()
            } else {
                reapplyImmersiveWithSettle()
            }
            nativeChannel?.invokeMethod("onPipModeChanged", mapOf("inPip" to false, "closed" to closedByX, "audioMode" to pipAudioMode))
        }
    }

    private fun copyImageUrlToClipboard(url: String, referer: String, incognito: Boolean): Boolean {
        if (url.isEmpty()) return false
        return runCatching {
            val maxBytes = 18 * 1024 * 1024
            val bytes: ByteArray? = if (url.startsWith("/") || url.startsWith("file://", true)) {
                val local = File(url.removePrefix("file://"))
                if (local.isFile && local.length() in 1L..maxBytes.toLong()) local.readBytes() else null
            } else if (url.startsWith("data:image/", true)) {
                val comma = url.indexOf(',')
                if (comma <= 0) null
                else {
                    val meta = url.substring(0, comma)
                    val payload = url.substring(comma + 1)
                    if (meta.contains(";base64", true)) Base64.decode(payload, Base64.DEFAULT)
                    else java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }
            } else if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 10000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "image/png,image/jpeg,image/webp,image/gif,image/*;q=0.9,*/*;q=0.5")
                    if (referer.startsWith("http", true)) setRequestProperty("Referer", referer)
                    val h = runCatching { Uri.parse(url).host }.getOrNull()
                    if (!incognito && !AurexAdBlocker.isHandsOffHost(h)) {
                        val ck = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                        if (!ck.isNullOrBlank()) setRequestProperty("Cookie", ck)
                    }
                }
                try {
                    if (conn.responseCode !in 200..299) null
                    else if (conn.contentLength > maxBytes) null
                    else conn.inputStream.use { inp ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16384)
                        var total = 0
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) return@use null
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                } finally {
                    conn.disconnect()
                }
            } else null

            if (bytes == null || bytes.isEmpty()) return@runCatching false
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching false
            val clipDir = File(cacheDir, "clip").apply { mkdirs() }
            val outFile = File(clipDir, "aurex_clip_${System.currentTimeMillis()}.png")
            outFile.outputStream().use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 95, fos) }
            bmp.recycle()
            // Keep only the 3 most recent clipped images
            clipDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { runCatching { it.delete() } }

            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
            cm.setPrimaryClip(ClipData.newUri(contentResolver, "Aurex Image", uri))
            true
        }.getOrDefault(false)
    }

    @Volatile private var lastCachePruneMs: Long = 0L

    private fun pruneStaleCacheFiles(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCachePruneMs < 10L * 60L * 1000L) return
        lastCachePruneMs = now
        val cutoff = now - 24L * 60L * 60L * 1000L
        listOf("shots", "clip").forEach { sub ->
            val dir = File(cacheDir, sub)
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { f -> if (f.lastModified() < cutoff) runCatching { if (f.isDirectory) f.deleteRecursively() else f.delete() } }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AurexCrashVault.recordMemoryTrim(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            val critical = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            runCatching { nativeChannel?.invokeMethod("onMemoryPressure", mapOf("critical" to critical)) }
            AurexHttp.trim()
            if (critical) runBg { CacheManager.cleanStaleTempDirs(applicationContext, aggressive = true); pruneStaleCacheFiles() }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    override fun onStop() {
        runCatching { CookieManager.getInstance().flush() }
        val bgWebViews = webViewFactory?.allPlayingWebViews().orEmpty()
        for (wv in bgWebViews) {
            wv.backgroundMediaActive = true
            wv.armBackgroundTransition(5_200L, forcePlaying = true)
        }
        super.onStop()
        if (bgWebViews.isNotEmpty() && !isFinishing && !isDestroyed) {
            for (wv in bgWebViews) {
                runCatching { wv.onResume(); wv.resumeTimers() }
            }
            for (delayMs in longArrayOf(260L, 750L)) {
                pipHandler.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    for (wv in bgWebViews) {
                        if (wv.isMediaPlaying && wv.backgroundMediaActive) {
                            runCatching {
                                wv.onResume()
                                wv.resumeTimers()
                                wv.evaluateJavascript(
                                    "try{if(!window.__aurexExplicitUserPause&&window.__aurexBgWasPlaying){var m=window.__axMedia;if(window.__lqPip&&window.__lqPip.resume)window.__lqPip.resume();else if(m&&m.play)m.play();}}catch(e){}",
                                    null
                                )
                            }
                        }
                    }
                }, delayMs)
            }
        } else if (!isInPipNow() && !ActiveInlinePlayerRegistry.hasActivePlayer()) {
            // Pause WebView JS timers when fully backgrounded with no media/PiP active.
            // Never call webView.onPause() so Android 16 TLHC Viz compositor stays healthy.
            runCatching { webViewFactory?.activeWebView()?.pauseTimers() }
        }
    }

    override fun onDestroy() {
        unregisterDownloadOsObservers()
        pipReceiver?.let { runCatching { unregisterReceiver(it) } }
        pipReceiver = null
        ActiveInlinePlayerRegistry.onStateChanged = null
        pendingFileChooserCb?.onReceiveValue(null)
        pendingFileChooserCb = null
        pendingDeleteMediaCb = null
        pendingDeleteMediaUri = ""
        webViewFactory?.disposePool()
        webViewFactory = null
        AurexExtensionBackgroundHost.onBadgeChanged = null
        AurexExtensionPopupFactory.disposePool()
        AurexExtensionEngine.flushAllStorageSync()
        AurexDownloadService.onNotifAction = null
        AurexCentralMediaHub.onSnapshotChanged = null
        AurexCentralMediaHub.onActionDispatched = null
        AurexCentralMediaHub.unregisterBackend(MediaSourceType.WEB)
        AurexCentralMediaHub.unregisterBackend(MediaSourceType.EXO_VIDEO)
        AurexBackgroundMediaService.onMediaAction = null
        AurexBackgroundMediaService.onMediaSeek = null
        AurexAudioEngine.onStateChanged = null
        AurexCentralMediaHub.stopSource(this, MediaSourceType.WEB)
        AurexCentralMediaHub.stopSource(this, MediaSourceType.EXO_VIDEO)
        ttsEngine?.release()
        ttsEngine = null
        runCatching { ioExecutor.shutdown() }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 9406) {
            val cb = pendingDeleteMediaCb
            val deletedUri = pendingDeleteMediaUri
            pendingDeleteMediaCb = null
            pendingDeleteMediaUri = ""
            val ok = resultCode == RESULT_OK
            if (ok && deletedUri.isNotEmpty()) {
                runBg { AurexMediaHub.onExternalMediaDeleted(applicationContext, deletedUri) }
            }
            cb?.invoke(ok)
            return
        }
        if (requestCode == 9405) {
            val cb = pendingExtInstallCb
            pendingExtInstallCb = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                cb?.invoke(mapOf("ok" to false, "error" to "Cancelled"))
                return
            }
            runBg {
                var displayName: String? = null
                runCatching {
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) displayName = c.getString(0)
                    }
                }
                val res = AurexExtensionEngine.installFromUri(applicationContext, uri, displayName)
                cb?.invoke(res)
            }
            return
        }
        if (requestCode == 9407) {
            val cb = pendingWebAppIconCb
            val appId = pendingWebAppIconId
            pendingWebAppIconCb = null
            pendingWebAppIconId = ""
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null || appId.isBlank()) {
                cb?.invoke(mapOf("ok" to false, "error" to "Cancelled"))
                return
            }
            runBg {
                val app = AurexWebAppStore.getById(applicationContext, appId)
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                val saved = if (app != null && bytes != null && bytes.isNotEmpty()) {
                    AurexWebAppStore.saveIconBytes(applicationContext, appId, bytes)
                } else null
                if (app != null && saved != null) {
                    AurexWebAppStore.updatePinnedShortcut(applicationContext, app, saved)
                    cb?.invoke(mapOf("ok" to true, "iconBase64" to Base64.encodeToString(saved, Base64.NO_WRAP)))
                } else {
                    cb?.invoke(mapOf("ok" to false, "error" to "Could not update icon"))
                }
            }
            return
        }
        if (requestCode == 9408) {
            val cb = pendingSubtitleCb
            pendingSubtitleCb = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                cb?.invoke(mapOf("ok" to false, "error" to "Cancelled"))
                return
            }
            runBg {
                var displayName = "Subtitles.srt"
                runCatching {
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val n = c.getString(0)
                            if (!n.isNullOrBlank()) displayName = n
                        }
                    }
                }
                val maxBytes = 5 * 1024 * 1024
                val bytes = runCatching {
                    contentResolver.openInputStream(uri)?.use { inp ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16384)
                        var total = 0
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) return@use null
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                }.getOrNull()
                if (bytes == null || bytes.isEmpty()) {
                    cb?.invoke(mapOf("ok" to false, "error" to "Could not read subtitle file"))
                    return@runBg
                }
                val text = try {
                    val dec = Charsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                } catch (_: Throwable) {
                    String(bytes, Charsets.ISO_8859_1)
                }
                cb?.invoke(mapOf("ok" to true, "name" to displayName, "content" to text))
            }
            return
        }
        if (requestCode == 9404) {
            val cb = pendingWallpaperCb
            pendingWallpaperCb = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                cb?.invoke(mapOf("ok" to false, "error" to "Cancelled"))
                return
            }
            runBg {
val outFile = File(filesDir, "start_wallpaper.jpg")
                val ok = runCatching {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    val maxDim = maxOf(opts.outWidth, opts.outHeight).coerceAtLeast(1)
                    var sample = 1
                    while (maxDim / sample > 1920) sample *= 2
                    val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decOpts) }
                        ?: return@runCatching false
                    outFile.outputStream().use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos) }
                    bmp.recycle()
                    outFile.isFile && outFile.length() > 512L
                }.getOrDefault(false)
                if (ok) cb?.invoke(mapOf("ok" to true, "path" to outFile.absolutePath))
                else cb?.invoke(mapOf("ok" to false, "error" to "Could not save wallpaper image"))
                        }
            return
        }
        if (requestCode == 9403) {
            val cb = pendingFileChooserCb
            pendingFileChooserCb = null
            if (resultCode != RESULT_OK || data == null) {
                cb?.onReceiveValue(null)
                return
            }
            val uris = ArrayList<Uri>()
            val clip = data.clipData
            if (clip != null && clip.itemCount > 0) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { uris.add(it) }
                }
            } else {
                data.data?.let { uris.add(it) }
            }
            cb?.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
            return
        }
        if (requestCode == 9401) {
            val bytes = pendingExportBytes
            val cb = pendingExportCb
            pendingExportBytes = null
            pendingExportCb = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null || bytes == null) {
                cb?.invoke(mapOf("ok" to false, "error" to "Export cancelled"))
                return
            }
            runBg {
val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } != null
                }.getOrDefault(false)
                cb?.invoke(if (ok) mapOf("ok" to true) else mapOf("ok" to false, "error" to "Could not write backup file"))
                        }
            return
        }
        if (requestCode == 9402) {
            val cb = pendingImportCb
            pendingImportCb = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) {
                cb?.invoke(mapOf("ok" to false, "error" to "Import cancelled"))
                return
            }
            runBg {
val bytes = runCatching {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    cb?.invoke(mapOf("ok" to true, "bytes" to bytes))
                } else {
                    cb?.invoke(mapOf("ok" to false, "error" to "Could not read backup file"))
                }
                        }
            return
        }
        if (AurexDeviceAuth.handleActivityResult(requestCode, resultCode, data)) return
        if (AurexGoogleAuth.handleActivityResult(this, requestCode, resultCode, data)) return
        super.onActivityResult(requestCode, resultCode, data)
    }
}
