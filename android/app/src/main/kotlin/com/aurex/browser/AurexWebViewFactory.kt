package com.aurex.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.print.PrintManager
import android.util.Log
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.ValueCallback
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.ProfileStore
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale
import kotlin.math.abs

class AurexWebViewFactory(
    private val activity: Activity,
    private val messenger: BinaryMessenger
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var spareWebView: AurexWebView? = null
    private var warmScheduled = false
    private val views = ConcurrentHashMap<Int, AurexPlatformWebView>()
    @Volatile private var activeViewId: Int = -1
    @Volatile private var lastMediaViewId: Int = -1

    internal fun activeViewIdPublic(): Int = activeViewId

    fun setLastMediaViewId(viewId: Int) {
        if (viewId >= 0 && views.containsKey(viewId)) {
            lastMediaViewId = viewId
        }
    }

    internal fun register(viewId: Int, pv: AurexPlatformWebView) {
        views[viewId] = pv
        if (activeViewId < 0) activeViewId = viewId
    }

    internal fun unregister(viewId: Int) {
        val removed = views.remove(viewId)
        if (activeViewId == viewId) {
            activeViewId = -1
        }
        if (lastMediaViewId == viewId) {
            lastMediaViewId = -1
        }
        if (removed?.isIncognito == true && views.values.none { it.isIncognito }) {
            scheduleIncognitoProfileWipe()
        }
    }

    private fun scheduleIncognitoProfileWipe() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        mainHandler.postDelayed({
            if (views.values.none { it.isIncognito }) {
                runCatching { ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE_NAME) }
            }
        }, 250L)
    }

    fun setActiveView(viewId: Int) {
        if (views.containsKey(viewId)) {
            val prevId = activeViewId
            val changed = prevId != viewId
            activeViewId = viewId
            views[viewId]?.onTabForegrounded()
            if (changed) {
                if (prevId >= 0 && prevId != viewId) {
                    views[prevId]?.onTabBackgrounded()
                    views[prevId]?.scheduleBackgroundFreeze(15_000L)
                }
                views.forEach { (id, pv) ->
                    if (id != viewId && id != prevId) {
                        pv.scheduleBackgroundFreeze(5_000L)
                    }
                }
                AurexExtensionBackgroundHost.notifyTabActivated(viewId)
            }
        }
    }

    fun clearActiveView() {
        activeViewId = -1
    }

    fun activePlatformWebView(): AurexPlatformWebView? =
        if (activeViewId < 0) null else views[activeViewId]

    fun ensureActiveWebViewInteractive() {
        mainHandler.post {
            activePlatformWebView()?.ensureInteractive()
        }
    }

    fun onConfigurationChanged() {
        val relayout = Runnable {
            for ((_, pv) in views) {
                val wv = pv.getAurexWebView()
                if (wv.isAttachedToWindow && wv.visibility == View.VISIBLE) {
                    runCatching {
                        wv.requestLayout()
                        wv.invalidate()
                    }
                    // Wait for real layout bounds change rather than an arbitrary postDelayed(120L).
                    wv.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View, left: Int, top: Int, right: Int, bottom: Int,
                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                        ) {
                            v.removeOnLayoutChangeListener(this)
                            v.postOnAnimation {
                                runCatching {
                                    v.requestLayout()
                                    v.invalidate()
                                }
                            }
                        }
                    })
                }
            }
        }
        val decor = activity.window?.decorView
        if (decor != null) {
            decor.postOnAnimation(relayout)
        } else {
            mainHandler.post(relayout)
        }
    }

    fun exactPlatformWebView(tabId: Int): AurexPlatformWebView? = views[tabId]

    fun platformWebView(tabId: Int): AurexPlatformWebView? =
        views[tabId] ?: activePlatformWebView()

    fun activeWebView(): AurexWebView? = activePlatformWebView()?.getAurexWebView()

    /**
     * Returns the exact WebView playing video for System PiP (even when the user
     * is currently viewing another tab like Wikipedia or pushed into Settings),
     * falling back to [activeWebView].
     */
    fun pipTargetWebView(): AurexWebView? {
        val active = activePlatformWebView()
        if (active != null && !active.isIncognito && active.getAurexWebView().isMediaPlaying) {
            return active.getAurexWebView()
        }
        for ((_, pv) in views) {
            if (!pv.isIncognito && pv.getAurexWebView().isMediaPlaying) {
                return pv.getAurexWebView()
            }
        }
        if (active != null && !active.isIncognito && active.getAurexWebView().backgroundMediaActive) {
            return active.getAurexWebView()
        }
        for ((_, pv) in views) {
            if (!pv.isIncognito && pv.getAurexWebView().backgroundMediaActive) {
                return pv.getAurexWebView()
            }
        }
        val pinned = if (lastMediaViewId >= 0) views[lastMediaViewId] else null
        if (pinned != null && !pinned.isIncognito) {
            return pinned.getAurexWebView()
        }
        return active?.getAurexWebView()
    }

    /** Returns the active media WebView (video or audio-only), prioritizing the Central Hub's active tabViewId. */
    fun mediaTargetWebView(): AurexWebView? {
        val hub = AurexCentralMediaHub.currentSnapshot()
        if (hub.sourceType == MediaSourceType.WEB && hub.tabViewId >= 0) {
            views[hub.tabViewId]?.takeIf { !it.isIncognito }?.getAurexWebView()?.let { return it }
        }
        return pipTargetWebView() ?: activeWebView()
    }

    /** Returns all non-incognito WebViews that are ACTUALLY playing media right now (never paused tabs). */
    fun allPlayingWebViews(): List<AurexWebView> {
        val out = ArrayList<AurexWebView>(2)
        for ((_, pv) in views) {
            val wv = pv.getAurexWebView()
            if (!pv.isIncognito && wv.isMediaPlaying) {
                out.add(wv)
            }
        }
        return out
    }

    fun isActiveIncognito(): Boolean = activePlatformWebView()?.isIncognito == true

    fun allTabsSnapshotJson(queryJson: String? = null): String {
        val q = if (!queryJson.isNullOrBlank()) runCatching { JSONObject(queryJson) }.getOrNull() else null
        val wantActive = if (q != null && q.has("active")) q.optBoolean("active") else null
        val wantIncognito = if (q != null && q.has("incognito")) q.optBoolean("incognito") else null
        val arr = org.json.JSONArray()
        var idx = 0
        for ((vid, pv) in views) {
            val isAct = (vid == activeViewId)
            if (wantActive != null && wantActive != isAct) continue
            if (wantIncognito != null && wantIncognito != pv.isIncognito) continue
            arr.put(JSONObject().apply {
                put("id", vid)
                put("windowId", 1)
                put("index", idx++)
                put("active", isAct)
                put("highlighted", isAct)
                put("currentWindow", true)
                put("incognito", pv.isIncognito)
                put("url", pv.pageUrl())
                put("title", pv.pageTitle())
                put("status", "complete")
            })
        }
        return arr.toString()
    }

    fun broadcastStorageChanged(extId: String, changesJson: String, areaName: String) {
        if (views.isEmpty()) return
        val qId = JSONObject.quote(extId)
        val qCh = JSONObject.quote(changesJson)
        val qArea = JSONObject.quote(areaName)
        val js = "window.__axExtStorageChanged&&window.__axExtStorageChanged($qId,$qCh,$qArea);"
        val h = Handler(Looper.getMainLooper())
        h.post {
            for (pv in views.values) {
                runCatching { pv.getAurexWebView().evaluateJavascript(js, null) }
            }
        }
    }

    fun pauseAllMedia() {
        views.values.forEach { pv ->
            val wv = pv.getAurexWebView()
            wv.isMediaPlaying = false
            wv.backgroundMediaActive = false
            runCatching {
                wv.evaluateJavascript(
                    "(function(){try{window.__axBgPlay=false;window.__aurexExplicitUserPause=true;window.__aurexExplicitPauseUntil=Date.now()+3000;if(window.__lqPip)window.__lqPip.setPlay(false);document.querySelectorAll('video,audio').forEach(function(m){try{m.pause();}catch(e){}});}catch(e){}})();",
                    null
                )
            }
        }
    }

    /** Pauses all other WebViews except [exceptViewId] so two browser tabs can never play audio simultaneously or hijack playback back. */
    fun pauseOtherWebViews(exceptViewId: Int) {
        views.forEach { (vid, pv) ->
            if (vid == exceptViewId) return@forEach
            val wv = pv.getAurexWebView()
            if (wv.isMediaPlaying || wv.backgroundMediaActive) {
                wv.isMediaPlaying = false
                wv.backgroundMediaActive = false
                runCatching { wv.onResume(); wv.resumeTimers() }
                runCatching {
                    wv.evaluateJavascript(
                        "(function(){try{window.__axBgPlay=false;window.__aurexExplicitUserPause=true;window.__aurexExplicitPauseUntil=Date.now()+3000;}catch(e){}})();",
                        null
                    )
                }
                runCatching { wv.pauseFromBg() }
            }
        }
    }

    private fun scheduleWarmSpare() {
        if (PerfTier.low || spareWebView != null || warmScheduled || views.isNotEmpty()) return
        if (activity.isFinishing || activity.isDestroyed) return
        warmScheduled = true
        Looper.myQueue().addIdleHandler {
            warmScheduled = false
            if (spareWebView == null && !activity.isFinishing && !activity.isDestroyed) {
                runCatching { spareWebView = AurexWebView(activity) }
            }
            false
        }
    }

    private fun takeWebView(incognito: Boolean): AurexWebView {
        if (!incognito && !PerfTier.low) {
            val wv = spareWebView
            spareWebView = null
            scheduleWarmSpare()
            if (wv != null) return wv
        }
        val wv = AurexWebView(activity)
        if (incognito && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching { WebViewCompat.setProfile(wv, INCOGNITO_PROFILE_NAME) }
        }
        return wv
    }

    companion object {
        const val INCOGNITO_PROFILE_NAME = "aurex_incognito"
        internal val EXT_LOCAL_ID_RE = Regex("aurex-ext\\.local/([^/]+)/")
    }

    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        @Suppress("UNCHECKED_CAST")
        val params = (args as? Map<String, Any?>) ?: emptyMap()
        val incognito = (params["incognito"] as? Boolean) ?: false
        return AurexPlatformWebView(activity, messenger, viewId, params, takeWebView(incognito), this)
    }

    fun disposePool() {
        views.clear()
        activeViewId = -1
        val wv = spareWebView
        spareWebView = null
        warmScheduled = false
        if (wv != null) {
            runCatching {
                wv.stopLoading()
                wv.onPause()
                wv.removeAllViews()
                wv.destroy()
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class AurexPlatformWebView(
    private val activity: Activity,
    messenger: BinaryMessenger,
    private val viewId: Int,
    private val params: Map<String, Any?>,
    private val webView: AurexWebView,
    private val factory: AurexWebViewFactory
) : PlatformView, MethodChannel.MethodCallHandler {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val channel = MethodChannel(messenger, AurexBridgeContracts.webViewChannel(viewId))
    private val flutterPrefs by lazy { activity.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE) }

    @Volatile private var adblockEnabled: Boolean = (params["adblock"] as? Boolean) ?: true
    @Volatile private var popupGuardEnabled: Boolean = (params["popupGuard"] as? Boolean) ?: true
    @Volatile private var stripTrackersEnabled: Boolean = (params["stripTrackers"] as? Boolean) ?: true
    @Volatile private var adultFilterEnabled: Boolean = (params["adultFilter"] as? Boolean) ?: false
    @Volatile private var httpsOnlyEnabled: Boolean = (params["httpsOnly"] as? Boolean) ?: false
    @Volatile private var desktopMode: Boolean = (params["desktop"] as? Boolean) ?: false
    @Volatile private var uaPreset: String = (params["uaPreset"] as? String).orEmpty().trim().ifEmpty { "auto" }
    @Volatile private var customUaString: String = (params["customUa"] as? String).orEmpty().trim()
    @Volatile private var darkWebEnabled: Boolean = (params["darkWeb"] as? Boolean) ?: true
    @Volatile private var darkConfigJson: String = (params["darkConfigJson"] as? String).orEmpty()
    @Volatile private var darkBgColor: Int = ((params["darkBgColor"] as? Number)?.toInt()) ?: Color.parseColor("#121418")
    @Volatile private var incognitoMode: Boolean = (params["incognito"] as? Boolean) ?: false
    @Volatile private var pipVideoState: Int = 0
    @Volatile private var isBackgroundFrozen: Boolean = false
    private var bgFreezeRunnable: Runnable? = null
    val isIncognito: Boolean get() = incognitoMode
    fun getAurexWebView(): AurexWebView = webView
    fun tabViewId(): Int = viewId
    fun pageUrl(): String = currentPageUrl
    fun pageTitle(): String = currentPageTitle
    fun requestOpenNewTab(url: String) {
        val u = url.trim()
        if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("https://aurex-ext.local/")) {
            sendEvent("onNewTabRequested", mapOf("url" to u))
        }
    }
    @Volatile private var videoDetectEnabled: Boolean = (params["videoDetect"] as? Boolean) ?: true
    @Volatile private var pullToRefreshEnabled: Boolean = (params["pullToRefresh"] as? Boolean) ?: true
    @Volatile private var autoHideToolbarEnabled: Boolean = (params["autoHideToolbar"] as? Boolean) ?: true
    @Volatile private var backgroundPlayEnabled: Boolean = (params["backgroundPlay"] as? Boolean) ?: true
    @Volatile private var useAurexPlayerEnabled: Boolean = (params["useAurexPlayer"] as? Boolean) ?: true
    @Volatile private var lastMediaPlayingAtMs: Long = 0L

    private fun updateBackgroundMediaActive(playing: Boolean) {
        // Keep native isMediaPlaying immediately in sync with JS reports so a user pause
        // is never misread as active playback during onPause()/onStop() transitions.
        webView.isMediaPlaying = playing
        if (!backgroundPlayEnabled || currentPageHandsOff) {
            webView.backgroundMediaActive = false
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (playing) {
            lastMediaPlayingAtMs = now
            webView.backgroundMediaActive = true
            if (!incognitoMode) factory.setLastMediaViewId(viewId)
            if (Build.VERSION.SDK_INT >= 26) {
                webView.post {
                    runCatching { webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
                }
            }
        } else {
            // Keep renderer alive across brief buffering or paused notification state,
            // without ever treating a paused tab as actively playing.
            val withinGrace = lastMediaPlayingAtMs > 0L && (now - lastMediaPlayingAtMs) < 15_000L
            webView.backgroundMediaActive = withinGrace || (AurexBackgroundMediaService.isRunning() && factory.activePlatformWebView() === this)
        }
    }
    @Volatile private var gpcEnabled: Boolean = (params["gpc"] as? Boolean) ?: true
    @Volatile private var dntEnabled: Boolean = (params["dnt"] as? Boolean) ?: true
    @Volatile private var fingerprintShieldEnabled: Boolean = (params["fingerprintShield"] as? Boolean) ?: true
    @Volatile private var thirdPartyCookiesEnabled: Boolean = (params["thirdPartyCookies"] as? Boolean) ?: false
    @Volatile private var openInAppsEnabled: Boolean = (params["openInApps"] as? Boolean) ?: true
    @Volatile private var openInWebAppsEnabled: Boolean = (params["openInWebApps"] as? Boolean) ?: true
    @Volatile private var freshReloadOnce: Boolean = false
    private var dynamicBootHandle: ScriptHandler? = null
    private var extDocStartHandle: ScriptHandler? = null
    private var appliedExtRevision: Int = -1
    private var lastDynamicBootSig: String = ""
    private val autoRedirectUrls = HashSet<String>()
    @Volatile private var websiteLangTag: String = (params["websiteLang"] as? String).orEmpty().trim()

    private fun formatAcceptLanguageHeader(rawTag: String): String? {
        val tag = rawTag.trim()
        if (tag.isEmpty() || tag.equals("auto", true)) return null
        val base = tag.substringBefore('-')
        val sb = StringBuilder(tag)
        if (base != tag) sb.append(',').append(base).append(";q=0.9")
        if (!base.equals("en", true)) sb.append(",en;q=0.5")
        return sb.toString()
    }

    private fun websiteLanguageJs(): String {
        val tag = websiteLangTag.trim()
        if (tag.isEmpty() || tag.equals("auto", true)) return ""
        val safeTag = tag.replace(SAFE_TAG_RE, "")
        if (safeTag.isEmpty()) return ""
        val base = safeTag.substringBefore('-')
        val langsJs = if (base != safeTag) "['$safeTag','$base']" else "['$safeTag']"
        return "(function(){try{var L=$langsJs;" +
            "Object.defineProperty(Navigator.prototype,'language',{get:function(){return L[0];},configurable:true});" +
            "Object.defineProperty(Navigator.prototype,'languages',{get:function(){return L.slice();},configurable:true});" +
            "}catch(e){}})();"
    }

    private fun injectWebsiteLanguageScript() {
        val js = websiteLanguageJs()
        if (js.isNotEmpty()) runCatching { webView.evaluateJavascript(js, null) }
    }
    @Volatile private var textZoomPercent: Int = ((params["textZoom"] as? Number)?.toInt() ?: 100).coerceIn(60, 200)
    @Volatile private var innerScrollBlockedPtr: Boolean = false
    @Volatile private var sitePopupAllowed: Boolean = (params["sitePopupAllowed"] as? Boolean) ?: false
    @Volatile private var currentPageUrl: String = ""
    @Volatile private var currentPageTitle: String = ""
    @Volatile private var currentPageHost: String = ""
    private val iconProbedHosts = HashSet<String>()
    private val openExtPortIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private var extPageRuntimeClient: Pair<String, AurexExtensionPortHub.RuntimeMessageClient>? = null
    @Volatile private var currentPageHandsOff: Boolean = false

    private val disposed = AtomicBoolean(false)
    private val blockedCount = AtomicInteger(0)
    private val blockedFlushScheduled = AtomicBoolean(false)
    @Volatile private var lastBlockedCategory: String = "ad"
    @Volatile private var lastBlockedDomain: String = ""
    private val pendingBlockedEvents = ArrayList<Map<String, String>>(16)
    private var lastReportedProgress: Int = -1
    private var navSeq: Int = 0
    private var lastCosmeticNavSeq: Int = -1
    private var lastAppliedUaKey: String = ""
    @Volatile private var isPageLoading: Boolean = false
    @Volatile private var lastPageStartedAtMs: Long = 0L
    @Volatile private var lastClearFocusAt: Long = 0L
    private val httpsUpgradeAttempts = HashMap<String, Long>()
    private val trackerStripAttempts = HashMap<String, Long>()
    private var lastRendererRecoveryMs: Long = 0L
    private var rendererRecoveryCount: Int = 0
    private var transientRetryUrl: String = ""
    private var transientRetryCount: Int = 0
    private var lastAppliedBgColor: Int? = null
    private var pendingRetryRunnable: Runnable? = null
    private var activeErrorOnCurrentLoad: Boolean = false
    private var lastOnlineCheckMs: Long = 0L

    private fun applyWebViewBg(color: Int) {
        if (lastAppliedBgColor != color) {
            lastAppliedBgColor = color
            webView.setBackgroundColor(color)
        }
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
    }
    private var lastOnlineValue: Boolean = true
    private val seenStreams = HashSet<String>()
    private val probedMediaUrls = HashSet<String>()
    private val sslBypassHosts = HashSet<String>()

    // Pending async callbacks (SSL, JS dialogs, Permissions)
    private var pendingSslHandler: SslErrorHandler? = null
    private var pendingSslHost: String = ""
    private var pendingJsResult: JsResult? = null
    private var pendingJsPrompt: JsPromptResult? = null
    private var pendingWebPerm: PermissionRequest? = null
    private var pendingGeoCb: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String = ""
    private var dialogBurstCount = 0
    private var activeShot: AurexLongShot? = null
    private var dialogBurstAt = 0L

    // Scroll-linked auto-hide + Pull-to-refresh gesture tracking
    private var isFingerDown = false
    private var lastUserTouchAt = 0L
    private var lastRealTapAt = 0L
    private var lastFingerUpAt = 0L
    private var lastScrollAt = 0L
    private val scrollIdleRunnable = Runnable {
        if (!disposed.get() && !isFingerDown && webView.isAttachedToWindow && webView.visibility == View.VISIBLE) {
            sendEvent("onScrollIdle", emptyMap())
        }
    }
    private var barVisibleReported = true
    private var barToggledAt = 0L
    private var lastUserRevealAt = 0L
    private var scrollAccum = 0
    private var touchLastRawY = 0f
    private var swipeAnchorX = 0f
    private var swipeAnchorY = 0f
    private var swipeDirSign = 0
    private var ptrTracking = false
    private var ptrActive = false
    private var ptrArmed = false
    private var ptrStartX = 0f
    private var ptrStartY = 0f
    private var ptrDownAtMs = 0L
    private var ptrLastSent = 0f

    private val chromeFullVer: String get() = cachedChromeFullVer
    private val chromeMajor: String get() = cachedChromeMajor

    private val mobileUa: String
        get() = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeMajor.0.0.0 Mobile Safari/537.36"

    private val desktopUa: String
        get() = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeMajor.0.0.0 Safari/537.36"

    private val safariIosUa: String = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1"

    private val firefoxUa: String = "Mozilla/5.0 (Android 15; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"

    init {
        factory.register(viewId, this)
        channel.setMethodCallHandler(this)
        AurexScrollCapture.registerWebView(webView)
        configureWebView()
        val initialUrl = (params["initialUrl"] as? String).orEmpty().trim()
        if (initialUrl.isNotEmpty()) {
            val cleaned = if (stripTrackersEnabled) AurexAdBlocker.stripTrackingParams(initialUrl) ?: initialUrl else initialUrl
            loadUrlWithHeaders(cleaned)
        }
    }

    private fun updateCurrentUrl(url: String) {
        if (url.isEmpty() || url == currentPageUrl) return
        currentPageUrl = url
        val h = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        currentPageHost = h
        currentPageHandsOff = AurexAdBlocker.isHandsOffHost(h)
        if (h.isNotEmpty()) AurexAdBlocker.popupGuard.visit(viewId, h)
    }

    private fun flushBlockedNow() {
        if (disposed.get()) return
        val events: List<Map<String, String>> = synchronized(pendingBlockedEvents) {
            if (pendingBlockedEvents.isEmpty()) emptyList() else {
                val copy = ArrayList(pendingBlockedEvents)
                pendingBlockedEvents.clear()
                copy
            }
        }
        val snap = blockedCount.get()
        if (snap > 0 || events.isNotEmpty()) {
            sendEvent("onBlockedCount", mapOf(
                "count" to snap,
                "category" to lastBlockedCategory,
                "domain" to lastBlockedDomain,
                "events" to events
            ))
        }
    }

    private val flushBlockedRunnable = Runnable {
        blockedFlushScheduled.set(false)
        flushBlockedNow()
    }

    private fun darkCfgForHost(host: String?): String {
        val h = host.orEmpty()
        if (AurexAdBlocker.isHandsOffHost(h)) return "{\"on\":false,\"light\":false,\"mode\":\"off\",\"nativeDark\":false}"
        val custom = darkConfigJson
        if (custom.isNotEmpty()) {
            return runCatching {
                val j = org.json.JSONObject(custom)
                if (j.optBoolean("on", false) && j.optBoolean("autoSkip", true) && j.optString("mode", "smart") != "nativeOnly") {
                    j.put("nativeDark", AurexLiteDark.isNativeHost(h))
                }
                j.toString()
            }.getOrDefault(custom)
        }
        val on = darkWebEnabled
        return "{\"on\":$on,\"light\":${!on},\"mode\":\"${if (on) "smart" else "off"}\",\"nativeDark\":${on && AurexLiteDark.isNativeHost(h)}}"
    }

    private fun pushDarkEngine(url: String?) {
        val u = url.orEmpty()
        if (!u.startsWith("http", true)) return
        val host = runCatching { Uri.parse(u).host }.getOrNull()
        val cfg = darkCfgForHost(host)
        webView.evaluateJavascript(AurexLiteDark.fastApplyJs(cfg)) { res ->
            if (res?.trim() != "1") {
                webView.evaluateJavascript(AurexLiteDark.standaloneCssJs(flutterPrefs, host, darkWebEnabled), null)
            }
        }
    }

    private fun syncYoutubeDarkCookie(url: String, dark: Boolean) {
        if (incognitoMode) return
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase(Locale.US).orEmpty()
        if (host != "youtube.com" && !host.endsWith(".youtube.com")) return
        runCatching {
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie("https://.youtube.com").orEmpty().ifBlank { cm.getCookie(url).orEmpty() }
            val existingPref = raw.split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("PREF=") }
                ?.substringAfter("PREF=")
                .orEmpty()
            val prefTokens = existingPref.split('&').filter { it.isNotBlank() }
            val hasDarkPref = prefTokens.any { it == "f6=400" }
            val hasAnyF6 = prefTokens.any { it.startsWith("f6=") }
            if ((dark && hasDarkPref) || (!dark && !hasAnyF6)) return
            val parts = prefTokens.filter { !it.startsWith("f6=") }.toMutableList()
            if (dark) parts.add("f6=400")
            val prefVal = parts.joinToString("&")
            cm.setCookie(
                "https://.youtube.com",
                "PREF=$prefVal; Domain=.youtube.com; Path=/; Max-Age=31536000; SameSite=Lax"
            )
            MEDIA_PROBE_EXEC.execute { runCatching { cm.flush() } }
        }
    }

    private fun reloadForThemeFlip(url: String) {
        if (!url.startsWith("http", true)) return
        val host = runCatching { Uri.parse(url).host }.getOrNull()
        if (AurexAdBlocker.isHandsOffHost(host)) return
        syncYoutubeDarkCookie(url, darkWebEnabled)
        val hdr = HashMap<String, String>()
        hdr["Cache-Control"] = "no-cache"
        hdr["Pragma"] = "no-cache"
        hdr["Sec-CH-Prefers-Color-Scheme"] = if (darkWebEnabled) "dark" else "light"
        if (!currentPageHandsOff) {
            if (gpcEnabled) hdr["Sec-GPC"] = "1"
            if (dntEnabled) hdr["DNT"] = "1"
        }
        formatAcceptLanguageHeader(websiteLangTag)?.let { hdr["Accept-Language"] = it }
        cancelPendingRetry()
        activeErrorOnCurrentLoad = false
        webView.stopLoading()
        applyWebViewBg(if (darkWebEnabled) darkBgColor else Color.WHITE)
        webView.loadUrl(url, hdr)
    }

    private fun installDynamicBootScript(script: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val wrapped = if (script.isBlank()) "" else "if(!${AurexAdBlocker.HANDS_OFF_FRAME_JS}){\n$script\n}"
        if (wrapped == lastDynamicBootSig) return
        lastDynamicBootSig = wrapped
        runCatching { dynamicBootHandle?.remove() }
        dynamicBootHandle = null
        if (wrapped.isNotEmpty()) {
            dynamicBootHandle = runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, wrapped, setOf("*"))
            }.getOrNull()
        }
    }

    private fun refreshExtensionDocStartScript() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val rev = AurexExtensionEngine.extensionRevision
        if (rev == appliedExtRevision) return
        appliedExtRevision = rev
        runCatching { extDocStartHandle?.remove() }
        extDocStartHandle = null
        val globalJs = AurexExtensionEngine.buildGlobalDocumentStartScript(incognitoMode)
        if (!globalJs.isNullOrEmpty()) {
            extDocStartHandle = runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, globalJs, setOf("*"))
            }.getOrNull()
        }
    }

    private fun loadUrlWithHeaders(url: String, fromAutoRetry: Boolean = false) {
        if (!fromAutoRetry) {
            cancelPendingRetry()
            transientRetryCount = 0
            transientRetryUrl = ""
        }
        activeErrorOnCurrentLoad = false
        updateCurrentUrl(url)
        applyUaAndHints(url)
        if (!incognitoMode) {
            val nowMs = SystemClock.uptimeMillis()
            if (nowMs - lastOnlineCheckMs > 1500L) {
                lastOnlineCheckMs = nowMs
                lastOnlineValue = NetworkAdvisor.isOnline(activity)
            }
            val online = lastOnlineValue
            webView.settings.cacheMode = when {
                freshReloadOnce -> WebSettings.LOAD_NO_CACHE
                !online -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                else -> WebSettings.LOAD_DEFAULT
            }
        }
        if (currentPageHost.isNotEmpty()) AurexDns.prewarm(currentPageHost)
        if (!url.startsWith("http", true)) { webView.loadUrl(url); return }
        syncYoutubeDarkCookie(url, darkWebEnabled)
        val hdr = HashMap<String, String>()
        hdr["Sec-CH-Prefers-Color-Scheme"] = if (darkWebEnabled) "dark" else "light"
        if (!currentPageHandsOff) {
            if (gpcEnabled) hdr["Sec-GPC"] = "1"
            if (dntEnabled) hdr["DNT"] = "1"
        }
        formatAcceptLanguageHeader(websiteLangTag)?.let { hdr["Accept-Language"] = it }
        webView.loadUrl(url, hdr)
    }

    private fun buildBrandList(): List<UserAgentMetadata.BrandVersion> = listOf(
        UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(chromeMajor).setFullVersion(chromeFullVer).build(),
        UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(chromeMajor).setFullVersion(chromeFullVer).build(),
        UserAgentMetadata.BrandVersion.Builder().setBrand("Not(A:Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
    )

    private data class ResolvedUaConfig(
        val targetUa: String,
        val preferredOverrideUa: String?,
        val isDesktop: Boolean,
        val isChrome: Boolean,
        val allowOnHandsOff: Boolean,
        val key: String
    )

    private fun resolveUaConfig(targetUrl: String): ResolvedUaConfig {
        val forceCwsDesktop = AurexWebStoreBridge.isChromeWebStoreUrl(targetUrl)
        val preset = uaPreset.lowercase(Locale.US)
        val hasExplicitPreset = preset != "auto" && preset.isNotBlank()
        return when {
            forceCwsDesktop -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = false,
                key = "cws_desktop|$desktopUa"
            )
            preset == "chrome_desktop" -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = true,
                key = "chrome_desktop|$desktopUa"
            )
            preset == "chrome_mobile" -> ResolvedUaConfig(
                targetUa = mobileUa,
                preferredOverrideUa = mobileUa,
                isDesktop = false,
                isChrome = true,
                allowOnHandsOff = true,
                key = "chrome_mobile|$mobileUa"
            )
            preset == "safari_ios" -> ResolvedUaConfig(
                targetUa = safariIosUa,
                preferredOverrideUa = safariIosUa,
                isDesktop = false,
                isChrome = false,
                allowOnHandsOff = true,
                key = "safari_ios|$safariIosUa"
            )
            preset == "firefox" -> ResolvedUaConfig(
                targetUa = firefoxUa,
                preferredOverrideUa = firefoxUa,
                isDesktop = false,
                isChrome = false,
                allowOnHandsOff = true,
                key = "firefox|$firefoxUa"
            )
            preset == "custom" && customUaString.isNotBlank() -> {
                val cUa = customUaString
                val isDesk = !cUa.contains("Mobile", ignoreCase = true) && !cUa.contains("Android", ignoreCase = true) && !cUa.contains("iPhone", ignoreCase = true)
                val isChr = cUa.contains("Chrome/", ignoreCase = true) && !cUa.contains("Firefox/", ignoreCase = true)
                ResolvedUaConfig(
                    targetUa = cUa,
                    preferredOverrideUa = cUa,
                    isDesktop = isDesk,
                    isChrome = isChr,
                    allowOnHandsOff = true,
                    key = "custom|$cUa"
                )
            }
            desktopMode -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = hasExplicitPreset,
                key = "auto_desktop|$desktopUa"
            )
            else -> ResolvedUaConfig(
                targetUa = mobileUa,
                preferredOverrideUa = null,
                isDesktop = false,
                isChrome = true,
                allowOnHandsOff = false,
                key = "auto_mobile|$mobileUa"
            )
        }
    }

    private fun applyUaAndHints(targetUrl: String = currentPageUrl) {
        val cfg = resolveUaConfig(targetUrl)
        val host = runCatching { Uri.parse(targetUrl).host }.getOrNull()
        val handsOff = if (host.isNullOrBlank()) currentPageHandsOff else AurexAdBlocker.isHandsOffHost(host)
        val effectiveKey = "${cfg.key}|ho=$handsOff"
        if (lastAppliedUaKey == effectiveKey && webView.settings.userAgentString == cfg.targetUa) return
        lastAppliedUaKey = effectiveKey
        webView.setPreferredUaForUrl(
            ua = cfg.preferredOverrideUa,
            targetUrl = targetUrl.ifBlank { null },
            allowOnHandsOff = cfg.allowOnHandsOff,
            isDesktop = cfg.isDesktop,
            isChrome = cfg.isChrome
        )
        if (handsOff && !cfg.allowOnHandsOff) return
        if (webView.settings.userAgentString != cfg.targetUa) {
            webView.settings.userAgentString = cfg.targetUa
        }
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val b = UserAgentMetadata.Builder()
                    .setMobile(!cfg.isDesktop)
                if (cfg.isChrome) {
                    b.setBrandVersionList(buildBrandList())
                        .setFullVersion(chromeFullVer)
                    if (cfg.isDesktop) {
                        b.setPlatform("Windows")
                            .setPlatformVersion("15.0.0")
                            .setArchitecture("x86")
                            .setModel("")
                            .setBitness(64)
                            .setWow64(false)
                    } else {
                        b.setPlatform("Android")
                            .setPlatformVersion("${Build.VERSION.RELEASE}.0.0")
                    }
                } else {
                    val isIos = cfg.targetUa.contains("iPhone", ignoreCase = true) || cfg.targetUa.contains("iPad", ignoreCase = true)
                    val plat = when {
                        isIos -> "iOS"
                        cfg.isDesktop -> "Windows"
                        else -> "Android"
                    }
                    b.setBrandVersionList(emptyList())
                        .setPlatform(plat)
                }
                WebSettingsCompat.setUserAgentMetadata(webView.settings, b.build())
            }
        }
    }

    private fun applyNativeDarkSettings(enabled: Boolean) {
        // Sync WebView's own theme (android:isLightTheme) + uiMode (UI_MODE_NIGHT_NO/YES)
        // so Chromium's Blink engine evaluates @media (prefers-color-scheme: dark/light)
        // accurately even for cross-origin stylesheets (e.g. gstatic.com on Chrome Web Store)
        // regardless of the Android OS system dark mode or Activity's dark NormalTheme.
        runCatching { webView.applyPreferredColorScheme(enabled) }
        // DarkEngine.js + Sec-CH-Prefers-Color-Scheme + matchMedia handles dark mode cleanly.
        // Keeping Chromium's algorithmic darkening OFF prevents double-darkening that turns
        // links and titles into muddy dim blue-grey on dark surfaces.
        runCatching {
            if (Build.VERSION.SDK_INT >= 33 && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDark(
                    webView.settings,
                    WebSettingsCompat.FORCE_DARK_OFF
                )
            }
        }
    }

    private fun configureWebView() {
        applyWebViewBg(if (darkWebEnabled) darkBgColor else Color.WHITE)
        webView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        webView.isNestedScrollingEnabled = false
        webView.enableLegacyBootstrap = true
        webView.sniffEnabled = false
        webView.onMediaStateChanged = { playing, muted, hasNext ->
            if (factory.activePlatformWebView() === this) {
                (activity as? PipHostActivity)?.syncPipFromBridge(playing, muted, hasNext)
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching { webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        }
        if (Build.VERSION.SDK_INT >= 35) {
            fun applyExplicitWebViewHz(target: View) {
                runCatching {
                    val disp = activity?.display ?: target.display
                    val cur = disp?.mode
                    val hz = if (cur != null) {
                        disp.supportedModes
                            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                            .maxByOrNull { it.refreshRate }
                            ?.refreshRate ?: cur.refreshRate
                    } else {
                        View::class.java.getField("REQUESTED_FRAME_RATE_CATEGORY_HIGH").getFloat(null)
                    }
                    val setReq = View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType)
                    setReq.invoke(target, hz)
                    (target.parent as? View)?.let { p -> setReq.invoke(p, hz) }
                }
            }
            applyExplicitWebViewHz(webView)
            webView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { applyExplicitWebViewHz(v) }
                override fun onViewDetachedFromWindow(v: View) {}
            })
        }
        webView.isVerticalScrollBarEnabled = false
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= 23) {
                offscreenPreRaster = false
            }
            useWideViewPort = true
            setGeolocationEnabled(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = if (incognitoMode && !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            textZoom = textZoomPercent
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        enableWebAuthnPasskeys(webView.settings)
        applyUaAndHints()
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
            if (!incognitoMode && WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
                WebSettingsCompat.setBackForwardCacheEnabled(webView.settings, true)
            }
            val cm = if (incognitoMode && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getProfile(AurexWebViewFactory.INCOGNITO_PROFILE_NAME)?.cookieManager
                    ?: CookieManager.getInstance()
            } else {
                CookieManager.getInstance()
            }
            cm.setAcceptThirdPartyCookies(webView, !incognitoMode && thirdPartyCookiesEnabled)
        }
        applyNativeDarkSettings(darkWebEnabled)
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val preDarkBootJs = """(function(){try{if(window!==window.top)return;var B=window.AurexDark;if(!B||typeof B.cfg!=='function')return;var h=(location.hostname||'').toLowerCase();var raw=B.cfg(h);window.__axPreDarkCfg={h:h,raw:raw||''};if(!raw)return;var c=JSON.parse(raw);if(!c)return;window.__axWantScheme=c.on?'dark':(c.light?'light':'');if(!window.__axMatchMediaHooked&&typeof window.matchMedia==='function'){window.__axMatchMediaHooked=true;var oMM=window.matchMedia.bind(window);window.matchMedia=function(q){var res=oMM(q);if(typeof q==='string'&&/prefers-color-scheme/i.test(q)){var sc=window.__axWantScheme;if(sc==='dark'||sc==='light'){var want=(sc==='dark'&&/dark/i.test(q))||(sc==='light'&&/light/i.test(q));try{return {matches:want,media:q,onchange:null,addListener:function(){},removeListener:function(){},addEventListener:function(){},removeEventListener:function(){},dispatchEvent:function(){return false;}};}catch(e){}}}return res;};}if(!c.on||c.mode==='off')return;var bg=c.bg||'#121418',sf=c.sf||'#191D24',bd=c.bd||'#2E3542',fg=c.fg||'#ECEFF4',mu=c.mu||'#A6B0C2',lk=c.lk||'#7CC0FF';var isYt=/(^|\.)youtube\.com$/i.test(h);var isWiki=/(^|\.)(wikipedia|wikimedia|wiktionary|wikiquote|wikibooks|wikisource|wikinews|wikiversity|wikivoyage|wikidata|mediawiki)\.org$/i.test(h);if(isWiki){try{document.documentElement.classList.remove('skin-theme-clientpref-day','skin-theme-clientpref-os');document.documentElement.classList.add('skin-theme-clientpref-night');}catch(e){}}var css='';if(c.mode==='filter'&&!c.nativeDark){var inv=c.preset==='oled'?'1.00':(c.preset==='sepia'?'0.90':'0.895');var br=(typeof c.br==='number'?c.br:1).toFixed(2),ct=(typeof c.ct==='number'?c.ct:1.05).toFixed(2);var sp=c.preset==='sepia'?Math.max(c.sp||0,0.28):(c.preset==='oled'&&(c.sp||0)<=0.05?0:(c.sp||0));var gs=c.gs||0;var flt='invert('+inv+') hue-rotate(180deg) brightness('+br+') contrast('+ct+')'+(sp>0.01?' sepia('+sp.toFixed(2)+')':'')+(gs>0.01?' grayscale('+gs.toFixed(2)+')':'');css='html,:root{color-scheme:dark!important;background-color:'+bg+'!important;filter:'+flt+'!important;}body{background-color:#ffffff!important;}img,video,canvas,iframe,embed,object,svg image,[role="img"]{filter:invert(1) hue-rotate(180deg)!important;}picture img,picture video,iframe img,svg svg,video:fullscreen{filter:none!important;}';}else{css='html,:root{color-scheme:dark!important;background-color:'+bg+'!important;color:'+fg+'!important;}body{background-color:'+bg+'!important;color:'+fg+'!important;}';if(!c.nativeDark&&c.mode!=='nativeOnly'){var EX=':not(img):not(video):not(picture):not(canvas):not(svg):not(iframe):not([role="img"]):not([data-ax-sb]):not(.__axSbLayer):not(.__axSbMark):not([data-ax-d])';css+=':where(main,section,article,aside,div,table,thead,tbody,tfoot,tr,td,ul,ol,li,dl,dd,dt,form,fieldset,details,summary,blockquote,figure,figcaption)'+EX+'{background-color:'+bg+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'+':where(header,nav,footer,th,thead tr,tr:nth-child(even),input,textarea,select,button,pre,code,dialog,[role="dialog"],[role="menu"])'+EX+'{background-color:'+sf+'!important;color:'+fg+'!important;border-color:'+bd+'!important;}'+'a:link:not([data-ax-d]){color:'+lk+'!important;}';}if(isYt){try{document.documentElement.setAttribute('dark','');}catch(e){}css+='ytm-app{background-color:'+bg+'!important;color:'+fg+'!important;--yt-spec-base-background:'+bg+'!important;--yt-spec-raised-background:'+sf+'!important;--yt-spec-menu-background:'+sf+'!important;--yt-spec-text-primary:'+fg+'!important;--yt-spec-text-secondary:'+mu+'!important;--yt-spec-icon-active-other:'+fg+'!important;--yt-spec-10-percent-layer:'+bd+'!important;}';}}var _pdOk=false;if(typeof CSSStyleSheet==='function'&&'adoptedStyleSheets' in document){try{var _pdS=window.__axPreDarkSheet||(window.__axPreDarkSheet=new CSSStyleSheet());_pdS.replaceSync(css);if(document.adoptedStyleSheets.indexOf(_pdS)<0)document.adoptedStyleSheets=document.adoptedStyleSheets.concat([_pdS]);_pdOk=true;}catch(eS){}}if(!_pdOk){var _insPd=function(){try{if(!document.head)return;var s=document.getElementById('__ax_pre_dark');if(!s){s=document.createElement('style');s.id='__ax_pre_dark';s.textContent=css;document.head.appendChild(s);}}catch(e){}};if(document.head)_insPd();else document.addEventListener('DOMContentLoaded',_insPd,{once:true});}}catch(e){}})();"""
                val genScript = AurexAdBlocker.genericScript()
                val noTapHighlightJs = """(function(){try{var css='*,*::before,*::after{-webkit-tap-highlight-color:transparent!important;tap-highlight-color:transparent!important;}';if(typeof CSSStyleSheet==='function'&&'adoptedStyleSheets' in document){try{var sh=new CSSStyleSheet();sh.replaceSync(css);document.adoptedStyleSheets=document.adoptedStyleSheets.concat([sh]);return;}catch(eS){}}function add(){if(!document.head||document.getElementById('__ax_no_tap_hl'))return;var s=document.createElement('style');s.id='__ax_no_tap_hl';s.textContent=css;document.head.appendChild(s);}if(document.head)add();else document.addEventListener('DOMContentLoaded',add,{once:true});}catch(e){}})();"""
                val videoVisGuardJs = """(function(){try{if(window.__axVidVisGuard)return;window.__axVidVisGuard=1;var h=(location.hostname||'').toLowerCase();var isYt=/(^|\.)youtu(\.be|be(-nocookie)?\.com)$/.test(h);if(!isYt)return;var ID='__ax_vid_vis_guard';var SKIP=':not(.progress-bar-line):not(.progress-bar-played):not(.progress-bar-loaded):not(.progress-bar-playhead-dot):not([class*="progress-bar-"]):not([class*="ytProgressBar"]):not(.ytp-play-progress):not(.ytp-load-progress):not(.ytp-scrubber-button):not([class*="sb-"]):not([id^="__axSb"]):not(.__axSbLayer):not(.__axSbMark):not([class*="__axSb"]):not([data-ax-sb]):not(.previewbar):not([class*="sponsorBlock"]):not([role="switch"]):not(.ytm-autonav-toggle-button-container):not([class*="autonav-toggle"]):not([class*="toggle-button"]):not([role="menu"]):not([role="dialog"]):not([role="listbox"]):not(.ytp-popup):not(.ytp-panel)';var CSS='html body #player-container-id,html body #player,html body #movie_player,html body #shorts-player,html body .html5-video-player,html body .html5-video-container,html body #player-control-container,html body ytm-custom-control,html body #player-control-overlay,html body .player-controls-background-container,html body .player-controls-content,html body .player-controls-top,html body .player-controls-middle,html body .player-controls-bottom,html body .player-controls-pb,html body .ytm-autonav-bar,html body #movie_player .ytp-chrome-top,html body #movie_player .ytp-chrome-bottom,html body #movie_player .ytp-gradient-top,html body #movie_player .ytp-gradient-bottom{background-color:transparent!important;background-image:none!important;--darkreader-inline-bgcolor:transparent!important;--darkreader-inline-bgimage:none!important;box-shadow:none!important;}'+'html body #player-control-overlay *'+SKIP+',html body ytm-custom-control *'+SKIP+',html body #movie_player .ytp-chrome-top *'+SKIP+',html body #movie_player .ytp-chrome-bottom *'+SKIP+'{background-color:transparent!important;background-image:none!important;--darkreader-inline-bgcolor:transparent!important;--darkreader-inline-bgimage:none!important;box-shadow:none!important;}'+'html body #player-control-overlay .player-controls-background{background-color:transparent!important;background-image:none!important;--darkreader-inline-bgcolor:transparent!important;--darkreader-inline-bgimage:none!important;}'+'html body #player-control-overlay.fadein .player-controls-background{background-color:rgba(0,0,0,0.38)!important;}'+'html body #player-control-overlay .time-display,html body #player-control-overlay button,html body #player-control-overlay ytm-paid-content-overlay-renderer{text-shadow:0 1px 3px rgba(0,0,0,0.75)!important;}'+'html body #movie_player video,html body #shorts-player video,html body .html5-video-player video,html body video.html5-main-video{opacity:1!important;visibility:visible!important;filter:none!important;-webkit-filter:none!important;background:transparent!important;--darkreader-inline-bgcolor:transparent!important;}';function ensureLast(){try{var p=document.head||document.documentElement;if(!p)return;var s=document.getElementById(ID);if(!s){s=document.createElement('style');s.id=ID;s.textContent=CSS;p.appendChild(s);}else if(p.lastElementChild!==s){p.appendChild(s);}}catch(e){}}ensureLast();if(!document.head)document.addEventListener('DOMContentLoaded',ensureLast,{once:true});var mo=new MutationObserver(function(muts){for(var i=0;i<muts.length;i++){var added=muts[i].addedNodes;for(var j=0;j<added.length;j++){var n=added[j];if(n&&n.nodeType===1&&(n.tagName==='STYLE'||n.tagName==='LINK')&&n.id!==ID){ensureLast();return;}}}});var target=document.head||document.documentElement;if(target)mo.observe(target,{childList:true});document.addEventListener('DOMContentLoaded',function(){try{if(document.head){mo.observe(document.head,{childList:true});ensureLast();}}catch(e){}},{once:true});}catch(e){}})();"""
                val uaCompatBootJs = buildUaCompatBootJs()
                val usePlayerBootJs = "window.__axUseAurexPlayer=${if (useAurexPlayerEnabled) "true" else "false"};"
                val bootScript = "if(location.protocol==='http:'||location.protocol==='https:'){\n$noTapHighlightJs\n;\n$uaCompatBootJs\n;\nif(window===window.top){\n$videoVisGuardJs\n;\n${AurexDistractionCache.BOOT_JS}\n}\n;\nif(!${AurexAdBlocker.HANDS_OFF_FRAME_JS}){\n$preDarkBootJs\n;\n$usePlayerBootJs\n;\n${AurexWebScripts.CHROME_COMPAT_AND_SNIFF_JS}\n;\n${AurexAdBlocker.AD_REQUEST_GUARD_JS}\n;\n${AurexAdBlocker.POPUP_GUARD_JS}\n;\n${AurexPipScripts.PIP_JS}\n;\nif(window===window.top){\n${AurexWebScripts.MEDIA_TRACKER_JS}\n;\n${AurexAdBlocker.ANTI_ADBLOCK_JS}\n;\n$genScript\n;\nif(/(^|\\.)youtu(\\.be|be(-nocookie)?\\.com)\$/i.test(location.hostname||\"\")){\n${AurexAdBlocker.YT_PRUNE_JS}\n}\n}\n}else{\n${AurexWebScripts.HANDS_OFF_SNIFF_JS}\n}\n}"
                WebViewCompat.addDocumentStartJavaScript(webView, bootScript, setOf("*"))
                val dynBoot = (params["dynamicBootJs"] as? String).orEmpty()
                if (dynBoot.isNotEmpty()) installDynamicBootScript(dynBoot)
                refreshExtensionDocStartScript()
            }
        }
        webView.addJavascriptInterface(DarkJsBridge(), "AurexDark")
        webView.addJavascriptInterface(DistractionJsBridge(), "AurexHide")
        webView.addJavascriptInterface(AdGuardJsBridge(), "AurexAdGuard")
        webView.addJavascriptInterface(AdultJsBridge(), "AurexAdult")
        webView.addJavascriptInterface(StreamJsBridge(), "AurexFlutterMedia")
        webView.addJavascriptInterface(MediaStateJsBridge(), "AurexFlutterPlayer")
        webView.addJavascriptInterface(AurexMediaJsBridge(), "AurexMedia")
        webView.addJavascriptInterface(ExtensionJsBridge(), "AurexExtBridge")
        webView.addJavascriptInterface(WebStoreJsBridge(), "AurexWebStore")
        webView.addJavascriptInterface(BlobDownloadJsBridge(), "AurexBlobDl")
        setupGesturesAndLongPress()

        webView.setFindListener { activeOrdinal, numberOfMatches, _ ->
            sendEvent("onFindMatches", mapOf("current" to (if (numberOfMatches > 0) activeOrdinal + 1 else 0), "total" to numberOfMatches))
        }
        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            val lowerUrl = url.lowercase(Locale.US)
            val lowerMime = (mimetype ?: "").lowercase(Locale.US)
            val lowerDisp = (contentDisposition ?: "").lowercase(Locale.US)
            if (lowerMime == "application/x-chrome-extension" ||
                lowerUrl.substringBefore('?').endsWith(".crx") ||
                lowerDisp.contains(".crx")
            ) {
                val guessedName = runCatching { android.webkit.URLUtil.guessFileName(url, contentDisposition, mimetype) }.getOrDefault("extension.crx")
                sendEvent("onCrxDownloadDetected", mapOf(
                    "url" to url,
                    "fileName" to guessedName
                ))
                return@setDownloadListener
            }
            if (url.startsWith("blob:", ignoreCase = true)) {
                startBlobDownloadJs(url, contentDisposition ?: "", mimetype ?: "")
                return@setDownloadListener
            }
            sendEvent("onDownloadRequested", mapOf(
                "url" to url,
                "ua" to (userAgent ?: webView.settings.userAgentString),
                "disposition" to (contentDisposition ?: ""),
                "mime" to (mimetype ?: ""),
                "size" to contentLength
            ))
        }
        val transparentPoster = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        webView.webChromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): android.graphics.Bitmap = transparentPoster

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) {
                    if (useAurexPlayerEnabled && !currentPageHandsOff) {
                        webView.evaluateJavascript(
                            "(function(){try{return (window.__lqPip&&window.__lqPip.enter(true,true))?'1':'0';}catch(e){return '0';}})()"
                        ) { raw ->
                            if (disposed.get()) return@evaluateJavascript
                            if (raw?.contains("1") == true) {
                                runCatching { callback.onCustomViewHidden() }
                                sendEvent("onFullscreenPlayerRequested", mapOf("fromCustomView" to true))
                            } else {
                                (activity as? MainActivity)?.enterWebFullscreen(view, callback)
                            }
                        }
                        return
                    }
                    (activity as? MainActivity)?.enterWebFullscreen(view, callback)
                }
            }

            override fun onHideCustomView() {
                (activity as? MainActivity)?.exitWebFullscreen()
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val p = newProgress.coerceIn(0, 100)
                if (p == 100 || p <= 15 || abs(p - lastReportedProgress) >= 8) {
                    lastReportedProgress = p
                    sendEvent("onProgress", mapOf("progress" to p / 100.0))
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentPageTitle = title
                    sendEvent("onTitleChanged", mapOf("title" to title))
                }
            }

            override fun onConsoleMessage(cm: android.webkit.ConsoleMessage?): Boolean {
                if (cm != null) {
                    if (cm.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                        val msg = cm.message().orEmpty()
                        if (msg.isNotBlank()) {
                            AurexCrashVault.recordJsError(currentPageHost.ifBlank { currentPageUrl }, msg, cm.lineNumber(), isIncognito)
                        }
                    }
                    if (currentPageHost.equals("aurex-ext.local", ignoreCase = true) || cm.sourceId().orEmpty().contains("aurex-ext.local")) {
                        val src = cm.sourceId().orEmpty()
                        val m = AurexWebViewFactory.EXT_LOCAL_ID_RE.find(src) ?: AurexWebViewFactory.EXT_LOCAL_ID_RE.find(currentPageUrl)
                        val eid = m?.groupValues?.getOrNull(1).orEmpty()
                        val lvlStr = when (cm.messageLevel()) {
                            android.webkit.ConsoleMessage.MessageLevel.ERROR -> "E"
                            android.webkit.ConsoleMessage.MessageLevel.WARNING -> "W"
                            else -> "D"
                        }
                        if (eid.isNotEmpty()) AurexExtensionEngine.appendExtLog(eid, lvlStr, "page", "${cm.message()} ($src:${cm.lineNumber()})")
                        if ((activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                            android.util.Log.d("AurexExtPage", "[${cm.messageLevel()}] ${cm.message()} ($src:${cm.lineNumber()})")
                        }
                    }
                }
                return super.onConsoleMessage(cm)
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {}

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (filePathCallback == null) return false
                val act = activity as? MainActivity ?: run {
                    filePathCallback.onReceiveValue(null)
                    return false
                }
                return act.launchFileChooser(filePathCallback, fileChooserParams)
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val recentTap = (SystemClock.uptimeMillis() - lastRealTapAt) <= 2000L
                val effGesture = isUserGesture && (recentTap || AurexAdBlocker.popupGuard.hasRecentInteractiveTap(viewId))
                if (popupGuardEnabled && !sitePopupAllowed && !effGesture && !AurexAdBlocker.popupGuard.isUserTrusted(currentPageHost)) {
                    notifyPopupBlocked(currentPageHost, "", "popup")
                    return false
                }
                fun handlePopupUrl(targetUrl: String, isRedirect: Boolean) {
                    if (!targetUrl.startsWith("http", true)) return
                    if (popupGuardEnabled && !sitePopupAllowed &&
                        AurexAdBlocker.shouldBlockPopupOrRedirect(targetUrl, currentPageUrl, effGesture, isRedirect, true, viewId)
                    ) {
                        val h = runCatching { Uri.parse(targetUrl).host }.getOrNull().orEmpty()
                        notifyPopupBlocked(h, targetUrl, "popup")
                        return
                    }
                    sendEvent("onNewTabRequested", mapOf("url" to targetUrl))
                }

                // Always prefer Chromium's WebViewTransport so tapping <a href="video"><img src="thumb.jpg"></a>
                // delivers the real <a href> / window.open() URL instead of hitTestResult.extra (which is the
                // <img> thumbnail URL for SRC_IMAGE_ANCHOR_TYPE!).
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                if (transport != null) {
                    val temp = WebView(activity)
                    runCatching {
                        temp.settings.javaScriptEnabled = false
                        temp.settings.blockNetworkLoads = true
                    }
                    temp.webViewClient = object : WebViewClient() {
                        private var handled = false
                        override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                            if (!handled) {
                                handled = true
                                val u = req?.url?.toString().orEmpty()
                                v?.stopLoading()
                                if (u.startsWith("http", true)) handlePopupUrl(u, req?.isRedirect == true)
                                mainHandler.post { runCatching { temp.destroy() } }
                            }
                            return true
                        }
                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                            if (!handled && !url.isNullOrBlank() && url.startsWith("http", true)) {
                                handled = true
                                v?.stopLoading()
                                handlePopupUrl(url, false)
                                mainHandler.post { runCatching { temp.destroy() } }
                            }
                        }
                    }
                    transport.webView = temp
                    resultMsg.sendToTarget()
                    mainHandler.postDelayed({ runCatching { temp.destroy() } }, 2500L)
                    return true
                }
                // Fallback only when resultMsg has no transport AND hit is a pure text anchor (never image/thumbnail).
                val hit = view?.hitTestResult
                if (hit?.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
                    val extraUrl = hit.extra.orEmpty().trim()
                    if (extraUrl.startsWith("http", true)) {
                        handlePopupUrl(extraUrl, false)
                    }
                }
                return false
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val originHost = (request.origin?.host ?: runCatching { Uri.parse(currentPageUrl).host }.getOrNull().orEmpty())
                    .lowercase(Locale.US).removePrefix("www.")
                val resources = request.resources
                val kinds = ArrayList<String>()
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) kinds.add("camera")
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) kinds.add("microphone")

                if (kinds.isEmpty()) {
                    val isHttps = request.origin?.scheme.equals("https", true)
                    val drm = resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }.toTypedArray()
                    activity.runOnUiThread {
                        if (isHttps && drm.isNotEmpty()) runCatching { request.grant(drm) }
                        else runCatching { request.deny() }
                    }
                    return
                }
                activity.runOnUiThread {
                    pendingWebPerm?.let { runCatching { it.deny() } }
                    pendingWebPerm = request
                    sendEvent("onSitePermissionRequest", mapOf(
                        "host" to originHost.ifEmpty { "This site" },
                        "kinds" to kinds
                    ))
                }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val host = runCatching { Uri.parse(origin).host }.getOrNull()?.lowercase(Locale.US)?.removePrefix("www.").orEmpty()
                if (AurexAdBlocker.isHandsOffHost(host)) {
                    callback.invoke(origin, false, false)
                    return
                }
                activity.runOnUiThread {
                    pendingGeoCb = callback
                    pendingGeoOrigin = origin
                    sendEvent("onSitePermissionRequest", mapOf(
                        "host" to host.ifEmpty { origin },
                        "kinds" to listOf("location")
                    ))
                }
            }

            private fun allowDialog(): Boolean {
                val now = SystemClock.uptimeMillis()
                if (now - dialogBurstAt > 6000L) dialogBurstCount = 0
                dialogBurstAt = now
                dialogBurstCount++
                return dialogBurstCount <= 3
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                if (!allowDialog()) { result.cancel(); return true }
                pendingJsResult?.cancel()
                pendingJsResult = result
                pendingJsPrompt = null
                sendEvent("onJsDialog", mapOf("kind" to "alert", "title" to "Alert", "message" to (message ?: ""), "defaultValue" to ""))
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                if (!allowDialog()) { result.cancel(); return true }
                pendingJsResult?.cancel()
                pendingJsResult = result
                pendingJsPrompt = null
                sendEvent("onJsDialog", mapOf("kind" to "confirm", "title" to "Confirm", "message" to (message ?: ""), "defaultValue" to ""))
                return true
            }

            override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
                if (!allowDialog()) { result.cancel(); return true }
                pendingJsResult?.cancel()
                pendingJsResult = result
                pendingJsPrompt = result
                sendEvent("onJsDialog", mapOf("kind" to "prompt", "title" to "Prompt", "message" to (message ?: ""), "defaultValue" to (defaultValue ?: "")))
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val req = request ?: return null
                val uri = req.url ?: return null
                val isExtLocal = uri.host.equals("aurex-ext.local", ignoreCase = true)
                val isChromeExt = uri.scheme.equals("chrome-extension", ignoreCase = true) && !uri.host.isNullOrBlank()
                if (isExtLocal || isChromeExt) {
                    val extId = if (isExtLocal) uri.pathSegments.firstOrNull().orEmpty() else uri.host.orEmpty()
                    val rel = if (isExtLocal) uri.pathSegments.drop(1).joinToString("/") else uri.path?.removePrefix("/").orEmpty()
                    if (extId.isNotEmpty() && rel.isNotEmpty()) {
                        val cleanRel = rel.substringBefore('?').substringBefore('#').lowercase(Locale.US)
                        if (cleanRel.endsWith(".html") || cleanRel.endsWith(".htm")) {
                            serveExtensionHtmlWithShim(extId, rel)?.let { return it }
                        }
                        AurexExtensionEngine.serveExtensionAsset(extId, rel)?.let { return it }
                    }
                }
                val isMain = req.isForMainFrame
                val checkVideo = videoDetectEnabled && !isMain
                if (!adblockEnabled && !adultFilterEnabled && !checkVideo) return null
                val scheme = uri.scheme ?: return null
                if (!scheme.equals("https", true) && !scheme.equals("http", true)) return null
                val reqHost = uri.host.orEmpty()

                if (adultFilterEnabled && AurexAdBlocker.isAdultHost(reqHost)) {
                    bumpBlocked("adult", reqHost)
                    if (isMain) {
                        sendEvent("onPopupBlocked", mapOf("host" to reqHost, "url" to uri.toString(), "kind" to "adult"))
                    }
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
                }
                if (isMain) {
                    if (adblockEnabled && !currentPageHandsOff &&
                        !AurexAdBlocker.popupGuard.isSessionAllowed(reqHost) &&
                        AurexAdBlocker.blocker?.isBadwareHost(reqHost) == true
                    ) {
                        bumpBlocked("ad", reqHost)
                        sendEvent("onPopupBlocked", mapOf("host" to reqHost, "url" to uri.toString(), "kind" to "redirect"))
                        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
                    }
                    return null
                }
                val hdrs = req.requestHeaders
                val accept = hdrs?.get("Accept") ?: hdrs?.get("accept")
                val url = uri.toString()
                if (adblockEnabled && !currentPageHandsOff && AurexAdBlocker.shouldBlock(url, reqHost, currentPageHost, accept, hdrs)) {
                    val cat = AurexAdBlocker.classifyBlock(url, reqHost)
                    bumpBlocked(cat, reqHost)
                    // Serve uBlock Origin-style 200 OK neutered surrogates for ad/analytics/anti-adblock SDKs
                    // & 1x1 transparent GIF/CSS probes so "Please turn off your adblocker" walls never trigger.
                    if (reqHost.endsWith("youtube.com", true) && accept?.contains("json", true) == true) {
                        return WebResourceResponse("application/json", "utf-8", 200, "OK", CORS_HEADERS, ByteArrayInputStream(EMPTY_JSON_BYTES))
                    }
                    AdBlocker.surrogateResponse(url, reqHost, accept, hdrs)?.let { return it }
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
                }
                if (checkVideo) {
                    val path = uri.path
                    if (path != null) {
                        val staticAsset = isLikelyStaticAsset(path)
                        val disguisedHint = isDisguisedManifestHint(url, accept)
                        if (!staticAsset || disguisedHint) {
                            val isYtVid = path.equals("/videoplayback", ignoreCase = true) && reqHost.endsWith("googlevideo.com", true)
                            if (isYtVid) {
                                val reqRef = hdrs?.get("Referer") ?: hdrs?.get("referer").orEmpty()
                                val reqOrigin = hdrs?.get("Origin") ?: hdrs?.get("origin").orEmpty()
                                val reqUa = hdrs?.get("User-Agent") ?: hdrs?.get("user-agent").orEmpty()
                                captureYoutubePlayback(uri, reqRef, reqUa, reqOrigin)
                            } else if (path.endsWith(".vtt", ignoreCase = true) || path.endsWith(".srt", ignoreCase = true)) {
                                sendEvent("onSubtitleDetected", mapOf("url" to url))
                            } else {
                                val kind = classifyMediaUrl(url, accept)
                                if (kind != null) {
                                    val reqRef = hdrs?.get("Referer") ?: hdrs?.get("referer").orEmpty()
                                    val reqOrigin = hdrs?.get("Origin") ?: hdrs?.get("origin").orEmpty()
                                    val reqUa = hdrs?.get("User-Agent") ?: hdrs?.get("user-agent").orEmpty()
                                    reportStream(url, kind, -1L, reqReferer = reqRef, reqUa = reqUa, reqOrigin = reqOrigin)
                                } else if (req.method.equals("GET", true)) {
                                    val rangeHdr = hdrs?.get("Range") ?: hdrs?.get("range")
                                    val uLow = url.lowercase()
                                    val skipRangeProbe = uLow.contains("token=") || uLow.contains("sig=") ||
                                        uLow.contains("signature=") || uLow.contains("expires=") ||
                                        uLow.contains("hdnea=") || uLow.contains("googlevideo.com") ||
                                        uLow.contains(".m4s") || uLow.contains(".ts?") || uLow.endsWith(".ts")
                                    if (rangeHdr != null && rangeHdr.startsWith("bytes=", true) && !skipRangeProbe && !isUnwantedMediaUrl(url)) {
                                        val reqRef = hdrs?.get("Referer") ?: hdrs?.get("referer").orEmpty()
                                        val reqOrigin = hdrs?.get("Origin") ?: hdrs?.get("origin").orEmpty()
                                        val reqUa = hdrs?.get("User-Agent") ?: hdrs?.get("user-agent").orEmpty()
                                        probeRangeMediaAsync(url, reqRef, reqUa, reqOrigin)
                                    }
                                }
                            }
                        }
                    }
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val req = request ?: return false
                val u = req.url ?: return false
                val scheme = u.scheme?.lowercase(Locale.US) ?: return false
                val targetUrl = u.toString()

                if (scheme == "magnet") {
                    if (openInAppsEnabled) {
                        runCatching {
                            activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, u))
                        }
                    }
                    return true
                }

                if (scheme == "http" || scheme == "https") {
                    if (req.isForMainFrame && adultFilterEnabled) {
                        if (AurexAdBlocker.isAdultUrl(targetUrl)) {
                            val blkHost = u.host.orEmpty()
                            bumpBlocked("adult", blkHost)
                            sendEvent("onPopupBlocked", mapOf("host" to blkHost, "url" to targetUrl, "kind" to "adult"))
                            return true
                        }
                        AurexAdBlocker.safeSearchUrl(targetUrl)?.let { safe ->
                            if (!safe.equals(targetUrl, ignoreCase = true)) { loadUrlWithHeaders(safe); return true }
                        }
                    }
                    val recentTap = (SystemClock.uptimeMillis() - lastRealTapAt) <= 2000L
                    val effGesture = req.hasGesture() || recentTap || AurexAdBlocker.popupGuard.hasRecentInteractiveTap(viewId)
                    if (req.isForMainFrame && popupGuardEnabled && !sitePopupAllowed &&
                        AurexAdBlocker.shouldBlockPopupOrRedirect(targetUrl, currentPageUrl, effGesture, req.isRedirect, false, viewId)
                    ) {
                        val h = u.host.orEmpty()
                        notifyPopupBlocked(h, targetUrl, "redirect")
                        return true
                    }
                    if (httpsOnlyEnabled && req.isForMainFrame && scheme == "http") {
                        val host = u.host.orEmpty().lowercase(Locale.US)
                        if (host != "localhost" && !host.startsWith("192.168.") && !host.startsWith("10.")) {
                            val now = SystemClock.uptimeMillis()
                            val prev = httpsUpgradeAttempts[host] ?: 0L
                            if (now - prev > 10_000L) {
                                if (httpsUpgradeAttempts.size > 64) httpsUpgradeAttempts.clear()
                                httpsUpgradeAttempts[host] = now
                                loadUrlWithHeaders("https://" + targetUrl.removePrefix("http://"))
                                return true
                            }
                        }
                    }
                    if (req.isForMainFrame && stripTrackersEnabled && !req.isRedirect) {
                        val cleaned = AurexAdBlocker.stripTrackingParams(targetUrl)
                        if (cleaned != null && cleaned != targetUrl) {
                            val now = SystemClock.uptimeMillis()
                            val prev = trackerStripAttempts[cleaned] ?: 0L
                            if (now - prev > 10_000L) {
                                if (trackerStripAttempts.size > 64) trackerStripAttempts.clear()
                                trackerStripAttempts[cleaned] = now
                                loadUrlWithHeaders(cleaned)
                                return true
                            }
                        }
                    }
                    if (!incognitoMode && openInWebAppsEnabled && req.isForMainFrame && effGesture) {
                        val matchedApp = AurexWebAppStore.findMatchingAppForUrl(activity, targetUrl)
                        if (matchedApp != null) {
                            val curCanon = AurexWebAppStore.canonicalHost(currentPageUrl)
                            val tgtCanon = AurexWebAppStore.canonicalHost(targetUrl)
                            if (curCanon.isEmpty() || curCanon != tgtCanon) {
                                if (AurexWebAppStore.launchWebApp(activity, matchedApp, targetUrl)) {
                                    return true
                                }
                            }
                        }
                    }
                    val fastAutoRedirect = !effGesture && (SystemClock.uptimeMillis() - lastPageStartedAtMs) <= 2500L
                    if (req.isForMainFrame && !effGesture && currentPageUrl.startsWith("http", true) && (req.isRedirect || fastAutoRedirect) && !targetUrl.equals(currentPageUrl, ignoreCase = true)) {
                        if (autoRedirectUrls.size > 64) autoRedirectUrls.clear()
                        autoRedirectUrls.add(currentPageUrl)
                    }
                    return false
                }
                if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") return false
                // Handle Android intent:// URIs safely (with browser_fallback_url + predatory redirect guard)
                val recentRealTap = (SystemClock.uptimeMillis() - lastRealTapAt) <= 1800L
                val validAppTap = req.hasGesture() || (recentRealTap && (
                    AurexAdBlocker.popupGuard.hasRecentInteractiveTap(viewId) ||
                    AurexAdBlocker.popupGuard.clickMatchesSchemeOrHost(viewId, targetUrl)
                ))
                if (!openInAppsEnabled) {
                    if (scheme == "intent") {
                        val fb = runCatching {
                            android.content.Intent.parseUri(targetUrl, android.content.Intent.URI_INTENT_SCHEME)
                                .getStringExtra("browser_fallback_url").orEmpty().trim()
                        }.getOrDefault("")
                        val fbScheme = runCatching { Uri.parse(fb).scheme?.lowercase(Locale.US) }.getOrNull()
                        if (fbScheme == "http" || fbScheme == "https") {
                            if (popupGuardEnabled && !sitePopupAllowed &&
                                AurexAdBlocker.shouldBlockPopupOrRedirect(fb, currentPageUrl, validAppTap, true, false, viewId)
                            ) {
                                val h = runCatching { Uri.parse(fb).host }.getOrNull().orEmpty()
                                notifyPopupBlocked(h, fb, "redirect")
                            } else {
                                loadUrlWithHeaders(fb)
                            }
                        }
                    }
                    return true
                }
                if (scheme == "intent" && validAppTap) {
                    val parsed = runCatching {
                        android.content.Intent.parseUri(targetUrl, android.content.Intent.URI_INTENT_SCHEME)
                    }.getOrNull()
                    if (parsed != null) {
                        parsed.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                        parsed.component = null
                        parsed.selector = null
                        parsed.flags = parsed.flags and (
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        ).inv()
                        if (parsed.`package` == activity.packageName) return true
                        val dataScheme = parsed.data?.scheme?.lowercase(Locale.US)
                        if (dataScheme == "file" || dataScheme == "content") return true
                        val fallbackUrl = parsed.getStringExtra("browser_fallback_url").orEmpty().trim()
                        if (popupGuardEnabled && !sitePopupAllowed &&
                            AurexAdBlocker.popupGuard.isBlockedIntent(parsed.`package`, fallbackUrl, currentPageHost, viewId)
                        ) {
                            val blkHost = parsed.`package`?.takeIf { it.isNotBlank() } ?: "intent"
                            notifyPopupBlocked(blkHost, fallbackUrl.ifEmpty { targetUrl }, "redirect")
                            return true
                        }
                        val launched = runCatching {
                            if (parsed.resolveActivity(activity.packageManager) != null) {
                                activity.startActivity(parsed)
                                true
                            } else false
                        }.getOrDefault(false)
                        if (!launched && fallbackUrl.startsWith("http", true)) {
                            if (popupGuardEnabled && !sitePopupAllowed &&
                                AurexAdBlocker.shouldBlockPopupOrRedirect(fallbackUrl, currentPageUrl, validAppTap, true, false, viewId)
                            ) {
                                val h = runCatching { Uri.parse(fallbackUrl).host }.getOrNull().orEmpty()
                                notifyPopupBlocked(h, fallbackUrl, "redirect")
                            } else {
                                loadUrlWithHeaders(fallbackUrl)
                            }
                        }
                    }
                    return true
                }
                // Safe external app links (UPI, WhatsApp, Telegram, mailto, tel) when user tapped
                if (AurexAdBlocker.isSafeAppScheme(scheme) && validAppTap) {
                    runCatching { activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, u)) }
                    return true
                }
                notifyPopupBlocked(scheme, targetUrl, "redirect")
                return true
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame != true) return
                val code = if (Build.VERSION.SDK_INT >= 23) (error?.errorCode ?: -1) else -1
                val desc = if (Build.VERSION.SDK_INT >= 23) (error?.description?.toString().orEmpty()) else "Connection failed"
                // Ignore cancelled navigations or benign sub-redirects.
                // NOTE: Do NOT ignore `code == -1` (`WebViewClient.ERROR_UNKNOWN`) when `desc` is non-empty!
                // Chromium Android WebView maps `ERR_QUIC_PROTOCOL_ERROR`, `ERR_HTTP2_PROTOCOL_ERROR`,
                // `ERR_NETWORK_CHANGED`, etc. to `ERROR_UNKNOWN (-1)`. Ignoring `code == -1` previously
                // skipped both auto-retry and Aurex's error overlay, exposing Android's stock error page.
                if (desc.contains("ERR_ABORTED", true) ||
                    desc.contains("ERR_UNKNOWN_URL_SCHEME", true) ||
                    (code == -1 && desc.isBlank())
                ) return
                val failUrl = request.url?.toString() ?: currentPageUrl
                activeErrorOnCurrentLoad = true
                val isQuicOrProto = desc.contains("ERR_QUIC_PROTOCOL_ERROR", true) ||
                    desc.contains("ERR_HTTP2_PROTOCOL_ERROR", true)
                // Only auto-retry fast transient socket/protocol drops; do NOT loop 2x30s on
                // ERR_TIMED_OUT / ERR_NAME_NOT_RESOLVED / ERR_ADDRESS_UNREACHABLE.
                val transient = isQuicOrProto ||
                    desc.contains("ERR_CONNECTION_RESET", true) ||
                    desc.contains("ERR_CONNECTION_CLOSED", true) ||
                    desc.contains("ERR_CONNECTION_ABORTED", true) ||
                    desc.contains("ERR_NETWORK_CHANGED", true) ||
                    desc.contains("ERR_SOCKET_NOT_CONNECTED", true)
                val maxRetries = if (isQuicOrProto) 2 else 1
                if (transient && failUrl.startsWith("http", true) && NetworkAdvisor.isOnline(activity)) {
                    if (transientRetryUrl != failUrl) {
                        transientRetryUrl = failUrl
                        transientRetryCount = 0
                    }
                    if (transientRetryCount < maxRetries) {
                        cancelPendingRetry()
                        transientRetryCount++
                        val delayMs = if (transientRetryCount == 1) 150L else 450L
                        runCatching { Uri.parse(failUrl).host?.let { AurexDns.prewarm(it) } }
                        val retryTask = Runnable {
                            pendingRetryRunnable = null
                            if (!disposed.get()) {
                                freshReloadOnce = true
                                loadUrlWithHeaders(failUrl, fromAutoRetry = true)
                            }
                        }
                        pendingRetryRunnable = retryTask
                        mainHandler.postDelayed(retryTask, delayMs)
                        return
                    }
                }
                cancelPendingRetry()
                isPageLoading = false
                AurexCrashVault.recordWebError(failUrl, code, desc, isIncognito)
                sendEvent("onPageError", mapOf(
                    "url" to failUrl,
                    "code" to code,
                    "description" to desc
                ))
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler, error: SslError) {
                val badUrl = error.url ?: view?.url.orEmpty()
                val host = runCatching { Uri.parse(badUrl).host }.getOrNull()?.lowercase(Locale.US)?.removePrefix("www.").orEmpty()
                val pageHost = runCatching { Uri.parse(currentPageUrl).host }.getOrNull()?.lowercase(Locale.US)?.removePrefix("www.").orEmpty()
                if (pageHost.isNotEmpty() && host.isNotEmpty() && host != pageHost && !host.endsWith(".$pageHost")) {
                    handler.cancel()
                    return
                }
                if (host.isNotEmpty() && host in sslBypassHosts) {
                    handler.proceed()
                    return
                }
                AurexCrashVault.recordWebError(badUrl, error.primaryError, "SSL_ERROR_${error.primaryError}", isIncognito)
                val reason = when (error.primaryError) {
                    SslError.SSL_EXPIRED -> "The website's security certificate has expired."
                    SslError.SSL_IDMISMATCH -> "The certificate does not match this domain name."
                    SslError.SSL_UNTRUSTED -> "The certificate authority is not trusted."
                    SslError.SSL_NOTYETVALID -> "The certificate is not valid yet (check device clock)."
                    else -> "The website's TLS certificate failed security verification."
                }
                pendingSslHandler?.cancel()
                pendingSslHandler = handler
                pendingSslHost = host
                sendEvent("onSslError", mapOf(
                    "host" to host.ifEmpty { "this site" },
                    "url" to badUrl,
                    "reason" to reason
                ))
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val u = url.orEmpty()
                if (u.startsWith("http", true) && u != currentPageUrl) {
                    currentPageUrl = u
                    AurexExtensionBackgroundHost.notifyWebNavigation("onHistoryStateUpdated", viewId, u)
                    sendEvent("onUrlChanged", mapOf(
                        "url" to u,
                        "title" to (view?.title ?: ""),
                        "canGoBack" to (view?.canGoBack() == true),
                        "canGoForward" to (view?.canGoForward() == true)
                    ))
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                val u = url.orEmpty()
                if (u.startsWith("chrome-error://", true)) return
                activeErrorOnCurrentLoad = false
                isPageLoading = true
                lastPageStartedAtMs = SystemClock.uptimeMillis()
                navSeq++
                lastCosmeticNavSeq = -1
                pipVideoState = 0
                webView.resetMediaState()
                updateCurrentUrl(u)
                applyWebViewBg(if (darkWebEnabled) darkBgColor else Color.WHITE)
                lastReportedProgress = -1
                if (blockedFlushScheduled.getAndSet(false)) {
                    mainHandler.removeCallbacks(flushBlockedRunnable)
                    flushBlockedNow()
                } else {
                    val hasPending = synchronized(pendingBlockedEvents) { pendingBlockedEvents.isNotEmpty() }
                    if (hasPending) flushBlockedNow()
                }
                blockedCount.set(0)
                barVisibleReported = true
                synchronized(seenStreams) { seenStreams.clear() }
                synchronized(probedMediaUrls) { probedMediaUrls.clear() }
                sendEvent("onToolbarVisibility", mapOf("visible" to true))
                if (AurexExtensionEngine.extensionRevision != appliedExtRevision) {
                    refreshExtensionDocStartScript()
                }
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    AurexExtensionBackgroundHost.notifyTabUpdated(viewId, u, currentPageTitle, "loading")
                    AurexExtensionBackgroundHost.notifyWebNavigation("onBeforeNavigate", viewId, u)
                    AurexExtensionBackgroundHost.notifyWebNavigation("onCommitted", viewId, u)
                }
                sendEvent("onPageStarted", mapOf(
                    "url" to u,
                    "canGoBack" to (view?.canGoBack() == true),
                    "canGoForward" to (view?.canGoForward() == true)
                ))
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                val u = url.orEmpty()
                val host = runCatching { Uri.parse(u).host }.getOrNull()
                runPageCommitBatch(u, host, includeLang = true)
                if (!currentPageHandsOff && (u.startsWith("http://", true) || u.startsWith("https://", true))) {
                    val hLow = host?.lowercase().orEmpty()
                    val eagerVideoHost = hLow == "youtube.com" || hLow.endsWith(".youtube.com") ||
                        hLow == "youtu.be" || hLow == "vimeo.com" || hLow.endsWith(".vimeo.com") ||
                        hLow == "twitch.tv" || hLow.endsWith(".twitch.tv") ||
                        hLow == "dailymotion.com" || hLow.endsWith(".dailymotion.com")
                    runCatching {
                        if (eagerVideoHost) {
                            webView.evaluateJavascript(
                                "if(window===window.top&&!window.__lqPip){\n${AurexPipScripts.PIP_JS}\n}",
                                null
                            )
                        } else {
                            webView.evaluateJavascript(
                                "(function(){if(window!==window.top||window.__lqPip||window.__lqPipWatch)return;window.__lqPipWatch=1;" +
                                "var fire=function(){if(window.__lqPipReq)return;window.__lqPipReq=1;try{window.AurexFlutterPlayer&&window.AurexFlutterPlayer.requestPip();}catch(e){}};" +
                                "if(document.querySelector('video,audio')){fire();return;}" +
                                "document.addEventListener('play',function(e){if(e&&e.target&&(e.target.tagName==='VIDEO'||e.target.tagName==='AUDIO'))fire();},true);" +
                                "var mo=new MutationObserver(function(){if(document.querySelector('video,audio')){mo.disconnect();fire();}});" +
                                "if(document.documentElement)mo.observe(document.documentElement,{childList:true,subtree:true});" +
                                "setTimeout(function(){try{mo.disconnect();}catch(e){}},20000);})();",
                                null
                            )
                        }
                    }
                }
                if (AurexWebStoreBridge.isChromeWebStoreUrl(u)) {
                    runCatching { webView.evaluateJavascript(AurexWebStoreBridge.WEBSTORE_BRIDGE_JS, null) }
                }
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    AurexExtensionBackgroundHost.notifyWebNavigation("onDOMContentLoaded", viewId, u)
                }
                if (AurexExtensionEngine.hasEnabledExtensions) {
                    injectExtensions(u, "document_start", skipGlobalDocStart = (extDocStartHandle != null))
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= 26) (detail?.didCrash() == true) else true
                isPageLoading = false
                AurexCrashVault.rendererRecoveries.incrementAndGet()
                AurexCrashVault.warn("WebView", "Renderer gone (crashed=$crashed) on ${currentPageUrl.substringBefore('?')}")
                val now = SystemClock.uptimeMillis()
                if (now - lastRendererRecoveryMs > 15_000L) rendererRecoveryCount = 0
                lastRendererRecoveryMs = now
                rendererRecoveryCount++
                if (rendererRecoveryCount <= 2) {
                    sendEvent("onRendererRecovered", mapOf("crashed" to crashed))
                } else {
                    sendEvent("onPageError", mapOf(
                        "url" to currentPageUrl,
                        "code" to -99,
                        "description" to "Page renderer stopped repeatedly. Tap Retry to reload."
                    ))
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val u = url.orEmpty()
                if (u.startsWith("chrome-error://", true) || activeErrorOnCurrentLoad || pendingRetryRunnable != null) return
                isPageLoading = false
                transientRetryCount = 0
                transientRetryUrl = ""
                updateCurrentUrl(u)
                if (freshReloadOnce) {
                    freshReloadOnce = false
                    webView.settings.cacheMode = if (incognitoMode && !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                }
                val host = currentPageHost.ifEmpty { null }
                if (!AurexAdBlocker.isHandsOffHost(host) && lastCosmeticNavSeq != navSeq) {
                    runPageCommitBatch(u, host, includeLang = false)
                }
                if (AurexWebStoreBridge.isChromeWebStoreUrl(u)) {
                    runCatching { webView.evaluateJavascript(AurexWebStoreBridge.WEBSTORE_BRIDGE_JS, null) }
                }
                if (AurexExtensionEngine.hasEnabledExtensions) {
                    injectExtensions(u, "document_end")
                    injectExtensions(u, "document_idle")
                }
                val finTitle = view?.title.orEmpty()
                if (finTitle.isNotBlank()) currentPageTitle = finTitle
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    AurexExtensionBackgroundHost.notifyTabUpdated(viewId, u, finTitle, "complete")
                    AurexExtensionBackgroundHost.notifyWebNavigation("onCompleted", viewId, u)
                    if (host != null && host.isNotEmpty() && !incognitoMode && iconProbedHosts.add(host)) {
                        if (iconProbedHosts.size > 64) {
                            iconProbedHosts.clear()
                            iconProbedHosts.add(host)
                        }
                        val pageUrlCopy = u
                        runCatching {
                            webView.evaluateJavascript(
                                "(function(){try{var ls=document.querySelectorAll('link[rel*=\"icon\"]'),best='',bs=-1;" +
                                "for(var i=0;i<ls.length;i++){var l=ls[i],h=l.href||'';if(!h||h.indexOf('http')!==0)continue;" +
                                "var hl=h.toLowerCase(),tp=(l.type||'').toLowerCase();" +
                                "if(tp.indexOf('svg')>=0||hl.indexOf('.svg')>=0)continue;" +
                                "var rel=(l.rel||'').toLowerCase(),sz=(l.getAttribute('sizes')||'').toLowerCase(),s=0;" +
                                "if(sz==='any'){s=256;}else{var m=sz.match(/(\\d+)x(\\d+)/);if(m)s=Math.min(parseInt(m[1],10)||0,parseInt(m[2],10)||0);}" +
                                "if(rel.indexOf('apple-touch-icon')>=0)s=Math.max(s,180)+20;" +
                                "else if(rel.indexOf('icon')>=0&&s===0)s=32;" +
                                "if(s>bs){bs=s;best=h;}}return best;}catch(e){return '';}})()"
                            ) { raw ->
                                val iconUrl = raw?.trim()?.trim('"')?.replace("\\/", "/").orEmpty()
                                if (iconUrl.startsWith("http://", true) || iconUrl.startsWith("https://", true)) {
                                    sendEvent("onPageIconDetected", mapOf("url" to pageUrlCopy, "iconUrl" to iconUrl))
                                }
                            }
                        }
                    }
                }
                sendEvent("onPageFinished", mapOf(
                    "url" to u,
                    "title" to finTitle,
                    "canGoBack" to (view?.canGoBack() == true),
                    "canGoForward" to (view?.canGoForward() == true)
                ))
            }
        }
    }

    private fun runPageCommitBatch(url: String, host: String?, includeLang: Boolean) {
        val batch = StringBuilder(768)
        if (url.startsWith("http", true)) {
            batch.append(AurexWebScripts.BLOB_DOWNLOAD_NAME_HOOK_JS).append("\n")
        }
        if (includeLang) {
            val langJs = websiteLanguageJs()
            if (langJs.isNotEmpty()) batch.append(langJs).append("\n")
        }
        val handsOff = AurexAdBlocker.isHandsOffHost(host)
        var hasDark = false
        if (!handsOff) {
            val cosJs = cosmeticAdCssJs(host)
            if (cosJs.isNotEmpty()) batch.append(cosJs).append("\n")
            if (url.startsWith("http", true)) {
                hasDark = true
                val cfg = darkCfgForHost(host)
                batch.append(AurexLiteDark.fastApplyJs(cfg))
            }
        }
        if (batch.isEmpty()) return
        if (hasDark) {
            webView.evaluateJavascript(batch.toString()) { res ->
                if (res?.trim() != "1") {
                    webView.evaluateJavascript(AurexLiteDark.standaloneCssJs(flutterPrefs, host, darkWebEnabled), null)
                }
            }
        } else {
            webView.evaluateJavascript(batch.toString(), null)
        }
    }

    private fun cosmeticAdCssJs(host: String?, force: Boolean = false): String {
        if (AurexAdBlocker.isHandsOffHost(host)) return ""
        if (!force && lastCosmeticNavSeq == navSeq) return ""
        lastCosmeticNavSeq = navSeq
        val batch = StringBuilder(256)
        if (adultFilterEnabled && !AdultFilter.skipsPageScan(host.orEmpty())) {
            batch.append(AurexAdBlocker.ADULT_SCAN_JS).append(";\n")
        }
        if (!adblockEnabled) {
            batch.append("(function(){var e=document.getElementById('__axCosmetic');if(e)e.remove();var l=document.getElementById('liquid-adblock');if(l)l.remove();})();")
            return batch.toString()
        }
        AurexAdBlocker.hostCosmeticJs(host)?.let { batch.append(it).append(";\n") }
        val hLow = host.orEmpty().lowercase(Locale.US)
        if (hLow == "youtu.be" || hLow == "youtube.com" || hLow.endsWith(".youtube.com") || hLow.endsWith(".youtube-nocookie.com")) {
            batch.append(AurexAdBlocker.YT_CLEAN_JS).append(";\n")
        }
        val css = AurexAdBlocker.cosmeticCssForHost(host)
        if (css.isNotEmpty()) {
            val quoted = JSONObject.quote(css)
            batch.append("(function(){try{var st=document.getElementById('__axCosmetic');if(!st){st=document.createElement('style');st.id='__axCosmetic';(document.head||document.documentElement).appendChild(st);}st.textContent=").append(quoted).append(";}catch(e){}})();")
        }
        return batch.toString()
    }

    private fun applyCosmeticAdCss(host: String?, force: Boolean = false) {
        val js = cosmeticAdCssJs(host, force)
        if (js.isNotEmpty()) webView.evaluateJavascript(js, null)
    }

    private fun setupGesturesAndLongPress() {
        val density = activity.resources.displayMetrics.density.coerceAtLeast(1f)
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
        val ptrDeadzonePx = maxOf(touchSlop * 2.2f, 34f * density)
        val ptrTriggerPx = (124f * density).coerceAtLeast(220f)
        val hideTouchPx = (22f * density).coerceAtLeast(22f)
        val showTouchPx = (16f * density).coerceAtLeast(16f)
        val hideThreshPx = (24f * density).toInt().coerceAtLeast(24)
        val showThreshPx = (14f * density).toInt().coerceAtLeast(14)
        val minFlingStepPx = (3f * density).toInt().coerceAtLeast(3)
        val minHideScrollY = (24f * density).toInt().coerceAtLeast(24)
        val topRevealY = (12f * density).toInt().coerceAtLeast(12)

        fun reportBarVisible(visible: Boolean, now: Long) {
            barVisibleReported = visible
            barToggledAt = now
            if (visible) lastUserRevealAt = now
            scrollAccum = 0
            sendEvent("onToolbarVisibility", mapOf("visible" to visible))
        }

        webView.setOnTouchListener { v, ev ->
            activeShot?.onTouch(ev.actionMasked)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) v.isEnabled = true
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    isFingerDown = true
                    val nowDown = SystemClock.uptimeMillis()
                    lastUserTouchAt = nowDown
                    scrollAccum = 0
                    swipeDirSign = 0
                    swipeAnchorX = ev.rawX
                    swipeAnchorY = ev.rawY
                    touchLastRawY = ev.rawY
                    mainHandler.removeCallbacks(scrollIdleRunnable)
                    // Always reset stale inner-scroll flag on touch-down; JS touchstart/touchmove/scroll sets it live
                    innerScrollBlockedPtr = false
                    val recentlyScrolled = (nowDown - lastScrollAt) < 350L
                    ptrTracking = pullToRefreshEnabled && !isPageLoading && !recentlyScrolled && v.scrollY <= 1 && !v.canScrollVertically(-1) && ev.pointerCount == 1
                    ptrActive = false
                    ptrArmed = false
                    ptrStartX = ev.rawX
                    ptrStartY = ev.rawY
                    ptrDownAtMs = nowDown
                    ptrLastSent = 0f
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (ptrActive) {
                        ptrActive = false
                        ptrArmed = false
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        sendEvent("onPullRefresh", mapOf("progress" to 0.0, "armed" to false, "triggered" to false))
                    }
                    ptrTracking = false
                    swipeDirSign = 0
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.pointerCount != 1) return@setOnTouchListener false
                    val nowMove = SystemClock.uptimeMillis()
                    val rawX = ev.rawX
                    val rawY = ev.rawY
                    val stepY = rawY - touchLastRawY
                    touchLastRawY = rawY

                    // Smart pull-to-refresh: requires strict vertical downward pull at true top when page is not scrolling/consuming touch
                    if (ptrTracking) {
                        val ptrDx = rawX - ptrStartX
                        val ptrDy = rawY - ptrStartY
                        if (!ptrActive) {
                            val isHorizontalSwipe = abs(ptrDx) > touchSlop * 0.45f && abs(ptrDx) > abs(ptrDy) * 0.65f
                            if (isPageLoading || innerScrollBlockedPtr || isHorizontalSwipe || ptrDy < -touchSlop * 0.5f || v.scrollY > 1 || (ptrDy > touchSlop * 0.8f && abs(ptrDx) > ptrDy * 0.42f)) {
                                ptrTracking = false
                            } else if (ptrDy > ptrDeadzonePx && abs(ptrDx) <= ptrDy * 0.42f) {
                                if (v.canScrollVertically(-1)) {
                                    ptrTracking = false
                                } else {
                                    ptrActive = true
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                    if (!barVisibleReported) reportBarVisible(true, nowMove)
                                }
                            }
                        }
                        if (ptrActive) {
                            if (innerScrollBlockedPtr || v.scrollY > 1 || v.canScrollVertically(-1)) {
                                ptrActive = false
                                ptrArmed = false
                                ptrTracking = false
                                ptrLastSent = 0f
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                sendEvent("onPullRefresh", mapOf("progress" to 0.0, "armed" to false, "triggered" to false))
                                return@setOnTouchListener false
                            }
                            val pull = (ptrDy - ptrDeadzonePx).coerceAtLeast(0f)
                            if (pull < 4f && ptrLastSent > 0.12f) {
                                ptrActive = false
                                ptrArmed = false
                                ptrTracking = false
                                ptrLastSent = 0f
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                sendEvent("onPullRefresh", mapOf("progress" to 0.0, "armed" to false, "triggered" to false))
                                return@setOnTouchListener false
                            }
                            val prog = (pull / ptrTriggerPx).coerceIn(0f, 1.3f)
                            val armedNow = prog >= 1.0f
                            if (abs(prog - ptrLastSent) >= 0.015f || armedNow != ptrArmed) {
                                val wasArmed = ptrArmed
                                ptrArmed = armedNow
                                ptrLastSent = prog
                                if (armedNow && !wasArmed) {
                                    Haptics.fire(webView, Hx.THRESHOLD)
                                } else if (!armedNow && wasArmed) {
                                    Haptics.fire(webView, Hx.TICK)
                                }
                                sendEvent("onPullRefresh", mapOf("progress" to prog.toDouble(), "armed" to armedNow, "triggered" to false))
                            }
                            return@setOnTouchListener true
                        }
                    }

                    // Exact touch-driven toolbar logic: SWIPE UP = HIDE, SWIPE DOWN = SHOW.
                    // Re-anchors immediately on direction reversal and works on both normal pages and SPA inner scrollers (YouTube, etc.).
                    if (autoHideToolbarEnabled && !ptrActive) {
                        val curSign = if (stepY < -2.0f) -1 else if (stepY > 2.0f) 1 else swipeDirSign
                        if (curSign != 0 && swipeDirSign != 0 && curSign != swipeDirSign) {
                            swipeAnchorX = rawX
                            swipeAnchorY = rawY
                        }
                        swipeDirSign = curSign
                        val dx = rawX - swipeAnchorX
                        val dy = rawY - swipeAnchorY
                        if (dy <= -hideTouchPx && abs(dy) > abs(dx) * 1.15f) {
                            // Finger swiped UP -> hide toolbar
                            if (barVisibleReported && nowMove - barToggledAt >= 120L) {
                                reportBarVisible(false, nowMove)
                                swipeAnchorX = rawX
                                swipeAnchorY = rawY
                            }
                        } else if (dy >= showTouchPx && abs(dy) > abs(dx) * 1.15f) {
                            // Finger swiped DOWN -> show toolbar (only emit on actual transition)
                            if (!barVisibleReported && nowMove - barToggledAt >= 90L) {
                                reportBarVisible(true, nowMove)
                                swipeAnchorX = rawX
                                swipeAnchorY = rawY
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isFingerDown = false
                    val nowUp = SystemClock.uptimeMillis()
                    lastFingerUpAt = nowUp
                    if (ev.actionMasked == MotionEvent.ACTION_UP && abs(ev.rawX - ptrStartX) < touchSlop * 1.25f && abs(ev.rawY - ptrStartY) < touchSlop * 1.25f) {
                        lastRealTapAt = nowUp
                    }
                    swipeDirSign = 0
                    if (ptrActive) {
                        val atTop = v.scrollY <= 1 && !v.canScrollVertically(-1)
                        val heldLongEnough = (nowUp - ptrDownAtMs) >= 140L
                        val fire = ptrArmed && atTop && !innerScrollBlockedPtr && heldLongEnough && ev.actionMasked == MotionEvent.ACTION_UP
                        ptrActive = false
                        ptrArmed = false
                        ptrTracking = false
                        ptrLastSent = 0f
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        if (fire) Haptics.fire(webView, Hx.PAGE_SNAP)
                        sendEvent("onPullRefresh", mapOf("progress" to 0.0, "armed" to false, "triggered" to fire))
                        if (fire) webView.reload()
                        return@setOnTouchListener true
                    }
                    ptrTracking = false
                }
            }
            false
        }

        webView.setOnScrollChangeListener { _, _, y, _, oldY ->
            val dy = y - oldY
            if (dy == 0) return@setOnScrollChangeListener
            val now = SystemClock.uptimeMillis()
            lastScrollAt = now
            mainHandler.removeCallbacks(scrollIdleRunnable)
            mainHandler.postDelayed(scrollIdleRunnable, 450L)
            if (!autoHideToolbarEnabled) return@setOnScrollChangeListener
            // Always reveal when scrolling back up to the very top of the page
            if (!barVisibleReported && dy < 0 && y <= topRevealY) {
                reportBarVisible(true, now)
                return@setOnScrollChangeListener
            }
            // While finger is down, the touch tracker above is the single source of truth (zero fighting)
            if (isFingerDown) return@setOnScrollChangeListener
            // Only react to recent user-initiated flings; ignore synthetic reflows and tiny rebound ticks
            if (now - lastFingerUpAt > 900L || abs(dy) < minFlingStepPx) return@setOnScrollChangeListener
            if (dy > 0) {
                // Never let residual momentum re-hide the toolbar right after a swipe-down reveal
                if (now - lastUserRevealAt < 350L) return@setOnScrollChangeListener
                if (scrollAccum < 0) scrollAccum = 0
                scrollAccum = (scrollAccum + dy).coerceAtMost(hideThreshPx * 4)
                if (barVisibleReported && scrollAccum >= hideThreshPx && y > minHideScrollY && now - barToggledAt >= 150L) {
                    reportBarVisible(false, now)
                }
            } else {
                if (scrollAccum > 0) scrollAccum = 0
                scrollAccum = (scrollAccum + dy).coerceAtLeast(-showThreshPx * 4)
                if (!barVisibleReported && scrollAccum <= -showThreshPx && now - barToggledAt >= 120L) {
                    reportBarVisible(true, now)
                }
            }
        }

        webView.setOnLongClickListener {
            val hit = webView.hitTestResult
            val type = hit.type
            val extra = hit.extra.orEmpty().trim()
            when (type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val imgUrl = if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) extra else ""
                    val msg = mainHandler.obtainMessage()
                    val replyHandler = Handler(Looper.getMainLooper()) { m ->
                        val href = m.data.getString("url").orEmpty().trim()
                        val title = m.data.getString("title").orEmpty().trim()
                        val linkUrl = href.ifBlank { if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) extra else "" }
                        if (linkUrl.isNotEmpty() || imgUrl.isNotEmpty()) {
                            sendEvent("onLongPressContext", mapOf(
                                "url" to linkUrl,
                                "imageUrl" to imgUrl,
                                "title" to title
                            ))
                        }
                        true
                    }
                    msg.target = replyHandler
                    webView.requestFocusNodeHref(msg)
                    true
                }
                WebView.HitTestResult.IMAGE_TYPE -> {
                    if (extra.isNotEmpty()) {
                        sendEvent("onLongPressContext", mapOf("url" to "", "imageUrl" to extra, "title" to ""))
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    private fun isLikelyStaticAsset(path: String): Boolean {
        val dot = path.lastIndexOf('.')
        if (dot < 0 || dot >= path.length - 1) return false
        return when (path.substring(dot + 1).lowercase(Locale.US)) {
            "js", "mjs", "css", "png", "jpg", "jpeg", "webp", "gif", "svg", "ico", "woff", "woff2", "ttf", "otf", "html", "htm" -> true
            else -> false
        }
    }

    private var lastPopupToastAt: Long = 0L
    private var lastPopupToastHost: String = ""

    private fun notifyPopupBlocked(host: String, url: String, kind: String) {
        bumpBlocked("popup", host)
        val now = SystemClock.uptimeMillis()
        val hNorm = host.lowercase(Locale.US)
        if ((hNorm == lastPopupToastHost && (now - lastPopupToastAt) < 1200L) ||
            (now - lastPopupToastAt) < 600L
        ) {
            return
        }
        lastPopupToastAt = now
        lastPopupToastHost = hNorm
        sendEvent("onPopupBlocked", mapOf("host" to host, "url" to url, "kind" to kind))
    }

    private fun bumpBlocked(category: String, domain: String) {
        blockedCount.incrementAndGet()
        lastBlockedCategory = category
        lastBlockedDomain = domain
        synchronized(pendingBlockedEvents) {
            if (pendingBlockedEvents.size < 64) {
                pendingBlockedEvents.add(mapOf(
                    "category" to category,
                    "domain" to domain,
                    "pageHost" to currentPageHost
                ))
            }
        }
        if (blockedFlushScheduled.compareAndSet(false, true)) {
            mainHandler.postDelayed(flushBlockedRunnable, 220L)
        }
    }

    private fun isDisguisedManifestHint(url: String, accept: String?): Boolean {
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

    private fun deriveOriginFromUrl(raw: String): String {
        val u = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return ""
        val scheme = u.scheme?.lowercase(Locale.US) ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        val host = u.host?.takeIf { it.isNotBlank() } ?: return ""
        val port = u.port
        val defaultPort = if (scheme == "https") 443 else 80
        return if (port > 0 && port != defaultPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    private fun isUnwantedMediaUrl(url: String, bypassExt: Boolean = false): Boolean {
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

    private fun classifyMediaUrl(url: String, accept: String? = null): String? {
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

    private fun isYoutubeBrowseFeedUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val h = u.host?.lowercase(Locale.US).orEmpty()
        if (h == "music.youtube.com") return false
        if (h != "youtube.com" && h != "m.youtube.com" && h != "www.youtube.com" && !h.endsWith(".youtube.com")) return false
        val p = (u.path ?: "/").lowercase(Locale.US)
        return !(p.startsWith("/watch") || p.startsWith("/shorts") || p.startsWith("/live") || p.startsWith("/embed") || p.startsWith("/clip"))
    }

    private fun captureYoutubePlayback(uri: Uri, reqReferer: String = "", reqUa: String = "", reqOrigin: String = "") {
        if (uri.getQueryParameter("ump") == "1" || uri.getQueryParameter("srfvp") == "1") return
        if (isYoutubeBrowseFeedUrl(currentPageUrl)) return
        val mime = uri.getQueryParameter("mime").orEmpty().lowercase(Locale.US)
        val kind = when {
            mime.startsWith("video/") -> "YT_VID"
            mime.startsWith("audio/") -> "YT_AUD"
            else -> return
        }
        val clen = uri.getQueryParameter("clen")?.toLongOrNull() ?: -1L
        if (clen in 0L..16383L) return
        val itag = uri.getQueryParameter("itag").orEmpty()
        val dedupeKey = if (itag.isNotEmpty()) "yt:$kind:$itag:$clen" else null
        if (dedupeKey != null) {
            val fresh = synchronized(seenStreams) {
                if (seenStreams.size > 96) seenStreams.clear()
                seenStreams.add(dedupeKey)
            }
            if (!fresh) return
        }
        val raw = uri.toString()
        val qIdx = raw.indexOf('?')
        if (qIdx < 0) return
        val base = raw.substring(0, qIdx)
        val kept = raw.substring(qIdx + 1).split('&').filter { part ->
            val k = part.substringBefore('=').lowercase(Locale.US)
            k.isNotEmpty() && k != "range" && k != "rn" && k != "rbuf" && k != "alr"
        }
        if (kept.isEmpty()) return
        val cleanUrl = "$base?${kept.joinToString("&")}"
        reportStream(cleanUrl, kind, clen, reqReferer = reqReferer, reqUa = reqUa, reqOrigin = reqOrigin)
    }

    private fun sameRegistrableSite(hostA: String?, hostB: String?): Boolean {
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

    private fun probeRangeMediaAsync(url: String, reqReferer: String, reqUa: String, reqOrigin: String) {
        if (disposed.get() || !url.startsWith("http", true) || url.length > 4096) return
        val alreadySeen = synchronized(seenStreams) { url in seenStreams }
        if (alreadySeen) return
        val freshProbe = synchronized(probedMediaUrls) {
            if (probedMediaUrls.size > 64) probedMediaUrls.clear()
            probedMediaUrls.add(url)
        }
        if (!freshProbe) return
        val pageUrlSnap = currentPageUrl
        val incognitoSnap = incognitoMode
        val effRef = reqReferer.trim().ifBlank { pageUrlSnap }
        val effUa = reqUa.trim().ifBlank { mobileUa }
        MEDIA_PROBE_EXEC.execute {
            if (disposed.get()) return@execute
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
                reportStream(url, kind, totalSize, reqReferer = reqReferer, reqUa = effUa, reqOrigin = reqOrigin)
            } catch (_: Throwable) {
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    private fun reportStream(
        url: String,
        kind: String,
        sizeBytes: Long,
        inlinePlaylist: String = "",
        reqReferer: String = "",
        reqUa: String = "",
        reqOrigin: String = ""
    ) {
        if (!url.startsWith("http", true) || url.length > 4096) return
        if (isUnwantedMediaUrl(url, bypassExt = inlinePlaylist.isNotEmpty())) return
        if ((kind == "MP4" || kind == "WEBM") && sizeBytes in 1L..163839L) return
        if (kind == "AUDIO" && sizeBytes in 1L..28671L) return
        val effReferer = reqReferer.trim().ifBlank { currentPageUrl }
        val effOrigin = reqOrigin.trim().takeIf { it.startsWith("http", true) }
            ?: if (reqReferer.isNotBlank() && reqReferer != currentPageUrl) deriveOriginFromUrl(reqReferer) else ""
        val dedupeTag = if (effOrigin.isNotEmpty()) "$url|$effOrigin" else url
        val added = synchronized(seenStreams) {
            if (seenStreams.size > 128) seenStreams.clear()
            seenStreams.add(dedupeTag)
        }
        if (!added && inlinePlaylist.isEmpty() && sizeBytes <= 0L) return
        val pageHost = runCatching { Uri.parse(currentPageUrl).host }.getOrNull()
        val urlHost = runCatching { Uri.parse(url).host }.getOrNull()
        val cookie = if (!incognitoMode && !AurexAdBlocker.isHandsOffHost(pageHost) && !AurexAdBlocker.isHandsOffHost(urlHost)) {
            val direct = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            if (direct.isNotBlank()) direct
            else {
                val refHost = runCatching { Uri.parse(effReferer).host }.getOrNull()
                if (effReferer.startsWith("http", true) && sameRegistrableSite(urlHost, refHost) && !AurexAdBlocker.isHandsOffHost(refHost)) {
                    runCatching { CookieManager.getInstance().getCookie(effReferer) }.getOrNull().orEmpty()
                } else ""
            }
        } else ""
        val effUa = reqUa.trim().ifBlank { webView.settings.userAgentString ?: mobileUa }
        sendEvent("onStreamDetected", mapOf(
            "url" to url,
            "kind" to kind,
            "sizeBytes" to sizeBytes,
            "referer" to effReferer,
            "origin" to effOrigin,
            "ua" to effUa,
            "cookie" to cookie,
            "inlinePlaylist" to inlinePlaylist.take(260000)
        ))
    }

    inner class StreamJsBridge {
        @JavascriptInterface
        fun onStream(url: String?, kind: String?, size: Double) {
            onStreamFromOrigin(url, kind, size, "", "")
        }

        @JavascriptInterface
        fun onStreamFrom(url: String?, kind: String?, size: Double, frameUrl: String?) {
            onStreamFromOrigin(url, kind, size, frameUrl, "")
        }

        @JavascriptInterface
        fun onStreamFromOrigin(url: String?, kind: String?, size: Double, frameUrl: String?, frameOrigin: String?) {
            if (!videoDetectEnabled || url.isNullOrBlank()) return
            val sz = if (size.isFinite() && size > 0) size.toLong() else -1L
            val ref = frameUrl?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            val org = frameOrigin?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            reportStream(url.trim(), kind?.ifBlank { "MP4" } ?: "MP4", sz, reqReferer = ref, reqOrigin = org)
        }

        @JavascriptInterface
        fun onHlsManifest(url: String?, text: String?) {
            onHlsManifestFromOrigin(url, text, "", "")
        }

        @JavascriptInterface
        fun onHlsManifestFrom(url: String?, text: String?, frameUrl: String?) {
            onHlsManifestFromOrigin(url, text, frameUrl, "")
        }

        @JavascriptInterface
        fun onHlsManifestFromOrigin(url: String?, text: String?, frameUrl: String?, frameOrigin: String?) {
            if (!videoDetectEnabled || url.isNullOrBlank() || text.isNullOrBlank()) return
            val ref = frameUrl?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            val org = frameOrigin?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            reportStream(url.trim(), "HLS", -1L, text, reqReferer = ref, reqOrigin = org)
        }

        @JavascriptInterface
        fun onDashManifest(url: String?, text: String?) {
            onDashManifestFromOrigin(url, text, "", "")
        }

        @JavascriptInterface
        fun onDashManifestFrom(url: String?, text: String?, frameUrl: String?) {
            onDashManifestFromOrigin(url, text, frameUrl, "")
        }

        @JavascriptInterface
        fun onDashManifestFromOrigin(url: String?, text: String?, frameUrl: String?, frameOrigin: String?) {
            if (!videoDetectEnabled || url.isNullOrBlank() || text.isNullOrBlank()) return
            val ref = frameUrl?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            val org = frameOrigin?.trim()?.takeIf { it.startsWith("http", true) }.orEmpty()
            reportStream(url.trim(), "DASH", -1L, text, reqReferer = ref, reqOrigin = org)
        }

        @JavascriptInterface
        fun setInnerScroll(blocked: Boolean) {
            innerScrollBlockedPtr = blocked
        }

        @JavascriptInterface
        fun prewarmHost(host: String?) {
            val h = host?.trim().orEmpty()
            if (h.isNotEmpty() && h.length <= 253) AurexDns.prewarm(h)
        }
    }

    inner class AdGuardJsBridge {
        @JavascriptInterface
        fun blocked(url: String?, kind: Int): Boolean {
            if (!adblockEnabled || currentPageHandsOff || url.isNullOrEmpty() || url.length > 4096) return false
            val hit = AurexAdBlocker.shouldBlockByType(url, currentPageHost, kind)
            if (hit) bumpBlocked(AurexAdBlocker.classifyBlock(url, hostOf(url)), hostOf(url))
            return hit
        }

        @JavascriptInterface
        fun fpExempt(): Boolean = !fingerprintShieldEnabled || currentPageHandsOff || AurexAdBlocker.isFpExemptHost(currentPageHost)

        @JavascriptInterface
        fun netExempt(): Boolean = !adblockEnabled || currentPageHandsOff || AurexAdBlocker.isNoCookieReplayHost(currentPageHost)

        @JavascriptInterface
        fun notifPerm(): Int = 0

        @JavascriptInterface
        fun askNotif() {}

        @JavascriptInterface
        fun popup(url: String?, flags: Int): Boolean {
            if (!popupGuardEnabled || sitePopupAllowed || currentPageHandsOff || url.isNullOrEmpty() || url.length > 4096) return false
            val targetHost = AurexAdBlocker.popupGuard.hostOf(url)
            val listHit = (adblockEnabled && AurexAdBlocker.blocker?.shouldBlock(url) == true) || AurexAdBlocker.popupGuard.knownPopNetwork(url)
            val isAdultJump = targetHost.isNotEmpty() && !AurexAdBlocker.isAdultHost(currentPageHost) && (AurexAdBlocker.isAdultHost(targetHost) || AurexAdBlocker.isAdultUrl(url))
            val v = AurexAdBlocker.popupGuard.assessOpen(url, currentPageHost, flags, listHit, strict = true, adult = isAdultJump)
            if (v.block) {
                notifyPopupBlocked(targetHost, url, "popup")
            }
            return v.block
        }

        @JavascriptInterface
        fun clicked(href: String?) {
            if (!href.isNullOrEmpty() && href.length <= 4096) AurexAdBlocker.popupGuard.click(viewId, href)
        }

        @JavascriptInterface
        fun tappedInteractive() { AurexAdBlocker.popupGuard.interactiveTap(viewId) }

        @JavascriptInterface
        fun exempt(): Boolean = AurexAdBlocker.popupGuard.isUserTrusted(currentPageHost)

        @JavascriptInterface
        fun note(kind: Int) {
            if (kind == 2) bumpBlocked("popup", currentPageHost)
        }
    }

    inner class AdultJsBridge {
        @JavascriptInterface
        fun flag(reason: String?) {
            if (!adultFilterEnabled) return
            mainHandler.post {
                if (currentPageHost.isNotEmpty() && !AdultFilter.skipsPageScan(currentPageHost)) {
                    val blockedUrl = webView.url?.takeIf { it.startsWith("http", true) } ?: currentPageUrl
                    bumpBlocked("adult", currentPageHost)
                    sendEvent("onPopupBlocked", mapOf("host" to currentPageHost, "url" to blockedUrl, "kind" to "adult"))
                    runCatching { webView.stopLoading(); webView.loadUrl("about:blank") }
                }
            }
        }
    }

    inner class DarkJsBridge {
        @JavascriptInterface
        fun cfg(host: String?): String = darkCfgForHost(host)
    }

    inner class DistractionJsBridge {
        @JavascriptInterface
        fun css(host: String?): String = AurexDistractionCache.cssFor(activity.applicationContext, host, incognitoMode)

        @JavascriptInterface
        fun onSelect(canUp: Boolean, canDn: Boolean) {
            sendEvent("onDistractionSelect", mapOf("canUp" to canUp, "canDn" to canDn))
        }

        @JavascriptInterface
        fun onClearSelection() {
            sendEvent("onDistractionClear", emptyMap())
        }

        @JavascriptInterface
        fun onHide(selector: String?, label: String?, isModal: Boolean) {
            sendEvent("onDistractionHide", mapOf(
                "selector" to (selector ?: ""),
                "label" to (label ?: "Hidden item"),
                "isModal" to isModal
            ))
        }

        @JavascriptInterface
        fun haptic(kind: Int) {
            mainHandler.post { Haptics.fireByName(webView, if (kind == 2) "confirm" else "tick") }
        }
    }

    @Volatile private var autoplayGuardBlocked: Boolean = false

    inner class MediaStateJsBridge {
        @JavascriptInterface
        fun isAutoplayBlocked(): Boolean = autoplayGuardBlocked

        @JavascriptInterface
        fun onState(playing: Boolean, hasVideo: Boolean, currentTime: Double, duration: Double, rate: Double, title: String?) {
            onState(playing, hasVideo, currentTime, duration, rate, title, false, "", "")
        }

        @JavascriptInterface
        fun onState(playing: Boolean, hasVideo: Boolean, currentTime: Double, duration: Double, rate: Double, title: String?, userInitiated: Boolean) {
            onState(playing, hasVideo, currentTime, duration, rate, title, userInitiated, "", "")
        }

        @JavascriptInterface
        fun onState(playing: Boolean, hasVideo: Boolean, currentTime: Double, duration: Double, rate: Double, title: String?, userInitiated: Boolean, artist: String?, artworkUrl: String?) {
            val isActiveFgVideo = hasVideo && factory.activePlatformWebView() === this@AurexPlatformWebView
            if (autoplayGuardBlocked && playing && !userInitiated && !isActiveFgVideo) {
                webView.post {
                    runCatching { webView.evaluateJavascript("try{if(window.__axMedia&&window.__axMedia.pause)window.__axMedia.pause();}catch(_){}", null) }
                }
                return
            }
            if (playing) {
                if (autoplayGuardBlocked) {
                    autoplayGuardBlocked = false
                    webView.post {
                        runCatching { webView.evaluateJavascript("try{window.__axBlockAutoplay=false;}catch(_){}", null) }
                    }
                }
                factory.setLastMediaViewId(viewId)
                if (userInitiated || isActiveFgVideo) {
                    mainHandler.post { factory.pauseOtherWebViews(viewId) }
                }
            }
            updateBackgroundMediaActive(playing)
            sendEvent("onMediaState", mapOf(
                "playing" to playing,
                "hasVideo" to hasVideo,
                "currentTime" to currentTime,
                "duration" to duration,
                "rate" to rate,
                "title" to (title?.trim().orEmpty()),
                "userInitiated" to userInitiated,
                "artist" to (artist?.trim().orEmpty()),
                "artworkUrl" to (artworkUrl?.trim().orEmpty())
            ))
        }

        @JavascriptInterface
        fun requestPip() {
            webView.post {
                if (currentPageHandsOff) return@post
                runCatching {
                    webView.evaluateJavascript(
                        "if(window===window.top&&!window.__lqPip){\n${AurexPipScripts.PIP_JS}\n}",
                        null
                    )
                }
            }
        }
    }

    inner class AurexMediaJsBridge {
        @JavascriptInterface
        fun useAurexPlayer(): Boolean = useAurexPlayerEnabled

        @JavascriptInterface
        fun vstate(state: Int) {
            vstate(state, 0, 0, true, 0.0)
        }

        @JavascriptInterface
        fun vstate(state: Int, width: Int, height: Int, audible: Boolean, durationSec: Double) {
            pipVideoState = state
            val playing = state == 1
            updateBackgroundMediaActive(playing)
            webView.onMediaStateChanged?.invoke(playing, !audible, false)
            sendEvent("onPipVideoState", mapOf(
                "state" to state,
                "width" to width,
                "height" to height,
                "audible" to audible,
                "duration" to durationSec
            ))
        }

        @JavascriptInterface
        fun astate(state: Int) {
            astate(state, false, "", "", "", 0.0)
        }

        @JavascriptInterface
        fun astate(state: Int, hasNext: Boolean, title: String?, artist: String?, artwork: String?, durationSec: Double) {
            sendEvent("onPipAudioState", mapOf(
                "state" to state,
                "hasNext" to hasNext,
                "title" to (title ?: ""),
                "artist" to (artist ?: ""),
                "artwork" to (artwork ?: ""),
                "duration" to durationSec
            ))
        }

        @JavascriptInterface
        fun fullscreen() {
            if (!useAurexPlayerEnabled || currentPageHandsOff) return
            sendEvent("onFullscreenPlayerRequested", mapOf("fromCustomView" to false))
        }

        @JavascriptInterface
        fun subData(json: String?) {
            subData("", json)
        }

        @JavascriptInterface
        fun subData(id: String?, json: String?) {
            if (!json.isNullOrEmpty()) {
                sendEvent("onPipSubData", mapOf("id" to (id ?: ""), "json" to json))
            }
        }

        @JavascriptInterface
        fun resumeReady() {
            resumeReady(true, 0.0)
        }

        @JavascriptInterface
        fun resumeReady(ok: Boolean, gen: Double) {
            sendEvent("onPipResumeReady", mapOf("ok" to ok, "gen" to gen))
        }

        @JavascriptInterface
        fun sbSkipped(
            label: String?,
            durSec: Double,
            showToast: Boolean,
            backToSec: Double,
            skipToSec: Double,
            category: String?,
            uuid: String?,
        ) {
            sendEvent(
                "onSponsorSkip",
                mapOf(
                    "label" to (label ?: "Sponsor"),
                    "durSec" to durSec,
                    "showToast" to showToast,
                    "backToSec" to backToSec,
                    "skipToSec" to skipToSec,
                    "category" to (category ?: "sponsor"),
                    "uuid" to (uuid ?: ""),
                )
            )
        }
    }

    private fun injectExtensions(url: String, runAt: String, skipGlobalDocStart: Boolean = false) {
        val script = AurexExtensionEngine.buildInjectionScript(url, runAt, incognitoMode, skipGlobalDocStart) ?: return
        runCatching { webView.evaluateJavascript(script, null) }
    }

    inner class WebStoreJsBridge {
        private fun isWebStorePage(): Boolean {
            val h = currentPageHost.lowercase(Locale.US)
            return h == "chromewebstore.google.com" || h == "chrome.google.com"
        }

        @JavascriptInterface
        fun isInstalled(extId: String?): Boolean {
            if (!isWebStorePage()) return false
            val id = extId.orEmpty().trim().lowercase(Locale.US)
            if (id.isEmpty()) return false
            return AurexExtensionEngine.isInstalled(activity.applicationContext, id)
        }

        @JavascriptInterface
        fun requestInstall(extId: String?, title: String?, iconUrl: String?) {
            if (!isWebStorePage()) return
            val id = extId.orEmpty().trim().lowercase(Locale.US)
            if (id.isEmpty()) return
            sendEvent("onWebStoreInstallRequest", mapOf(
                "extId" to id,
                "title" to title.orEmpty().trim(),
                "iconUrl" to iconUrl.orEmpty().trim()
            ))
        }

        @JavascriptInterface
        fun requestRemove(extId: String?, title: String?) {
            if (!isWebStorePage()) return
            val id = extId.orEmpty().trim().lowercase(Locale.US)
            if (id.isEmpty()) return
            sendEvent("onWebStoreRemoveRequest", mapOf(
                "extId" to id,
                "title" to title.orEmpty().trim()
            ))
        }
    }

    private fun serveExtensionHtmlWithShim(extId: String, relPath: String): WebResourceResponse? {
        return runCatching {
            val dir = AurexExtensionEngine.extensionDir(extId)
            val cleanRel = relPath.substringBefore('?').substringBefore('#').removePrefix("/")
            val file = java.io.File(dir, cleanRel)
            if (!file.exists() || !file.isFile) return null
            if (!file.canonicalPath.startsWith(dir.canonicalPath)) return null
            val rawHtml = file.readText(Charsets.UTF_8)
            val manifestJson = AurexExtensionEngine.getCachedManifestJson(extId)
            val i18nJson = AurexExtensionEngine.getCachedLocaleMessagesJson(extId, compact = false)
            val shimTag = "<script>" + buildExtPageShimJs(extId, manifestJson, i18nJson) + "</script>"
            val headMatch = HEAD_OPEN_TAG_RE.find(rawHtml)
            val injected = if (headMatch != null) {
                rawHtml.substring(0, headMatch.range.last + 1) + shimTag + rawHtml.substring(headMatch.range.last + 1)
            } else {
                shimTag + rawHtml
            }
            mainHandler.post {
                if (disposed.get()) return@post
                AurexExtensionBackgroundHost.syncEnabled(activity.applicationContext)
                extPageRuntimeClient?.let { (oldId, oldClient) ->
                    AurexExtensionPortHub.unregisterRuntimeClient(oldId, oldClient)
                }
                val client = object : AurexExtensionPortHub.RuntimeMessageClient {
                    override fun deliverRuntimeBroadcast(msgJson: String) {
                        if (disposed.get()) return
                        val qMsg = JSONObject.quote(msgJson)
                        mainHandler.post {
                            if (!disposed.get()) {
                                runCatching {
                                    webView.evaluateJavascript("window.__axDeliverRuntimeMsg&&window.__axDeliverRuntimeMsg($qMsg);", null)
                                }
                            }
                        }
                    }
                }
                extPageRuntimeClient = extId to client
                AurexExtensionPortHub.registerRuntimeClient(extId, client)
            }
            WebResourceResponse(
                "text/html",
                "utf-8",
                200,
                "OK",
                mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"),
                ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8))
            )
        }.getOrNull()
    }

    private fun buildExtPageShimJs(extId: String, manifestJson: String, i18nJson: String): String {
        val qId = JSONObject.quote(extId)
        val qManifest = JSONObject.quote(manifestJson)
        val qI18n = JSONObject.quote(i18nJson)
        val qBase = JSONObject.quote("https://aurex-ext.local/$extId/")
        val qTok = JSONObject.quote(AurexExtensionEngine.BRIDGE_TOKEN)
        val dollar = "$"
        return """(function(){
            try{
                window.addEventListener('error',function(ev){try{console.error('[ExtPageError]',ev&&ev.message,ev&&ev.filename,ev&&ev.lineno);}catch(e){}});
                window.addEventListener('unhandledrejection',function(ev){try{console.error('[ExtPageReject]',ev&&ev.reason&&(ev.reason.stack||ev.reason.message||String(ev.reason)));}catch(e){}});
                var EXT_ID=$qId;
                var BASE=$qBase;
                var MANIFEST={};try{MANIFEST=JSON.parse($qManifest);}catch(e){}
                var I18N={};try{I18N=JSON.parse($qI18n);}catch(e){}
                var B=window.AurexExtBridge;
                var TOK=$qTok;
                function mkEvent(){
                    var ls=[];
                    return {
                        addListener:function(fn){if(typeof fn==='function'&&ls.indexOf(fn)<0)ls.push(fn);},
                        removeListener:function(fn){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);},
                        hasListener:function(fn){return ls.indexOf(fn)>=0;},
                        hasListeners:function(){return ls.length>0;},
                        _emit:function(){var a=arguments;ls.slice().forEach(function(fn){try{fn.apply(null,a);}catch(e){console.error('[ExtPageEvent]',e);}});}
                    };
                }
                var ports={};
                var reqCbs={};
                var reqSeq=1;
                var onMessageEv=mkEvent();
                var onConnectEv=mkEvent();
                var onStorageChangedEv=mkEvent();
                window.__axDeliverPortMsg=function(pid,msgJson){
                    try{var p=ports[pid];if(!p)return;var data=null;try{data=JSON.parse(msgJson);}catch(e){data=msgJson;}p.onMessage._emit(data,p);}catch(e){}
                };
                window.__axDeliverPortDisconnect=function(pid){
                    try{var p=ports[pid];if(!p)return;delete ports[pid];p.onDisconnect._emit(p);}catch(e){}
                };
                window.__axDeliverRuntimeMsg=function(msgJson){
                    try{var data=null;try{data=JSON.parse(msgJson);}catch(e){data=msgJson;}onMessageEv._emit(data,{id:EXT_ID,url:BASE},function(){});}catch(e){}
                };
                window.__axDeliverRuntimeReply=function(rid,respJson){
                    try{var cb=reqCbs[rid];if(!cb)return;delete reqCbs[rid];var v=undefined;if(respJson&&respJson!=='undefined'){try{v=JSON.parse(respJson);}catch(e){v=respJson;}}cb(v);}catch(e){}
                };
                function mkStorageArea(areaName){
                    var a=areaName==='sync'?'sync':'local';
                    if(areaName==='session'){
                        var smem={};
                        return {
                            get:function(keys,cb){
                                var k=keys,c=cb;
                                if(typeof keys==='function'){c=keys;k=null;}
                                var out={};
                                if(k==null){Object.keys(smem).forEach(function(key){out[key]=smem[key];});}
                                else if(typeof k==='string'){if(k in smem)out[k]=smem[k];}
                                else if(Array.isArray(k)){k.forEach(function(key){if(key in smem)out[key]=smem[key];});}
                                else if(typeof k==='object'){Object.keys(k).forEach(function(key){out[key]=(key in smem)?smem[key]:k[key];});}
                                if(typeof c==='function')setTimeout(function(){c(out);},0);
                                return Promise.resolve(out);
                            },
                            set:function(items,cb){
                                if(items&&typeof items==='object')Object.keys(items).forEach(function(key){smem[key]=items[key];});
                                if(typeof cb==='function')setTimeout(function(){cb();},0);
                                return Promise.resolve();
                            },
                            remove:function(keys,cb){
                                (Array.isArray(keys)?keys:[keys]).forEach(function(key){delete smem[key];});
                                if(typeof cb==='function')setTimeout(function(){cb();},0);
                                return Promise.resolve();
                            },
                            clear:function(cb){smem={};if(typeof cb==='function')setTimeout(function(){cb();},0);return Promise.resolve();},
                            getBytesInUse:function(keys,cb){var c=typeof keys==='function'?keys:cb;if(typeof c==='function')setTimeout(function(){c(0);},0);return Promise.resolve(0);}
                        };
                    }
                    return {
                        get:function(keys,cb){
                            var k=keys,c=cb;
                            if(typeof keys==='function'){c=keys;k=null;}
                            var out={};
                            try{
                                var kj=k==null?'':(typeof k==='string'?JSON.stringify([k]):(Array.isArray(k)?JSON.stringify(k):JSON.stringify(Object.keys(k))));
                                var raw=B&&B.storageGetArea?B.storageGetArea(TOK,EXT_ID,a,kj):(B&&B.storageGet?B.storageGet(TOK,EXT_ID,kj):'{}');
                                var parsed=JSON.parse(raw||'{}');
                                if(k&&typeof k==='object'&&!Array.isArray(k)){
                                    Object.keys(k).forEach(function(key){out[key]=(key in parsed)?parsed[key]:k[key];});
                                }else{out=parsed;}
                            }catch(e){}
                            if(typeof c==='function')setTimeout(function(){c(out);},0);
                            return Promise.resolve(out);
                        },
                        set:function(items,cb){
                            try{
                                var raw=JSON.stringify(items||{});
                                if(B&&B.storageSetArea)B.storageSetArea(TOK,EXT_ID,a,raw);
                                else if(B&&B.storageSet)B.storageSet(TOK,EXT_ID,raw);
                                var ch={};Object.keys(items||{}).forEach(function(k){ch[k]={newValue:items[k]};});
                                onStorageChangedEv._emit(ch,a);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        remove:function(keys,cb){
                            try{
                                var arr=Array.isArray(keys)?keys:[keys];
                                var s=JSON.stringify(arr);
                                if(B&&B.storageRemoveArea)B.storageRemoveArea(TOK,EXT_ID,a,s);
                                else if(B&&B.storageRemove)B.storageRemove(TOK,EXT_ID,s);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        clear:function(cb){
                            try{
                                if(B&&B.storageClearArea)B.storageClearArea(TOK,EXT_ID,a);
                                else if(B&&B.storageClear)B.storageClear(TOK,EXT_ID);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        getBytesInUse:function(keys,cb){
                            var c=typeof keys==='function'?keys:cb;
                            if(typeof c==='function')setTimeout(function(){c(0);},0);
                            return Promise.resolve(0);
                        }
                    };
                }
                function getI18nMsg(key,subs){
                    if(key==='@@ui_locale')return 'en';
                    if(key==='@@bidi_dir')return 'ltr';
                    if(key==='@@extension_id')return EXT_ID;
                    var entry=I18N[key];
                    if(!entry||!entry.message)return '';
                    var msg=String(entry.message);
                    var arr=subs==null?[]:(Array.isArray(subs)?subs:[subs]);
                    if(entry.placeholders){
                        Object.keys(entry.placeholders).forEach(function(pk){
                            var content=String((entry.placeholders[pk]&&entry.placeholders[pk].content)||'');
                            var m=content.match(/^\\$dollar(\\d+)$dollar/);
                            var rep=m?(arr[parseInt(m[1],10)-1]||''):content;
                            msg=msg.replace(new RegExp('\\$dollar'+pk+'\\$dollar','gi'),String(rep));
                        });
                    }
                    for(var i=0;i<arr.length;i++){msg=msg.replace(new RegExp('\\$dollar'+(i+1),'g'),String(arr[i]));}
                    return msg;
                }
                function sendMsgImpl(extOrMsg,maybeMsg,maybeOpts,maybeCb){
                    var msg=extOrMsg,cb=null;
                    if(typeof extOrMsg==='string'&&arguments.length>=2){msg=maybeMsg;cb=typeof maybeOpts==='function'?maybeOpts:maybeCb;}
                    else{cb=typeof maybeMsg==='function'?maybeMsg:(typeof maybeOpts==='function'?maybeOpts:maybeCb);}
                    var rid='pg_'+(reqSeq++)+'_'+Date.now();
                    return new Promise(function(resolve){
                        reqCbs[rid]=function(resp){
                            if(typeof cb==='function'){try{cb(resp);}catch(e){}}
                            resolve(resp);
                        };
                        try{
                            if(B&&B.sendRuntimeMessageAsync)B.sendRuntimeMessageAsync(TOK,EXT_ID,rid,JSON.stringify(msg==null?null:msg));
                            else if(B&&B.sendRuntimeMessage){B.sendRuntimeMessage(TOK,EXT_ID,JSON.stringify(msg==null?null:msg));reqCbs[rid](undefined);}
                        }catch(e){reqCbs[rid](undefined);}
                    });
                }
                function queryTabsImpl(q,cb){
                    var arr=[];
                    try{var raw=B&&B.tabsQuery?B.tabsQuery(TOK,JSON.stringify(q||{})):'[]';arr=JSON.parse(raw||'[]');}catch(e){arr=[];}
                    if(typeof cb==='function')setTimeout(function(){cb(arr);},0);
                    return Promise.resolve(arr);
                }
                var runtimeObj={
                    id:EXT_ID,
                    lastError:null,
                    getURL:function(p){return BASE+String(p||'').replace(/^\/+/,'');},
                    getManifest:function(){return MANIFEST;},
                    connect:function(extOrInfo,maybeInfo){
                        var info=(typeof extOrInfo==='string')?(maybeInfo||{}):(extOrInfo||{});
                        var pname=String(info.name||'options');
                        var pid='pgport_'+(reqSeq++)+'_'+Date.now();
                        var port={
                            name:pname,
                            sender:{id:EXT_ID,url:location.href},
                            onMessage:mkEvent(),
                            onDisconnect:mkEvent(),
                            postMessage:function(m){try{if(B&&B.portPostMessage)B.portPostMessage(TOK,pid,JSON.stringify(m==null?null:m));}catch(e){}},
                            disconnect:function(){try{delete ports[pid];if(B&&B.portDisconnect)B.portDisconnect(TOK,pid);}catch(e){}}
                        };
                        ports[pid]=port;
                        try{if(B&&B.portOpen)B.portOpen(TOK,EXT_ID,pid,pname);}catch(e){}
                        return port;
                    },
                    sendMessage:sendMsgImpl,
                    onMessage:onMessageEv,
                    onConnect:onConnectEv,
                    onInstalled:mkEvent(),
                    onStartup:mkEvent(),
                    getPlatformInfo:function(cb){var info={os:'android',arch:'arm64',nacl_arch:'arm'};if(typeof cb==='function')cb(info);return Promise.resolve(info);},
                    getBrowserInfo:function(cb){var info={name:'Chrome',vendor:'Google',version:${JSONObject.quote(chromeFullVer)},buildID:''};if(typeof cb==='function')cb(info);return Promise.resolve(info);},
                    getBackgroundPage:function(cb){if(typeof cb==='function')cb(null);return Promise.resolve(null);},
                    setUninstallURL:function(url,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    requestUpdateCheck:function(cb){if(typeof cb==='function')cb('no_update',{});return Promise.resolve({status:'no_update'});},
                    restart:function(){},
                    onUpdateAvailable:mkEvent(),
                    onSuspend:mkEvent(),
                    onSuspendCanceled:mkEvent(),
                    onRestartRequired:mkEvent(),
                    onMessageExternal:mkEvent(),
                    onConnectExternal:mkEvent(),
                    openOptionsPage:function(cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    reload:function(){try{location.reload();}catch(e){}}
                };
                var tabsObj={
                    query:queryTabsImpl,
                    get:function(id,cb){return queryTabsImpl({}).then(function(a){var t=a[0]||{id:id||1,url:location.href,title:document.title||'',active:true,windowId:1};if(typeof cb==='function')cb(t);return t;});},
                    getCurrent:function(cb){var t={id:1,url:location.href,title:document.title||'',active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    create:function(props,cb){var u=(props&&props.url)||'';if(u&&u.indexOf('http')!==0)u=runtimeObj.getURL(u);try{if(u&&B&&B.openTab)B.openTab(TOK,u);}catch(e){}var t={id:2,url:u,active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    update:function(id,props,cb){var t={id:id||1,url:(props&&props.url)||location.href,active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    remove:function(id,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    reload:function(id,props,cb){try{if(B&&B.reloadActiveTab)B.reloadActiveTab(TOK);}catch(e){}if(typeof cb==='function')cb();return Promise.resolve();},
                    sendMessage:function(tid,msg,opts,cb){var c=typeof opts==='function'?opts:cb;return sendMsgImpl(msg,c);},
                    onUpdated:mkEvent(),
                    onActivated:mkEvent(),
                    onRemoved:mkEvent(),
                    onCreated:mkEvent()
                };
                var winObj={id:1,focused:true,top:0,left:0,width:window.innerWidth||412,height:window.innerHeight||915,incognito:false,type:'normal',state:'normal'};
                var windowsObj={
                    WINDOW_ID_NONE:-1,
                    WINDOW_ID_CURRENT:-2,
                    getCurrent:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c(winObj);return Promise.resolve(winObj);},
                    getLastFocused:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c(winObj);return Promise.resolve(winObj);},
                    getAll:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c([winObj]);return Promise.resolve([winObj]);},
                    create:function(d,cb){if(d&&d.url&&B&&B.openTab)B.openTab(TOK,d.url);if(typeof cb==='function')cb(winObj);return Promise.resolve(winObj);},
                    update:function(id,d,cb){if(typeof cb==='function')cb(winObj);return Promise.resolve(winObj);},
                    remove:function(id,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    onFocusChanged:mkEvent(),
                    onCreated:mkEvent(),
                    onRemoved:mkEvent()
                };
                var fontsList=[
                    {fontId:'Roboto',displayName:'Roboto'},
                    {fontId:'Noto Sans',displayName:'Noto Sans'},
                    {fontId:'Arial',displayName:'Arial'},
                    {fontId:'Georgia',displayName:'Georgia'},
                    {fontId:'Times New Roman',displayName:'Times New Roman'},
                    {fontId:'Courier New',displayName:'Courier New'},
                    {fontId:'Verdana',displayName:'Verdana'},
                    {fontId:'sans-serif',displayName:'Sans Serif'},
                    {fontId:'serif',displayName:'Serif'},
                    {fontId:'monospace',displayName:'Monospace'}
                ];
                var actionObj={
                    setIcon:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setBadgeText:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setBadgeBackgroundColor:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setTitle:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setPopup:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    getPopup:function(d,cb){if(typeof cb==='function')cb('');return Promise.resolve('');},
                    onClicked:mkEvent()
                };
                var chromeObj={
                    runtime:runtimeObj,
                    storage:{local:mkStorageArea('local'),sync:mkStorageArea('sync'),session:mkStorageArea('session'),managed:mkStorageArea('managed'),onChanged:onStorageChangedEv},
                    i18n:{getMessage:getI18nMsg,getUILanguage:function(){return 'en-US';},getAcceptLanguages:function(cb){var l=['en-US','en'];if(typeof cb==='function')cb(l);return Promise.resolve(l);}},
                    tabs:tabsObj,
                    windows:windowsObj,
                    fontSettings:{getFontList:function(cb){if(typeof cb==='function')cb(fontsList);return Promise.resolve(fontsList);}},
                    commands:{getAll:function(cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},onCommand:mkEvent()},
                    extension:{getURL:runtimeObj.getURL,getBackgroundPage:function(){return null;},getViews:function(){return [window];},inIncognitoContext:false,isAllowedIncognitoAccess:function(cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},isAllowedFileSchemeAccess:function(cb){if(typeof cb==='function')cb(false);return Promise.resolve(false);}},
                    management:{getSelf:function(cb){var s={id:EXT_ID,name:MANIFEST.name||EXT_ID,version:MANIFEST.version||'1.0',enabled:true,type:'extension',installType:'normal'};if(typeof cb==='function')cb(s);return Promise.resolve(s);}},
                    permissions:{contains:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},getAll:function(cb){var r={permissions:[],origins:['<all_urls>']};if(typeof cb==='function')cb(r);return Promise.resolve(r);},request:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},remove:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},onAdded:mkEvent(),onRemoved:mkEvent()},
                    action:actionObj,
                    browserAction:actionObj,
                    alarms:{create:function(){},clear:function(n,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},clearAll:function(cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},get:function(n,cb){if(typeof cb==='function')cb(undefined);return Promise.resolve(undefined);},getAll:function(cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},onAlarm:mkEvent()},
                    contextMenus:{create:function(p,cb){if(typeof cb==='function')cb();return (p&&p.id)||'1';},update:function(i,p,cb){if(typeof cb==='function')cb();return Promise.resolve();},remove:function(i,cb){if(typeof cb==='function')cb();return Promise.resolve();},removeAll:function(cb){if(typeof cb==='function')cb();return Promise.resolve();},onClicked:mkEvent()},
                    webNavigation:{onCommitted:mkEvent(),onCompleted:mkEvent(),onBeforeNavigate:mkEvent(),onHistoryStateUpdated:mkEvent()},
                    scripting:{executeScript:function(d,cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},insertCSS:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},removeCSS:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},registerContentScripts:function(s,cb){if(typeof cb==='function')cb();return Promise.resolve();},unregisterContentScripts:function(f,cb){if(typeof cb==='function')cb();return Promise.resolve();},getRegisteredContentScripts:function(f,cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);}}
                };
                window.chrome=chromeObj;
                window.browser=chromeObj;
            }catch(e){console.error('[ExtPageShimInit]',e);}
        })();"""
    }

    inner class ExtensionJsBridge {
        private fun validTok(tok: String?): Boolean = tok != null && tok == AurexExtensionEngine.BRIDGE_TOKEN

        @JavascriptInterface
        fun storageGet(tok: String?, extId: String?, keysJson: String?): String {
            if (!validTok(tok)) return "{}"
            val id = extId.orEmpty()
            if (id.isEmpty()) return "{}"
            return AurexExtensionEngine.storageGetJson(activity.applicationContext, id, keysJson)
        }

        @JavascriptInterface
        fun storageSet(tok: String?, extId: String?, itemsJson: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageSetJson(activity.applicationContext, id, itemsJson.orEmpty())
        }

        @JavascriptInterface
        fun storageRemove(tok: String?, extId: String?, keysJson: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageRemoveJson(activity.applicationContext, id, keysJson.orEmpty())
        }

        @JavascriptInterface
        fun storageClear(tok: String?, extId: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageClear(activity.applicationContext, id)
        }

        @JavascriptInterface
        fun storageGetArea(tok: String?, extId: String?, area: String?, keysJson: String?): String {
            if (!validTok(tok)) return "{}"
            val id = extId.orEmpty()
            if (id.isEmpty()) return "{}"
            return AurexExtensionEngine.storageGetJson(activity.applicationContext, id, keysJson, area ?: "local")
        }

        @JavascriptInterface
        fun storageSetArea(tok: String?, extId: String?, area: String?, itemsJson: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageSetJson(activity.applicationContext, id, itemsJson.orEmpty(), area ?: "local")
        }

        @JavascriptInterface
        fun storageRemoveArea(tok: String?, extId: String?, area: String?, keysJson: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageRemoveJson(activity.applicationContext, id, keysJson.orEmpty(), area ?: "local")
        }

        @JavascriptInterface
        fun storageClearArea(tok: String?, extId: String?, area: String?): Boolean {
            if (!validTok(tok)) return false
            val id = extId.orEmpty()
            if (id.isEmpty()) return false
            return AurexExtensionEngine.storageClear(activity.applicationContext, id, area ?: "local")
        }

        @JavascriptInterface
        fun openTab(tok: String?, url: String?) {
            if (!validTok(tok)) return
            val u = url.orEmpty().trim()
            if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("https://aurex-ext.local/")) {
                sendEvent("onNewTabRequested", mapOf("url" to u))
            }
        }

        @JavascriptInterface
        fun sendRuntimeMessage(tok: String?, extId: String?, msgJson: String?) {
            if (!validTok(tok)) return
            val id = extId.orEmpty().trim()
            if (id.isEmpty()) return
            val senderJson = JSONObject().apply {
                put("id", id)
                put("url", currentPageUrl)
                put("frameId", 0)
                put("tab", JSONObject().apply {
                    put("id", viewId)
                    put("url", currentPageUrl)
                    put("title", currentPageTitle)
                })
            }.toString()
            AurexExtensionBackgroundHost.dispatchRuntimeMessage(id, msgJson.orEmpty(), senderJson) {}
        }

        @JavascriptInterface
        fun sendRuntimeMessageAsync(tok: String?, extId: String?, reqId: String?, msgJson: String?) {
            if (!validTok(tok)) return
            val id = extId.orEmpty().trim()
            val rid = reqId.orEmpty().trim()
            if (id.isEmpty() || rid.isEmpty()) return
            val senderJson = JSONObject().apply {
                put("id", id)
                put("url", currentPageUrl)
                put("frameId", 0)
                put("tab", JSONObject().apply {
                    put("id", viewId)
                    put("url", currentPageUrl)
                    put("title", currentPageTitle)
                })
            }.toString()
            AurexExtensionBackgroundHost.dispatchRuntimeMessage(id, msgJson.orEmpty(), senderJson) { resp ->
                if (disposed.get()) return@dispatchRuntimeMessage
                val qRid = JSONObject.quote(rid)
                val qResp = JSONObject.quote(resp)
                mainHandler.post {
                    if (!disposed.get()) {
                        runCatching {
                            webView.evaluateJavascript("window.__axDeliverRuntimeReply&&window.__axDeliverRuntimeReply($qRid,$qResp);", null)
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun portOpen(tok: String?, extId: String?, portId: String?, portName: String?) {
            if (!validTok(tok)) return
            val id = extId.orEmpty().trim()
            val pid = portId.orEmpty().trim()
            if (id.isEmpty() || pid.isEmpty()) return
            openExtPortIds.add(pid)
            val client = object : AurexExtensionPortHub.ClientEndpoint {
                override fun deliverPortMessage(portId: String, msgJson: String) {
                    if (disposed.get()) return
                    val qPid = JSONObject.quote(portId)
                    val qMsg = JSONObject.quote(msgJson)
                    mainHandler.post {
                        if (!disposed.get()) {
                            runCatching {
                                webView.evaluateJavascript("window.__axDeliverPortMsg&&window.__axDeliverPortMsg($qPid,$qMsg);", null)
                            }
                        }
                    }
                }
                override fun deliverPortDisconnect(portId: String) {
                    openExtPortIds.remove(portId)
                    if (disposed.get()) return
                    val qPid = JSONObject.quote(portId)
                    mainHandler.post {
                        if (!disposed.get()) {
                            runCatching {
                                webView.evaluateJavascript("window.__axDeliverPortDisconnect&&window.__axDeliverPortDisconnect($qPid);", null)
                            }
                        }
                    }
                }
            }
            val isExtPage = currentPageUrl.startsWith("https://aurex-ext.local/")
            AurexExtensionPortHub.openPort(
                extId = id,
                portId = pid,
                portName = portName.orEmpty().ifBlank { if (isExtPage) "options" else "content" },
                source = if (isExtPage) "options" else "content",
                senderUrl = currentPageUrl,
                senderTitle = currentPageTitle,
                senderTabId = viewId,
                client = client
            )
        }

        @JavascriptInterface
        fun portPostMessage(tok: String?, portId: String?, msgJson: String?) {
            if (!validTok(tok)) return
            val pid = portId.orEmpty().trim()
            if (pid.isEmpty()) return
            AurexExtensionPortHub.postFromClient(pid, msgJson.orEmpty())
        }

        @JavascriptInterface
        fun portDisconnect(tok: String?, portId: String?) {
            if (!validTok(tok)) return
            val pid = portId.orEmpty().trim()
            if (pid.isEmpty()) return
            openExtPortIds.remove(pid)
            AurexExtensionPortHub.disconnectFromClient(pid)
        }

        @JavascriptInterface
        fun tabsQuery(tok: String?, queryJson: String?): String {
            if (!validTok(tok)) return "[]"
            val active = factory.activePlatformWebView()
            val u = active?.pageUrl().orEmpty().ifBlank { currentPageUrl.ifBlank { "https://www.google.com/" } }
            val t = active?.pageTitle().orEmpty().ifBlank { currentPageTitle }
            val tid = active?.tabViewId() ?: viewId
            val tab = JSONObject().apply {
                put("id", tid)
                put("index", 0)
                put("windowId", 1)
                put("active", true)
                put("highlighted", true)
                put("currentWindow", true)
                put("url", u)
                put("title", t)
                put("status", "complete")
                put("incognito", active?.isIncognito == true)
            }
            return org.json.JSONArray().put(tab).toString()
        }

        @JavascriptInterface
        fun reloadActiveTab(tok: String?) {
            if (!validTok(tok)) return
            mainHandler.post {
                runCatching { factory.activeWebView()?.reload() }
            }
        }
    }


    private fun startBlobDownloadJs(blobUrl: String, disposition: String, mime: String) {
        val qUrl = JSONObject.quote(blobUrl)
        val qDisp = JSONObject.quote(disposition)
        val qMime = JSONObject.quote(mime)
        val qPage = JSONObject.quote(currentPageUrl)
        val js = """(function(){
            try{
                var B=window.AurexBlobDl;if(!B)return;
                var sid='b_'+Date.now()+'_'+Math.floor(Math.random()*99999);
                var u=$qUrl,disp=$qDisp,hintMime=$qMime,pageUrl=$qPage;
                var suggested='';
                try{
                    if(window.__axBlobNames&&window.__axBlobNames[u])suggested=window.__axBlobNames[u];
                    if(!suggested){
                        var a=document.querySelector('a[href="'+u.replace(/"/g,'\\"')+'"][download]');
                        if(a&&(a.download||a.getAttribute('download')))suggested=a.download||a.getAttribute('download');
                    }
                }catch(e){}
                fetch(u).then(function(r){
                    if(!r.ok)throw new Error('Blob HTTP '+r.status);
                    return r.blob();
                }).then(function(blob){
                    var total=blob.size||0;
                    var effMime=(blob.type||hintMime||'application/octet-stream');
                    B.onStart(sid,u,suggested,disp,effMime,total,pageUrl,document.title||'');
                    var CHUNK=196608,off=0;
                    function next(){
                        if(off>=total){B.onEnd(sid);return;}
                        var slice=blob.slice(off,Math.min(total,off+CHUNK));
                        var fr=new FileReader();
                        fr.onload=function(){
                            try{
                                var s=String(fr.result||'');
                                var comma=s.indexOf(',');
                                var b64=comma>=0?s.slice(comma+1):s;
                                B.onChunk(sid,b64);
                                off+=slice.size;
                                setTimeout(next,0);
                            }catch(err){B.onError(sid,String(err));}
                        };
                        fr.onerror=function(){B.onError(sid,'Blob read failed');};
                        fr.readAsDataURL(slice);
                    }
                    next();
                }).catch(function(err){B.onError(sid,String(err));});
            }catch(e){}
        })();"""
        mainHandler.post { runCatching { webView.evaluateJavascript(js, null) } }
    }

    inner class BlobDownloadJsBridge {
        @JavascriptInterface
        fun onStart(
            sessionId: String?,
            url: String?,
            suggestedName: String?,
            disposition: String?,
            mime: String?,
            totalBytes: Long,
            pageUrl: String?,
            pageTitle: String?
        ) {
            val sid = sessionId?.trim().orEmpty()
            if (sid.isEmpty()) return
            sendEvent("onBlobDownloadStart", mapOf(
                "sessionId" to sid,
                "url" to (url ?: ""),
                "suggestedName" to (suggestedName ?: ""),
                "disposition" to (disposition ?: ""),
                "mime" to (mime ?: "application/octet-stream"),
                "totalBytes" to totalBytes,
                "pageUrl" to (pageUrl ?: ""),
                "pageTitle" to (pageTitle ?: "")
            ))
        }

        @JavascriptInterface
        fun onChunk(sessionId: String?, base64Chunk: String?) {
            val sid = sessionId?.trim().orEmpty()
            val b64 = base64Chunk.orEmpty()
            if (sid.isEmpty() || b64.isEmpty()) return
            sendEvent("onBlobDownloadChunk", mapOf("sessionId" to sid, "b64" to b64))
        }

        @JavascriptInterface
        fun onEnd(sessionId: String?) {
            val sid = sessionId?.trim().orEmpty()
            if (sid.isEmpty()) return
            sendEvent("onBlobDownloadEnd", mapOf("sessionId" to sid))
        }

        @JavascriptInterface
        fun onError(sessionId: String?, message: String?) {
            val sid = sessionId?.trim().orEmpty()
            if (sid.isEmpty()) return
            sendEvent("onBlobDownloadError", mapOf("sessionId" to sid, "error" to (message ?: "Blob download failed")))
        }
    }

    private fun sendEvent(method: String, args: Map<String, Any?>) {
        if (disposed.get()) return
        mainHandler.post { if (!disposed.get()) runCatching { channel.invokeMethod(method, args) } }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "loadUrl" -> {
                val raw = call.argument<String>("url").orEmpty()
                val u = if (stripTrackersEnabled) AurexAdBlocker.stripTrackingParams(raw) ?: raw else raw
                if (u.isNotEmpty()) loadUrlWithHeaders(u)
                result.success(null)
            }
            "allowRedirectUrl" -> {
                val raw = call.argument<String>("url").orEmpty()
                val openHere = call.argument<Boolean>("openHere") ?: true
                if (raw.isNotEmpty()) {
                    AurexAdBlocker.popupGuard.allowForSession(raw)
                    if (openHere) loadUrlWithHeaders(raw)
                }
                result.success(null)
            }
            "allowAdultUrl" -> {
                val raw = call.argument<String>("url").orEmpty()
                val openHere = call.argument<Boolean>("openHere") ?: true
                if (raw.isNotEmpty()) {
                    val h = runCatching { Uri.parse(raw).host }.getOrNull().orEmpty()
                    if (h.isNotEmpty()) AdultFilter.allowHostForSession(h)
                    if (openHere) loadUrlWithHeaders(raw)
                }
                result.success(null)
            }
            "clearAdultUnlocks" -> {
                AdultFilter.clearSessionUnlocks()
                result.success(null)
            }
            "setWebsiteLanguage" -> {
                websiteLangTag = call.argument<String>("lang").orEmpty().trim()
                injectWebsiteLanguageScript()
                result.success(null)
            }
            "setTextZoom" -> {
                val pct = (call.argument<Int>("percent") ?: 100).coerceIn(60, 200)
                textZoomPercent = pct
                webView.settings.textZoom = pct
                result.success(null)
            }
            "setUserAgentPreset" -> {
                val nextPreset = call.argument<String>("preset")?.trim()?.ifEmpty { "auto" } ?: "auto"
                val nextCustom = call.argument<String>("customUa")?.trim().orEmpty()
                uaPreset = nextPreset
                customUaString = nextCustom
                if (nextPreset.equals("chrome_desktop", true)) {
                    desktopMode = true
                } else if (nextPreset.equals("chrome_mobile", true) || nextPreset.equals("safari_ios", true) || nextPreset.equals("firefox", true)) {
                    desktopMode = false
                }
                lastAppliedUaKey = ""
                applyUaAndHints(currentPageUrl)
                val live = currentPageUrl.ifBlank { webView.url.orEmpty() }
                if (live.startsWith("http", true)) {
                    freshReloadOnce = true
                    loadUrlWithHeaders(live)
                }
                result.success(null)
            }
            "syncSiteProfile" -> {
                val desk = call.argument<Boolean>("desktop") ?: desktopMode
                val nextPreset = call.argument<String>("uaPreset")?.trim()?.ifEmpty { "auto" } ?: uaPreset
                val nextCustom = call.argument<String>("customUa")?.trim() ?: customUaString
                val dark = call.argument<Boolean>("darkWeb") ?: darkWebEnabled
                val cfgJson = call.argument<String>("darkConfigJson")
                val bgArg = call.argument<Number>("darkBgColor")?.toInt()
                val ab = call.argument<Boolean>("adblock") ?: adblockEnabled
                val pop = call.argument<Boolean>("sitePopupAllowed") ?: sitePopupAllowed
                val zoom = (call.argument<Int>("textZoom") ?: textZoomPercent).coerceIn(60, 200)
                val host = runCatching { Uri.parse(currentPageUrl).host }.getOrNull()
                val handsOff = AurexAdBlocker.isHandsOffHost(host)
                val hasExplicitUa = !nextPreset.equals("auto", true)
                val nextDesk = if (handsOff && !hasExplicitUa) false else desk
                val uaChanged = desktopMode != nextDesk || uaPreset != nextPreset || customUaString != nextCustom
                desktopMode = nextDesk
                uaPreset = nextPreset
                customUaString = nextCustom
                val darkChanged = darkWebEnabled != dark || (cfgJson != null && cfgJson != darkConfigJson)
                val abChanged = adblockEnabled != ab
                darkWebEnabled = dark
                if (cfgJson != null) darkConfigJson = cfgJson
                if (bgArg != null) darkBgColor = bgArg
                adblockEnabled = ab
                if (abChanged && currentPageHost.isNotEmpty()) {
                    AurexRustCore.setHostAllowlisted(currentPageHost, !ab)
                }
                sitePopupAllowed = pop
                textZoomPercent = zoom
                if (uaChanged) {
                    lastAppliedUaKey = ""
                    applyUaAndHints(currentPageUrl)
                }
                if (webView.settings.textZoom != zoom) webView.settings.textZoom = zoom
                applyWebViewBg(if (dark) darkBgColor else Color.WHITE)
                applyNativeDarkSettings(dark)
                if (darkChanged) pushDarkEngine(currentPageUrl)
                if (abChanged) applyCosmeticAdCss(host, force = true)
                result.success(null)
            }
            "goBack" -> {
                cancelPendingRetry()
                activeErrorOnCurrentLoad = false
                if (isPageLoading) {
                    runCatching { webView.stopLoading() }
                    isPageLoading = false
                }
                if (!webView.canGoBack()) {
                    result.success(false)
                } else {
                    val list = runCatching { webView.copyBackForwardList() }.getOrNull()
                    if (list != null && list.currentIndex > 0) {
                        val curUrl = (list.currentItem?.url ?: webView.url ?: "").trim()
                        var idx = list.currentIndex - 1
                        var skipped = 0
                        while (idx >= 0 && skipped < 3) {
                            val u = (list.getItemAtIndex(idx)?.url ?: "").trim()
                            val isTrap = u.isBlank() ||
                                u.equals("about:blank", ignoreCase = true) ||
                                u.startsWith("chrome-error://", ignoreCase = true) ||
                                u in autoRedirectUrls ||
                                (idx == list.currentIndex - 1 && curUrl.isNotEmpty() && u.equals(curUrl, ignoreCase = true))
                            if (!isTrap) break
                            idx--
                            skipped++
                        }
                        if (idx < 0) {
                            result.success(false)
                        } else {
                            val steps = idx - list.currentIndex
                            if (steps < -1 && webView.canGoBackOrForward(steps)) {
                                webView.goBackOrForward(steps)
                            } else {
                                webView.goBack()
                            }
                            result.success(true)
                        }
                    } else {
                        webView.goBack()
                        result.success(true)
                    }
                }
            }
            "goForward" -> {
                if (webView.canGoForward()) webView.goForward()
                result.success(webView.canGoForward())
            }
            "reload" -> {
                cancelPendingRetry()
                applyWebViewBg(if (darkWebEnabled) darkBgColor else Color.WHITE)
                val liveUrl = webView.url.orEmpty()
                if ((liveUrl.startsWith("chrome-error://", true) || activeErrorOnCurrentLoad) && currentPageUrl.startsWith("http", true)) {
                    loadUrlWithHeaders(currentPageUrl)
                } else {
                    webView.reload()
                }
                result.success(null)
            }
            "stopLoading" -> {
                cancelPendingRetry()
                webView.stopLoading()
                result.success(null)
            }
            "setDesktopMode" -> {
                val on = call.argument<Boolean>("enabled") ?: false
                desktopMode = on
                applyUaAndHints()
                val liveUrl = webView.url.orEmpty()
                if (liveUrl.startsWith("http", true)) {
                    freshReloadOnce = true
                    webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    loadUrlWithHeaders(liveUrl)
                }
                result.success(null)
            }
            "setDarkWeb" -> {
                val on = call.argument<Boolean>("enabled") ?: true
                val cfgJson = call.argument<String>("configJson")
                val bgArg = call.argument<Number>("bgColor")?.toInt()
                val changed = darkWebEnabled != on
                darkWebEnabled = on
                if (cfgJson != null) darkConfigJson = cfgJson
                if (bgArg != null) darkBgColor = bgArg
                applyWebViewBg(if (on) darkBgColor else Color.WHITE)
                applyNativeDarkSettings(on)
                val liveUrl = runCatching { webView.url }.getOrNull().orEmpty().ifBlank { currentPageUrl }
                val host = runCatching { Uri.parse(liveUrl).host }.getOrNull()
                if (changed && liveUrl.startsWith("http", true) && AurexLiteDark.needsReloadOnFlip(host)) reloadForThemeFlip(liveUrl)
                else pushDarkEngine(liveUrl)
                result.success(null)
            }
            "setPrivacyFlags" -> {
                call.argument<Boolean>("adblock")?.let {
                    adblockEnabled = it
                    val h = runCatching { Uri.parse(currentPageUrl).host }.getOrNull()
                    if (!h.isNullOrBlank()) AurexRustCore.setHostAllowlisted(h, !it)
                    applyCosmeticAdCss(h, force = true)
                }
                call.argument<Boolean>("popupGuard")?.let { popupGuardEnabled = it }
                call.argument<Boolean>("stripTrackers")?.let { stripTrackersEnabled = it }
                call.argument<Boolean>("adultFilter")?.let {
                    adultFilterEnabled = it
                    if (it) AdultFilter.loadBigList()
                    else AdultFilter.clearSessionUnlocks()
                }
                call.argument<Boolean>("httpsOnly")?.let { httpsOnlyEnabled = it }
                call.argument<Boolean>("videoDetect")?.let { videoDetectEnabled = it }
                call.argument<Boolean>("pullToRefresh")?.let { pullToRefreshEnabled = it }
                call.argument<Boolean>("autoHideToolbar")?.let {
                    autoHideToolbarEnabled = it
                    if (!it && !barVisibleReported) {
                        barVisibleReported = true
                        sendEvent("onToolbarVisibility", mapOf("visible" to true))
                    }
                }
                call.argument<Boolean>("sitePopupAllowed")?.let { sitePopupAllowed = it }
                call.argument<Boolean>("backgroundPlay")?.let { on ->
                    backgroundPlayEnabled = on
                    if (!on) webView.backgroundMediaActive = false
                    webView.evaluateJavascript("window.__axBgPlay=${if (on) "true" else "false"};", null)
                }
                call.argument<Boolean>("useAurexPlayer")?.let { on ->
                    useAurexPlayerEnabled = on
                    webView.evaluateJavascript("window.__axUseAurexPlayer=${if (on) "true" else "false"};", null)
                }
                call.argument<Boolean>("gpc")?.let { gpcEnabled = it }
                call.argument<Boolean>("dnt")?.let { dntEnabled = it }
                call.argument<Boolean>("fingerprintShield")?.let { fingerprintShieldEnabled = it }
                call.argument<Boolean>("openInApps")?.let { openInAppsEnabled = it }
                call.argument<Boolean>("openInWebApps")?.let { openInWebAppsEnabled = it }
                call.argument<Boolean>("thirdPartyCookies")?.let { on ->
                    thirdPartyCookiesEnabled = on
                    runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(webView, !incognitoMode && on) }
                }
                result.success(null)
            }
            "evaluateJs" -> {
                val script = call.argument<String>("script").orEmpty()
                if (script.isEmpty()) {
                    result.success("")
                } else {
                    webView.evaluateJavascript(script) { raw -> result.success(raw ?: "") }
                }
            }
            "setDynamicBootScript" -> {
                val script = call.argument<String>("script").orEmpty()
                installDynamicBootScript(script)
                result.success(null)
            }
            "resolveSslError" -> {
                val proceed = call.argument<Boolean>("proceed") ?: false
                val h = pendingSslHandler
                pendingSslHandler = null
                if (proceed) {
                    if (pendingSslHost.isNotEmpty()) sslBypassHosts.add(pendingSslHost)
                    runCatching { h?.proceed() }
                } else {
                    runCatching { h?.cancel() }
                }
                result.success(null)
            }
            "resolveJsDialog" -> {
                val ok = call.argument<Boolean>("ok") ?: false
                val text = call.argument<String>("text") ?: ""
                val pr = pendingJsPrompt
                val jr = pendingJsResult
                pendingJsPrompt = null
                pendingJsResult = null
                if (pr != null) {
                    if (ok) pr.confirm(text) else pr.cancel()
                } else if (jr != null) {
                    if (ok) jr.confirm() else jr.cancel()
                }
                result.success(null)
            }
            "resolveSitePermission" -> {
                val allow = call.argument<Boolean>("allow") ?: false
                val permReq = pendingWebPerm
                val geoCb = pendingGeoCb
                val geoOrg = pendingGeoOrigin
                pendingWebPerm = null
                pendingGeoCb = null
                pendingGeoOrigin = ""

                if (permReq != null) {
                    if (allow) {
                        val needed = ArrayList<String>()
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in permReq.resources &&
                            ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                        ) needed.add(Manifest.permission.CAMERA)
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in permReq.resources &&
                            ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        ) needed.add(Manifest.permission.RECORD_AUDIO)

                        if (needed.isEmpty()) {
                            runCatching { permReq.grant(permReq.resources) }
                        } else {
                            (activity as? MainActivity)?.requestOsPermissions(needed.toTypedArray()) { granted ->
                                if (granted) runCatching { permReq.grant(permReq.resources) }
                                else runCatching { permReq.deny() }
                            }
                        }
                    } else {
                        runCatching { permReq.deny() }
                    }
                } else if (geoCb != null) {
                    if (allow) {
                        val fine = ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (fine) {
                            geoCb.invoke(geoOrg, true, false)
                        } else {
                            (activity as? MainActivity)?.requestOsPermissions(
                                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                            ) { granted ->
                                geoCb.invoke(geoOrg, granted, false)
                            }
                        }
                    } else {
                        geoCb.invoke(geoOrg, false, false)
                    }
                }
                result.success(null)
            }
            "findAll" -> {
                val q = call.argument<String>("query").orEmpty()
                if (q.isEmpty()) {
                    webView.clearMatches()
                    sendEvent("onFindMatches", mapOf("current" to 0, "total" to 0))
                } else {
                    webView.findAllAsync(q)
                }
                result.success(null)
            }
            "findNext" -> {
                val fwd = call.argument<Boolean>("forward") ?: true
                webView.findNext(fwd)
                result.success(null)
            }
            "clearFind" -> {
                webView.clearMatches()
                result.success(null)
            }
            "readerMode" -> {
                webView.evaluateJavascript(AurexWebScripts.READER_MODE_JS) { raw ->
                    result.success(raw?.trim('"') ?: "none")
                }
            }
            "extractArticleText" -> {
                webView.evaluateJavascript(AurexWebScripts.EXTRACT_ARTICLE_TEXT_JS) { raw ->
                    val decoded = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                    result.success(decoded)
                }
            }
            "setPaused" -> {
                val paused = call.argument<Boolean>("paused") ?: false
                val keepAlive = paused && webView.backgroundMediaActive
                if (!keepAlive) {
                    runCatching {
                        if (paused) {
                            isFingerDown = false
                            ptrTracking = false
                            ptrActive = false
                            ptrArmed = false
                            ptrLastSent = 0f
                            webView.parent?.requestDisallowInterceptTouchEvent(false)
                            // Never call webView.onPause() or RENDERER_PRIORITY_WAIVED on live TLHC PlatformViews:
                            // on Android 16 + WebView 161, pausing/waiving background WebViews stalls Chromium's
                            // shared Viz compositor and leaves tabs permanently black even after reload.
                        } else {
                            ensureInteractive()
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    val prio = if (paused && !keepAlive) WebView.RENDERER_PRIORITY_BOUND else WebView.RENDERER_PRIORITY_IMPORTANT
                    runCatching { webView.setRendererPriorityPolicy(prio, false) }
                }
                result.success(null)
            }
            "mediaControl" -> {
                val action = call.argument<String>("action").orEmpty()
                val value = call.argument<Double>("value") ?: 0.0
                if (isBackgroundFrozen) {
                    isBackgroundFrozen = false
                    runCatching { webView.onResume(); webView.resumeTimers() }
                }
                val js = when (action) {
                    "toggle" -> "window.__axMedia&&window.__axMedia.toggle();"
                    "play" -> "window.__axMedia&&window.__axMedia.play();"
                    "pause" -> "window.__axMedia&&window.__axMedia.pause();"
                    "next" -> "window.__axMedia&&window.__axMedia.next();"
                    "prev" -> "window.__axMedia&&window.__axMedia.prev();"
                    "seekBy" -> "window.__axMedia&&window.__axMedia.seekBy($value);"
                    "seekTo", "seekAbs" -> "window.__axMedia&&window.__axMedia.seekTo($value);"
                    "setRate" -> "window.__axMedia&&window.__axMedia.setRate($value);"
                    else -> ""
                }
                if (js.isNotEmpty()) webView.evaluateJavascript(js, null)
                result.success(null)
            }
            "captureScreenshot" -> {
                val fullPage = call.argument<Boolean>("fullPage") ?: true
                val maxPages = call.argument<Int>("maxPages") ?: 35
                val bgColor = call.argument<Number>("bgColor")?.toInt() ?: Color.WHITE
                activeShot?.cancel()
                val shot = AurexLongShot(
                    ctx = activity.applicationContext,
                    webView = webView,
                    onProgress = { pages, max, coverage ->
                        sendEvent("onShotProgress", mapOf("pages" to pages, "maxPages" to max, "coverage" to coverage))
                    },
                    onDone = { res ->
                        activeShot = null
                        sendEvent("onShotDone", res)
                    },
                    onModeChanged = { manual ->
                        sendEvent("onShotModeChanged", mapOf("manual" to manual))
                    }
                )
                activeShot = shot
                shot.start(fullPage = fullPage, maxPagesLimit = maxPages, bgColor = bgColor)
                result.success(null)
            }
            "setScreenshotMode" -> {
                val manual = call.argument<Boolean>("manual") ?: false
                activeShot?.setManualMode(manual)
                result.success(null)
            }
            "stopScreenshot" -> {
                activeShot?.stopEarlyAndFinish()
                result.success(null)
            }
            "cancelScreenshot" -> {
                activeShot?.cancel()
                activeShot = null
                result.success(null)
            }
            "printPage" -> {
                runCatching {
                    val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
                    val title = webView.title?.ifBlank { "Aurex Page" } ?: "Aurex Page"
                    pm.print(title, webView.createPrintDocumentAdapter(title), null)
                }
                result.success(null)
            }
            "clearCache" -> {
                webView.clearCache(true)
                result.success(null)
            }
            "clearHistory" -> {
                webView.clearHistory()
                result.success(null)
            }
            "getCertificateInfo" -> {
                val cert = webView.certificate
                if (cert == null) {
                    result.success(null)
                } else {
                    var sha256 = ""
                    var sigAlg = ""
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        runCatching {
                            val x509 = cert.x509Certificate
                            if (x509 != null) {
                                sigAlg = x509.sigAlgName.orEmpty()
                                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(x509.encoded)
                                sha256 = digest.joinToString(":") { b -> "%02X".format(b) }
                            }
                        }
                    }
                    result.success(mapOf(
                        "issuedToCn" to cert.issuedTo?.cName.orEmpty(),
                        "issuedToOrg" to cert.issuedTo?.oName.orEmpty(),
                        "issuedByCn" to cert.issuedBy?.cName.orEmpty(),
                        "issuedByOrg" to cert.issuedBy?.oName.orEmpty(),
                        "validFromMs" to (cert.validNotBeforeDate?.time ?: 0L),
                        "validToMs" to (cert.validNotAfterDate?.time ?: 0L),
                        "sha256" to sha256,
                        "sigAlg" to sigAlg
                    ))
                }
            }
            "clearFocus" -> {
                lastClearFocusAt = SystemClock.uptimeMillis()
                isFingerDown = false
                ptrTracking = false
                ptrActive = false
                ptrArmed = false
                ptrLastSent = 0f
                runCatching { webView.parent?.requestDisallowInterceptTouchEvent(false) }
                runCatching { webView.clearFocus() }
                runCatching {
                    webView.evaluateJavascript("(function(){try{var a=document.activeElement;if(a&&a.blur)a.blur();}catch(e){}})();", null)
                }
                result.success(null)
            }
            "captureSnapshot" -> {
                val reqWidth = (call.argument<Int>("maxWidth") ?: 540).coerceIn(180, 720)
                val allowSurfaceCopy = call.argument<Boolean>("allowSurfaceCopy") ?: false
                val w = webView.width
                val h = webView.height
                if (w <= 0 || h <= 0) {
                    result.success(null)
                    return
                }
                val scale = (reqWidth.toFloat() / w.toFloat()).coerceAtMost(1f)
                val tw = (w * scale).toInt().coerceAtLeast(1)
                val th = (h * scale).toInt().coerceAtLeast(1)
                val replied = AtomicBoolean(false)
                fun finish(bytes: ByteArray?) {
                    if (replied.compareAndSet(false, true)) {
                        mainHandler.post { result.success(bytes) }
                    }
                }
                // Sample a 9x13 grid (117 points) so AMOLED pure-black dark pages with
                // text/UI elements are not falsely rejected as blank captures.
                fun isBitmapBlankOrBlack(bmp: Bitmap): Boolean {
                    val bw = bmp.width
                    val bh = bmp.height
                    if (bw <= 0 || bh <= 0) return true
                    var firstPixel = 0
                    var hasFirst = false
                    for (yi in 1..13) {
                        val py = ((bh * yi) / 14).coerceIn(0, bh - 1)
                        for (xi in 1..9) {
                            val px = ((bw * xi) / 10).coerceIn(0, bw - 1)
                            val c = bmp.getPixel(px, py)
                            val a = (c ushr 24) and 0xFF
                            val r = (c ushr 16) and 0xFF
                            val g = (c ushr 8) and 0xFF
                            val b = c and 0xFF
                            if (a > 16 && (r >= 4 || g >= 4 || b >= 4)) return false
                            if (!hasFirst) {
                                firstPixel = c
                                hasFirst = true
                            } else if (c != firstPixel && a > 16) {
                                return false
                            }
                        }
                    }
                    return true
                }
                fun findFlutterSurfaceView(root: View): SurfaceView? {
                    var best: SurfaceView? = null
                    var bestArea = 0L
                    val stack = ArrayDeque<View>()
                    stack.add(root)
                    while (stack.isNotEmpty()) {
                        val v = stack.removeLast()
                        if (v.visibility != View.VISIBLE) continue
                        if (v is SurfaceView && v.holder?.surface?.isValid == true && v.width > 0 && v.height > 0) {
                            val cls = v.javaClass.name
                            if (cls.contains("FlutterSurfaceView")) return v
                            val area = v.width.toLong() * v.height.toLong()
                            if (area > bestArea) {
                                bestArea = area
                                best = v
                            }
                        }
                        if (v is ViewGroup) {
                            for (i in 0 until v.childCount) { stack.add(v.getChildAt(i)) }
                        }
                    }
                    return best
                }
                val captureStartNs = System.nanoTime()
                fun encodeAndFinish(bmp: Bitmap, source: String) {
                    MEDIA_PROBE_EXEC.execute {
                        val bytes = runCatching {
                            val baos = java.io.ByteArrayOutputStream(24 * 1024)
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                            baos.toByteArray()
                        }.getOrNull()
                        runCatching { bmp.recycle() }
                        val elapsedMs = (System.nanoTime() - captureStartNs) / 1_000_000L
                        Log.d("AurexTiming", "[Snapshot] source=$source bytes=${bytes?.size ?: 0} elapsed=${elapsedMs}ms")
                        finish(bytes)
                    }
                }
                fun trySurfacePixelCopyFallback() {
                    if (!allowSurfaceCopy || Build.VERSION.SDK_INT < 26 || !webView.isAttachedToWindow || webView.visibility != View.VISIBLE) {
                        finish(null)
                        return
                    }
                    val decor = activity.window?.decorView
                    val sv = decor?.let { findFlutterSurfaceView(it) }
                    if (sv == null || sv.width <= 0 || sv.height <= 0) {
                        finish(null)
                        return
                    }
                    val wvLoc = IntArray(2)
                    val svLoc = IntArray(2)
                    webView.getLocationInWindow(wvLoc)
                    sv.getLocationInWindow(svLoc)
                    val relX = wvLoc[0] - svLoc[0]
                    val relY = wvLoc[1] - svLoc[1]
                    val srcRect = Rect(
                        relX.coerceAtLeast(0),
                        relY.coerceAtLeast(0),
                        (relX + w).coerceAtMost(sv.width),
                        (relY + h).coerceAtMost(sv.height)
                    )
                    if (srcRect.width() < (w * 0.5f).toInt().coerceAtLeast(1) ||
                        srcRect.height() < (h * 0.5f).toInt().coerceAtLeast(1)
                    ) {
                        finish(null)
                        return
                    }
                    val dstScale = (reqWidth.toFloat() / srcRect.width().toFloat()).coerceAtMost(1f)
                    val dstW = (srcRect.width() * dstScale).toInt().coerceAtLeast(1)
                    val dstH = (srcRect.height() * dstScale).toInt().coerceAtLeast(1)
                    val dstBmp = runCatching { Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888) }.getOrNull()
                    if (dstBmp == null) {
                        finish(null)
                        return
                    }
                    try {
                        PixelCopy.request(sv, srcRect, dstBmp, { copyRes ->
                            if (copyRes == PixelCopy.SUCCESS) {
                                MEDIA_PROBE_EXEC.execute {
                                    if (isBitmapBlankOrBlack(dstBmp)) {
                                        runCatching { dstBmp.recycle() }
                                        finish(null)
                                    } else {
                                        encodeAndFinish(dstBmp, "PixelCopyFallback")
                                    }
                                }
                            } else {
                                runCatching { dstBmp.recycle() }
                                finish(null)
                            }
                        }, mainHandler)
                    } catch (_: Throwable) {
                        runCatching { dstBmp.recycle() }
                        finish(null)
                    }
                }
                // Capture pure WebView content first via webView.draw() so Flutter overlays
                // (floating capsule toolbar, MediaFab) are never baked into the tab snapshot.
                // Only fall back to FlutterSurfaceView PixelCopy if webView.draw() is blank/black
                // (e.g. hardware-only WebGL/DRM surface).
                val swBmp = runCatching {
                    Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565).also { b ->
                        val c = android.graphics.Canvas(b)
                        c.scale(scale, scale)
                        webView.draw(c)
                    }
                }.getOrNull()
                if (swBmp != null) {
                    MEDIA_PROBE_EXEC.execute {
                        if (isBitmapBlankOrBlack(swBmp)) {
                            runCatching { swBmp.recycle() }
                            mainHandler.post { trySurfacePixelCopyFallback() }
                        } else {
                            encodeAndFinish(swBmp, "webView.draw")
                        }
                    }
                } else {
                    trySurfacePixelCopyFallback()
                }
            }
            "setActive" -> {
                factory.setActiveView(viewId)
                ensureInteractive()
                barVisibleReported = true
                scrollAccum = 0
                swipeDirSign = 0
                sendEvent("onToolbarVisibility", mapOf("visible" to true))
                result.success(null)
            }
            "setAudioMuted" -> {
                val muted = call.argument<Boolean>("muted") ?: false
                val handledNatively = if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                    runCatching { WebViewCompat.setAudioMuted(webView, muted); true }.getOrDefault(false)
                } else false
                if (!handledNatively) {
                    webView.evaluateJavascript("(function(){try{document.querySelectorAll('video,audio').forEach(function(m){m.muted=" + muted + ";});}catch(e){}})();", null)
                }
                result.success(handledNatively)
            }
            "isAudioMuted" -> {
                val muted = if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                    runCatching { WebViewCompat.isAudioMuted(webView) }.getOrDefault(false)
                } else false
                result.success(muted)
            }
            "pipCommand" -> {
                val js = call.argument<String>("js").orEmpty()
                if (js.isEmpty()) {
                    result.success(null)
                } else {
                    webView.evaluateJavascript(js) { res ->
                        result.success(res)
                    }
                }
            }
            "armSeamlessReparent" -> {
                val ms = (call.argument<Number>("ms")?.toLong() ?: 4500L).coerceIn(500L, 12_000L)
                webView.armSeamlessReparent(ms)
                result.success(null)
            }
            "prepareForPip" -> {
                webView.prepareForPip()
                result.success(null)
            }
            "onReturnFromPip" -> {
                webView.onReturnFromPip()
                result.success(null)
            }
            "setPipLowPower" -> {
                val on = call.argument<Boolean>("on") ?: false
                webView.pipLowPower = on
                result.success(null)
            }
            "setAutoplayGuard" -> {
                val blocked = call.argument<Boolean>("blocked") ?: false
                autoplayGuardBlocked = blocked
                runCatching {
                    webView.settings.mediaPlaybackRequiresUserGesture = blocked
                    val flag = if (blocked) "true" else "false"
                    webView.evaluateJavascript("window.__axBlockAutoplay=$flag;", null)
                }
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    internal fun onTabForegrounded() {
        bgFreezeRunnable?.let { mainHandler.removeCallbacks(it) }
        bgFreezeRunnable = null
        isBackgroundFrozen = false
        runCatching {
            if (webView.visibility != View.VISIBLE) webView.visibility = View.VISIBLE
            if (Build.VERSION.SDK_INT >= 26) {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
            webView.ensureSurfaceRendered(forceRebind = true)
        }
    }

    internal fun onTabBackgrounded() {
        if (disposed.get()) return
        webView.markSurfaceHidden()
        if (!backgroundPlayEnabled || currentPageHandsOff) return
        // Only arm background playback protection when media is ACTUALLY playing right now;
        // never force-resume a video the user already paused.
        val isActivelyPlaying = webView.isMediaPlaying || pipVideoState == 1
        if (isActivelyPlaying) {
            webView.armSeamlessReparent(4_500L)
            webView.armBackgroundTransition(4_800L, forcePlaying = true)
            if (Build.VERSION.SDK_INT >= 26) {
                runCatching { webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
            }
        }
    }

    internal fun scheduleBackgroundFreeze(delayMs: Long = 15_000L) {
        if (disposed.get() || isBackgroundFrozen) return
        bgFreezeRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            bgFreezeRunnable = null
            if (disposed.get() || isBackgroundFrozen) return@Runnable
            if (factory.activePlatformWebView() === this) return@Runnable
            val now = SystemClock.uptimeMillis()
            if (isPageLoading || webView.backgroundMediaActive || webView.isMediaPlaying || pipVideoState > 0 ||
                (lastMediaPlayingAtMs > 0L && (now - lastMediaPlayingAtMs) < 30_000L)) return@Runnable
            runCatching {
                webView.evaluateJavascript(
                    "(function(){try{var ms=document.querySelectorAll('video,audio');for(var i=0;i<ms.length;i++){if(!ms[i].paused&&!ms[i].ended)return '1';}}catch(e){}return '0';})()"
                ) { raw ->
                    if (disposed.get() || isBackgroundFrozen || factory.activePlatformWebView() === this) return@evaluateJavascript
                    if (raw?.contains("1") == true) {
                        lastMediaPlayingAtMs = SystemClock.uptimeMillis()
                        if (backgroundPlayEnabled && !currentPageHandsOff) {
                            webView.backgroundMediaActive = true
                        }
                        return@evaluateJavascript
                    }
                    if (isPageLoading || webView.backgroundMediaActive || webView.isMediaPlaying || pipVideoState > 0) return@evaluateJavascript
                    isBackgroundFrozen = true
                    runCatching {
                        // Keep renderer BOUND without waivedWhenNotVisible or webView.onPause() so
                        // Android 16 / WebView 161 never stalls the shared Viz compositor across tabs.
                        if (Build.VERSION.SDK_INT >= 26) {
                            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false)
                        }
                    }
                }
            }
        }
        bgFreezeRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    internal fun ensureInteractive() {
        bgFreezeRunnable?.let { mainHandler.removeCallbacks(it) }
        bgFreezeRunnable = null
        isBackgroundFrozen = false
        isFingerDown = false
        ptrTracking = false
        ptrActive = false
        ptrArmed = false
        ptrLastSent = 0f
        runCatching {
            if (webView.visibility != View.VISIBLE) webView.visibility = View.VISIBLE
            if (!webView.isEnabled) webView.isEnabled = true
            webView.parent?.requestDisallowInterceptTouchEvent(false)
            if (Build.VERSION.SDK_INT >= 26) {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
            webView.ensureSurfaceRendered()
        }
    }

    override fun getView(): View = webView

    override fun dispose() {
        disposed.set(true)
        mainHandler.removeCallbacks(scrollIdleRunnable)
        cancelPendingRetry()
        extPageRuntimeClient?.let { (oldId, oldClient) ->
            AurexExtensionPortHub.unregisterRuntimeClient(oldId, oldClient)
        }
        extPageRuntimeClient = null
        synchronized(openExtPortIds) {
            openExtPortIds.forEach { pid ->
                runCatching { AurexExtensionPortHub.disconnectFromClient(pid) }
            }
            openExtPortIds.clear()
        }
        runCatching { extDocStartHandle?.remove() }
        extDocStartHandle = null
        AurexExtensionBackgroundHost.notifyTabRemoved(viewId)
        factory.unregister(viewId)
        webView.onMediaStateChanged = null
        AurexAdBlocker.popupGuard.forget(viewId)
        mainHandler.removeCallbacksAndMessages(null)
        channel.setMethodCallHandler(null)
        activeShot?.cancel()
        activeShot = null
        AurexScrollCapture.unregisterWebView(webView)
        runCatching { pendingSslHandler?.cancel() }
        runCatching { pendingJsResult?.cancel() }
        runCatching { pendingWebPerm?.deny() }
        pendingSslHandler = null
        pendingJsResult = null
        pendingJsPrompt = null
        pendingWebPerm = null
        pendingGeoCb = null
        runCatching {
            webView.backgroundMediaActive = false
            webView.stopLoading()
            webView.onPause()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
        }
    }

    companion object {
        private val MEDIA_PROBE_EXEC = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "aurex-media-probe").apply { isDaemon = true }
        }
        private val cachedChromeFullVer: String by lazy {
            val pkgVer = if (Build.VERSION.SDK_INT >= 26) {
                runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
            } else null
            pkgVer?.takeIf { it.contains('.') } ?: "136.0.0.0"
        }
        private val cachedChromeMajor: String by lazy {
            cachedChromeFullVer.substringBefore('.').takeIf { it.toIntOrNull() in 80..400 } ?: "136"
        }
        private val EMPTY_BYTES = ByteArray(0)
        private val EMPTY_JSON_BYTES = "{}".toByteArray()
        private val CORS_HEADERS = mapOf("Access-Control-Allow-Origin" to "*")
        private val SAFE_TAG_RE = Regex("[^A-Za-z0-9-]")
        private val HEAD_OPEN_TAG_RE = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
        private val UNWANTED_MEDIA_RE = Regex(
            "(?:^|[/_.?&-])(?:sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|notification[-_]?sound|hover[-_]?sound|pop[-_]?sound|ui[-_]?chime|chime[-_]?sound|ui[-_]?ding|ding[-_]?(?:sound|sfx)|beep[-_]?(?:sound|sfx)|whoosh[-_]?(?:sound|sfx)|storyboard|sprite[-_]?(?:sheet|anim|thumb|preview)|hover[-_]?preview|thumb[-_]?preview|mini[-_]?preview|vpreview|preroll|pre[-_]?roll|midroll|postroll|ad[-_]?video|ad[-_]?break|vast[-_]?(?:ad|tag|video|xml)|vpaid|hero[-_]?bg|bg[-_]?video|background[-_]?video|ambient[-_]?(?:bg|video|loop)|decorative[-_]?(?:vid|video|bg|loop|anim)|banner[-_]?vid|banner[-_]?video|lottie|(?:loading|ui)[-_]?(?:spinner|loader)|(?:spinner|loader|skeleton|placeholder)[-_]?(?:anim|vid|video|bg|loop|ui)|avatar[-_]?(?:loop|anim|vid|video|clip)|sticker[-_]?(?:pack|anim|loop|vid)|emoji[-_]?(?:anim|loop|vid)|promo[-_]?(?:vid|video|bg|loop)|marketing[-_]?(?:vid|video|bg|loop)|homepage[-_]?(?:vid|video|bg|loop)|landing[-_]?(?:vid|video|bg|loop)|teaser[-_]?(?:vid|video|clip|loop)|reel[-_]?preview|card[-_]?preview|hover[-_]?(?:vid|video)|gifv?)(?:[/_.?&#-]|$)",
            RegexOption.IGNORE_CASE
        )

        private fun buildUaCompatBootJs(): String {
            val maj = cachedChromeMajor
            val full = cachedChromeFullVer
            val androidVer = "${Build.VERSION.RELEASE}.0.0"
            return """(function(){
try{
 if(navigator.webdriver===true){
  Object.defineProperty(Navigator.prototype,'webdriver',{get:function(){return false;},configurable:true});
 }
}catch(e){}
try{
 var ua=String(navigator.userAgent||'');
 var isChr=/Chrome\/(\d+)/i.test(ua)&&!/Firefox\//i.test(ua);
 if(!isChr)return;
 var m=ua.match(/Chrome\/(\d+)/i);
 var maj=(m&&m[1])||'$maj';
 var full=(maj==='$maj')?'$full':(maj+'.0.0.0');
 var isMob=/Mobile|Android/i.test(ua);
 var plat=isMob?'Android':'Windows';
 var platVer=isMob?'$androidVer':'15.0.0';
 var brands=[{brand:'Chromium',version:maj},{brand:'Google Chrome',version:maj},{brand:'Not(A:Brand',version:'24'}];
 var fullList=[{brand:'Chromium',version:full},{brand:'Google Chrome',version:full},{brand:'Not(A:Brand',version:'24.0.0.0'}];
 var cur=navigator.userAgentData;
 var needsFix=!cur||!Array.isArray(cur.brands)||cur.brands.length<2||cur.brands.some(function(b){return !b||/webview/i.test(String(b.brand||''));})||cur.mobile!==isMob||String(cur.platform||'')!==plat;
 if(needsFix){
  var uad={
   brands:brands,
   mobile:isMob,
   platform:plat,
   getHighEntropyValues:function(hints){
    var out={brands:brands,mobile:isMob,platform:plat};
    if(Array.isArray(hints)){
     for(var i=0;i<hints.length;i++){
      var k=hints[i];
      if(k==='architecture')out.architecture=isMob?'':'x86';
      else if(k==='bitness')out.bitness=isMob?'':'64';
      else if(k==='fullVersionList')out.fullVersionList=fullList;
      else if(k==='model')out.model='';
      else if(k==='platformVersion')out.platformVersion=platVer;
      else if(k==='uaFullVersion')out.uaFullVersion=full;
      else if(k==='wow64')out.wow64=false;
     }
    }
    return Promise.resolve(out);
   },
   toJSON:function(){return {brands:brands,mobile:isMob,platform:plat};}
  };
  Object.defineProperty(Navigator.prototype,'userAgentData',{get:function(){return uad;},configurable:true});
 }
}catch(e){}
})();"""
        }

    }
}
