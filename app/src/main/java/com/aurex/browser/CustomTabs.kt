package com.aurex.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsSessionToken
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.delay
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

private const val EXTRA_ENABLE_EPHEMERAL_BROWSING =
    "androidx.browser.customtabs.extra.ENABLE_EPHEMERAL_BROWSING"
private val CT_EMPTY_BYTES = ByteArray(0)
private val CT_EMPTY_JSON = "{}".toByteArray(Charsets.UTF_8)
private const val EXTRA_INITIAL_ACTIVITY_HEIGHT_PX =
    "androidx.browser.customtabs.extra.INITIAL_ACTIVITY_HEIGHT_PX"
private const val EXTRA_TOOLBAR_CORNER_RADIUS_DP =
    "androidx.browser.customtabs.extra.TOOLBAR_CORNER_RADIUS_DP"
private const val EXTRA_CLOSE_BUTTON_POSITION =
    "androidx.browser.customtabs.extra.CLOSE_BUTTON_POSITION"
private const val CLOSE_BUTTON_POSITION_END = 2
private const val EXTRA_CLOSE_BUTTON_ICON =
    "android.support.customtabs.extra.CLOSE_BUTTON_ICON"
internal const val PREF_CUSTOM_TABS_ENABLED = "customTabsEnabled"

internal object CustomTabsSessionRegistry {
    private val sessions = ConcurrentHashMap<CustomTabsSessionToken, CustomTabsCallback>()

    fun register(token: CustomTabsSessionToken) {
        token.callback?.let { sessions[token] = it }
    }

    fun unregister(token: CustomTabsSessionToken) {
        sessions.remove(token)
    }

    fun notify(intent: Intent?, event: Int) {
        val token = intent?.let { CustomTabsSessionToken.getSessionTokenFromIntent(it) } ?: return
        val cb = sessions[token] ?: token.callback ?: return
        runCatching { cb.onNavigationEvent(event, Bundle.EMPTY) }
    }
}

/**
 * Android Custom Tabs Provider Service (`android.support.customtabs.action.CustomTabsService`):
 * supports warmup, session management, DNS prewarming (`mayLaunchUrl`), and navigation event callbacks.
 */
class AurexCustomTabsService : CustomTabsService() {

    override fun warmup(flags: Long): Boolean {
        PerfTier.init(applicationContext)
        Haptics.init(applicationContext)
        return true
    }

    override fun newSession(sessionToken: CustomTabsSessionToken): Boolean {
        CustomTabsSessionRegistry.register(sessionToken)
        return true
    }

    override fun cleanUpSession(sessionToken: CustomTabsSessionToken): Boolean {
        CustomTabsSessionRegistry.unregister(sessionToken)
        return super.cleanUpSession(sessionToken)
    }

    @Suppress("DEPRECATION")
    override fun mayLaunchUrl(
        sessionToken: CustomTabsSessionToken,
        url: Uri?,
        extras: Bundle?,
        otherLikelyBundles: List<Bundle>?
    ): Boolean {
        url?.host?.takeIf { it.isNotBlank() }?.let { AurexDns.prewarm(it) }
        otherLikelyBundles?.forEach { b ->
            val other = if (Build.VERSION.SDK_INT >= 33) {
                b.getParcelable(KEY_URL, Uri::class.java)
            } else {
                b.getParcelable(KEY_URL)
            }
            other?.host?.takeIf { it.isNotBlank() }?.let { AurexDns.prewarm(it) }
        }
        return true
    }

    override fun extraCommand(commandName: String, args: Bundle?): Bundle? = null

    override fun updateVisuals(sessionToken: CustomTabsSessionToken, bundle: Bundle?): Boolean = false

    override fun requestPostMessageChannel(
        sessionToken: CustomTabsSessionToken,
        postMessageOrigin: Uri
    ): Boolean = false

    override fun postMessage(
        sessionToken: CustomTabsSessionToken,
        message: String,
        extras: Bundle?
    ): Int = RESULT_FAILURE_DISALLOWED

