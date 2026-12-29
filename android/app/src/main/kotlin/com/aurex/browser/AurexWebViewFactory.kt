package com.aurex.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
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
import java.util.concurrent.ConcurrentHashMap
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

    private fun injectWebsiteLanguageScript() {
        val js = AurexWebViewUaHelper.websiteLanguageJs(websiteLangTag)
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
            AurexWebViewMediaSniffer.MEDIA_PROBE_EXEC.execute { runCatching { cm.flush() } }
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
        AurexWebViewUaHelper.formatAcceptLanguageHeader(websiteLangTag)?.let { hdr["Accept-Language"] = it }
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
        AurexWebViewUaHelper.formatAcceptLanguageHeader(websiteLangTag)?.let { hdr["Accept-Language"] = it }
        webView.loadUrl(url, hdr)
    }

    private fun applyUaAndHints(targetUrl: String = currentPageUrl) {
        val cfg = AurexWebViewUaHelper.resolveUaConfig(targetUrl, uaPreset, customUaString, desktopMode)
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
        AurexWebViewUaHelper.applyUaMetadata(webView.settings, cfg)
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
                val bootScript = AurexWebViewBootScripts.buildDocumentStartBootScript(useAurexPlayerEnabled)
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
                        val staticAsset = AurexWebViewMediaSniffer.isLikelyStaticAsset(path)
                        val disguisedHint = AurexWebViewMediaSniffer.isDisguisedManifestHint(url, accept)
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
                                val kind = AurexWebViewMediaSniffer.classifyMediaUrl(url, accept)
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
                                    if (rangeHdr != null && rangeHdr.startsWith("bytes=", true) && !skipRangeProbe && !AurexWebViewMediaSniffer.isUnwantedMediaUrl(url)) {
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
            val langJs = AurexWebViewUaHelper.websiteLanguageJs(websiteLangTag)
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

    private fun captureYoutubePlayback(uri: Uri, reqReferer: String = "", reqUa: String = "", reqOrigin: String = "") {
        if (uri.getQueryParameter("ump") == "1" || uri.getQueryParameter("srfvp") == "1") return
        if (AurexWebViewMediaSniffer.isYoutubeBrowseFeedUrl(currentPageUrl)) return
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

    private fun probeRangeMediaAsync(url: String, reqReferer: String, reqUa: String, reqOrigin: String) {
        if (disposed.get() || !url.startsWith("http", true) || url.length > 4096) return
        val alreadySeen = synchronized(seenStreams) { url in seenStreams }
        if (alreadySeen) return
        val freshProbe = synchronized(probedMediaUrls) {
            if (probedMediaUrls.size > 64) probedMediaUrls.clear()
            probedMediaUrls.add(url)
        }
        if (!freshProbe) return
        AurexWebViewMediaSniffer.probeRangeMediaAsync(
            url = url,
            reqReferer = reqReferer,
            reqUa = reqUa,
            reqOrigin = reqOrigin,
            pageUrlSnap = currentPageUrl,
            incognitoSnap = incognitoMode,
            isDisposed = { disposed.get() },
            onDetected = { u, kind, totalSize, ref, effUa, origin ->
                reportStream(u, kind, totalSize, reqReferer = ref, reqUa = effUa, reqOrigin = origin)
            }
        )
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
        if (AurexWebViewMediaSniffer.isUnwantedMediaUrl(url, bypassExt = inlinePlaylist.isNotEmpty())) return
        if ((kind == "MP4" || kind == "WEBM") && sizeBytes in 1L..163839L) return
        if (kind == "AUDIO" && sizeBytes in 1L..28671L) return
        val effReferer = reqReferer.trim().ifBlank { currentPageUrl }
        val effOrigin = reqOrigin.trim().takeIf { it.startsWith("http", true) }
            ?: if (reqReferer.isNotBlank() && reqReferer != currentPageUrl) AurexWebViewMediaSniffer.deriveOriginFromUrl(reqReferer) else ""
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
                if (effReferer.startsWith("http", true) && AurexWebViewMediaSniffer.sameRegistrableSite(urlHost, refHost) && !AurexAdBlocker.isHandsOffHost(refHost)) {
                    runCatching { CookieManager.getInstance().getCookie(effReferer) }.getOrNull().orEmpty()
                } else ""
            }
        } else ""
        val effUa = reqUa.trim().ifBlank { webView.settings.userAgentString ?: AurexWebViewUaHelper.mobileUa }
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
            val injected = AurexExtensionPageShim.injectShimIntoHtml(rawHtml, extId, manifestJson, i18nJson)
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
        val js = AurexExtensionPageShim.buildBlobDownloadJs(blobUrl, disposition, mime, currentPageUrl)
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
                AurexWebViewSnapshotter.captureSnapshot(
                    activity = activity,
                    webView = webView,
                    mainHandler = mainHandler,
                    reqWidth = reqWidth,
                    allowSurfaceCopy = allowSurfaceCopy,
                    onResult = { bytes -> result.success(bytes) }
                )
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
        private val EMPTY_BYTES = ByteArray(0)
        private val EMPTY_JSON_BYTES = "{}".toByteArray()
        private val CORS_HEADERS = mapOf("Access-Control-Allow-Origin" to "*")
    }
}
