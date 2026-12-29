package com.aurex.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsSessionToken
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object CustomTabsSessionRegistry {
    private val sessions = ConcurrentHashMap<CustomTabsSessionToken, CustomTabsCallback>()
    fun register(token: CustomTabsSessionToken) { token.callback?.let { sessions[token] = it } }
    fun unregister(token: CustomTabsSessionToken) { sessions.remove(token) }
    fun notify(intent: Intent?, event: Int) {
        val token = intent?.let { CustomTabsSessionToken.getSessionTokenFromIntent(it) } ?: return
        val cb = sessions[token] ?: token.callback ?: return
        runCatching { cb.onNavigationEvent(event, Bundle.EMPTY) }
    }
}

/**
 * Pre-warmed single-slot WebView pool so external links open instantaneously
 * (~40ms native paint, zero Flutter engine cold boot).
 */
internal object CustomTabWebViewPool {
    @Volatile private var warmWebView: AurexWebView? = null

    fun prewarm(appContext: Context) {
        if (warmWebView != null) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (warmWebView != null) return@post
            runCatching {
                val wrapper = MutableContextWrapper(appContext.applicationContext)
                warmWebView = AurexWebView(wrapper)
            }
        }
    }

    fun acquire(activity: Activity): AurexWebView {
        val wv = warmWebView
        if (wv != null) {
            warmWebView = null
            val inner = (wv.context as? AurexWebViewThemeContext)?.baseContext ?: wv.context
            (inner as? MutableContextWrapper)?.baseContext = activity
            return wv
        }
        return AurexWebView(MutableContextWrapper(activity))
    }
}

class AurexCustomTabsService : CustomTabsService() {
    override fun warmup(flags: Long): Boolean {
        PerfTier.init(applicationContext)
        Haptics.init(applicationContext)
        AurexAdBlocker.warmUp(applicationContext)
        CustomTabWebViewPool.prewarm(applicationContext)
        return true
    }

    override fun newSession(sessionToken: CustomTabsSessionToken): Boolean { CustomTabsSessionRegistry.register(sessionToken); return true }
    override fun cleanUpSession(sessionToken: CustomTabsSessionToken): Boolean { CustomTabsSessionRegistry.unregister(sessionToken); return super.cleanUpSession(sessionToken) }

    @Suppress("DEPRECATION")
    override fun mayLaunchUrl(
        sessionToken: CustomTabsSessionToken,
        url: Uri?,
        extras: Bundle?,
        otherLikelyBundles: List<Bundle>?
    ): Boolean {
        url?.host?.takeIf { it.isNotBlank() }?.let { AurexDns.prewarm(it) }
        CustomTabWebViewPool.prewarm(applicationContext)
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
    override fun requestPostMessageChannel(sessionToken: CustomTabsSessionToken, postMessageOrigin: Uri): Boolean = false
    override fun postMessage(sessionToken: CustomTabsSessionToken, message: String, extras: Bundle?): Int = RESULT_FAILURE_DISALLOWED
    override fun validateRelationship(sessionToken: CustomTabsSessionToken, relation: Int, origin: Uri, extras: Bundle?): Boolean = false
    override fun receiveFile(sessionToken: CustomTabsSessionToken, uri: Uri, purpose: Int, extras: Bundle?): Boolean = false
}

class IntentRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        if (incoming?.action == Intent.ACTION_SEND) {
            val sharedText = incoming.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val urlMatch = Regex("""https?://[^\s<>"']+""").find(sharedText)?.value
                ?.trimEnd('.', ',', ';', ')', ']', '}')
            if (!urlMatch.isNullOrBlank()) {
                val main = Intent(this, MainActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = Uri.parse(urlMatch)
                    putExtra("aurex_share_download", true)
                    putExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, true)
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
            return
        }
        val dataUri = incoming?.data
        val scheme = dataUri?.scheme?.lowercase(Locale.US)
        if (dataUri == null || (scheme != "http" && scheme != "https")) {
            finish()
            return
        }
        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val customTabsOn = sp.getBoolean("flutter.customTabsEnabled", true)
        val instantOpenLinks = sp.getBoolean("flutter.instantOpenLinks", true)
        val forceFullBrowser = incoming.getBooleanExtra("aurex_open_full", false)
        val isCustomTab = !forceFullBrowser && customTabsOn &&
            (incoming.hasExtra(CustomTabsIntent.EXTRA_SESSION) || instantOpenLinks)