    override fun validateRelationship(
        sessionToken: CustomTabsSessionToken,
        relation: Int,
        origin: Uri,
        extras: Bundle?
    ): Boolean = false

    override fun receiveFile(
        sessionToken: CustomTabsSessionToken,
        uri: Uri,
        purpose: Int,
        extras: Bundle?
    ): Boolean = false
}

/**
 * Zero-UI router for external `ACTION_VIEW` http/https intents:
 *  - Custom Tab intents (`EXTRA_SESSION`) -> launches [CustomTabActivity] inside the calling app's task.
 *  - Normal links (or when Custom Tabs are disabled in Settings) -> forwards to [MainActivity].
 */
class IntentRouterActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        val dataUri = incoming?.data
        val scheme = dataUri?.scheme?.lowercase()
        if (dataUri == null || (scheme != "http" && scheme != "https")) {
            finish()
            return
        }
        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val customTabsOn = sp.getBoolean(PREF_CUSTOM_TABS_ENABLED, true)
        val isCustomTab = customTabsOn && incoming.hasExtra(CustomTabsIntent.EXTRA_SESSION)

        if (isCustomTab) {
            val ct = Intent(this, CustomTabActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = dataUri
                incoming.extras?.let { putExtras(it) }
            }
            runCatching { startActivity(ct) }
        } else {
            val main = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = dataUri
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            runCatching { startActivity(main) }
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}

/**
 * Aurex Custom Tab Activity:
 * Renders external app links inside the calling app's task using [AurexWebView] with shared cookies,
 * AdBlocker, DarkEngine, calling-app toolbar & navbar colors, Partial Custom Tab sheet height,
 * Ephemeral mode, hold-to-copy URL bar, and a single clean "Open in Aurex Browser" action button.
 */
class CustomTabActivity : ComponentActivity() {

    private var webView: AurexWebView? = null
    private var docStartHandle: ScriptHandler? = null
    private var lastScriptUrl: String = ""
    @Volatile private var topHostLower: String = ""
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var blocker: AdBlocker
    private var distractionStore: DistractionStore? = null
    private var isEphemeral = false
    private var darkSite = false
    private var currentUrl by mutableStateOf("")
    private var currentTitle by mutableStateOf("")
    private var loadProgress by mutableFloatStateOf(0.08f)
    private var isExpandedFull by mutableStateOf(true)
    private var ctDarkMode: Boolean = true
    private var ctLightStatusBar: Boolean = false
    private var initialHeightPx = 0
    private var cornerRadiusDp = 16

    @Suppress("DEPRECATION")
    private fun parseCloseIcon(i: Intent): Bitmap? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(EXTRA_CLOSE_BUTTON_ICON, Bitmap::class.java)
        else i.getParcelableExtra(EXTRA_CLOSE_BUTTON_ICON)

