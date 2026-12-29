package com.aurex.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Looper
import android.os.Message
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.View
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What kind of stream the sniffer found. */
enum class AurexStreamKind { MP4, M4V, WEBM, HLS, DASH, AUDIO, FILE, BLOB }

/**
 * A video the page is playing / loading, ready to be handed to the downloader.
 *
 *  - [url]      the real stream URL, or the raw blob: URL for [AurexStreamKind.BLOB].
 *  - [pageUrl]  canonical page URL (hash + tracking params stripped). For a blob this is the
 *               extraction target, because a blob: link can never be fetched on its own.
 *  - [cookie]   CookieManager cookies for the download target (page URL for a blob).
 */
data class AurexDetectedStream(
    val url: String,
    val kind: AurexStreamKind,
    val pageUrl: String,
    val title: String,
    val cookie: String?,
    val userAgent: String,
    val referer: String,
    val sizeBytes: Long = -1L
) {
    val isBlob: Boolean get() = kind == AurexStreamKind.BLOB
}

/**
 * AurexWebView – custom WebView that stops Chromium from throttling CPU timers,
 * video decoding, and audio scheduling whenever the Activity is backgrounded,
 * minimised, or in Picture-in-Picture mode.
 *
 * Key overrides:
 *  - [onWindowVisibilityChanged] → always passes VISIBLE to super while background
 *    media is active, so Chromium's renderer never enters its "backgrounded" low-power
 *    state.
 *  - [onWindowFocusChanged] → always passes true to super while background media is
 *    active, stopping focus-loss JS-timer throttling.
 *
 * Both flags are gated on [backgroundMediaActive] so the behaviour is only applied
 * when the user has actually started playing something; idle tabs continue to behave
 * normally.
 *
 * Play / pause control
 * --------------------
 * YouTube's own player API (#movie_player.getPlayerState / pauseVideo / playVideo) is always
 * targeted first, the plain <video> element is only the fallback. The real playback state is
 * pushed back to Kotlin immediately through [PipBridge.onState] (from <video> events, from
 * YouTube's onStateChange, right after every toggle and from a 1.5 s re-sync), so the PiP
 * buttons and the browser's own play/pause icons never drift apart. Listen with
 * [onMediaStateChanged] / read [isMediaPlaying].
 *
 * Universal video stream sniffer
 * ------------------------------
 * Streams (.mp4 .m4v .webm .m3u8 .mpd) are detected two ways, both off the render path:
 *  1. Network: every WebViewClient.shouldInterceptRequest call is checked with a pure string
 *     test; only a match is handed to a background thread. [setWebViewClient] is overridden so
 *     the page's own client is wrapped transparently (every callback is forwarded unchanged).
 *     [sniffRequest] is also public in case a client wants to call it directly.
 *  2. DOM: a MutationObserver + media-event listener finds <video>/<source> elements and
 *     resource-timing entries. A blob: video is reported together with the canonical page URL,
 *     title and user agent; cookies are attached on the Kotlin side.
 * Clips under 200 KB and known ad / tracker hosts are dropped. Results arrive on the main
 * thread through [onStreamDetected] and are kept in [detectedStreams].
 */
private val WV_TOKEN_RX = Regex(""";\s*wv\b""", RegexOption.IGNORE_CASE)
private val BUILD_TOKEN_RX = Regex("""\s+Build/[^;)]+""", RegexOption.IGNORE_CASE)
private val VERSION_TOKEN_RX = Regex("""\bVersion/\d+(?:\.\d+)*\s+""", RegexOption.IGNORE_CASE)
private val CHROME_VER_RX = Regex("""\bChrome/(\d+)(?:\.\d+){0,3}""", RegexOption.IGNORE_CASE)
private val MULTI_SPACE_RX = Regex("""\s{2,}""")

/**
 * Produces the exact standard Reduced User-Agent used by real Google Chrome on Android 14–17:
 * `Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/<major>.0.0.0 Mobile Safari/537.36`
 * Eliminates BOTH WebView markers (`; wv`, `Version/4.0`, device model) AND legacy Android 16/17 UA parser rejections.
 */
internal fun sanitizeChromeUa(raw: String): String {
    if (raw.isBlank()) return raw
    val major = CHROME_VER_RX.find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 80..400 }
    if (major != null) {
        val isMobile = raw.contains("Mobile", ignoreCase = true) || raw.contains("Android", ignoreCase = true)
        return if (isMobile) {
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
        } else {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        }
    }
    return raw
        .replace(WV_TOKEN_RX, "")
        .replace(BUILD_TOKEN_RX, "")
        .replace(VERSION_TOKEN_RX, "")
        .replace(MULTI_SPACE_RX, " ")
        .trim()
}

/** Enables WebAuthn / Passkeys in Android WebView via Credential Manager (2 = BROWSER mode, R8-safe, zero reflection). */
@SuppressLint("WrongConstant")
internal fun enableWebAuthnPasskeys(ws: WebSettings) {
    runCatching {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            WebSettingsCompat.setWebAuthenticationSupport(ws, 2)
        }
    }
}

/**
 * ContextThemeWrapper for [AurexWebView] that decouples Chromium WebView's
 * `@media (prefers-color-scheme: dark/light)` evaluation from the Activity's
 * dark [NormalTheme] (`android:isLightTheme=false`) and the Android OS system
 * dark mode (`UI_MODE_NIGHT_YES`).
 *
 * Preserves the Activity as [baseContext] so `<select>` dialogs, Autofill, and
 * IME window tokens continue to work normally.
 */
internal class AurexWebViewThemeContext(
    base: Context,
    initialDark: Boolean = false
) : ContextThemeWrapper(
    base,
    if (initialDark) android.R.style.Theme_DeviceDefault_NoActionBar
    else android.R.style.Theme_DeviceDefault_Light_NoActionBar
) {
    @Volatile
    private var darkMode: Boolean = initialDark
    val isDarkMode: Boolean get() = darkMode
    private var cachedResources: Resources? = null
    private var cachedBaseUiMode: Int = Int.MIN_VALUE
    private var cachedOrientation: Int = Int.MIN_VALUE
    private var cachedDensityDpi: Int = Int.MIN_VALUE
    private var cachedFontScale: Float = -1f

    fun applyNightBits(src: Configuration): Configuration {
        val cfg = Configuration(src)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (darkMode) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        return cfg
    }

    override fun getResources(): Resources {
        val baseCfg = baseContext.resources.configuration
        val existing = cachedResources
        if (existing != null &&
            cachedBaseUiMode == baseCfg.uiMode &&
            cachedOrientation == baseCfg.orientation &&
            cachedDensityDpi == baseCfg.densityDpi &&
            cachedFontScale == baseCfg.fontScale
        ) {
            return existing
        }
        val cfg = applyNightBits(baseCfg)
        cachedBaseUiMode = baseCfg.uiMode
        cachedOrientation = baseCfg.orientation
        cachedDensityDpi = baseCfg.densityDpi
        cachedFontScale = baseCfg.fontScale
        val res = baseContext.createConfigurationContext(cfg).resources
        cachedResources = res
        return res
    }

    fun setDarkMode(dark: Boolean): Configuration {
        darkMode = dark
        setTheme(
            if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar
        )
        val baseCfg = baseContext.resources.configuration
        val cfg = applyNightBits(baseCfg)
        cachedBaseUiMode = baseCfg.uiMode
        cachedOrientation = baseCfg.orientation
        cachedDensityDpi = baseCfg.densityDpi
        cachedFontScale = baseCfg.fontScale
        cachedResources = baseContext.createConfigurationContext(cfg).resources
        return cfg
    }

    companion object {
        fun wrap(context: Context): AurexWebViewThemeContext {
            if (context is AurexWebViewThemeContext) return context
            val initialDark = runCatching {
                context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                    .getBoolean("flutter.darkWeb", true)
            }.getOrDefault(true)
            return AurexWebViewThemeContext(context, initialDark)
        }
    }
}

class AurexWebView(context: Context) : WebView(AurexWebViewThemeContext.wrap(context)) {

    private val themeContext: AurexWebViewThemeContext?
        get() = context as? AurexWebViewThemeContext
    private var appliedPreferredDark: Boolean? = null