        if (isCustomTab) {
            val ct = Intent(this, AurexCustomTabActivity::class.java).apply {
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

@SuppressLint("SetJavaScriptEnabled")
class AurexCustomTabActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var titleText: TextView
    private lateinit var hostText: TextView
    private lateinit var progressBar: ProgressBar
    private var fullscreenContainer: FrameLayout? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var fileChooserCb: ValueCallback<Array<Uri>>? = null

    @Volatile private var currentUrl: String = ""
    @Volatile private var currentPageHost: String = ""
    private val emptyBytes = ByteArray(0)
    private val corsHeaders = mapOf("Access-Control-Allow-Origin" to "*")
    private var adblockEnabled: Boolean = true
    private var httpsOnlyEnabled: Boolean = false
    private var darkWebEnabled: Boolean = true
    private var autoDismissCookies: Boolean = true

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { handleBackNavigation() }
        }
        AurexAdBlocker.warmUp(applicationContext)

        val rawUrl = intent?.dataString.orEmpty().trim()
        if (rawUrl.isEmpty()) {
            finish()
            return
        }
        val initialUrl = unwrapBounceUrl(rawUrl)
        currentUrl = initialUrl
        currentPageHost = runCatching { Uri.parse(currentUrl).host }.getOrNull().orEmpty()
        if (currentPageHost.isNotBlank()) AurexDns.prewarm(currentPageHost)

        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        adblockEnabled = sp.getBoolean("flutter.adblock", true)
        httpsOnlyEnabled = sp.getBoolean("flutter.httpsOnly", false)
        darkWebEnabled = sp.getBoolean("flutter.darkWeb", true)
        autoDismissCookies = sp.getBoolean("flutter.autoDismissCookies", true)

        val barColor = if (intent?.hasExtra(CustomTabsIntent.EXTRA_TOOLBAR_COLOR) == true) {
            intent.getIntExtra(CustomTabsIntent.EXTRA_TOOLBAR_COLOR, Color.parseColor("#0F1320"))
        } else {
            Color.parseColor("#0F1320")
        }
        val isDarkBar = colorLuminance(barColor) < 0.5
        val fgColor = if (isDarkBar) Color.parseColor("#F5F7FF") else Color.parseColor("#12141C")
        val subColor = if (isDarkBar) Color.argb(185, 224, 232, 255) else Color.argb(175, 24, 28, 42)
        val bgCol = if (isDarkBar) Color.parseColor("#0A0C16") else Color.parseColor("#F4F6FB")
        runCatching {
            @Suppress("DEPRECATION")
            window.statusBarColor = barColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = bgCol
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isDarkBar
                isAppearanceLightNavigationBars = !isDarkBar
            }
            AurexSystemBars.applyNormal(window)
        }

        buildLayout(barColor, fgColor, subColor, isDarkBar)
        configureWebView()
        webView.loadUrl(initialUrl)
    }

    private fun unwrapBounceUrl(url: String): String {
        return runCatching {
            val u = Uri.parse(url)
            val host = u.host.orEmpty().lowercase(Locale.US)
            val target = when {
                host == "l.facebook.com" || host == "lm.facebook.com" || host == "l.instagram.com" -> u.getQueryParameter("u")
                host == "www.google.com" && u.path == "/url" -> u.getQueryParameter("q") ?: u.getQueryParameter("url")
                host == "www.youtube.com" && u.path == "/redirect" -> u.getQueryParameter("q")
                host == "out.reddit.com" -> u.getQueryParameter("url")
                host.endsWith("safelinks.protection.outlook.com") -> u.getQueryParameter("url")
                else -> null
            }
            if (!target.isNullOrBlank() && (target.startsWith("http://") || target.startsWith("https://"))) target else url
        }.getOrDefault(url)
    }