    private fun applyPartialSheetWindow(full: Boolean) {
        val dm = resources.displayMetrics
        if (!full && initialHeightPx > 0) {
            val h = initialHeightPx.coerceIn((dm.heightPixels * 0.35f).toInt(), (dm.heightPixels * 0.92f).toInt())
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, h)
            window.setGravity(Gravity.BOTTOM)
        } else {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setGravity(Gravity.TOP)
        }
    }

    private fun openInFullAurex() {
        val u = currentUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: return
        val i = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(u)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        runCatching { startActivity(i) }
        finish()
    }

    private fun handleExternalScheme(rawUrl: String, uri: Uri): Boolean {
        val sch = uri.scheme?.lowercase().orEmpty()
        if (sch == "http" || sch == "https") return false
        if (sch == "intent") {
            return runCatching {
                val parsed = Intent.parseUri(rawUrl, Intent.URI_INTENT_SCHEME).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(parsed)
                true
            }.getOrElse {
                val fallback = runCatching {
                    Intent.parseUri(rawUrl, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
                }.getOrNull()
                if (!fallback.isNullOrBlank() && (fallback.startsWith("http://", true) || fallback.startsWith("https://", true))) {
                    webView?.loadUrl(fallback)
                    true
                } else false
            }
        }
        return runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(initialUrl: String, adblockOn: Boolean, popupOn: Boolean): AurexWebView {
        val w = AurexWebView(this).apply {
            backgroundMediaActive = false
            sniffEnabled = false
            setBackgroundColor(if (darkSite) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = !isEphemeral
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                offscreenPreRaster = !PerfTier.low
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
                cacheMode = if (isEphemeral) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            }
            if (Build.VERSION.SDK_INT >= 33) {
                runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false) }
            }
            // NEVER mutate process-wide CookieManager.setAcceptCookie(false) — that would disable cookies across Aurex Browser!
            runCatching {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, !isEphemeral)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet()) }
            }
            addJavascriptInterface(object {
                @JavascriptInterface
                fun cfg(host: String?): String {
                    val h = host.orEmpty()
                    if (isHandsOffHost(h)) return "{\"on\":false,\"light\":false,\"nativeDark\":false}"
                    val on = darkSite
                    return "{\"on\":$on,\"light\":${!on},\"nativeDark\":${on && DarkEngine.isNativeHost(h)}}"
                }
            }, "AurexDark")
            addJavascriptInterface(object {
                @JavascriptInterface
                fun css(host: String?): String {
                    if (isEphemeral) return ""
                    return distractionStore?.cssFor(host, false).orEmpty()
                }
            }, "AurexHide")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val earlySb = StringBuilder()
                if (adblockOn) earlySb.append(AdBlocker.ANTI_ADBLOCK_JS).append(AdBlocker.YT_PRUNE_JS).append(blocker.genericScript())
                if (popupOn || adblockOn) earlySb.append("\n;").append(AdBlocker.POPUP_GUARD_JS)
                earlySb.append("\n;").append(DarkEngine.JS)
                if (!isEphemeral) earlySb.append("\n;").append(DistractionEngine.BOOT_JS)
                runCatching {
                    docStartHandle?.remove()
                    docStartHandle = WebViewCompat.addDocumentStartJavaScript(this, earlySb.toString(), setOf("*"))
                }
            }
            setDownloadListener { dlUrl, userAgent, contentDisposition, mimeType, _ ->
                if (dlUrl.startsWith("http://", true) || dlUrl.startsWith("https://", true)) {
                    val dm = (applicationContext as? AurexApp)?.downloads
                    if (dm != null) {
                        dm.start(dlUrl, userAgent, contentDisposition, mimeType, currentUrl)
                    } else {
                        openInFullAurex()
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val scheme = request.url?.scheme
                    if (scheme == null || (!scheme.equals("https", true) && !scheme.equals("http", true))) return null
                    val reqHost = request.url?.host.orEmpty().lowercase()
                    if (request.isForMainFrame) {
                        topHostLower = reqHost
                        return null
                    }
                    if (!adblockOn || reqHost.isEmpty()) return null
                    val pageHost = topHostLower
                    if (isHandsOffHost(pageHost) || isMetaCdnHost(reqHost)) return null
                    val u = request.url.toString()
                    if (blocker.isGithubEssential(reqHost, pageHost) || blocker.isYoutubeEssential(u, reqHost, pageHost)) return null
                    val hdrs = request.requestHeaders
                    val acceptHdr = hdrs?.get("Accept")
                    val reqType = blocker.inferType(u, acceptHdr, hdrs)
                    val sameHostFast = reqHost == pageHost &&
                        (reqType == FilterEngine.T_CSS || reqType == FilterEngine.T_FONT || reqType == FilterEngine.T_MEDIA ||
                            (reqType == FilterEngine.T_IMAGE && !u.contains("/ads", true) && !u.contains("pagead", true) && !u.contains("pixel", true)))
                    if (!sameHostFast && blocker.shouldBlockRequest(u, reqHost, pageHost, reqType, essentialsChecked = true)) {
                        return if (u.contains("/youtubei/", true)) {
                            WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(CT_EMPTY_JSON))
                        } else {
                            WebResourceResponse(
                                "text/plain", "utf-8", 403, "Blocked",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                ByteArrayInputStream(CT_EMPTY_BYTES)
                            )
                        }
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url ?: return false
                    return handleExternalScheme(u.toString(), u)
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    lastScriptUrl = ""
                    currentUrl = url
                    loadProgress = 0.12f
                    val targetBg = if (darkSite) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
                    if ((view.background as? android.graphics.drawable.ColorDrawable)?.color != targetBg) {
                        view.setBackgroundColor(targetBg)
                    }
                    CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.NAVIGATION_STARTED)
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    lastScriptUrl = url
                    applyPageScripts(view, url, adblockOn, popupOn)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    currentUrl = url
                    currentTitle = view.title.orEmpty().ifBlank { Uri.parse(url).host.orEmpty() }
                    loadProgress = 1f
                    if (lastScriptUrl != url) {
                        lastScriptUrl = url
                        applyPageScripts(view, url, adblockOn, popupOn)
                    } else {
                        runCatching { view.evaluateJavascript("(function(){if(window.__aurexDark&&window.__aurexDark.detect)window.__aurexDark.detect();})()", null) }
                    }
                    CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.NAVIGATION_FINISHED)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    loadProgress = (newProgress / 100f).coerceIn(0.04f, 1f)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) currentTitle = title
                }

                override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                    if (view == null) { callback?.onCustomViewHidden(); return }
                    exitCustomFullscreen()
                    customFullscreenView = view
                    customFullscreenCallback = callback
                    (window.decorView as? ViewGroup)?.addView(
                        view,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    )
                }

                override fun onHideCustomView() {
                    exitCustomFullscreen()
                }
            }
        }
        w.loadUrl(initialUrl)
        return w
    }

    private fun exitCustomFullscreen(): Boolean {
        val v = customFullscreenView ?: return false
        customFullscreenView = null
        val cb = customFullscreenCallback
        customFullscreenCallback = null
        runCatching { (v.parent as? ViewGroup)?.removeView(v) }
        runCatching { cb?.onCustomViewHidden() }
        return true
    }

    private fun applyPageScripts(view: WebView, url: String, adblockOn: Boolean, popupOn: Boolean) {
        if (isHandsOffHost(url)) return
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        val isYt = url.contains("youtube.com") || url.contains("youtu.be")
        if (adblockOn && !isYt) view.evaluateJavascript(AdBlocker.HIDE_JS, null)
        if (popupOn || adblockOn) view.evaluateJavascript(AdBlocker.POPUP_JS, null)
        if (adblockOn && isYt) view.evaluateJavascript(AdBlocker.YT_JS, null)
        if (adblockOn && host.isNotEmpty()) {
            blocker.hostCosmeticJs(host)?.let { view.evaluateJavascript(it, null) }
        }
        val cfg = """{"on":$darkSite,"light":${!darkSite},"nativeDark":${darkSite && DarkEngine.isNativeHost(host)}}"""
        view.evaluateJavascript(DarkEngine.fastApplyJs(cfg)) { r ->
            if (r != "1") runCatching { view.evaluateJavascript(DarkEngine.applyJs(cfg), null) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PerfTier.init(applicationContext)
        Haptics.init(applicationContext)
        blocker = AdBlocker.shared(applicationContext)
        distractionStore = DistractionStore(applicationContext)

        val initialUrl = intent?.dataString?.trim().orEmpty()
        if (!initialUrl.startsWith("http://", true) && !initialUrl.startsWith("https://", true)) {
            finish()
            return
        }
        currentUrl = initialUrl
        currentTitle = Uri.parse(initialUrl).host.orEmpty()

        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val adblockOn = sp.getBoolean("adblock", true)
        val popupOn = sp.getBoolean("popupBlock", true)
        val appDarkMode = sp.getInt("themeMode", ThemeModes.AUTO)
        val sysDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val reqScheme = intent.getIntExtra(CustomTabsIntent.EXTRA_COLOR_SCHEME, CustomTabsIntent.COLOR_SCHEME_SYSTEM)
        val useDark = when (reqScheme) {
            CustomTabsIntent.COLOR_SCHEME_DARK -> true
            CustomTabsIntent.COLOR_SCHEME_LIGHT -> false
            else -> when (appDarkMode) {
                ThemeModes.DARK -> true
                ThemeModes.LIGHT -> false
                else -> sysDark
            }
        }
        darkSite = useDark && sp.getInt("darkWeb", 1) != 0
        isEphemeral = intent.getBooleanExtra(EXTRA_ENABLE_EPHEMERAL_BROWSING, false)
        initialHeightPx = intent.getIntExtra(EXTRA_INITIAL_ACTIVITY_HEIGHT_PX, 0)
        cornerRadiusDp = intent.getIntExtra(EXTRA_TOOLBAR_CORNER_RADIUS_DP, 16).coerceIn(0, 28)
        val closeAtEnd = intent.getIntExtra(EXTRA_CLOSE_BUTTON_POSITION, 0) == CLOSE_BUTTON_POSITION_END
        isExpandedFull = initialHeightPx <= 0

        val schemeKey = if (useDark) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT
        val colorParams = runCatching { CustomTabsIntent.getColorSchemeParams(intent, schemeKey) }.getOrNull()
        val barColorInt = colorParams?.toolbarColor
        val navColorInt = colorParams?.navigationBarColor
        val showTitle = intent.getIntExtra(CustomTabsIntent.EXTRA_TITLE_VISIBILITY_STATE, CustomTabsIntent.SHOW_PAGE_TITLE) ==
            CustomTabsIntent.SHOW_PAGE_TITLE
        val customCloseBmp = parseCloseIcon(intent)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyPartialSheetWindow(isExpandedFull)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = navColorInt ?: android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
        val barBg = barColorInt?.let { Color(it) } ?: if (useDark) Color(0xFF10131C) else Color(0xFFF4F6FB)
        val lightBar = barBg.luminance() > 0.5f
        ctDarkMode = useDark
        ctLightStatusBar = lightBar
        SystemNavBarHelper.apply(this, useDark, hideGesturePill = true, updateWindowBg = false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBar
            isAppearanceLightNavigationBars = if (navColorInt != null) Color(navColorInt).luminance() > 0.5f else !useDark
        }

        val wv = buildWebView(initialUrl, adblockOn, popupOn)
        webView = wv

        val scrollBridge = ViewerScrollBridge()
        val ctComposeView = androidx.compose.ui.platform.ComposeView(this)
        ctComposeView.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        ctComposeView.setContent {
                androidx.compose.runtime.CompositionLocalProvider(LocalViewerScrollBridge provides scrollBridge) {
            AurexTheme(
                accent = Color(sp.getInt("accent", 0xFF0A84FF.toInt())),
                glass = sp.getFloat("glass", 0.86f),
                haptics = sp.getBoolean("haptics", true),
                glow = sp.getBoolean("glow", true),
                mode = if (useDark) ThemeModes.DARK else ThemeModes.LIGHT,
                darkWindowBgArgb = null,
                lightWindowBgArgb = null,
                lightStatusBarOverride = lightBar
            ) {
                RegisterWebViewForScrollCapture(wv)
                CustomTabScreen(
                    webView = wv,
                    url = currentUrl,
                    title = currentTitle,
                    progress = loadProgress,
                    barBg = barBg,
                    onBarFg = if (lightBar) Color(0xFF0F172A) else Color(0xFFF8FAFC),
                    showTitle = showTitle,
                    closeAtEnd = closeAtEnd,
                    isEphemeral = isEphemeral,
                    isPartialSheet = initialHeightPx > 0 && !isExpandedFull,
                    cornerRadiusDp = if (initialHeightPx > 0 && !isExpandedFull) cornerRadiusDp else 0,
                    customCloseBmp = customCloseBmp,
                    onClose = { finish() },
                    onExpandFull = {
                        isExpandedFull = true
                        applyPartialSheetWindow(true)
                    },
                    onCopyLink = {
                        val cm = getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("URL", currentUrl))
                    },
                    onBack = {
                        when {
                            exitCustomFullscreen() -> Unit
                            wv.canGoBack() -> wv.goBack()
                            else -> finish()
                        }
                    },
                    onOpenInAurex = { openInFullAurex() }
                )
            }
        }
            }
        setContentView(ViewerScrollCaptureHost(this, scrollBridge, ctComposeView))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUrl = intent.dataString?.trim().orEmpty()
        if (nextUrl.startsWith("http://", true) || nextUrl.startsWith("https://", true)) {
            currentUrl = nextUrl
            currentTitle = Uri.parse(nextUrl).host.orEmpty()
            loadProgress = 0.12f
            webView?.loadUrl(nextUrl)
        }
    }

    override fun onStart() {
        super.onStart()
        CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.TAB_SHOWN)
    }

    private fun syncCustomTabNavBar() {
        SystemNavBarHelper.apply(this, ctDarkMode, hideGesturePill = true, updateWindowBg = false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = ctLightStatusBar
    }

    override fun onResume() {
        super.onResume()
        syncCustomTabNavBar()
        runCatching { webView?.onResume() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncCustomTabNavBar()
    }

    override fun onPause() {
        runCatching { webView?.onPause() }
        super.onPause()
    }

    override fun onStop() {
        CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.TAB_HIDDEN)
        super.onStop()
    }

    override fun onDestroy() {
        exitCustomFullscreen()
        runCatching { docStartHandle?.remove() }
        docStartHandle = null
        webView?.let { w ->
            w.onBackdropDirty = null
            if (isEphemeral) {
                // RAM-only clearCache(false) avoids wiping the main Aurex Browser's shared disk cache!
                runCatching { w.clearCache(false); w.clearHistory(); w.clearFormData() }
            }
            runCatching { (w.parent as? ViewGroup)?.removeView(w); w.stopLoading(); w.onPause(); w.destroy() }
        }
        webView = null
        super.onDestroy()
    }
}