    /**
     * Switches Chromium WebView's native `prefers-color-scheme` media feature
     * (`isLightTheme` + `UI_MODE_NIGHT_YES/NO`) to match Aurex's website dark
     * mode setting, covering same-origin and cross-origin stylesheets alike.
     * No-ops when already in the requested mode to avoid mid-load layout/style invalidation.
     */
    fun applyPreferredColorScheme(dark: Boolean) {
        val tc = themeContext ?: return
        val current = appliedPreferredDark ?: tc.isDarkMode
        if (appliedPreferredDark != null && current == dark) return
        appliedPreferredDark = dark
        val changed = tc.isDarkMode != dark
        val cfg = tc.setDarkMode(dark)
        if (changed) {
            runCatching { dispatchConfigurationChanged(cfg) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        val adjusted = if (newConfig != null) {
            themeContext?.applyNightBits(newConfig) ?: newConfig
        } else {
            null
        }
        super.onConfigurationChanged(adjusted)
    }

    /**
     * Set to true whenever background / PiP media playback should run unthrottled.
     * BrowserState sets this via [setBackgroundMediaActive] from the main thread
     * whenever the video state changes.
     */
    @Volatile
    var backgroundMediaActive: Boolean = false
    /** True during System PiP / Audio-only mode: skips stream sniffing & relaxes JS polling to save battery. */
    @Volatile var pipLowPower: Boolean = false

    /** Called on webpage scroll/load; `settleOnly = true` during active scroll for zero main-thread stutter. */
    @Volatile
    var onBackdropDirty: ((settleOnly: Boolean) -> Unit)? = null

    fun notifyBackdropDirty() {
        onBackdropDirty?.invoke(false)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt || l != oldl) {
            onBackdropDirty?.invoke(true)
        }
    }

    private var lastImeEnterAtMs: Long = 0L

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun performEditorAction(editorAction: Int): Boolean {
                val handled = super.performEditorAction(editorAction)
                if (editorAction == EditorInfo.IME_ACTION_GO ||
                    editorAction == EditorInfo.IME_ACTION_SEARCH ||
                    editorAction == EditorInfo.IME_ACTION_SEND ||
                    editorAction == EditorInfo.IME_ACTION_DONE ||
                    editorAction == EditorInfo.IME_ACTION_NEXT ||
                    editorAction == EditorInfo.IME_ACTION_UNSPECIFIED
                ) {
                    scheduleImeEnterFallback()
                }
                return handled
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                val handled = super.sendKeyEvent(event)
                if (event.action == KeyEvent.ACTION_UP &&
                    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                ) {
                    scheduleImeEnterFallback()
                }
                return handled
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP &&
            (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            scheduleImeEnterFallback()
        }
        return handled
    }

    private fun scheduleImeEnterFallback() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastImeEnterAtMs < 280L) return
        lastImeEnterAtMs = now
        post {
            val urlBefore = runCatching { url.orEmpty() }.getOrDefault("")
            postDelayed({
                runCatching {
                    if (url.orEmpty() != urlBefore) return@runCatching
                    evaluateJavascript(
                        """(function(){
                          try {
                            var el = document.activeElement;
                            if (!el || el === document.body || el === document.documentElement) return;
                            var tag = (el.tagName || '').toUpperCase();
                            var isEditable = tag === 'INPUT' || tag === 'TEXTAREA' || el.isContentEditable;
                            if (!isEditable) return;
                            var hint = (el.getAttribute('enterkeyhint') || '').toLowerCase();
                            var isMulti = (tag === 'TEXTAREA' || el.isContentEditable) && hint !== 'go' && hint !== 'search' && hint !== 'send';
                            if (isMulti) return;
                            var val = (tag === 'INPUT' || tag === 'TEXTAREA') ? (el.value || '') : (el.textContent || '');
                            if (!val.trim()) return;
                            var evInit = {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true, cancelable:true};
                            var kd = new KeyboardEvent('keydown', evInit);
                            var kp = new KeyboardEvent('keypress', evInit);
                            var ku = new KeyboardEvent('keyup', evInit);
                            var notCancelled = el.dispatchEvent(kd);
                            el.dispatchEvent(kp);
                            el.dispatchEvent(ku);
                            if (!notCancelled) return;
                            var badBtn = /voice|mic|microphone|clear|close|back|cancel|dismiss|camera|lens|image|scan|delete/i;
                            function isSafeSubmit(b) {
                              if (!b || b.disabled) return false;
                              var lbl = ((b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '') + ' ' + (b.className || '')).toLowerCase();
                              if (badBtn.test(lbl)) return false;
                              return true;
                            }
                            var form = el.form || (el.closest ? el.closest('form') : null);
                            if (form) {
                              var fbtn = form.querySelector('button[type="submit"],input[type="submit"]');
                              if (fbtn && isSafeSubmit(fbtn)) { fbtn.click(); return; }
                              if (typeof form.requestSubmit === 'function') { form.requestSubmit(); return; }
                              form.submit();
                              return;
                            }
                            var scope = el.parentElement ? (el.parentElement.parentElement || el.parentElement) : document;
                            var cands = scope.querySelectorAll('button[type="submit"],input[type="submit"],button[aria-label],button[title]');
                            for (var i = 0; i < cands.length; i++) {
                              var b = cands[i];
                              if (!isSafeSubmit(b)) continue;
                              var t = ((b.type || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '')).toLowerCase();
                              if (t.indexOf('submit') >= 0 || /\b(search|go|send)\b/.test(t)) {
                                b.click();
                                return;
                              }
                            }
                          } catch(e) {}
                        })();""",
                        null
                    )
                }
            }, 110L)
        }
    }


    // ------------------------------------------------------------------------------------
    // Stream sniffer state (declared before the init blocks that use it)
    // ------------------------------------------------------------------------------------

    /** Called on the main thread whenever a new downloadable stream is found. */
    @Volatile
    var onStreamDetected: ((AurexDetectedStream) -> Unit)? = null

    @Volatile private var cachedPageUrl: String = ""
    @Volatile private var cachedTitle: String = ""
    @Volatile private var cachedUa: String = ""
    @Volatile private var userClient: WebViewClient? = null

    private val seenKeys = ConcurrentHashMap<String, Boolean>()
    private val detected = ArrayList<AurexDetectedStream>()

    // ------------------------------------------------------------------------------------
    // Our JS bridges (window.AurexMedia, AurexPipBridge ...) are invisible to Instagram.
    // addJavascriptInterface puts a named object on window of EVERY page, scripts or not, and any
    // page can list window's properties. Instagram therefore gets a page without them. Android applies
    // add / remove at the next document load, so this is synced right before each navigation.
    // (Declared before the init blocks that register the bridges.)
    // ------------------------------------------------------------------------------------
    private val bridges = LinkedHashMap<String, Any>()
    @Volatile private var bridgesExposed = true

    override fun addJavascriptInterface(obj: Any, name: String) {
        bridges[name] = obj
        if (bridgesExposed) super.addJavascriptInterface(obj, name)
    }

    // ------------------------------------------------------------------------------------
    // User agent. The "desktop site" switch swaps in a Linux-desktop user agent. On a phone that is a lie
    // that does not add up (touch screen, mobile client hints, phone screen size), and Instagram checks exactly
    // that kind of mismatch on a signed-in account. So Instagram always gets the phone's own WebView agent;
    // every other site gets what the user chose. Synced together with the bridges, before each navigation.
    // ------------------------------------------------------------------------------------
    /** True native mobile Android WebView UA string (kept strictly for hands-off Meta/Instagram sessions). */
    private val rawMobileUa: String =
        runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { settings.userAgentString }.getOrNull().orEmpty()

    /**
     * Standard Chrome-for-Android mobile UA: strips Android WebView markers (`; wv`, `Version/4.0 `, `Build/...`)
     * so embedded video players never reject Aurex with "This player isn't supported in this browser".
     */
    private val chromeMobileUa: String = sanitizeChromeUa(rawMobileUa)

    /** Original mobile Chromium Client Hints, captured eagerly before any override. */
    private val rawMobileMeta: UserAgentMetadata? =
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                WebSettingsCompat.getUserAgentMetadata(settings)
            } else null
        }.getOrNull()

    private val chromiumFullVersion: String by lazy {
        val fromPkg = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        } else null
        val fromUa = Regex("""\bChrome/(\d+\.\d+\.\d+\.\d+)""").find(rawMobileUa)?.groupValues?.get(1)
        val raw = fromPkg?.takeIf { it.contains('.') } ?: fromUa ?: "136.0.0.0"
        raw.trim()
    }

    private val chromiumMajorVersion: String by lazy {
        chromiumFullVersion.substringBefore('.').takeIf { it.toIntOrNull() in 80..400 } ?: "136"
    }

    /**
     * Always constructs a complete 3-brand Chrome `Sec-CH-UA` list (`Chromium` + `Google Chrome` + `Not(A:Brand`),
     * even on Android 16/17 WebView where `getUserAgentMetadata().brandVersionList` is empty or omits "Google Chrome".
     */
    private fun chromeBrandList(base: UserAgentMetadata?): List<UserAgentMetadata.BrandVersion> {
        val maj = chromiumMajorVersion
        val full = chromiumFullVersion
        val srcList = base?.brandVersionList.orEmpty()
        val mapped = srcList.map { bv ->
            if (bv.brand.contains("WebView", ignoreCase = true)) {
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(bv.majorVersion.ifBlank { maj })
                    .setFullVersion(bv.fullVersion.ifBlank { full })
                    .build()
            } else {
                bv
            }
        }.toMutableList()
        if (mapped.none { it.brand.equals("Google Chrome", ignoreCase = true) }) {
            mapped.add(
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(maj)
                    .setFullVersion(full)
                    .build()
            )
        }
        if (mapped.none { it.brand.equals("Chromium", ignoreCase = true) }) {
            mapped.add(
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium")
                    .setMajorVersion(maj)
                    .setFullVersion(full)
                    .build()
            )
        }
        if (mapped.size < 3) {
            mapped.add(
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Not(A:Brand")
                    .setMajorVersion("24")
                    .setFullVersion("24.0.0.0")
                    .build()
            )
        }
        return mapped
    }

    /** Clean Mobile Chrome Client Hints (Sec-CH-UA: "Google Chrome", Sec-CH-UA-Mobile: ?1, Platform: Android). */
    private val chromeMobileMeta: UserAgentMetadata? by lazy {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return@runCatching null
            val base = rawMobileMeta
            val b = if (base != null) UserAgentMetadata.Builder(base) else UserAgentMetadata.Builder()
            b.setBrandVersionList(chromeBrandList(base))
                .setFullVersion(chromiumFullVersion)
                .setMobile(true)
                .setPlatform("Android")
                .setPlatformVersion("${Build.VERSION.RELEASE}.0.0")
                .build()
        }.getOrNull()
    }

    /** Desktop Chrome Client Hints (Sec-CH-UA: "Google Chrome", Sec-CH-UA-Mobile: ?0, Platform: Windows x86_64). */
    private val desktopUaMeta: UserAgentMetadata? by lazy {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return@runCatching null
            val base = rawMobileMeta
            val b = if (base != null) UserAgentMetadata.Builder(base) else UserAgentMetadata.Builder()
            val brands = chromeBrandList(base)
            if (brands.isNotEmpty()) b.setBrandVersionList(brands)
            b.setMobile(false)
                .setPlatform("Windows")
                .setPlatformVersion("15.0.0")
                .setArchitecture("x86")
                .setModel("")
                .setBitness(64)
                .setWow64(false)
                .build()
        }.getOrNull()
    }

    @Volatile private var wantedUa: String? = null
    @Volatile private var wantedUaAllowHandsOff: Boolean = false
    @Volatile private var wantedUaIsDesktop: Boolean = false
    @Volatile private var wantedUaIsChrome: Boolean = true
    // -1 = unset, 1 = Chrome Mobile (default), 2 = Custom / Desktop / Non-Chrome UA override
    private var appliedUaMode: Int = -1
    private var appliedUaString: String = ""

    /** Minimal Client Hints metadata for non-Chrome UA presets (Safari iOS, Firefox, custom non-Chrome). */
    private fun nonChromeMeta(isMobile: Boolean, platform: String): UserAgentMetadata? = runCatching {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return@runCatching null
        UserAgentMetadata.Builder()
            .setBrandVersionList(emptyList())
            .setMobile(isMobile)
            .setPlatform(platform)
            .build()
    }.getOrNull()

    /** The user agent the user asked for on ordinary sites (null = standard Chrome Mobile). Main thread. */
    fun setPreferredUa(ua: String?) {
        setPreferredUaForUrl(ua, runCatching { url }.getOrNull())
    }

    /** Lightweight per-navigation UA sync: only mutates WebSettings when UA or mode actually changes. */
    fun setPreferredUaForUrl(
        ua: String?,
        targetUrl: String?,
        allowOnHandsOff: Boolean = false,
        isDesktop: Boolean = (ua != null && !ua.contains("Mobile", ignoreCase = true) && !ua.contains("Android", ignoreCase = true)),
        isChrome: Boolean = (ua == null || (ua.contains("Chrome/", ignoreCase = true) && !ua.contains("Firefox/", ignoreCase = true)))
    ) {
        val changed = wantedUa != ua ||
            wantedUaAllowHandsOff != allowOnHandsOff ||
            wantedUaIsDesktop != isDesktop ||
            wantedUaIsChrome != isChrome
        wantedUa = ua
        wantedUaAllowHandsOff = allowOnHandsOff
        wantedUaIsDesktop = isDesktop
        wantedUaIsChrome = isChrome
        applyUaFor(targetUrl ?: runCatching { url }.getOrNull(), force = changed)
    }

    /**
     * Applies Chrome Mobile (mode 1) or user-selected UA override (mode 2).
     * When all mobile sites share the exact same standard Chrome-for-Android UA & Client Hints,
     * normal mobile browsing never mutates `settings.userAgentString` mid-load.
     */
    private fun applyUaFor(target: String?, force: Boolean = false): Boolean {
        val handsOff = isHandsOffHost(target)
        val useOverride = wantedUa != null && (!handsOff || wantedUaAllowHandsOff)
        val nextMode = if (useOverride) 2 else 1
        val nextUa = (if (useOverride) wantedUa else chromeMobileUa).orEmpty()
        val prevMode = appliedUaMode
        if (!force && nextMode == prevMode && appliedUaString == nextUa) return false
        appliedUaMode = nextMode
        appliedUaString = nextUa
        var mutated = false
        runCatching {
            if (nextUa.isNotBlank() && settings.userAgentString != nextUa) {
                settings.userAgentString = nextUa
                cachedUa = nextUa
                mutated = true
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val meta = when {
                    !useOverride -> chromeMobileMeta
                    wantedUaIsChrome && wantedUaIsDesktop -> desktopUaMeta
                    wantedUaIsChrome -> chromeMobileMeta
                    else -> {
                        val isIos = nextUa.contains("iPhone", ignoreCase = true) || nextUa.contains("iPad", ignoreCase = true)
                        val plat = when {
                            isIos -> "iOS"
                            wantedUaIsDesktop -> "Windows"
                            else -> "Android"
                        }
                        nonChromeMeta(!wantedUaIsDesktop, plat)
                    }
                }
                if (meta != null && (mutated || nextMode != prevMode || force)) {
                    WebSettingsCompat.setUserAgentMetadata(settings, meta)
                }
            }
            if (prevMode == 2 && nextMode != 2) {
                // Reset desktop zoom scale only when leaving Desktop / override mode
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                setInitialScale(0)
            }
        }
        return mutated
    }

    /** Proactively strips all Aurex JS bridges (except passive AurexHide) before a child popup window (`onCreateWindow`) loads a social host. */
    fun hideBridgesBeforeLoad() {
        if (!bridgesExposed) return
        bridgesExposed = false
        for (name in bridges.keys) {
            if (name == "AurexHide") continue
            super.removeJavascriptInterface(name)
        }
    }

    /** Toggles JS bridges for hands-off social hosts ONLY (never mutates User-Agent or triggers a Chromium reload). */
    private fun syncBridgesOnly(target: String?) {
        if (target.isNullOrEmpty() || !target.startsWith("http", ignoreCase = true)) return
        val expose = !isHandsOffHost(target)
        if (expose == bridgesExposed) return
        bridgesExposed = expose
        for ((name, obj) in bridges) {
            if (name == "AurexHide") continue
            if (expose) super.addJavascriptInterface(obj, name) else super.removeJavascriptInterface(name)
        }
    }

    /** Back / forward never call loadUrl: sync JS bridges for the destination history item without touching UA. */
    private fun syncForHistory(delta: Int) {
        runCatching {
            val list = copyBackForwardList()
            list.getItemAtIndex(list.currentIndex + delta)?.url?.let { syncBridgesOnly(it) }
        }
    }

    override fun goBack() {
        syncForHistory(-1)
        super.goBack()
    }

    override fun goForward() {
        syncForHistory(1)
        super.goForward()
    }

    override fun goBackOrForward(steps: Int) {
        syncForHistory(steps)
        super.goBackOrForward(steps)
    }

    /** Main thread. Syncs UA (only if Mobile <-> Desktop changed) and JS bridges before an explicit `loadUrl`. */
    fun syncBridgesFor(target: String?) {
        if (target.isNullOrEmpty() || !target.startsWith("http", ignoreCase = true)) return
        applyUaFor(target)
        syncBridgesOnly(target)
    }

    override fun loadUrl(url: String) {
        syncBridgesFor(url)
        super.loadUrl(url)
    }

    override fun loadUrl(url: String, additionalHttpHeaders: Map<String, String>) {
        syncBridgesFor(url)
        super.loadUrl(url, additionalHttpHeaders)
    }

    /**
     * The single choke point for EVERY script Aurex runs inside a page (theme colour, adult scan, dark mode,
     * PiP / media controls, notification polling, screenshots ...). On Instagram none of them may run: the page
     * is the account's live session. The caller still gets an answer ("null": what a script that returns
     * nothing gives), so nothing waits forever.
     */
    override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
        if (isHandsOffHost(url)) {
            if (resultCallback != null) post { resultCallback.onReceiveValue("null") }
            return
        }
        super.evaluateJavascript(script, resultCallback)
    }

    /**
     * False while "Video download" is off: no request is checked, the DOM sniffer is not installed
     * in new pages and the bridge ignores whatever an already loaded page still sends. Nothing is
     * queued, probed or kept in memory.
     */
    @Volatile
    var enableLegacyBootstrap: Boolean = false

    @Volatile
    var sniffEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) clearDetected()
        }

    /** Forgets every stream found so far. */
    fun clearDetected() {
        synchronized(detected) { detected.clear() }
        seenKeys.clear()
    }

    init {
        // No forced layer type: the window is already hardware accelerated, and flipping a WebView
        // between LAYER_TYPE_NONE / HARDWARE re-allocates its render surface (flash, missing icons,
        // dropped video frames). It stays at the default for its whole life.

        // Lock the renderer process at IMPORTANT priority and prevent it from being
        // killed when the activity goes to the background (second arg = false means
        // "do not kill on low memory when unimportant").
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)
        }

        // Required for background audio / video playback: a user gesture has
        // already happened (they pressed play), so the gesture gate must be open.
        settings.apply {
            mediaPlaybackRequiresUserGesture = false
            javaScriptEnabled              = true
            domStorageEnabled              = true
        }
        applyUaFor(null, force = true)
        enableWebAuthnPasskeys(settings)
    }

    /**
     * Chromium monitors window visibility to decide whether to throttle background
     * tasks (timers, decoding workers, audio scheduling). By always reporting VISIBLE
     * to the renderer while [backgroundMediaActive] is true we keep everything running
     * at full speed during PiP and background playback.
     */
    @Volatile private var suppressedWindowHide: Boolean = false
    @Volatile private var reparentingUntilMs: Long = 0L
    @Volatile private var surfaceNeedsRebind: Boolean = false
    @Volatile private var destroyedFlag: Boolean = false
    private var seamlessResumeToken: Int = 0
    private var visualWatchdogGen: Long = 0L
    private var lastSurfaceNudgeAtMs: Long = 0L
    private var nudgingSurfaceNow: Boolean = false
    private var surfaceWatchdogRunnable: Runnable? = null
    private var surfaceEscalationRunnable: Runnable? = null

    /** Protects a live playing WebView during atomic Activity/PiP reparenting so Chromium never sees a hidden bounce. */
    fun armSeamlessReparent(durationMs: Long = 3_800L) {
        val target = android.os.SystemClock.uptimeMillis() + durationMs.coerceIn(800L, 6_000L)
        if (target > reparentingUntilMs) reparentingUntilMs = target
        backgroundMediaActive = true
    }

    private fun isReparentingNow(): Boolean =
        android.os.SystemClock.uptimeMillis() < reparentingUntilMs

    /** Marks that this WebView left the visible foreground so the next foreground attach guarantees a fresh Viz surface commit. */
    fun markSurfaceHidden() {
        surfaceNeedsRebind = true
    }

    private fun cancelSurfaceWatchdogs() {
        surfaceWatchdogRunnable?.let { removeCallbacks(it) }
        surfaceWatchdogRunnable = null
        surfaceEscalationRunnable?.let { removeCallbacks(it) }
        surfaceEscalationRunnable = null
    }

    /**
     * Triggers a safe, non-destructive Chromium compositor commit on Android 16 / Flutter
     * Texture Layer Hybrid Composition (`initSurfaceAndroidView`) without mutating child bounds
     * (`layout(b - 1)`) or faking `onWindowVisibilityChanged(INVISIBLE)` — both of which can
     * desync Flutter's `PlatformViewWrapper` ImageReader buffer queue or tear down Chromium's
     * LayerTreeFrameSink into a permanent black screen.
     */
    private fun nudgeVizCompositorCommit() {
        if (destroyedFlag || !isAttachedToWindow || visibility != View.VISIBLE || isReparentingNow() || pipLowPower) return
        runCatching {
            onResume()
            resumeTimers()
            invalidate()
            postInvalidateOnAnimation()
            evaluateJavascript(
                "(function(){try{requestAnimationFrame(function(){});}catch(e){}})();",
                null
            )
        }
    }

    /**
     * Self-verifying Android 16 / Flutter AndroidViewSurface compositor recovery.
     * Ensures the active WebView actually paints a fresh frame after any tab switch, Offstage toggle,
     * app resume, or visibility/reparent transition without tearing down its surface.
     */
    fun ensureSurfaceRendered(forceRebind: Boolean = false) {
        if (destroyedFlag) return
        runCatching {
            onResume()
            resumeTimers()
            invalidate()
            postInvalidateOnAnimation()
        }
        if (!isAttachedToWindow || visibility != View.VISIBLE || width <= 10 || height <= 10) {
            surfaceNeedsRebind = true
            return
        }

        val now = android.os.SystemClock.uptimeMillis()
        val shouldRebindNow = forceRebind || surfaceNeedsRebind
        cancelSurfaceWatchdogs()
        val gen = ++visualWatchdogGen

        if (shouldRebindNow) {
            surfaceNeedsRebind = false
            if (now - lastSurfaceNudgeAtMs >= 140L) {
                lastSurfaceNudgeAtMs = now
                nudgeVizCompositorCommit()
            }
        }

        // Verify Chromium actually commits a visual frame to the surface; retry safely if stalled.
        var committed = false
        runCatching {
            postVisualStateCallback(gen, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (requestId == visualWatchdogGen) {
                        committed = true
                        cancelSurfaceWatchdogs()
                    }
                }
            })
        }

        val watchdog = Runnable {
            surfaceWatchdogRunnable = null
            if (destroyedFlag || committed || gen != visualWatchdogGen) return@Runnable
            if (!isAttachedToWindow || !isShown) return@Runnable
            lastSurfaceNudgeAtMs = android.os.SystemClock.uptimeMillis()
            runCatching {
                requestLayout()
                nudgeVizCompositorCommit()
            }
        }
        surfaceWatchdogRunnable = watchdog
        postDelayed(watchdog, 260L)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        if (visibility != View.VISIBLE) {
            surfaceNeedsRebind = true
        }
        if ((backgroundMediaActive || isMediaPlaying || isReparentingNow()) && visibility != View.VISIBLE && !isHandsOffHost(url)) {
            super.onVisibilityChanged(changedView, View.VISIBLE)
        } else {
            super.onVisibilityChanged(changedView, visibility)
        }
        if (visibility == View.VISIBLE && !destroyedFlag) {
            postOnAnimation { ensureSurfaceRendered() }
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        val reparenting = isReparentingNow()
        if (visibility != View.VISIBLE) {
            surfaceNeedsRebind = true
        }
        if ((backgroundMediaActive || isMediaPlaying || reparenting) && visibility != View.VISIBLE && !isHandsOffHost(url)) {
            if (!reparenting) suppressedWindowHide = true
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else if (visibility == View.VISIBLE && suppressedWindowHide && !reparenting) {
            suppressedWindowHide = false
            super.onWindowVisibilityChanged(View.VISIBLE)
            if (!isEnabled) isEnabled = true
            requestLayout()
            invalidate()
        } else {
            if (visibility == View.VISIBLE) {
                suppressedWindowHide = false
                if (!isEnabled) isEnabled = true
            }
            super.onWindowVisibilityChanged(visibility)
        }
        if (visibility == View.VISIBLE) {
            kickBootstrap()
            if (!destroyedFlag) postOnAnimation { ensureSurfaceRendered() }
        }
    }

    /** Rebinds Chromium's video surface safely without bouncing INVISIBLE (which can wedge TLHC surfaces on Android 16). */
    fun reattachVideoSurface(forceVisibilityBounce: Boolean = false) {
        suppressedWindowHide = false
        runCatching {
            if (!isEnabled) isEnabled = true
            requestLayout()
            invalidate()
        }
        ensureSurfaceRendered(forceRebind = true)
    }

    /**
     * Keeps HTML5 video playing seamlessly across an atomic WebView reparent (Fullscreen <-> Internal PiP):
     * wakes the renderer immediately without bouncing INVISIBLE, and issues short token-guarded resume nudges
     * in case Chromium's native onDetachedFromWindow() paused the media element asynchronously.
     */
    fun ensureSeamlessPlayAfterAttach(wasPlaying: Boolean, keepPipLayout: Boolean = false) {
        val tok = ++seamlessResumeToken
        suppressedWindowHide = false
        runCatching {
            settings.mediaPlaybackRequiresUserGesture = false
            onResume()
            resumeTimers()
            requestLayout()
            invalidate()
        }
        if (!wasPlaying) return
        backgroundMediaActive = true
        armSeamlessReparent(3_200L)
        armBackgroundTransition(4_800L, forcePlaying = true)
        val enterPart = if (keepPipLayout) "p.enter&&p.enter(true);" else ""
        val resumeJs = "(function(){try{if(window.__aurexExplicitUserPause)return;var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(4800);${enterPart}p.resume&&p.resume();p.revive&&p.revive(false);}var m=window.__axMedia;if(m){var els=document.querySelectorAll('video,audio');for(var i=0;i<els.length;i++){var v=els[i];if(v&&v.paused&&!v.ended&&v.__axWasPlaying){var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});break;}}}}catch(e){}})()"
        runCatching { evaluateJavascript(resumeJs, null) }
        val nudgeJs = "(function(){try{if(window.__aurexExplicitUserPause)return;var p=window.__lqPip;if(p&&p.resume)p.resume();var els=document.querySelectorAll('video,audio');for(var i=0;i<els.length;i++){var v=els[i];if(v&&v.paused&&!v.ended&&v.__axWasPlaying){var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});break;}}}catch(e){}})()"
        for (dMs in longArrayOf(35L, 140L, 360L)) {
            postDelayed({
                if (tok != seamlessResumeToken || !isAttachedToWindow) return@postDelayed
                runCatching {
                    onResume()
                    resumeTimers()
                    evaluateJavascript(nudgeJs, null)
                }
            }, dMs)
        }
    }

    /**
     * When the Activity loses focus (entering PiP, screen-off, etc.) Chromium's
     * focus-loss path can throttle JS timers. Reporting focus = true while media is
     * active prevents that path from firing.
     */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if ((backgroundMediaActive || isMediaPlaying || isReparentingNow()) && !isHandsOffHost(url)) {   // same reasoning as above: Instagram sees real focus
            super.onWindowFocusChanged(true)
        } else {
            super.onWindowFocusChanged(hasWindowFocus)
        }
        syncPipTransition()
    }

    /**
     * Called when the PiP window opens. A forced hardware layer on a WebView is a known cause of
     * "sound plays, picture is black / frozen" once the view is resized into the small window, so the
     * layer is dropped while PiP is open (the window itself is hardware accelerated anyway). The
     * renderer is also told explicitly that it is resumed and visible.
     */
    fun prepareForPip() {
        runCatching { onResume() }
        runCatching { resumeTimers() }
        runCatching { requestLayout(); invalidate() }
    }

    /** The window changes size when PiP opens / closes; used to notice the PiP -> browser return. */
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (!nudgingSurfaceNow) {
            syncPipTransition()
            if (surfaceNeedsRebind && !destroyedFlag && w > 10 && h > 10 && visibility == View.VISIBLE && isAttachedToWindow) {
                postOnAnimation { ensureSurfaceRendered() }
            }
        }
    }



    // ------------------------------------------------------------------------------------
    // PiP media control + real-time state sync
    // ------------------------------------------------------------------------------------

    /** Last real playback state reported by the page (true = actually playing). Main-thread updated. */
    @Volatile
    var isMediaPlaying: Boolean = false
        internal set

    /** Last real mute state reported by the page. */
    @Volatile
    var isMediaMuted: Boolean = false
        private set

    /** True when the current streaming site has a Next video / playlist item (used by System & In-App PiP). */
    @Volatile
    var hasNextMedia: Boolean = false
        private set

    /**
     * Called on the main thread every time the page's REAL playback state changes
     * (isPlaying, isMuted, hasNext). Hook the browser's own play/pause icons here so they
     * follow the page exactly like the PiP buttons do.
     */
    @Volatile
    var onMediaStateChanged: ((Boolean, Boolean, Boolean) -> Unit)? = null

    /** Last known bounding rect of the active <video> inside the window (for smooth Android 12+ PiP zoom). */
    @Volatile var videoRectInWindow: android.graphics.Rect? = null

    /** Clears cached media flags on top-level navigation so stale playing state never leaks across pages. */
    fun resetMediaState() {
        isMediaPlaying = false
        isMediaMuted = false
        hasNextMedia = false
        videoRectInWindow = null
    }
    private val winLoc = IntArray(2)

    /** Called by the page (JS) on every video / YouTube player event; forwards the state at once. */
    inner class PipBridge {
        @JavascriptInterface
        fun onState(isPlaying: Boolean, isMuted: Boolean, hasNext: Boolean) {
            post {
                if (!isAttachedToWindow || (!isShown && !backgroundMediaActive)) return@post
                isMediaPlaying = isPlaying
                isMediaMuted = isMuted
                hasNextMedia = hasNext
                onMediaStateChanged?.invoke(isPlaying, isMuted, hasNext)

                val act = hostActivity() ?: return@post
                if (act.isFinishing || act.isDestroyed) return@post
                PipSupport.updatePipState(act, isPlaying, isMuted, hasNext)
            }
        }

        @JavascriptInterface
        fun onVideoBounds(leftPx: Float, topPx: Float, rightPx: Float, bottomPx: Float) {
            post {
                if (!isAttachedToWindow || !isShown) return@post
                val w = (rightPx - leftPx).toInt()
                val h = (bottomPx - topPx).toInt()
                if (w < 64 || h < 64) {
                    videoRectInWindow = null
                    return@post
                }
                getLocationInWindow(winLoc)
                val l = (winLoc[0] + leftPx.toInt()).coerceAtLeast(0)
                val t = (winLoc[1] + topPx.toInt()).coerceAtLeast(0)
                val r = (winLoc[0] + rightPx.toInt()).coerceAtLeast(l + 1)
                val b = (winLoc[1] + bottomPx.toInt()).coerceAtLeast(t + 1)
                videoRectInWindow = android.graphics.Rect(l, t, r, b)
            }
        }
    }

    private var wasInPip = false

    /**
     * Re-installs the listeners after every page load (a new document has no flag set). When the
     * listeners are already installed the tick instead asks the page to re-sync its real playback
     * state, which repairs any desync (YouTube changing state without a <video> event, SPA
     * navigation swapping the player element, ...). The page only reports when something changed.
     */
    private var bootstrapActive = true

    /** Runs one immediate bootstrap check (called on attach / navigation) then backs off cleanly. */
    fun kickBootstrap() {
        if (!enableLegacyBootstrap || !isAttachedToWindow || !bootstrapActive) return
        removeCallbacks(bootstrapTick)
        postDelayed(bootstrapTick, 1800L)
    }

    override fun onPause() {
        bootstrapActive = false
        removeCallbacks(bootstrapTick)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        bootstrapActive = true
        kickBootstrap()
    }

    private val bootstrapTick = object : Runnable {
        override fun run() {
            if (!enableLegacyBootstrap || !isAttachedToWindow || !bootstrapActive) return
            if (windowVisibility != View.VISIBLE && !backgroundMediaActive) {
                // Stop polling while hidden with no background media; onWindowVisibilityChanged/onResume restarts it.
                return
            }
            refreshPageInfo()
            val curUrl = url
            if (curUrl.isNullOrBlank() || curUrl == "about:blank" || isHandsOffHost(curUrl)) {
                // Navigation/onPageFinished calls kickBootstrap() when a real page loads.
                return
            }
            evaluateJavascript(CHECK_JS) { r ->
                if (r != "true") evaluateJavascript(BOOTSTRAP_JS, null)
                else if (isMediaPlaying || backgroundMediaActive) evaluateJavascript(SYNC_JS, null)
            }
            if (sniffEnabled && !pipLowPower && (!PerfTier.low || isMediaPlaying || backgroundMediaActive)) {
                evaluateJavascript(CHECK_SNIFF_JS) { r ->
                    if (r != "true" && sniffEnabled && !pipLowPower) evaluateJavascript(SNIFF_JS, null)
                }
            }
            val nextMs = when {
                pipLowPower -> if (PerfTier.low) 16_000L else 12_000L
                isMediaPlaying || backgroundMediaActive -> if (PerfTier.low) 6_000L else 3_500L
                else -> if (PerfTier.low) 18_000L else 10_000L
            }
            postDelayed(this, nextMs)
        }
    }

    init {
        addJavascriptInterface(PipBridge(), "AurexPipBridge")
    }

    init {
        addJavascriptInterface(SniffBridge(), "AurexSniffBridge")
        cachedUa = runCatching { settings.userAgentString }.getOrNull().orEmpty()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(bootstrapTick)
        if (enableLegacyBootstrap) post(bootstrapTick)
        if (isReparentingNow() && (backgroundMediaActive || isMediaPlaying)) {
            ensureSeamlessPlayAfterAttach(wasPlaying = true, keepPipLayout = false)
        }
        if (!destroyedFlag && visibility == View.VISIBLE) {
            postOnAnimation { ensureSurfaceRendered() }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(bootstrapTick)
        cancelSurfaceWatchdogs()
        surfaceNeedsRebind = true
        super.onDetachedFromWindow()
    }

    override fun destroy() {
        destroyedFlag = true
        removeCallbacks(bootstrapTick)
        cancelSurfaceWatchdogs()
        onBackdropDirty = null
        onStreamDetected = null
        onMediaStateChanged = null
        seenKeys.clear()
        synchronized(detected) { detected.clear() }
        super.destroy()
    }

    /**
     * Transition-only guard. Called from MainActivity right when onUserLeaveHint() / entering PiP
     * fires: for the next 1200 ms (a page-side timestamp, no timer to throttle) the page may
     * restart a video that the system pauses during the hand-over. At every other time a pause is
     * left alone, so YouTube's own button and the PiP button work on the first tap.
     */
    fun armBackgroundTransition(durationMs: Long = 1_800L, forcePlaying: Boolean = false) {
        val dur = durationMs.coerceIn(800L, 6_000L)
        runJs(
            "(function(){var now=Date.now();" +
                    "if($forcePlaying){if(!window.__aurexExplicitUserPause&&!(window.__aurexExplicitPauseUntil&&now<window.__aurexExplicitPauseUntil)){window.__aurexBgWasPlaying=true;}}" +
                    "else if(!(now<(window.__aurexBgTransitionUntil||0))){" +
                    "var was=false;" +
                    "try{var mp=document.getElementById('movie_player');" +
                    "var ms=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<ms.length;i++){if(ms[i]&&!ms[i].paused&&!ms[i].ended){was=true;break;}}" +
                    "if(!was&&mp&&typeof mp.getPlayerState==='function'){was=(mp.getPlayerState()===1);}}catch(e){}" +
                    "window.__aurexBgWasPlaying=was;}" +
                    "window.__aurexBgTransitionStart=now;" +
                    "window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,now+$dur);})();"
        )
    }

    /**
     * PiP -> normal browser: clears the PiP flags and fires a resize so YouTube refreshes its
     * control overlay and answers the first tap, then forces a fresh state report so every play /
     * pause icon matches the page. Called by MainActivity.onPictureInPictureModeChanged(false)
     * and, as a fallback, when the window is seen leaving PiP.
     */
    private var keepTransitionAt = 0L

    fun onReturnFromPip(keepTransition: Boolean = false) {
        // The size-change fallback (syncPipTransition) calls this a moment after MainActivity did;
        // it must not wipe the hand-over window MainActivity just armed.
        val now = System.currentTimeMillis()
        if (keepTransition) keepTransitionAt = now
        val keep = keepTransition || now - keepTransitionAt < 1_500L
        wasInPip = false
        // No layer-type flip and no synthetic resize here: __lqPip.exit() (called right after by
        // MainActivity) removes the PiP stylesheet and fires ONE resize after the layout settled.
        // An earlier resize ran while the PiP stylesheet was still applied, so YouTube measured a
        // wrong player size (controls / icons vanished) and re-laid-out twice (jitter).
        runJs(
            "window.__aurexInPip=false;window.__aurexAutoResumeGuard=false;" +   // legacy flag, unused here
                    (if (keep) "" else "window.__aurexBgTransitionUntil=0;") +
                    "window.__aurexReport&&window.__aurexReport();"
        )
    }

    /**
     * PiP centre button / browser play-pause: YouTube's #movie_player API is targeted first
     * (getPlayerState() === 1 -> pauseVideo(), otherwise playVideo()); the plain <video> element is
     * only the fallback. An explicit pause is never auto-resumed, and the real resulting state is
     * reported straight back through [PipBridge.onState].
     */
    fun togglePlayPauseFromPip() = runJs("try{if(window.__axMedia&&window.__axMedia.toggle){window.__axMedia.toggle();}else{" + TOGGLE_PLAY_JS + "}}catch(e){}")

    /** Explicit play/resume from central media hub, notification, or background controls. */
    fun playFromBg() = runJs("try{window.__aurexExplicitPauseUntil=0;window.__aurexExplicitUserPause=false;window.__aurexExplicitUserPlay=true;setTimeout(function(){window.__aurexExplicitUserPlay=false;},700);if(window.__axMedia&&window.__axMedia.play){window.__axMedia.play();}else if(window.__lqPip&&window.__lqPip.setPlay){window.__lqPip.setPlay(true);}else if(window.__lqPip&&window.__lqPip.setAudioPlay){window.__lqPip.setAudioPlay(true);}else if(window.__lqPip&&window.__lqPip.resume){window.__lqPip.resume();}}catch(e){}")

    /** Explicit pause from central media hub, notification, or background controls. */
    fun pauseFromBg() = runJs("try{window.__aurexExplicitUserPlay=false;window.__aurexExplicitUserPause=true;window.__aurexExplicitPauseUntil=Date.now()+1400;if(window.__axMedia&&window.__axMedia.pause){window.__axMedia.pause();}else if(window.__lqPip&&window.__lqPip.setPlay){window.__lqPip.setPlay(false);}else if(window.__lqPip&&window.__lqPip.pause){window.__lqPip.pause();}}catch(e){}")

    /** PiP / notification next track button. */
    fun playNextFromPip() = runJs("try{if(window.__axMedia&&window.__axMedia.next){window.__axMedia.next();}else{" + NEXT_JS + "}}catch(e){}")

    /** Notification / Audio Pill previous track button. */
    fun playPrevFromPip() = runJs("try{if(window.__axMedia&&window.__axMedia.prev){window.__axMedia.prev();}else if(window.__lqPip&&window.__lqPip.prevTrack){window.__lqPip.prevTrack();}}catch(e){}")

    /** Notification / Dynamic Island seekbar scrub. */
    fun seekToFromBg(sec: Double) {
        val safeSec = if (sec.isFinite() && sec >= 0.0) sec else 0.0
        runJs("try{if(window.__axMedia&&window.__axMedia.seekTo){window.__axMedia.seekTo($safeSec);}else{var m=document.querySelector('video,audio');if(m&&isFinite($safeSec)){m.currentTime=$safeSec;}}}catch(e){}")
    }

    private fun runJs(js: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) evaluateJavascript(js, null)
        else post { evaluateJavascript(js, null) }
    }

    private fun hostActivity(): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private fun syncPipTransition() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val now = hostActivity()?.isInPictureInPictureMode ?: return
        if (now == wasInPip) return
        wasInPip = now
        if (now) runJs("window.__aurexInPip=true;window.__aurexReport&&window.__aurexReport();")
        else onReturnFromPip()
    }

    // ------------------------------------------------------------------------------------
    // Universal video stream sniffer – public API
    // ------------------------------------------------------------------------------------

    /**
     * Network hook. Safe to call from any thread (Chromium calls shouldInterceptRequest on an IO
     * thread). The synchronous cost is one string check; everything else runs on a background
     * thread, so page rendering is never slowed down. Never throws.
     */
    fun sniffRequest(request: WebResourceRequest?) {
        if (!enableLegacyBootstrap || !sniffEnabled) return
        val req = request ?: return
        try {
            if (!req.method.equals("GET", ignoreCase = true)) return
            val url = req.url?.toString() ?: return
            if (url.length > MAX_URL_LEN) return
            val kind = classify(url) ?: return
            if (isHandsOffHost(cachedPageUrl) || isHandsOffHost(url) || isNoCookieReplayHost(cachedPageUrl)) return
            val hdr = req.requestHeaders
            val referer = hdr?.get("Referer") ?: hdr?.get("referer") ?: cachedPageUrl
            enqueue(Candidate(url, kind, cachedPageUrl, referer, cachedTitle, cachedUa, -1L))
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------------------------
    // Universal video stream sniffer – internals
    // ------------------------------------------------------------------------------------

    private class Candidate(
        val url: String,
        val kind: AurexStreamKind,
        val pageUrl: String,
        val referer: String,
        val title: String,
        val ua: String,
        val sizeHint: Long
    )

    private class Probe(val size: Long, val reject: Boolean, val overrideKind: AurexStreamKind? = null)

    /** Called by the page's DOM observer (JavaBridge thread). Input is untrusted and validated. */
    inner class SniffBridge {
        @JavascriptInterface
        fun onVideo(
            url: String?,
            kind: String?,
            pageUrl: String?,
            title: String?,
            ua: String?,
            sizeBytes: Double
        ) {
            if (!enableLegacyBootstrap || !sniffEnabled) return
            try {
                val u = url?.trim().orEmpty()
                if (u.isEmpty() || u.length > MAX_URL_LEN) return
                val page = pageUrl?.trim().orEmpty()
                if (!isHttp(page) || page.length > MAX_URL_LEN) return
                val k = when (kind) {
                    "mp4" -> AurexStreamKind.MP4
                    "m4v" -> AurexStreamKind.M4V
                    "webm" -> AurexStreamKind.WEBM
                    "m3u8" -> AurexStreamKind.HLS
                    "mpd" -> AurexStreamKind.DASH
                    "audio" -> AurexStreamKind.AUDIO
                    "file" -> AurexStreamKind.FILE
                    "blob" -> AurexStreamKind.BLOB
                    else -> return
                }
                if (k == AurexStreamKind.BLOB) {
                    if (!u.startsWith("blob:")) return
                } else if (!isHttp(u)) {
                    return
                }
                val size = if (sizeBytes >= 0.0) sizeBytes.toLong() else -1L
                enqueue(
                    Candidate(
                        url = u,
                        kind = k,
                        pageUrl = page,
                        referer = page,
                        title = title?.trim().orEmpty().take(300),
                        ua = ua?.trim().orEmpty().take(500),
                        sizeHint = size
                    )
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun isHttp(u: String): Boolean =
        u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)

    /** Classifies media URLs by path extension OR standard query parameters while filtering out individual TS/M4S chunks. */
    private fun classify(url: String): AurexStreamKind? {
        if (!isHttp(url)) return null
        val low = url.lowercase()
        var end = low.indexOfAny(charArrayOf('?', '#'))
        if (end < 0) end = low.length
        if (end >= 2) {
            val dot = low.lastIndexOf('.', end - 1)
            if (dot >= 0 && end - dot <= 6) {
                when (low.substring(dot + 1, end)) {
                    "ts", "m4s", "cmfv", "cmfa", "vtt", "srt", "key", "jpg", "jpeg", "png", "webp", "gif", "svg", "woff", "woff2", "css", "js" -> return null
                    "mp4", "mov", "mkv", "flv" -> return AurexStreamKind.MP4
                    "m4v" -> return AurexStreamKind.M4V
                    "webm" -> return AurexStreamKind.WEBM
                    "m3u8" -> return AurexStreamKind.HLS
                    "mpd" -> return AurexStreamKind.DASH
                    "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav" -> return AurexStreamKind.AUDIO
                }
            }
        }
        // Standard query-param hints used by CDNs without file extensions in the path
        if (low.contains(".m3u8") || low.contains("format=m3u8") || low.contains("type=m3u8") ||
            low.contains("mpegurl") || low.contains("manifest(format=m3u8") || low.contains("/playlist.m3u8")
        ) {
            return AurexStreamKind.HLS
        }
        if (low.contains(".mpd?") || low.contains("format=mpd") || low.contains("type=mpd") || low.contains("dash+xml")) {
            return AurexStreamKind.DASH
        }
        if (low.contains("mime=video%2fmp4") || low.contains("mime=video/mp4")) return AurexStreamKind.MP4
        if (low.contains("mime=video%2fwebm") || low.contains("mime=video/webm")) return AurexStreamKind.WEBM
        return null
    }

    private fun isAdUrl(url: String): Boolean {
        if (url.startsWith("blob:", ignoreCase = true)) return false
        val u = Uri.parse(url)
        val host = u.host?.lowercase() ?: return false
        for (h in AD_HOSTS) {
            if (host == h || host.endsWith(".$h")) return true
        }
        val path = (u.path ?: "").lowercase()
        for (hint in AD_PATH_HINTS) {
            if (path.contains(hint)) return true
        }
        return false
    }

    private fun dedupeKey(c: Candidate): String {
        if (c.kind == AurexStreamKind.BLOB) return "blob|" + c.pageUrl
        val u = Uri.parse(c.url)
        val q = if (c.kind == AurexStreamKind.FILE) "?" + (u.query ?: "") else ""
        return (u.host ?: "") + (u.path ?: "") + q + "|" + c.kind
    }

    private fun enqueue(c: Candidate) {
        // Nobody listens: do not probe links (a probe request can use up a one-time / IP-bound video link).
        if (onStreamDetected == null) return
        if (isAdUrl(c.url)) return
        if (c.kind == AurexStreamKind.BLOB && isAdUrl(c.pageUrl)) return
        if (seenKeys.size > MAX_SEEN) seenKeys.clear()
        if (seenKeys.putIfAbsent(dedupeKey(c), true) != null) return
        try {
            sniffExec.execute { process(c) }
        } catch (_: Throwable) {
        }
    }

    /** Runs on the sniffer thread: size filter, cookies, publish. */
    private fun process(c: Candidate) {
        try {
            // Instagram: no background probing, no cookies, nothing of ours.
            if (isHandsOffHost(c.url) || isHandsOffHost(c.pageUrl) || isNoCookieReplayHost(c.url) || isNoCookieReplayHost(c.pageUrl)) return
            val isBlob = c.kind == AurexStreamKind.BLOB
            val cookieUrl = if (isBlob) c.pageUrl else c.url
            val cookie = siteCookie(cookieUrl)
            val referer = c.referer.ifBlank { c.pageUrl }
            val ua = c.ua.ifBlank { cachedUa }
            var size = c.sizeHint

            var kind = c.kind
            when (c.kind) {
                AurexStreamKind.MP4, AurexStreamKind.M4V, AurexStreamKind.WEBM, AurexStreamKind.AUDIO, AurexStreamKind.FILE -> {
                    // Never send a second HTTP probe to signed/one-time-token URLs (can invalidate token or trigger 429/403!)
                    val lowU = c.url.lowercase()
                    val hasAuthToken = lowU.contains("token=") || lowU.contains("sig=") || lowU.contains("signature=") ||
                        lowU.contains("expires=") || lowU.contains("exp=") || lowU.contains("hash=") ||
                        lowU.contains("auth=") || lowU.contains("hmac=") || lowU.contains("policy=") ||
                        lowU.contains("md5=") || lowU.contains("key=")
                    if (!hasAuthToken) {
                        val p = probeSize(c.url, ua, cookie, referer)
                        if (p.reject) return
                        if (p.overrideKind != null) {
                            kind = p.overrideKind
                            size = -1L
                        } else {
                            size = p.size
                            if (size in 0 until MIN_STREAM_BYTES) return      // tiny ad / tracker clip
                        }
                    }
                }
                AurexStreamKind.BLOB -> {
                    if (size in 0 until MIN_STREAM_BYTES) return
                }
                else -> Unit                                          // manifests are always small
            }

            val host = runCatching { Uri.parse(c.pageUrl.ifBlank { c.url }).host }.getOrNull().orEmpty()
            val title = c.title.ifBlank { cachedTitle }.ifBlank { host }.ifBlank { "video" }
            val stream = AurexDetectedStream(
                url = c.url,
                kind = kind,
                pageUrl = c.pageUrl.ifBlank { c.url },
                title = title,
                cookie = cookie,
                userAgent = ua,
                referer = referer,
                sizeBytes = size
            )
            fun streamRank(s: AurexDetectedStream): Long = when (s.kind) {
                AurexStreamKind.HLS -> 5_000_000_000L
                AurexStreamKind.DASH -> 4_500_000_000L
                AurexStreamKind.MP4, AurexStreamKind.M4V, AurexStreamKind.WEBM -> 3_000_000_000L + s.sizeBytes.coerceAtLeast(0L)
                AurexStreamKind.FILE -> 2_000_000_000L + s.sizeBytes.coerceAtLeast(0L)
                AurexStreamKind.AUDIO -> 1_500_000_000L + s.sizeBytes.coerceAtLeast(0L)
                AurexStreamKind.BLOB -> 1_000_000_000L + s.sizeBytes.coerceAtLeast(0L)
            }
            synchronized(detected) {
                detected.removeAll { it.url == stream.url && it.pageUrl == stream.pageUrl }
                detected.add(0, stream)
                detected.sortByDescending { streamRank(it) }
                while (detected.size > MAX_KEEP) detected.removeAt(detected.size - 1)
            }
            post { onStreamDetected?.invoke(stream) }
        } catch (_: Throwable) {
        }
    }

    /** One tiny ranged GET (bytes=0-0): total size from Content-Range / Content-Length. Never blocks the UI. */
    private fun probeSize(url: String, ua: String, cookie: String?, referer: String): Probe {
        return try {
            val targetHost = Uri.parse(url).host.orEmpty()
            val pageHost = Uri.parse(referer).host.orEmpty()
            if (isPrivateOrLocalHost(targetHost) && !isPrivateOrLocalHost(pageHost)) {
                return Probe(-1L, true)
            }
            val rb = Request.Builder()
                .url(url)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-0")
            if (ua.isNotBlank()) rb.header("User-Agent", ua)
            if (!cookie.isNullOrBlank()) {
                rb.header("Cookie", cookie)
                rb.tag(CookieHome::class.java, CookieHome.of(url))
            }
            if (referer.isNotBlank()) {
                rb.header("Referer", referer)
                runCatching {
                    val ru = Uri.parse(referer)
                    if (!ru.scheme.isNullOrBlank() && !ru.host.isNullOrBlank()) {
                        rb.header("Origin", "${ru.scheme}://${ru.host}")
                    }
                }
            }
            sniffHttp.newCall(rb.build()).execute().use { r ->
                if (r.code == 404 || r.code == 410) return Probe(-1L, true)
                val type = r.header("Content-Type").orEmpty().lowercase()
                if (type.contains("mpegurl")) return Probe(-1L, false, AurexStreamKind.HLS)
                if (type.contains("dash+xml")) return Probe(-1L, false, AurexStreamKind.DASH)
                if (type.startsWith("text/") || type.startsWith("image/") ||
                    type.contains("json") || type.contains("xml")
                ) {
                    return Probe(-1L, true)
                }
                var total = when (r.code) {
                    206 -> r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    200 -> r.header("Content-Length")?.toLongOrNull() ?: -1L
                    else -> -1L
                }
                if (total < 0L && (r.code == 416 || r.code == 405)) {
                    val headReq = rb.removeHeader("Range").head().build()
                    runCatching {
                        sniffHttp.newCall(headReq).execute().use { hr ->
                            val ht = hr.header("Content-Type").orEmpty().lowercase()
                            if (ht.contains("mpegurl")) return Probe(-1L, false, AurexStreamKind.HLS)
                            if (ht.contains("dash+xml")) return Probe(-1L, false, AurexStreamKind.DASH)
                            total = hr.header("Content-Length")?.toLongOrNull() ?: -1L
                        }
                    }
                }
                Probe(total, false)
            }
        } catch (_: Exception) {
            Probe(-1L, false)       // cannot tell: keep it rather than lose a real video
        }
    }

    /** Main thread: keeps page URL / title / user agent fresh for network-sniffed streams. */
    private fun refreshPageInfo() {
        try {
            val u = url
            if (u != null && isHttp(u)) cachedPageUrl = u
            val t = title
            if (!t.isNullOrBlank()) cachedTitle = t
            val ua = settings.userAgentString
            if (!ua.isNullOrBlank()) cachedUa = ua
        } catch (_: Throwable) {
        }
    }

    private fun noteNavigation(newUrl: String?) {
        if (newUrl == null || !isHttp(newUrl)) return
        val prev = cachedPageUrl.substringBefore('#')
        cachedPageUrl = newUrl
        if (newUrl.substringBefore('#') != prev) seenKeys.clear()
        refreshPageInfo()
    }

    // ------------------------------------------------------------------------------------
    // Transparent WebViewClient wrapper: sniffs requests, forwards EVERYTHING else unchanged
    // ------------------------------------------------------------------------------------

    override fun setWebViewClient(client: WebViewClient) {
        userClient = client
        super.setWebViewClient(if (client is SniffingClient) client else SniffingClient(client))
    }

    override fun getWebViewClient(): WebViewClient =
        userClient ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) super.getWebViewClient() else WebViewClient()

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class SniffingClient(private val d: WebViewClient) : WebViewClient() {

        private fun handleNativeTransition(target: String?): Boolean {
            if (target.isNullOrEmpty() || !target.startsWith("http", ignoreCase = true)) return false
            syncBridgesOnly(target)
            // Only when an override tab (mode 2) crosses into a hands-off host without explicit override does UA change;
            // stop the pending navigation first so Chromium cannot queue a reload of the old page, then load target cleanly.
            val nextMode = if (wantedUa != null && (!isHandsOffHost(target) || wantedUaAllowHandsOff)) 2 else 1
            if (wantedUa != null && appliedUaMode != -1 && nextMode != appliedUaMode) {
                stopLoading()
                applyUaFor(target)
                post { super@AurexWebView.loadUrl(target) }
                return true
            }
            return false
        }

        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
            if (d.shouldOverrideUrlLoading(view, url)) return true
            return handleNativeTransition(url)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            if (d.shouldOverrideUrlLoading(view, request)) return true
            if (request != null && request.isForMainFrame) {
                return handleNativeTransition(request.url?.toString())
            }
            return false
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            noteNavigation(url)
            d.onPageStarted(view, url, favicon)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            noteNavigation(url)
            kickBootstrap()
            d.onPageFinished(view, url)
        }

        override fun onLoadResource(view: WebView?, url: String?) {
            d.onLoadResource(view, url)
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            d.onPageCommitVisible(view, url)
        }

        override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? =
            d.shouldInterceptRequest(view, url)

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            sniffRequest(request)
            // Back / forward / reload / redirects never pass shouldOverrideUrlLoading: the top-level request
            // itself is the last moment before the new document exists (network thread -> main thread).
            if (request != null && request.isForMainFrame) {
                val target = request.url?.toString()
                if (target != null && target.startsWith("http", ignoreCase = true) &&
                    isHandsOffHost(target) == bridgesExposed
                ) {
                    post { syncBridgesOnly(target) }
                }
            }
            return d.shouldInterceptRequest(view, request)
        }

        override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
            d.onReceivedError(view, errorCode, description, failingUrl)
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            d.onReceivedError(view, request, error)
        }

        override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
            d.onReceivedHttpError(view, request, errorResponse)
        }

        override fun onFormResubmission(view: WebView?, dontResend: Message?, resend: Message?) {
            d.onFormResubmission(view, dontResend, resend)
        }

        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
            noteNavigation(url)
            d.doUpdateVisitedHistory(view, url, isReload)
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            d.onReceivedSslError(view, handler, error)
        }

        override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest?) {
            d.onReceivedClientCertRequest(view, request)
        }

        override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
            d.onReceivedHttpAuthRequest(view, handler, host, realm)
        }

        override fun shouldOverrideKeyEvent(view: WebView?, event: KeyEvent?): Boolean =
            d.shouldOverrideKeyEvent(view, event)

        override fun onUnhandledKeyEvent(view: WebView?, event: KeyEvent?) {
            d.onUnhandledKeyEvent(view, event)
        }

        override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
            d.onScaleChanged(view, oldScale, newScale)
        }

        override fun onReceivedLoginRequest(view: WebView?, realm: String?, account: String?, args: String?) {
            d.onReceivedLoginRequest(view, realm, account, args)
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean =
            d.onRenderProcessGone(view, detail)

        override fun onSafeBrowsingHit(
            view: WebView?,
            request: WebResourceRequest?,
            threatType: Int,
            callback: SafeBrowsingResponse?
        ) {
            d.onSafeBrowsingHit(view, request, threatType, callback)
        }
    }

    private companion object {
        const val CHECK_JS = "window.__aurexPipInstalled===true"
        const val CHECK_SNIFF_JS = "window.__aurexSniffInstalled===true"

        /** Asks the installed page script to re-read the real player state (reports only on change). */
        const val SYNC_JS = "window.__aurexSync&&window.__aurexSync();"

        const val MIN_STREAM_BYTES = 200L * 1024L
        const val MAX_URL_LEN = 4096
        const val MAX_SEEN = 256
        const val MAX_KEEP = 24

        /** Ad / tracker hosts (suffix match). Streams from these are never reported. */
        val AD_HOSTS = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "imasdk.googleapis.com",
            "2mdn.net", "adnxs.com", "adsrvr.org", "moatads.com", "pubmatic.com", "rubiconproject.com",
            "openx.net", "criteo.com", "criteo.net", "taboola.com", "outbrain.com", "scorecardresearch.com",
            "amazon-adsystem.com", "smartadserver.com", "adform.net", "yieldmo.com", "teads.tv",
            "spotxchange.com", "springserve.com", "tremorhub.com", "adsafeprotected.com", "innovid.com",
            "serving-sys.com", "mookie1.com", "vungle.com", "applovin.com", "mopub.com", "adcolony.com",
            "unityads.unity3d.com", "ads.twitter.com", "ads.tiktok.com", "ads.yahoo.com", "advertising.com",
            "casalemedia.com", "lijit.com", "sharethrough.com", "connatix.com", "primis.tech",
            "adsystem.com", "exoclick.com", "juicyads.com", "trafficjunky.net", "popads.net", "propellerads.com",
            "tenor.com", "giphy.com", "gfycat.com"
        )

        /** Path fragments that mark ads, GIFs, UI chimes, or decorative previews. */
        val AD_PATH_HINTS = listOf(
            "/ads/", "/adserver/", "/adserv", "/vast/", "/preroll", "/pre-roll", "/midroll", "/doubleclick/", "/ad_break",
            "/tweet_video/", "/sfx/", "/ui-sounds/", "/click-sound", "/storyboard", "/sprite", "/hover-preview"
        )

        val sniffExec: ThreadPoolExecutor by lazy {
            ThreadPoolExecutor(
                2, 2, 20L, TimeUnit.SECONDS,
                LinkedBlockingQueue<Runnable>(64),
                ThreadFactory { r ->
                    Thread(r, "aurex-sniff").apply {
                        isDaemon = true
                        priority = Thread.MIN_PRIORITY
                    }
                },
                ThreadPoolExecutor.DiscardOldestPolicy()
            ).apply { allowCoreThreadTimeOut(true) }
        }

        val sniffHttp: OkHttpClient by lazy {
            AurexHttp.shared.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addNetworkInterceptor(CookieGuard.interceptor)
                .build()
        }

        // Every action is wrapped in a function so repeated calls never re-declare a global const.
        // A user action cancels the transition guard first, so a pause from PiP is never undone.
        // YouTube's #movie_player API is always tried first; the plain <video> is only the fallback.
        // The real resulting state is reported back to Kotlin right away and twice more shortly
        // after (the player applies pauseVideo / playVideo asynchronously).
        val TOGGLE_PLAY_JS = """
            (function() {
              window.__aurexBgTransitionUntil = 0;
              if (window.__axMedia && window.__axMedia.toggle) { window.__axMedia.toggle(); return; }
              if (window.__lqPipOn && window.__lqPip && window.__lqPip.toggle) { window.__lqPip.toggle(); return; }
              if (window.__lqPip && window.__lqPip.hasAudio && window.__lqPip.hasAudio() && window.__lqPip.toggleAudio) { window.__lqPip.toggleAudio(); return; }
              var getV = function() { return document.querySelector('video,audio'); };
              var getMp = function() { return document.getElementById('movie_player'); };
              // The REAL media state decides: YouTube reports 3 (buffering) / -1 (unstarted) while
              // the picture is actually playing, which used to turn a pause tap into a no-op play.
              var isPlaying = function() {
                var v = getV();
                if (v) return !v.paused && !v.ended;
                var mp = getMp();
                if (mp && mp.getPlayerState) { var s = mp.getPlayerState(); return s === 1 || s === 3; }
                return false;
              };
              var rep = function() { try { window.__aurexReport && window.__aurexReport(); } catch (e) {} };
              var was = isPlaying();
              if (was) {
                window.__aurexExplicitUserPause = true;
                try { var m1 = getMp(); if (m1 && m1.pauseVideo) m1.pauseVideo(); } catch (e) {}
                try { var v1 = getV(); if (v1) v1.pause(); } catch (e) {}
              } else {
                window.__aurexExplicitUserPause = false;
                try { var m2 = getMp(); if (m2 && m2.playVideo) m2.playVideo(); } catch (e) {}
                try { var v2 = getV(); if (v2) { var p = v2.play(); if (p && p.catch) p.catch(function(){}); } } catch (e) {}
              }
              rep();
              setTimeout(rep, 120);
              setTimeout(function() {
                // Verify: if nothing changed, press the site's own button as a last resort.
                if (isPlaying() === was) {
                  var b = document.querySelector('.ytp-play-button, button.player-control-play-pause-icon, .ytmCustomControlsPlayPauseButton');
                  if (b) b.click();
                }
                rep();
              }, 420);
              setTimeout(rep, 900);
            })();
        """.trimIndent()

        val NEXT_JS = """
            (function(){
              window.__aurexExplicitUserPause = false;
              window.__aurexBgWasPlaying = true;
              window.__aurexBgTransitionStart = Date.now();
              window.__aurexBgTransitionUntil = Math.max(window.__aurexBgTransitionUntil || 0, Date.now() + 6000);
              if (window.__lqPip && window.__lqPip.nextTrack) {
                try {
                  window.__lqPip.armTransition && window.__lqPip.armTransition(6000);
                  if (window.__lqPip.nextTrack()) {
                    setTimeout(function(){ try { window.__aurexReport && window.__aurexReport(); } catch (e) {} }, 420);
                    return;
                  }
                } catch (e) {}
              }
              var curHref = location.href;
              var curVid = '';
              try { curVid = new URL(curHref).searchParams.get('v') || ''; } catch (e) {}
              function findUpNextLink(){
                var sels = [
                  'ytm-video-with-context-renderer a[href*="/watch?v="]',
                  'ytm-compact-video-renderer a[href*="/watch?v="]',
                  'a.compact-media-item-image[href*="/watch?v="]',
                  'ytd-compact-video-renderer a#thumbnail[href*="/watch?v="]'
                ];
                for (var i = 0; i < sels.length; i++) {
                  var list = document.querySelectorAll(sels[i]);
                  for (var j = 0; j < list.length; j++) {
                    var a = list[j];
                    var h = a.getAttribute('href') || '';
                    if (h && (!curVid || h.indexOf('v=' + curVid) < 0)) return a;
                  }
                }
                return null;
              }
              var mp = document.getElementById('movie_player');
              var b = document.querySelector('.ytp-next-button:not([aria-disabled="true"]), a.ytp-next-button, button[aria-label*="Next"]:not([disabled])');
              if (mp && typeof mp.nextVideo === 'function') {
                try { mp.nextVideo(); } catch (e) {}
              } else if (b) {
                try { b.click(); } catch (e) {}
              }
              setTimeout(function(){
                try {
                  if (location.href === curHref) {
                    var nb = document.querySelector('.ytp-next-button:not([aria-disabled="true"]), a.ytp-next-button, button[aria-label*="Next"]:not([disabled])');
                    if (nb) { nb.click(); }
                    else {
                      var up = findUpNextLink();
                      if (up) up.click();
                    }
                  }
                } catch (e) {}
                try { window.__aurexReport && window.__aurexReport(); } catch (e) {}
              }, 260);
              setTimeout(function(){ try { window.__aurexReport && window.__aurexReport(); } catch (e) {} }, 900);
            })();
        """.trimIndent()

        /**
         * Installed once per document. Nothing is overridden: HTMLMediaElement.prototype.pause / play
         * are only saved (window.__origPause / __origPlay) and never replaced. Capture-phase listeners
         * on document see every <video>. A pause is auto-resumed ONLY while
         * Date.now() < __aurexBgTransitionUntil (set from Kotlin when leaving the app / entering PiP),
         * the video was playing when the window was armed, and no explicit user pause is flagged;
         * any touch / key on the page cancels that window, so the user's own pause is never fought.
         * At all other times the pause happens naturally.
         *
         * Playing state is read from YouTube's #movie_player (getPlayerState) first and from the
         * <video> element otherwise. It is reported to Kotlin through AurexPipBridge on every
         * play / playing / pause / volumechange (and waiting / canplay / ended), on YouTube's own
         * onStateChange, after every toggle (window.__aurexReport) and on the 1.5 s re-sync
         * (window.__aurexSync).
         */
        val BOOTSTRAP_JS = """
            (function(){
              if (!window.__origPause) {
                window.__origPause = HTMLMediaElement.prototype.pause;
                window.__origPlay = HTMLMediaElement.prototype.play;
              }
              if (window.__aurexPipInstalled) return;
              window.__aurexPipInstalled = true;
              window.__aurexBgTransitionUntil = window.__aurexBgTransitionUntil || 0;
              window.__aurexExplicitUserPause = false;
              window.__aurexInPip = !!window.__aurexInPip;
              var last = '';
              function ytPlayer(){
                var mp = document.getElementById('movie_player');
                return (mp && typeof mp.getPlayerState === 'function' &&
                        typeof mp.pauseVideo === 'function' && typeof mp.playVideo === 'function') ? mp : null;
              }
              function isYtBrowseFeed(){
                try {
                  if (window.__axIsYtBrowseFeed) return !!window.__axIsYtBrowseFeed();
                  var h = (location.hostname || '').toLowerCase();
                  if (h === 'music.youtube.com') return false;
                  if (h !== 'youtube.com' && h !== 'm.youtube.com' && h !== 'www.youtube.com' && !h.endsWith('.youtube.com')) return false;
                  var p = (location.pathname || '/').toLowerCase();
                  return !(p.indexOf('/watch') === 0 || p.indexOf('/shorts') === 0 || p.indexOf('/live') === 0 || p.indexOf('/embed') === 0 || p.indexOf('/clip') === 0);
                } catch (e) { return false; }
              }
              function isRealVideo(el){
                if (!el || el.tagName !== 'VIDEO') return false;
                try {
                  if (isYtBrowseFeed()) return false;
                  if (window.__axIsRealPipVideo) return !!window.__axIsRealPipVideo(el);
                  if (el.getAttribute('aria-hidden') === 'true') return false;
                  var role = (el.getAttribute('role') || '').toLowerCase();
                  if (role === 'presentation' || role === 'none' || role === 'img') return false;
                  if (window.__axIsDecoMedia && window.__axIsDecoMedia(el)) return false;
                  if ((el.muted || el.volume < 0.01) && !el.__axUserEngaged) return false;
                  if ((el.videoWidth > 0 && el.videoWidth < 240) || (el.videoHeight > 0 && el.videoHeight < 160)) return false;
                  if (isFinite(el.duration) && el.duration > 0 && el.duration < 10.0) return false;
                } catch (e) {}
                return true;
              }
              function activeVideo(v){
                var mp = ytPlayer();
                var mv = (mp && mp.querySelector) ? mp.querySelector('video') : null;
                if (mv && isRealVideo(mv)) return mv;
                if (v && isRealVideo(v)) return v;
                var all = document.querySelectorAll('video');
                var best = null, bestScore = -1;
                for (var i = 0; i < all.length; i++) {
                  var cand = all[i];
                  if (!isRealVideo(cand)) continue;
                  var sc = 0;
                  if (!cand.paused && !cand.ended) sc += 100;
                  if (!cand.muted) sc += 30;
                  var rc = cand.getBoundingClientRect ? cand.getBoundingClientRect() : null;
                  if (rc && rc.width >= 160 && rc.height >= 120) sc += 20;
                  if (sc > bestScore) { bestScore = sc; best = cand; }
                }
                return best;
              }
              function nextAvailable(){
                try {
                  if (window.__lqPip && window.__lqPip.hasNextTrack && window.__lqPip.hasNextTrack()) return true;
                } catch (e) {}
                var mp = ytPlayer();
                if (mp && typeof mp.nextVideo === 'function') return true;
                var b = document.querySelector('.ytp-next-button:not([aria-disabled="true"]), a.ytp-next-button, button[data-testid="control-button-skip-forward"]:not([disabled]), .skipControl__next:not([disabled]), button[aria-label*="Next" i]:not([disabled])');
                if (b) return true;
                if (location.hostname.indexOf('youtube.com') >= 0 && (location.pathname.indexOf('/watch') === 0 || location.pathname.indexOf('/shorts') === 0)) {
                  return true;
                }
                return false;
              }
              function isPlayingNow(v){
                // The <video> element is the truth (like the native player's getPlayWhenReady()).
                // YouTube's getPlayerState() lags behind a pause/play done on the element, which left
                // the PiP button showing "pause" for a video that was already paused.
                if (v && v.tagName === 'VIDEO') return !v.paused && !v.ended;
                var mp = ytPlayer();
                if (mp) {
                  try {
                    var s = mp.getPlayerState();
                    if (s === 1) return true;
                    if (s === 2 || s === 0) return false;
                  } catch (e) {}
                }
                return !!v && !v.paused && !v.ended;
              }
              function isMutedNow(v){
                var mp = document.getElementById('movie_player');
                if (mp && typeof mp.isMuted === 'function') {
                  try { return !!mp.isMuted(); } catch (e) {}
                }
                return !!(v && v.muted);
              }
              function report(v, force){
                try {
                  if (!window.AurexPipBridge) return;
                  v = activeVideo(v);
                  if (!v) {
                    if (last && last.indexOf('true|') === 0) {
                      last = 'false|false|false';
                      window.AurexPipBridge.onState(false, false, false);
                    }
                    return;
                  }
                  var playing = isPlayingNow(v), muted = isMutedNow(v), next = nextAvailable();
                  if (playing && muted && !v.__axUserEngaged) playing = false;
                  var key = playing + '|' + muted + '|' + next;
                  if (!force && key === last) return;
                  last = key;
                  window.AurexPipBridge.onState(playing, muted, next);
                  try {
                    if (v && v.getBoundingClientRect && window.AurexPipBridge.onVideoBounds) {
                      var rc = v.getBoundingClientRect();
                      var dpr = window.devicePixelRatio || 1;
                      if (rc.width >= 60 && rc.height >= 60) {
                        window.AurexPipBridge.onVideoBounds(rc.left * dpr, rc.top * dpr, rc.right * dpr, rc.bottom * dpr);
                      }
                    }
                  } catch (e) {}
                } catch (e) {}
              }
              function hookYt(){
                var mp = ytPlayer();
                if (!mp || mp.__aurexHooked) return;
                try {
                  mp.addEventListener('onStateChange', function(){ report(null, true); });
                  mp.__aurexHooked = true;
                } catch (e) {}
              }
              window.__aurexReport = function(){ hookYt(); report(null, true); };
              window.__aurexSync = function(){ hookYt(); report(null, false); };
              ['pointerdown','touchstart','click','keydown'].forEach(function(t){
                document.addEventListener(t, function(){
                  window.__aurexLastTapAt = Date.now();
                  window.__aurexBgTransitionUntil = 0;
                }, { capture: true, passive: true });
              });
              ['play','playing','pause','waiting','canplay','volumechange','ended'].forEach(function(t){
                document.addEventListener(t, function(e){
                  var v = e.target;
                  if (!v || v.tagName !== 'VIDEO') return;
                  if (t === 'play' || t === 'playing') window.__aurexExplicitUserPause = false;
                  var recentTap = (Date.now() - (window.__aurexLastTapAt || 0)) < 1500;
                  if (t === 'pause' && !recentTap && Date.now() < window.__aurexBgTransitionUntil &&
                      !window.__aurexExplicitUserPause && window.__aurexBgWasPlaying === true && !v.ended) {
                    try {
                      var mp = ytPlayer();
                      if (mp) { mp.playVideo(); }
                      else {
                        var p = window.__origPlay.call(v);
                        if (p && p.catch) p.catch(function(){});
                      }
                    } catch (err) {}
                    return;
                  }
                  hookYt();
                  report(v);
                }, true);
              });
              hookYt();
              report(null, true);
            })();
        """.trimIndent()

        /**
         * DOM video sniffer (installed once per document, independent of the PiP script).
         * Finds <video>, <source>, and resource-timing entries ending in .mp4 .m4v .webm .m3u8 .mpd.
         * A blob: video is reported with the cleaned page URL, title and user agent so the downloader
         * gets an extraction target instead of a raw blob link. Work is batched through
         * requestIdleCallback (or a 600 ms timeout) so it never competes with rendering. Nothing is
         * prevented or stopped, no media method is replaced.
         */
        val SNIFF_JS = """
            (function(){
              if (window.__aurexSniffInstalled) return;
              window.__aurexSniffInstalled = true;
              var B = window.AurexSniffBridge;
              if (!B) return;
              var seen = {};
              var blobInfo = {};
              var count = 0;
              var MIN_BLOB = 204800;
              try {
                var origCreate = URL.createObjectURL;
                if (origCreate && !origCreate.__aurexWrapped) {
                  var wrapped = function(o){
                    var u = origCreate.apply(this, arguments);
                    try {
                      blobInfo[u] = {
                        ms: (typeof MediaSource !== 'undefined' && o instanceof MediaSource),
                        size: (o && typeof o.size === 'number') ? o.size : -1
                      };
                    } catch (e) {}
                    return u;
                  };
                  wrapped.__aurexWrapped = true;
                  URL.createObjectURL = wrapped;
                }
              } catch (e) {}
              function absUrl(u){
                try { return new URL(u, document.baseURI).href; } catch (e) { return u; }
              }
              function pageUrl(){
                try {
                  var u = new URL(location.href);
                  u.hash = '';
                  ['utm_source','utm_medium','utm_campaign','utm_term','utm_content','fbclid','gclid','igshid','si'].forEach(function(k){
                    u.searchParams.delete(k);
                  });
                  return u.href;
                } catch (e) { return location.href; }
              }
              function kindOf(u){
                var low = String(u || '').toLowerCase();
                var p = low.split('#')[0].split('?')[0];
                var i = p.lastIndexOf('.');
                if (i >= 0) {
                  var e = p.substring(i + 1);
                  if (e === 'ts' || e === 'm4s' || e === 'vtt' || e === 'srt') return '';
                  if (e === 'mp4' || e === 'mov' || e === 'mkv') return 'mp4';
                  if (e === 'm4v' || e === 'webm' || e === 'm3u8' || e === 'mpd') return e;
                  if (e === 'mp3' || e === 'm4a' || e === 'aac' || e === 'ogg' || e === 'oga' || e === 'opus' || e === 'flac' || e === 'wav') return 'audio';
                }
                if (low.indexOf('.m3u8') >= 0 || low.indexOf('format=m3u8') >= 0 || low.indexOf('mpegurl') >= 0) return 'm3u8';
                if (low.indexOf('.mpd?') >= 0 || low.indexOf('.mpd') >= 0 || low.indexOf('format=mpd') >= 0 || low.indexOf('dash+xml') >= 0) return 'mpd';
                if (low.indexOf('mime=video%2fmp4') >= 0 || low.indexOf('mime=video/mp4') >= 0) return 'mp4';
                if (low.indexOf('mime=audio%2f') >= 0 || low.indexOf('mime=audio/') >= 0) return 'audio';
                return '';
              }
              function kindFromMime(ct){
                if (!ct) return '';
                var c = String(ct).toLowerCase();
                if (c.indexOf('mpegurl') >= 0) return 'm3u8';
                if (c.indexOf('dash+xml') >= 0) return 'mpd';
                if (c.indexOf('video/mp4') >= 0 || c.indexOf('video/quicktime') >= 0) return 'mp4';
                if (c.indexOf('video/webm') >= 0) return 'webm';
                if (c.indexOf('audio/') === 0) return 'audio';
                return '';
              }
              function send(u, kind, size){
                var key = (kind === 'blob') ? ('blob|' + pageUrl()) : u;
                if (seen[key] || count > 240) return;
                seen[key] = 1;
                count++;
                try {
                  B.onVideo(u, kind, pageUrl(), document.title || '', navigator.userAgent || '', size);
                } catch (e) {}
              }
              function handle(raw, v, forceKind){
                if (!raw) return;
                var u = absUrl(String(raw));
                if (u.indexOf('blob:') === 0) {
                  var bi = blobInfo[u];
                  if (bi && !bi.ms && bi.size >= 0 && bi.size < MIN_BLOB) return;
                  send(u, 'blob', (bi && !bi.ms) ? bi.size : -1);
                  return;
                }
                if (u.indexOf('http') !== 0) return;
                var k = forceKind || kindOf(u);
                if (k) send(u, k, -1);
                else if (v) send(u, 'file', -1);
              }
              function scanVideo(v){
                try {
                  if (!v) return;
                  if (v.getAttribute && (v.getAttribute('aria-hidden') === 'true' || v.getAttribute('role') === 'presentation')) return;
                  var d = v.duration;
                  if (isFinite(d) && d > 0 && d < 3.0) return;
                  if ((v.videoWidth > 0 && v.videoWidth < 140) || (v.videoHeight > 0 && v.videoHeight < 140)) return;
                  if (v.loop && !v.controls && (v.muted || v.volume < 0.01)) return;
                  handle(v.currentSrc, v);
                  var a = v.getAttribute('src');
                  if (a) handle(a, v);
                  var s = v.querySelectorAll('source');
                  for (var i = 0; i < s.length; i++) handle(s[i].src || s[i].getAttribute('src'), v);
                } catch (e) {}
              }
              // Recursive open Shadow DOM walker (captures Reddit, Lit & modern Web Component players)
              function scanRoot(root, depth){
                if (!root || depth > 5) return;
                try {
                  var vs = root.querySelectorAll ? root.querySelectorAll('video,audio') : [];
                  for (var i = 0; i < vs.length; i++) scanVideo(vs[i]);
                  var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
                  var lim = Math.min(all.length, 320);
                  for (var j = 0; j < lim; j++) {
                    if (all[j].shadowRoot) scanRoot(all[j].shadowRoot, depth + 1);
                  }
                } catch (e) {}
              }
              // Non-intrusive fetch() & XHR inspector for dynamic HLS/DASH manifests (HLS.js, Dash.js, Shaka, Plyr)
              try {
                if (window.fetch && !window.fetch.__aurexSniff) {
                  var origFetch = window.fetch;
                  var wrappedFetch = function(input, init){
                    var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    if (reqUrl && kindOf(reqUrl)) handle(reqUrl, null);
                    var p = origFetch.apply(this, arguments);
                    if (p && p.then) {
                      p.then(function(resp){
                        try {
                          if (!resp || !resp.url) return;
                          var mk = kindFromMime(resp.headers && resp.headers.get && resp.headers.get('content-type'));
                          if (mk) handle(resp.url, null, mk);
                        } catch (e) {}
                      }).catch(function(){});
                    }
                    return p;
                  };
                  wrappedFetch.__aurexSniff = true;
                  window.fetch = wrappedFetch;
                }
                if (window.XMLHttpRequest && XMLHttpRequest.prototype && !XMLHttpRequest.prototype.open.__aurexSniff) {
                  var origOpen = XMLHttpRequest.prototype.open;
                  var origSend = XMLHttpRequest.prototype.send;
                  XMLHttpRequest.prototype.open = function(m, u){
                    try {
                      this.__aurexUrl = u ? absUrl(String(u)) : '';
                      if (this.__aurexUrl && kindOf(this.__aurexUrl)) handle(this.__aurexUrl, null);
                    } catch (e) {}
                    return origOpen.apply(this, arguments);
                  };
                  XMLHttpRequest.prototype.open.__aurexSniff = true;
                  XMLHttpRequest.prototype.send = function(){
                    try {
                      var xhr = this;
                      xhr.addEventListener('readystatechange', function(){
                        if (xhr.readyState === 2) {
                          try {
                            var mk = kindFromMime(xhr.getResponseHeader && xhr.getResponseHeader('content-type'));
                            if (mk) handle(xhr.responseURL || xhr.__aurexUrl, null, mk);
                          } catch (e) {}
                        }
                      });
                    } catch (e) {}
                    return origSend.apply(this, arguments);
                  };
                }
              } catch (e) {}
              var resSeen = 0;
              function scanResources(){
                try {
                  var es = performance.getEntriesByType('resource');
                  for (; resSeen < es.length; resSeen++) {
                    var n = es[resSeen].name;
                    if (n && kindOf(n)) handle(n, null);
                  }
                } catch (e) {}
              }
              var metaScanned = false;
              function scanMetadata(){
                if (metaScanned) return;
                metaScanned = true;
                try {
                  var metas = document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"]');
                  for (var i = 0; i < metas.length; i++) {
                    var c = metas[i].getAttribute('content');
                    if (c && kindOf(c)) handle(c, null);
                  }
                  var scripts = document.querySelectorAll('script[type="application/ld+json"]');
                  for (var j = 0; j < scripts.length && j < 8; j++) {
                    var txt = scripts[j].textContent || '';
                    if (txt.indexOf('contentUrl') < 0) continue;
                    var ms = txt.match(/https?:\/\/[^"'\s<>]+/g);
                    if (ms) {
                      for (var k = 0; k < ms.length; k++) {
                        if (kindOf(ms[k])) handle(ms[k], null);
                      }
                    }
                  }
                  // Popular embedded web players (JWPlayer, Video.js, Plyr/DPlayer/Artplayer)
                  if (typeof window.jwplayer === 'function') {
                    try {
                      var jp = window.jwplayer();
                      var item = jp && jp.getPlaylistItem ? jp.getPlaylistItem() : null;
                      if (item) {
                        if (item.file) handle(item.file, null);
                        if (item.sources && item.sources.length) {
                          for (var s = 0; s < item.sources.length; s++) {
                            if (item.sources[s] && item.sources[s].file) handle(item.sources[s].file, null);
                          }
                        }
                      }
                    } catch (e) {}
                  }
                  if (window.videojs && window.videojs.players) {
                    try {
                      var ps = window.videojs.players;
                      for (var pk in ps) {
                        var pl = ps[pk];
                        if (pl && pl.currentSrc) handle(pl.currentSrc(), null);
                      }
                    } catch (e) {}
                  }
                } catch (e) {}
              }
              function scanAll(){
                scanRoot(document, 0);
                scanResources();
                scanMetadata();
              }
              var pending = false;
              function schedule(){
                if (pending) return;
                pending = true;
                var run = function(){ pending = false; scanAll(); };
                if (window.requestIdleCallback) window.requestIdleCallback(run, { timeout: 1500 });
                else setTimeout(run, 600);
              }
              function hasVideo(n){
                if (!n || n.nodeType !== 1) return false;
                var t = n.tagName;
                if (t === 'VIDEO' || t === 'AUDIO' || t === 'SOURCE') return true;
                return !!(n.getElementsByTagName && n.getElementsByTagName('video').length);
              }
              try {
                new MutationObserver(function(muts){
                  if (pending) return;
                  var checked = 0;
                  for (var i = 0; i < muts.length && checked < 24; i++) {
                    var m = muts[i];
                    if (m.type === 'attributes') {
                      checked++;
                      if (hasVideo(m.target)) { schedule(); return; }
                      continue;
                    }
                    var a = m.addedNodes;
                    for (var j = 0; a && j < a.length && checked < 24; j++) {
                      checked++;
                      if (hasVideo(a[j])) { schedule(); return; }
                    }
                  }
                }).observe(document.documentElement || document, {
                  childList: true, subtree: true, attributes: true, attributeFilter: ['src']
                });
              } catch (e) {}
              ['loadstart','loadedmetadata','play','playing'].forEach(function(t){
                document.addEventListener(t, function(e){
                  var v = e.target;
                  if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO')) { scanVideo(v); scanResources(); }
                }, true);
              });
              scanAll();
              setTimeout(scanAll, 1500);
            })();
        """.trimIndent()
    }
}