    private fun colorLuminance(c: Int): Double {
        val r = Color.red(c) / 255.0
        val g = Color.green(c) / 255.0
        val b = Color.blue(c) / 255.0
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun buildLayout(barColor: Int, fgColor: Int, subColor: Int, isDarkBar: Boolean) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (isDarkBar) Color.parseColor("#0A0C16") else Color.parseColor("#F4F6FB"))
        }

        // Apple Liquid Glass Floating Pill Header Bar
        val headerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(10), dp(8), dp(10), dp(6))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(if (isDarkBar) Color.argb(46, 255, 255, 255) else Color.argb(28, 0, 0, 0))
                setStroke(1, if (isDarkBar) Color.argb(52, 255, 255, 255) else Color.argb(36, 0, 0, 0))
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        fun iconBtn(symbol: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = symbol
            setTextColor(fgColor)
            textSize = 16.5f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(26, Color.red(fgColor), Color.green(fgColor), Color.blue(fgColor)))
            }
            setOnClickListener { onClick() }
        }

        header.addView(iconBtn("✕") { finish() }, LinearLayout.LayoutParams(dp(34), dp(34)))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            setOnClickListener { copyCurrentUrl() }
            setOnLongClickListener { copyCurrentUrl(); true }
        }
        titleText = TextView(this).apply {
            text = Uri.parse(currentUrl).host.orEmpty().removePrefix("www.").ifBlank { "Aurex Instant" }
            setTextColor(fgColor)
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        hostText = TextView(this).apply {
            text = (if (currentUrl.startsWith("https://")) "🔒 " else "") +
                currentUrl.removePrefix("https://").removePrefix("http://")
            setTextColor(subColor)
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(titleText)
        titleCol.addView(hostText)
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(iconBtn("⤴") { shareCurrentUrl() }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(6) })

        val openPill = TextView(this).apply {
            text = "Aurex ↗"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#0A84FF"))
            }
            setOnClickListener { openInAurexBrowser() }
        }
        header.addView(openPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))

        headerWrap.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(headerWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 15
        }
        root.addView(progressBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2)))

        webView = CustomTabWebViewPool.acquire(this)
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        // Android 15 (targetSdk 35) edge-to-edge inset clearance so status bar / cutout
        // never clips the floating header pill and nav bar / IME never clips page content.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            headerWrap.setPadding(
                dp(10) + sys.left,
                dp(8) + sys.top,
                dp(10) + sys.right,
                dp(6)
            )
            root.setPadding(0, 0, 0, maxOf(sys.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun configureWebView() {
        val pkgVer = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        } else null
        val fullVer = pkgVer?.takeIf { it.contains('.') } ?: "136.0.0.0"
        val major = fullVer.substringBefore('.').takeIf { it.toIntOrNull() in 80..400 } ?: "136"

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= 23) offscreenPreRaster = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
            (webView as? AurexWebView)?.applyPreferredColorScheme(darkWebEnabled)
            if (Build.VERSION.SDK_INT >= 33 && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                @Suppress("DEPRECATION") WebSettingsCompat.setForceDark(webView.settings, WebSettingsCompat.FORCE_DARK_OFF)
            }
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun cfg(host: String?): String {
                    val h = host.orEmpty()
                    if (AurexAdBlocker.isHandsOffHost(h)) return "{\"on\":false,\"light\":false,\"nativeDark\":false}"
                    return "{\"on\":$darkWebEnabled,\"light\":${!darkWebEnabled},\"nativeDark\":${darkWebEnabled && AurexLiteDark.isNativeHost(h)}}"
                }
            }, "AurexDark")
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun css(host: String?): String = AurexDistractionCache.cssFor(applicationContext, host, false)
            }, "AurexHide")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val boot = "if(!${AurexAdBlocker.HANDS_OFF_FRAME_JS}){\n${AurexAdBlocker.GPC_JS}\n;\n${AurexAdBlocker.ANTI_ADBLOCK_JS}\n;\n${AurexAdBlocker.YT_PRUNE_JS}\n;\n${AurexAdBlocker.genericScript()}\n;\n${AurexDistractionCache.BOOT_JS}\n}"
                WebViewCompat.addDocumentStartJavaScript(webView, boot, setOf("*"))
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val brands = listOf(
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(major).setFullVersion(fullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(major).setFullVersion(fullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Not(A:Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
                )
                val meta = UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(fullVer)
                    .setMobile(true)
                    .setPlatform("Android")
                    .setPlatformVersion("${Build.VERSION.RELEASE}.0.0")
                    .build()
                WebSettingsCompat.setUserAgentMetadata(webView.settings, meta)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress >= 99) View.GONE else View.VISIBLE
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) titleText.text = title
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (filePathCallback == null) return false
                fileChooserCb?.onReceiveValue(null)
                fileChooserCb = filePathCallback
                val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return runCatching {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(i, "Choose file"), 9501)
                    true
                }.getOrDefault(false)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || callback == null) return
                exitFullscreen()
                val box = FrameLayout(this@AurexCustomTabActivity).apply {
                    setBackgroundColor(Color.BLACK)
                    addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                (window.decorView as? ViewGroup)?.addView(
                    box,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
                fullscreenContainer = box
                fullscreenCallback = callback
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                AurexSystemBars.applyImmersive(window)
            }

            override fun onHideCustomView() {
                exitFullscreen()
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val req = request ?: return null
                val url = req.url?.toString() ?: return null
                val reqHost = req.url?.host.orEmpty()
                val hdrs = req.requestHeaders
                val accept = hdrs?.get("Accept") ?: hdrs?.get("accept")
                if (adblockEnabled && !req.isForMainFrame && AurexAdBlocker.shouldBlock(url, reqHost, currentPageHost, accept, hdrs)) {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", corsHeaders, ByteArrayInputStream(emptyBytes))
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                val scheme = u.scheme?.lowercase(Locale.US) ?: return false
                if (scheme == "http" || scheme == "https") {
                    val raw = u.toString()
                    val unwrapped = unwrapBounceUrl(raw)
                    if (unwrapped != raw && request.isForMainFrame) {
                        view?.loadUrl(unwrapped)
                        return true
                    }
                    if (httpsOnlyEnabled && request.isForMainFrame && scheme == "http") {
                        view?.loadUrl("https://" + raw.removePrefix("http://"))
                        return true
                    }
                    return false
                }
                if (AurexAdBlocker.isSafeAppScheme(scheme)) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                }
                return true
            }

            private fun injectPageEnhancements(view: WebView?, url: String?) {
                val wv = view ?: return
                val host = runCatching { Uri.parse(url.orEmpty()).host }.getOrNull()
                if (AurexAdBlocker.isHandsOffHost(host)) return
                val applyLite = darkWebEnabled && !AurexLiteDark.isNativeHost(host)
                wv.evaluateJavascript(AurexLiteDark.standaloneCssJs(getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE), host, applyLite), null)
                if (!AurexAdBlocker.isFpExemptHost(host)) {
                    wv.evaluateJavascript(AurexAdBlocker.FINGERPRINT_SHIELD_JS, null)
                    wv.evaluateJavascript(AurexAdBlocker.WEBRTC_SHIELD_JS, null)
                }
                if (autoDismissCookies) {
                    wv.evaluateJavascript(COOKIE_BANNER_DISMISS_JS, null)
                }
                if (adblockEnabled) {
                    AurexAdBlocker.hostCosmeticJs(host)?.let { wv.evaluateJavascript(it, null) }
                    val hLow = host.orEmpty().lowercase(Locale.US)
                    if (hLow == "youtu.be" || hLow == "youtube.com" || hLow.endsWith(".youtube.com")) wv.evaluateJavascript(AurexAdBlocker.YT_CLEAN_JS, null)
                    val css = AurexAdBlocker.cosmeticCssForHost(host)
                    if (css.isNotEmpty()) {
                        val quoted = JSONObject.quote(css)
                        view?.evaluateJavascript(
                            "(function(){try{var st=document.getElementById('__axCosmetic');if(!st){st=document.createElement('style');st.id='__axCosmetic';(document.head||document.documentElement).appendChild(st);}st.textContent=$quoted;}catch(e){}})()",
                            null
                        )
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                injectPageEnhancements(view, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.NAVIGATION_FINISHED)
                val u = url.orEmpty()
                if (u.isNotEmpty()) {
                    currentUrl = u
                    val rawHost = runCatching { Uri.parse(u).host }.getOrNull().orEmpty()
                    currentPageHost = rawHost
                    val h = rawHost.removePrefix("www.")
                    hostText.text = (if (u.startsWith("https://")) "🔒 " else "") + h.ifBlank { u }
                    injectPageEnhancements(view, u)
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= 26) detail?.didCrash() == true else false
                AurexCrashVault.recordRendererGone("CustomTab", crashed, currentPageHost)
                runCatching {
                    (view?.parent as? ViewGroup)?.removeView(view)
                    view?.destroy()
                }
                if (!isFinishing && !isDestroyed) {
                    runCatching { recreate() }.onFailure { finish() }
                }
                return true
            }
        }
    }

    private fun copyCurrentUrl() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("URL", currentUrl))
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
    }

    private fun shareCurrentUrl() {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, currentUrl)
        }
        runCatching { startActivity(Intent.createChooser(i, "Share")) }
    }

    private fun openInAurexBrowser() {
        val i = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(currentUrl)
            putExtra("aurex_open_full", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(i) }
        finish()
    }

    private fun exitFullscreen() {
        fullscreenContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        fullscreenContainer = null
        runCatching { fullscreenCallback?.onCustomViewHidden() }
        fullscreenCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        AurexSystemBars.applyNormal(window)
    }

    override fun setRequestedOrientation(requestedOrientation: Int) {
        val normalized = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> requestedOrientation
        }
        val wantsLandscape = normalized == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            normalized == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        if (wantsLandscape && fullscreenContainer == null) return
        super.setRequestedOrientation(normalized)
    }

    override fun onResume() {
        super.onResume()
        if (fullscreenContainer == null) AurexSystemBars.applyNormal(window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && fullscreenContainer == null) AurexSystemBars.applyNormal(window)
    }

    private fun handleBackNavigation() {
        if (fullscreenContainer != null) {
            exitFullscreen()
            return
        }
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
            return
        }
        finish()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleBackNavigation()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 9501) {
            val cb = fileChooserCb
            fileChooserCb = null
            val uri = if (resultCode == RESULT_OK) data?.data else null
            cb?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onStart() {
        super.onStart()
        CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.TAB_SHOWN)
    }

    override fun onStop() {
        CustomTabsSessionRegistry.notify(intent, CustomTabsCallback.TAB_HIDDEN)
        runCatching { CookieManager.getInstance().flush() }
        super.onStop()
    }

    override fun onDestroy() {
        fileChooserCb?.onReceiveValue(null)
        fileChooserCb = null
        runCatching {
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        CustomTabWebViewPool.prewarm(applicationContext)
        super.onDestroy()
    }

    companion object {
        private const val COOKIE_BANNER_DISMISS_JS = """(function(){try{
if(window.__axCookieDismissed)return;window.__axCookieDismissed=1;
var sels=['#onetrust-reject-all-handler','.ot-pc-refuse-all-handler','#CybotCookiebotDialogBodyButtonDecline','#didomi-notice-disagree-button','button[data-testid="reject-all"]','button[aria-label*="Reject" i]','button[aria-label*="Decline" i]','.qc-cmp2-summary-buttons button:first-child','.cmplz-deny','.cc-deny'];
function tryClick(){
 for(var i=0;i<sels.length;i++){
  var b=document.querySelector(sels[i]);
  if(b&&b.offsetParent!==null){b.click();return true;}
 }
 return false;
}
if(!tryClick()){setTimeout(tryClick,700);setTimeout(tryClick,1800);}
}catch(e){}})();"""
    }
}