@Composable
private fun CustomTabScreen(
    webView: AurexWebView,
    url: String,
    title: String,
    progress: Float,
    barBg: Color,
    onBarFg: Color,
    showTitle: Boolean,
    closeAtEnd: Boolean,
    isEphemeral: Boolean,
    isPartialSheet: Boolean,
    cornerRadiusDp: Int,
    customCloseBmp: Bitmap?,
    onClose: () -> Unit,
    onExpandFull: () -> Unit,
    onCopyLink: () -> Unit,
    onBack: () -> Unit,
    onOpenInAurex: () -> Unit
) {
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val clearBg = LocalPalette.current.bg.toArgb()
    val ctBackdrop = remember { GlassBackdrop() }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var toastTick by remember { mutableIntStateOf(0) }

    val host = remember(url) { runCatching { Uri.parse(url).host.orEmpty().removePrefix("www.") }.getOrDefault("") }
    val isHttps = url.startsWith("https://", true)
    val closeImg = remember(customCloseBmp) { customCloseBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val topShape = RoundedCornerShape(topStart = cornerRadiusDp.dp, topEnd = cornerRadiusDp.dp)

    DisposableEffect(webView, clearBg) {
        ctBackdrop.attachWebView(webView, clearBg)
        webView.onBackdropDirty = { settleOnly -> ctBackdrop.scheduleWebSnapshot(settleOnly = settleOnly) }
        onDispose {
            webView.onBackdropDirty = null
            ctBackdrop.attachWebView(null)
        }
    }

    LaunchedEffect(toastTick) {
        if (toastMsg != null) {
            delay(1_900L)
            toastMsg = null
        }
    }

    BackHandler { onBack() }

    @Composable
    fun CloseButton() {
        GlowPress(
            onClick = onClose,
            shape = CircleShape,
            modifier = Modifier.size(40.dp)
        ) {
            if (closeImg != null) {
                Image(closeImg, "Close", Modifier.size(22.dp))
            } else {
                Icon(AppleIcons.Close, "Close", tint = onBarFg, modifier = Modifier.size(20.dp))
            }
        }
    }

    CompositionLocalProvider(LocalGlassBackdrop provides ctBackdrop) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(topShape)
                .background(LocalPalette.current.bg)
        ) {
            Column(Modifier.fillMaxSize()) {
                // Minimal Custom Tab Header: Close · Hold-to-copy Title/URL · Single "Open in Aurex" button
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(barBg)
                        .then(if (isPartialSheet) Modifier.padding(top = 6.dp) else Modifier.statusBarsPadding())
                ) {
                    if (isPartialSheet) {
                        Box(
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .clickable { Haptics.fire(view, Hx.TAP); onExpandFull() }
                                .padding(vertical = 4.dp, horizontal = 24.dp)
                        ) {
                            Box(
                                Modifier
                                    .width(38.dp)
                                    .height(4.dp)
                                    .clip(Capsule)
                                    .background(onBarFg.copy(alpha = 0.28f))
                            )
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!closeAtEnd) CloseButton()

                        // Hold (long-press) on title/link to copy full URL
                        GlowPress(
                            onClick = {},
                            onLongClick = {
                                onCopyLink()
                                Haptics.fire(view, Hx.SUCCESS)
                                toastMsg = "Link copied"
                                toastTick++
                            },
                            haptic = false,
                            longPressHaptic = Hx.HOLD,
                            shape = RoundedCornerShape(12.dp),
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 2.dp)
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                if (showTitle && title.isNotBlank()) {
                                    Text(
                                        text = title,
                                        color = onBarFg,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isEphemeral) AppleIcons.Incognito else if (isHttps) AppleIcons.Lock else AppleIcons.Info,
                                        contentDescription = null,
                                        tint = onBarFg.copy(alpha = 0.72f),
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = if (isEphemeral) "Ephemeral · $host" else host.ifBlank { url },
                                        color = onBarFg.copy(alpha = 0.74f),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Single clean action button: Open website in Aurex Browser
                        GlowPress(
                            onClick = {
                                Haptics.fire(view, Hx.WINDOW_OPEN)
                                onOpenInAurex()
                            },
                            haptic = false,
                            shape = CircleShape,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = AppleIcons.OpenInBrowser,
                                contentDescription = "Open in Aurex Browser",
                                tint = onBarFg,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (closeAtEnd) CloseButton()
                    }

                    if (progress < 0.99f) {
                        Box(Modifier.fillMaxWidth().height(2.dp).background(onBarFg.copy(alpha = 0.08f))) {
                            Box(
                                Modifier
                                    .fillMaxWidth(progress.coerceIn(0.05f, 1f))
                                    .height(2.dp)
                                    .background(style.accent)
                            )
                        }
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            (webView.parent as? ViewGroup)?.removeView(webView)
                            addView(webView, ViewGroup.LayoutParams(-1, -1))
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                )
            }

            // Sleek Aurex Liquid Glass Toast Pill for hold-to-copy feedback
            AnimatedVisibility(
                visible = toastMsg != null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .comfortableNavBarsPadding()
                    .padding(bottom = 24.dp, start = 24.dp, end = 24.dp),
                enter = fadeIn(tween(140, easing = AurexMotion.EaseApple)) +
                    slideInVertically(AurexMotion.SlideInSpring) { it / 2 } +
                    scaleIn(AurexMotion.SpringBloom, initialScale = 0.92f),
                exit = fadeOut(tween(110, easing = AurexMotion.EaseExit)) +
                    slideOutVertically(tween(115, easing = AurexMotion.EaseExit)) { it / 2 } +
                    scaleOut(tween(110), targetScale = 0.94f)
            ) {
                Row(
                    Modifier
                        .liquidWindowDrag(
                            maxPullDp = 36.dp,
                            dismissDir = LiquidDismissDir.ANY,
                            dismissThresholdDp = 48.dp,
                            onDismiss = { toastMsg = null }
                        )
                        .liquidGlass(Capsule, 1.12f, reactive = true)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(7.dp).background(style.accent, CircleShape))
                    Spacer(Modifier.width(9.dp))
                    Text(toastMsg.orEmpty(), color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
