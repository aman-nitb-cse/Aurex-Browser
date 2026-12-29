package com.aurex.browser

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.PictureInPictureParams
import android.app.PictureInPictureUiState
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.abs

@SuppressLint("SetJavaScriptEnabled")
class AurexWebAppActivity : Activity(), PipHostActivity {
    companion object {
        const val EXTRA_APP_TITLE = "aurex_webapp_title"
        private const val REQ_FILE_CHOOSER = 9502
        private const val REQ_ICON_PICKER = 9503

        // Removes WebView blue tap-highlight shade, long-press callout/selection, and image drag
        // outside editable fields so installed shortcut apps feel 100% native.
        private const val APP_NATIVE_FEEL_JS =
            "(function(){try{" +
                "var s=document.getElementById('__axWaNative');" +
                "if(!s){" +
                "s=document.createElement('style');s.id='__axWaNative';" +
                "s.textContent=" +
                "'html,body,a,button,img,video,svg,[role=\"button\"],[role=\"link\"]{-webkit-tap-highlight-color:transparent!important;-webkit-touch-callout:none!important;}" +
                "*:not(input):not(textarea):not([contenteditable=\"true\"]):not([contenteditable=\"\"]){-webkit-tap-highlight-color:transparent!important;-webkit-touch-callout:none!important;-webkit-user-select:none!important;user-select:none!important;}" +
                "input,textarea,[contenteditable=\"true\"],[contenteditable=\"\"]{-webkit-user-select:text!important;user-select:text!important;}" +
                "img,a{-webkit-user-drag:none!important;}';" +
                "(document.head||document.documentElement).appendChild(s);" +
                "}" +
                "if(!window.__axWaNativeCtx){" +
                "window.__axWaNativeCtx=1;" +
                "window.addEventListener('contextmenu',function(e){" +
                "var t=e.target;if(t&&(t.tagName==='INPUT'||t.tagName==='TEXTAREA'||t.isContentEditable))return;" +
                "e.preventDefault();" +
                "},true);" +
                "}" +
            "}catch(_){}})();"
    }

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: AurexWebView
    private var ptrPill: LinearLayout? = null
    private var ptrIconView: RefreshSymbolView? = null

    private var ptrPillBg: GradientDrawable? = null
    private var ptrSpinAnimator: ObjectAnimator? = null
    private var launchCover: FrameLayout? = null
    private var launchCoverDismissed: Boolean = false
    private var fullscreenContainer: FrameLayout? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var fileChooserCb: ValueCallback<Array<Uri>>? = null

    private lateinit var appConfig: WebAppConfig
    @Volatile private var currentUrl: String = ""
    @Volatile private var currentPageHost: String = ""
    @Volatile private var currentPageTitle: String = ""
    private val emptyBytes = ByteArray(0)
    private val corsHeaders = mapOf("Access-Control-Allow-Origin" to "*")
    private val uiHandler = Handler(Looper.getMainLooper())
    private var kbAppliedCssPx: Float = 0f
    private var kbSettleRunnable: Runnable? = null

    // Visual-keyboard IME management (unified with Aurex Browser):
    // Keep the WebView layout viewport completely fixed during IME animations to eliminate
    // delayed surface pops, Gboard strip double-jumps, fixed bottom nav bars jumping up,
    // and staircase lag on close. Apply settled CSS scroll/body padding and lift only
    // an active fixed/sticky bottom composer.
    private fun syncWebKeyboardInset(imeBottomPx: Int) {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val imeCssPx = imeBottomPx / density
        if (imeCssPx <= 24f) {
            kbSettleRunnable?.let { uiHandler.removeCallbacks(it) }
            kbSettleRunnable = null
            if (kbAppliedCssPx > 0f) {
                kbAppliedCssPx = 0f
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(
                        "(function(){try{var s=document.getElementById('__axKbPad');if(s)s.remove();var ls=document.querySelectorAll('[data-ax-kb-lift]');for(var i=0;i<ls.length;i++){var el=ls[i];el.style.transform=el.getAttribute('data-ax-kb-prev-t')||'';el.style.transition=el.getAttribute('data-ax-kb-prev-tr')||'';el.removeAttribute('data-ax-kb-lift');el.removeAttribute('data-ax-kb-prev-t');el.removeAttribute('data-ax-kb-prev-tr');}}catch(_){}})();",
                        null,
                    )
                }
            }
            return
        }
        if (imeCssPx < 100f) return
        if (kbAppliedCssPx > 0f && kotlin.math.abs(imeCssPx - kbAppliedCssPx) < 14f) return
        kbSettleRunnable?.let { uiHandler.removeCallbacks(it) }
        val kbInt = imeCssPx.toInt()
        val task = Runnable {
            kbSettleRunnable = null
            if (isFinishing || isDestroyed || !::webView.isInitialized) return@Runnable
            kbAppliedCssPx = imeCssPx
            webView.evaluateJavascript(
                "(function(){try{var kb=$kbInt;var s=document.getElementById('__axKbPad');if(!s){s=document.createElement('style');s.id='__axKbPad';(document.head||document.documentElement).appendChild(s);}s.textContent='html{scroll-padding-bottom:'+kb+'px!important;}body{padding-bottom:calc(env(safe-area-inset-bottom,0px) + '+kb+'px)!important;}';var e=document.activeElement;if(!e||e===document.body||e===document.documentElement)return;var t=(e.tagName||'').toUpperCase();if(t!=='INPUT'&&t!=='TEXTAREA'&&!e.isContentEditable)return;var vh=window.innerHeight-kb;var r=e.getBoundingClientRect();var fixedAnc=null,cur=e;while(cur&&cur!==document.body&&cur!==document.documentElement){var pos=getComputedStyle(cur).position;if(pos==='fixed'||pos==='sticky'){fixedAnc=cur;break;}cur=cur.parentElement;}if(fixedAnc){var fr=fixedAnc.getBoundingClientRect();if(fr.bottom>vh&&fr.height<window.innerHeight*0.45){if(!fixedAnc.hasAttribute('data-ax-kb-lift')){fixedAnc.setAttribute('data-ax-kb-lift','1');fixedAnc.setAttribute('data-ax-kb-prev-t',fixedAnc.style.transform||'');fixedAnc.setAttribute('data-ax-kb-prev-tr',fixedAnc.style.transition||'');}var prevT=fixedAnc.getAttribute('data-ax-kb-prev-t')||'';fixedAnc.style.transition='transform 160ms cubic-bezier(0.22,1,0.36,1)';fixedAnc.style.transform=(prevT?prevT+' ':'')+'translateY(-'+kb+'px)';return;}}if(r.bottom>vh-12){e.scrollIntoView({block:'center',inline:'nearest',behavior:'smooth'});}}catch(_){}})();",
                null,
            )
        }
        kbSettleRunnable = task
        uiHandler.postDelayed(task, 110L)
    }

    // Per-app settings (persisted in AurexWebAppStore)
    private var adblockEnabled: Boolean = true
    private var darkWebEnabled: Boolean = true
    private var darkPreset: String = "auto"
    private var darkStrategy: String = "smart"
    private var bgPlaybackEnabled: Boolean = true
    private var pipEnabled: Boolean = true
    private var useAurexPlayerEnabled: Boolean = true

    // Live sniffed stream & subtitle URLs for instant fullscreen handoff to Aurex Player
    @Volatile private var lastSniffedStreamUrl: String = ""
    @Volatile private var lastSniffedStreamReferer: String = ""
    @Volatile private var lastSniffedStreamUa: String = ""
    @Volatile private var lastSniffedStreamIsHls: Boolean = false
    @Volatile private var lastSniffedStreamIsDash: Boolean = false
    private val sniffedSubtitleUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var pullToRefreshEnabled: Boolean = false
    private var desktopModeEnabled: Boolean = false
    private var keepScreenOnEnabled: Boolean = false
    private var edgeToEdgeEnabled: Boolean = true
    private var captureLinksEnabled: Boolean = true
    private var externalInBrowserEnabled: Boolean = true

    // Inherited global browser privacy/network defaults
    private var httpsOnlyEnabled: Boolean = false
    private var gpcEnabled: Boolean = true
    private var dntEnabled: Boolean = true
    private var thirdPartyCookiesEnabled: Boolean = true
    private var websiteLangTag: String = ""
    private var uaMajor: String = "136"
    private var uaFullVer: String = "136.0.0.0"

    // Pull-to-refresh state
    private var ptrStartX = 0f
    private var ptrStartY = 0f
    private var ptrPulling = false
    private var ptrTriggered = false
    private var ptrDownAtMs = 0L
    private var ptrLastScrollAtMs = 0L
    @Volatile private var ptrInnerBlocked = false

    // Media, Background Playback & PiP state
    @Volatile private var pipVideoState: Int = 0 // 0=none, 1=playing, 2=paused, 3=buffering
    @Volatile private var pipVideoW: Int = 0
    @Volatile private var pipVideoH: Int = 0
    @Volatile private var pipVideoAudible: Boolean = false
    @Volatile private var pipVideoDur: Int = 0
    @Volatile private var pipAudioState: Int = 0
    @Volatile private var pipHasNext: Boolean = false
    @Volatile private var pipMuted: Boolean = false
    @Volatile private var pipAudioTitle: String = ""
    @Volatile private var pipAudioArtist: String = ""
    @Volatile private var pipAudioArt: String = ""
    @Volatile private var lastVideoPlayStartAt: Long = 0L
    @Volatile private var pipEnterRequestedAtMs: Long = 0L
    @Volatile private var pipTransitioningAtMs: Long = 0L
    @Volatile private var suppressPipUntilMs: Long = 0L
    @Volatile private var pipTrustUntilMs: Long = 0L
    @Volatile private var pipAudioMode: Boolean = false
    @Volatile private var pipEnteredForSession: Boolean = false
    @Volatile private var isActivityResumed: Boolean = false
    @Volatile private var ownsBgService: Boolean = false
    private var pipReceiver: BroadcastReceiver? = null
    private val pipCloseCheckRunnable = Runnable {
        if (!isActivityResumed && !pipAudioMode && (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isInPictureInPictureMode)) {
            if (!bgPlaybackEnabled) {
                pauseAllWebMedia()
            } else if (hasActiveMedia()) {
                activateBackgroundPlaybackMode()
            }
        }
    }

    // Built-in Aurex Cinema Player overlay state (used when useAurexPlayerEnabled == true)
    private var playerOverlay: FrameLayout? = null
    private var playerHudContainer: View? = null
    private var playerPlayBtn: TextView? = null
    private var playerTimeCur: TextView? = null
    private var playerTimeDur: TextView? = null
    private var playerSeekBar: SeekBar? = null
    private var playerSpeedBtn: TextView? = null
    private var playerFitBtn: TextView? = null
    private var playerMuteBtn: TextView? = null
    private var playerLockBtn: TextView? = null
    private var playerTitleView: TextView? = null
    private var playerSeekBadge: TextView? = null
    private var playerHudVisible: Boolean = true
    private var playerLocked: Boolean = false
    private var playerUserSeeking: Boolean = false
    private var playerDurationSec: Double = 0.0
    private var playerIsPlaying: Boolean = true
    private var playerIsMuted: Boolean = false
    private var playerSpeedIdx: Int = 1 // 1.0x
    private val playerSpeeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    private var playerFitIdx: Int = 0 // contain / cover / fill
    private val playerFitModes = arrayOf("contain", "cover", "fill")
    private val playerFitLabels = arrayOf("Fit", "Crop", "Fill")
    private val playerHideHudRunnable = Runnable {
        if (playerOverlay != null && playerIsPlaying && !playerUserSeeking) {
            setPlayerHudVisible(false)
        }
    }
    private val playerPollRunnable = object : Runnable {
        override fun run() {
            if (playerOverlay == null || !::webView.isInitialized) return
            webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.info?window.__lqPip.info():''}catch(e){''}") { raw ->
                parsePlayerInfoJson(raw)
            }
            uiHandler.postDelayed(this, 500L)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { handleBackNavigation() }
        }
        AurexAdBlocker.warmUp(applicationContext)

        val docUrl = intent?.dataString.orEmpty().trim()
        val targetUrl = intent?.getStringExtra(AurexWebAppStore.EXTRA_TARGET_URL).orEmpty().trim()
        val initialUrl = targetUrl.ifEmpty { docUrl }
        val initialScheme = runCatching { Uri.parse(initialUrl).scheme?.lowercase(Locale.US) }.getOrNull()
        if (initialUrl.isEmpty() || (initialScheme != "http" && initialScheme != "https")) {
            finish()
            return
        }
        currentUrl = initialUrl
        currentPageHost = runCatching { Uri.parse(currentUrl).host }.getOrNull().orEmpty()

        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        if (AurexLiteSponsorBlock.isYoutubeHost(initialUrl)) {
            AurexLiteSponsorBlock.prewarm(sp)
        }
        val globalAdblock = sp.getBoolean("flutter.adblock", true)
        val globalDark = sp.getBoolean("flutter.darkWeb", true)
        val globalAutoPip = sp.getBoolean("flutter.autoPip", true)
        httpsOnlyEnabled = sp.getBoolean("flutter.httpsOnly", false)
        gpcEnabled = sp.getBoolean("flutter.gpcEnabled", true)
        dntEnabled = sp.getBoolean("flutter.dnt", true)
        thirdPartyCookiesEnabled = sp.getBoolean("flutter.thirdPartyCookies", true)
        websiteLangTag = sp.getString("flutter.webLangCode", "").orEmpty().trim()
        if (websiteLangTag.equals("auto", true)) websiteLangTag = ""

        val extraId = intent?.getStringExtra(AurexWebAppStore.EXTRA_APP_ID)
        val docScheme = runCatching { Uri.parse(docUrl).scheme?.lowercase(Locale.US) }.getOrNull()
        val rootUrl = if (docUrl.isNotEmpty() && (docScheme == "http" || docScheme == "https")) docUrl else initialUrl
        val extraTitle = intent?.getStringExtra(EXTRA_APP_TITLE).orEmpty().ifBlank {
            AurexWebAppStore.canonicalHost(rootUrl).ifBlank { "Web App" }
        }
        val existing = AurexWebAppStore.findByIdOrUrl(this, extraId, rootUrl)
        appConfig = existing ?: AurexWebAppStore.upsert(
            this,
            WebAppConfig(
                id = extraId?.takeIf { it.isNotBlank() } ?: "ax_pwa_${rootUrl.hashCode()}",
                title = extraTitle,
                url = rootUrl,
                host = AurexWebAppStore.canonicalHost(rootUrl),
                darkMode = globalDark,
                pipEnabled = globalAutoPip,
                adblock = globalAdblock,
            )
        )
        syncFieldsFromConfig()
        applyTaskAppearance()

        rootContainer = FrameLayout(this)
        webView = AurexWebView(this).apply {
            enableLegacyBootstrap = true
            onMediaStateChanged = { playing, muted, hasNext ->
                syncPipFromBridge(playing, muted, hasNext)
            }
        }
        rootContainer.addView(
            webView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        setupPullToRefreshOverlay()
        setupLaunchCover()
        setContentView(rootContainer)
        enableHighRefreshRate()
        registerPipActionReceiver()

        applySystemBarsAndInsets()
        applyKeepScreenOn()
        configureWebView()
        loadUrlWithHeaders(initialUrl)
    }

    private fun syncFieldsFromConfig() {
        adblockEnabled = appConfig.adblock
        darkWebEnabled = appConfig.darkMode
        darkPreset = appConfig.darkPreset.ifBlank { "auto" }
        darkStrategy = appConfig.darkStrategy.ifBlank { "smart" }
        bgPlaybackEnabled = appConfig.bgPlayback
        pipEnabled = appConfig.pipEnabled
        useAurexPlayerEnabled = appConfig.useAurexPlayer
        pullToRefreshEnabled = appConfig.pullToRefresh
        desktopModeEnabled = appConfig.desktopMode
        keepScreenOnEnabled = appConfig.keepScreenOn
        edgeToEdgeEnabled = appConfig.edgeToEdge
        captureLinksEnabled = appConfig.captureLinks
        externalInBrowserEnabled = appConfig.externalInBrowser
    }

    private fun applyKeepScreenOn() {
        if (keepScreenOnEnabled || playerOverlay != null || fullscreenContainer != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun applySystemBarsAndInsets() {
        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val barCol = AurexLiteDark.resolveSurfaceColor(sp, darkWebEnabled, darkPreset)
        rootContainer.setBackgroundColor(barCol)
        if (::webView.isInitialized) webView.setBackgroundColor(barCol)
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            window.statusBarColor = barCol
            @Suppress("DEPRECATION")
            window.navigationBarColor = if (edgeToEdgeEnabled) Color.TRANSPARENT else barCol
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = !edgeToEdgeEnabled
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !darkWebEnabled
                isAppearanceLightNavigationBars = !darkWebEnabled
            }
            if (playerOverlay == null && fullscreenContainer == null && !inPip) {
                AurexSystemBars.applyNormal(window)
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val inImmersive = playerOverlay != null || fullscreenContainer != null ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode)
            if (inImmersive) {
                v.setPadding(0, 0, 0, 0)
                syncWebKeyboardInset(0)
                return@setOnApplyWindowInsetsListener insets
            }
            val statusCutout = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val tappable = insets.getInsets(WindowInsetsCompat.Type.tappableElement())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // Never include ime.bottom in rootContainer padding so the WebView surface
            // never resizes/reflows on IME open/close (Chrome Android visual-keyboard mode).
            val bottomPad = if (edgeToEdgeEnabled) tappable.bottom else nav.bottom
            v.setPadding(statusCutout.left, statusCutout.top, statusCutout.right, bottomPad)
            syncWebKeyboardInset(ime.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun resolveUserAccentColor(): Int {
        return runCatching {
            val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            val raw = sp.all["flutter.accentColor"]
            when (raw) {
                is Long -> raw.toInt()
                is Int -> raw
                else -> 0xFF0A84FF.toInt()
            }
        }.getOrDefault(0xFF0A84FF.toInt())
    }

    private class RefreshSymbolView(context: Context, initialColor: Int) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = initialColor
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = initialColor
        }
        private val arcRect = RectF()
        private val arrowPath = Path()

        var symbolColor: Int = initialColor
            set(value) {
                if (field != value) {
                    field = value
                    strokePaint.color = value
                    fillPaint.color = value
                    invalidate()
                }
            }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val minSide = minOf(w, h)
            if (minSide <= 0f) return
            val sw = (minSide * 0.135f).coerceAtLeast(2f)
            strokePaint.strokeWidth = sw
            val pad = sw * 1.15f
            arcRect.set(pad, pad, w - pad, h - pad)
            // 270-degree clockwise arc ending at top-right (-60 deg)
            canvas.drawArc(arcRect, 30f, 270f, false, strokePaint)
            // Crisp arrowhead at the -60 deg end of the arc
            val r = (arcRect.width() * 0.5f)
            val cx = arcRect.centerX()
            val cy = arcRect.centerY()
            val rad = Math.toRadians(-52.0)
            val tipX = cx + (r * kotlin.math.cos(rad)).toFloat()
            val tipY = cy + (r * kotlin.math.sin(rad)).toFloat()
            val head = minSide * 0.27f
            arrowPath.reset()
            arrowPath.moveTo(tipX + head * 0.30f, tipY + head * 0.15f)
            arrowPath.lineTo(tipX - head * 0.72f, tipY + head * 0.36f)
            arrowPath.lineTo(tipX - head * 0.10f, tipY - head * 0.68f)
            arrowPath.close()
            canvas.drawPath(arrowPath, fillPaint)
        }
    }

    private fun setupLaunchCover() {
        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val bgCol = AurexLiteDark.resolveSurfaceColor(sp, darkWebEnabled, darkPreset)
        val cover = FrameLayout(this).apply {
            setBackgroundColor(bgCol)
            isClickable = false
            isFocusable = false
        }
        val iconBytes = AurexWebAppStore.loadIconBytes(this, appConfig.id)
        if (iconBytes != null && iconBytes.isNotEmpty()) {
            val bmp = runCatching { BitmapFactory.decodeByteArray(iconBytes, 0, iconBytes.size) }.getOrNull()
            if (bmp != null) {
                val iv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
                        }
                    }
                }
                cover.addView(
                    iv,
                    FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER)
                )
            }
        }
        launchCover = cover
        launchCoverDismissed = false
        rootContainer.addView(
            cover,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        uiHandler.postDelayed({ dismissLaunchCover() }, 1500L)
    }

    private fun dismissLaunchCover() {
        if (launchCoverDismissed) return
        launchCoverDismissed = true
        val cover = launchCover ?: return
        cover.animate().alpha(0f).setDuration(180L).withEndAction {
            runCatching { rootContainer.removeView(cover) }
            if (launchCover === cover) launchCover = null
        }.start()
    }

    private fun applyPtrVisualState(armed: Boolean) {
        val accent = resolveUserAccentColor()
        val bg = ptrPillBg ?: return
        val icon = ptrIconView
        if (armed) {
            bg.setColor(accent)
            bg.setStroke(dp(1), Color.argb(72, 255, 255, 255))
            icon?.symbolColor = Color.WHITE
        } else {
            if (darkWebEnabled) {
                bg.setColor(Color.argb(232, 24, 28, 36))
                bg.setStroke(dp(1), Color.argb(56, 255, 255, 255))
            } else {
                bg.setColor(Color.argb(242, 248, 250, 253))
                bg.setStroke(dp(1), Color.argb(32, 0, 0, 0))
            }
            icon?.symbolColor = accent
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPullToRefreshOverlay() {
        val accent = resolveUserAccentColor()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        ptrPillBg = bg

        val iconView = RefreshSymbolView(this, accent)
        ptrIconView = iconView

        val orbSize = dp(42)
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = bg
            elevation = dp(6).toFloat()
            visibility = View.GONE
            alpha = 0f
            addView(
                iconView,
                LinearLayout.LayoutParams(dp(19), dp(19))
            )
        }
        ptrPill = pill
        applyPtrVisualState(armed = false)
        pill.minimumWidth = orbSize
        pill.minimumHeight = orbSize

        rootContainer.addView(
            pill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(14)
            }
        )

        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        val deadzonePx = maxOf(touchSlop * 2.2f, dp(34).toFloat())
        val triggerPx = dp(124).toFloat()
        if (Build.VERSION.SDK_INT >= 23) {
            webView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (scrollY != oldScrollY) {
                    ptrLastScrollAtMs = SystemClock.uptimeMillis()
                    if (scrollY > 1 && ptrPulling) {
                        ptrPulling = false
                        ptrTriggered = false
                        hidePtrPill()
                    }
                }
            }
        }
        webView.setOnTouchListener { _, ev ->
            if (!pullToRefreshEnabled || fullscreenContainer != null || playerOverlay != null) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val now = SystemClock.uptimeMillis()
                    ptrStartX = ev.rawX
                    ptrStartY = ev.rawY
                    ptrDownAtMs = now
                    ptrInnerBlocked = false
                    val cooledDown = (now - ptrLastScrollAtMs) >= 350L
                    ptrPulling = webView.scrollY <= 1 && cooledDown
                    ptrTriggered = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (ptrPulling) {
                        ptrPulling = false
                        ptrTriggered = false
                        hidePtrPill()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ptrPulling) {
                        val dx = abs(ev.rawX - ptrStartX)
                        val dy = ev.rawY - ptrStartY
                        if (ptrInnerBlocked || webView.scrollY > 1 || dy < 0f || (dy > dp(8) && dx > dy * 0.42f)) {
                            ptrPulling = false
                            ptrTriggered = false
                            hidePtrPill()
                        } else if (dy > deadzonePx) {
                            val effective = dy - deadzonePx
                            val span = (triggerPx - deadzonePx).coerceAtLeast(dp(48).toFloat())
                            val progress = (effective / span).coerceIn(0f, 1.3f)
                            val damped = if (progress <= 1f) progress else 1f + (progress - 1f) * 0.35f
                            val opacity = (progress * 1.5f).coerceIn(0f, 1f)
                            val ready = dy >= triggerPx
                            val scale = (0.72f + 0.28f * progress.coerceIn(0f, 1f)) + if (ready) 0.10f else 0f
                            pill.animate().cancel()
                            ptrSpinAnimator?.cancel()
                            pill.visibility = View.VISIBLE
                            pill.alpha = opacity
                            pill.scaleX = scale
                            pill.scaleY = scale
                            pill.translationY = damped * dp(34).toFloat()
                            iconView.rotation = progress * 320f
                            if (ready && !ptrTriggered) {
                                ptrTriggered = true
                                applyPtrVisualState(armed = true)
                                Haptics.fire(pill, Hx.THRESHOLD)
                            } else if (!ready && ptrTriggered) {
                                ptrTriggered = false
                                applyPtrVisualState(armed = false)
                                Haptics.fire(pill, Hx.TICK)
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val heldEnough = (SystemClock.uptimeMillis() - ptrDownAtMs) >= 140L
                    if (ptrPulling && ptrTriggered && heldEnough && !ptrInnerBlocked && webView.scrollY <= 1 && ev.actionMasked == MotionEvent.ACTION_UP) {
                        Haptics.fire(pill, Hx.PAGE_SNAP)
                        pill.animate().scaleX(1f).scaleY(1f).translationY(dp(34).toFloat()).setDuration(160L).start()
                        ptrSpinAnimator?.cancel()
                        ptrSpinAnimator = ObjectAnimator.ofFloat(iconView, View.ROTATION, iconView.rotation, iconView.rotation + 360f).apply {
                            duration = 620L
                            repeatCount = ValueAnimator.INFINITE
                            interpolator = LinearInterpolator()
                            start()
                        }
                        webView.reload()
                        uiHandler.postDelayed({ hidePtrPill() }, 580L)
                    } else {
                        hidePtrPill()
                    }
                    ptrPulling = false
                    ptrTriggered = false
                }
            }
            false
        }
    }

    private fun hidePtrPill() {
        ptrSpinAnimator?.cancel()
        ptrSpinAnimator = null
        ptrPill?.let { p ->
            p.animate().alpha(0f).translationY(0f).scaleX(0.72f).scaleY(0.72f).setDuration(190L).withEndAction {
                p.visibility = View.GONE
                ptrIconView?.rotation = 0f
                applyPtrVisualState(armed = false)
            }.start()
        }
    }

    private fun openInAurexBrowser(url: String) {
        suppressPipUntilMs = SystemClock.uptimeMillis() + 1_800L
        val i = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            putExtra(AurexWebAppStore.EXTRA_BYPASS_WEBAPP, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(i) }
    }

    private fun syncYoutubeDarkCookie(dark: Boolean) {
        val host = currentPageHost.ifBlank { appConfig.host }
        if (!AurexLiteSponsorBlock.isYoutubeHost(host)) return
        runCatching {
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie("https://.youtube.com").orEmpty()
                .ifBlank { cm.getCookie("https://m.youtube.com").orEmpty() }
            val existingPref = raw.split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("PREF=") }
                ?.substringAfter("PREF=")
                .orEmpty()
            val tokens = existingPref.split('&').filter { it.isNotBlank() && !it.startsWith("f6=") }.toMutableList()
            if (dark) tokens.add("f6=400")
            val next = "PREF=${tokens.joinToString("&")}; Domain=.youtube.com; Path=/; Max-Age=31536000; SameSite=Lax"
            cm.setCookie("https://.youtube.com", next)
            cm.flush()
        }
    }

    private fun applyLiveDarkState(reloadIfNativeFlip: Boolean = false) {
        syncYoutubeDarkCookie(darkWebEnabled)
        runCatching { webView.applyPreferredColorScheme(darkWebEnabled) }
        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        val host = currentPageHost.ifBlank { appConfig.host }
        val cssJs = AurexLiteDark.standaloneCssJs(sp, host, darkWebEnabled, darkPreset, darkStrategy)
        webView.evaluateJavascript(cssJs, null)
        if (reloadIfNativeFlip && darkStrategy != "force" && AurexLiteDark.needsReloadOnFlip(host)) {
            loadUrlWithHeaders(currentUrl.ifBlank { appConfig.url })
        }
    }

    @Volatile private var lastSbVideoId: String = ""

    private fun triggerYoutubeSponsorBlock(urlOrVideoId: String?, force: Boolean = false) {
        if (!::webView.isInitialized) return
        val target = urlOrVideoId.orEmpty().trim()
        val isYt = AurexLiteSponsorBlock.isYoutubeHost(currentUrl.ifBlank { appConfig.url }) ||
            AurexLiteSponsorBlock.isYoutubeHost(target)
        if (!isYt) return
        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        if (!AurexLiteSponsorBlock.isEnabled(sp)) {
            lastSbVideoId = ""
            webView.evaluateJavascript(AurexLiteSponsorBlock.CLEAR_JS, null)
            return
        }
        val vid = AurexLiteSponsorBlock.extractVideoId(target)
        if (vid.isNullOrBlank()) {
            lastSbVideoId = ""
            webView.evaluateJavascript(AurexLiteSponsorBlock.CLEAR_JS, null)
            return
        }
        if (!force && vid == lastSbVideoId) return
        lastSbVideoId = vid
        Thread {
            val res = AurexLiteSponsorBlock.fetchRawSegments(sp, vid)
            if (isFinishing || isDestroyed || lastSbVideoId != vid) return@Thread
            if (!res.ok) {
                // Transient network error — allow retry on next watcher/navigation tick
                if (lastSbVideoId == vid) lastSbVideoId = ""
                return@Thread
            }
            val js = if (res.segments.length() == 0) AurexLiteSponsorBlock.CLEAR_JS
                else AurexLiteSponsorBlock.buildInjectJs(sp, vid, res.segments)
            uiHandler.post {
                if (!isFinishing && !isDestroyed && ::webView.isInitialized && lastSbVideoId == vid) {
                    webView.evaluateJavascript(js, null)
                }
            }
        }.apply { isDaemon = true; name = "ax-wa-sb" }.start()
    }

    private fun syncAurexPlayerJsFlag() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript("try{window.__axUseAurexPlayer=$useAurexPlayerEnabled;}catch(e){}", null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val docUrl = intent.dataString.orEmpty().trim()
        val targetUrl = intent.getStringExtra(AurexWebAppStore.EXTRA_TARGET_URL).orEmpty().trim()
        val u = targetUrl.ifEmpty { docUrl }
        val uScheme = runCatching { Uri.parse(u).scheme?.lowercase(Locale.US) }.getOrNull()
        if (uScheme == "http" || uScheme == "https") {
            val docScheme = runCatching { Uri.parse(docUrl).scheme?.lowercase(Locale.US) }.getOrNull()
            val safeDocUrl = if (docScheme == "http" || docScheme == "https") docUrl else u
            val extraId = intent.getStringExtra(AurexWebAppStore.EXTRA_APP_ID)
            val prevAppId = if (::appConfig.isInitialized) appConfig.id else ""
            AurexWebAppStore.findByIdOrUrl(this, extraId, safeDocUrl)?.let { found ->
                val switchedApp = prevAppId.isNotEmpty() && found.id != prevAppId
                appConfig = found
                syncFieldsFromConfig()
                applyTaskAppearance()
                applySystemBarsAndInsets()
                applyKeepScreenOn()
                applyUserAgent()
                syncAurexPlayerJsFlag()
                if (switchedApp) {
                    currentUrl = u
                    currentPageHost = runCatching { Uri.parse(u).host }.getOrNull().orEmpty()
                    loadUrlWithHeaders(u)
                    return
                }
            }
            val liveUrl = syncLiveUrlFromWebView()
            val hasLoadedPage = ::webView.isInitialized && liveUrl.startsWith("http", true)
            // Launcher shortcut tap (no explicit EXTRA_TARGET_URL) on an already-running Web App:
            // resume seamlessly where the user left off instead of auto-reloading the home page.
            if (targetUrl.isEmpty() && hasLoadedPage) {
                return
            }
            // Explicit deep-link intent: only navigate if it actually points to a different URL.
            if (hasLoadedPage && targetUrl.isNotEmpty() && targetUrl == liveUrl) {
                return
            }
            currentUrl = u
            currentPageHost = runCatching { Uri.parse(u).host }.getOrNull().orEmpty()
            loadUrlWithHeaders(u)
        }
    }

    private fun applyTaskAppearance(overrideIconBytes: ByteArray? = null) {
        runCatching {
            val label = appConfig.title.ifBlank { appConfig.host.ifBlank { "Web App" } }
            val iconBytes = overrideIconBytes ?: AurexWebAppStore.loadIconBytes(this, appConfig.id)
            val iconBmp = AurexShortcutIcon.buildTaskIconBitmap(iconBytes, label, appConfig.host)
            val bg = if (darkWebEnabled) Color.parseColor("#0D1018") else Color.WHITE
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(label, iconBmp, bg))
        }
    }

    private fun formatAcceptLanguageHeader(rawTag: String): String? {
        val tag = rawTag.trim()
        if (tag.isEmpty() || tag.equals("auto", true)) return null
        val base = tag.substringBefore('-')
        val sb = StringBuilder(tag)
        if (base != tag) sb.append(',').append(base).append(";q=0.9")
        if (!base.equals("en", true)) sb.append(",en;q=0.5")
        return sb.toString()
    }

    private fun injectWebsiteLanguageScript(wv: WebView) {
        val safeTag = websiteLangTag.replace(Regex("[^A-Za-z0-9-]"), "")
        if (safeTag.isEmpty()) return
        val base = safeTag.substringBefore('-')
        val langsJs = if (base != safeTag) "['$safeTag','$base']" else "['$safeTag']"
        val js = "(function(){try{var L=$langsJs;" +
            "Object.defineProperty(Navigator.prototype,'language',{get:function(){return L[0];},configurable:true});" +
            "Object.defineProperty(Navigator.prototype,'languages',{get:function(){return L.slice();},configurable:true});" +
            "}catch(e){}})();"
        runCatching { wv.evaluateJavascript(js, null) }
    }

    private fun loadUrlWithHeaders(rawUrl: String) {
        val url = if (httpsOnlyEnabled && rawUrl.startsWith("http://", true)) {
            "https://" + rawUrl.substring(7)
        } else rawUrl
        if (AurexLiteSponsorBlock.isYoutubeHost(url)) syncYoutubeDarkCookie(darkWebEnabled)
        val hdr = HashMap<String, String>()
        hdr["Sec-CH-Prefers-Color-Scheme"] = if (darkWebEnabled) "dark" else "light"
        if (gpcEnabled) hdr["Sec-GPC"] = "1"
        if (dntEnabled) hdr["DNT"] = "1"
        formatAcceptLanguageHeader(websiteLangTag)?.let { hdr["Accept-Language"] = it }
        webView.loadUrl(url, hdr)
    }

    private fun applyUserAgent() {
        webView.settings.userAgentString = if (desktopModeEnabled) {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$uaMajor.0.0.0 Safari/537.36"
        } else {
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$uaMajor.0.0.0 Mobile Safari/537.36"
        }
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val brands = listOf(
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(uaMajor).setFullVersion(uaFullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(uaMajor).setFullVersion(uaFullVer).build(),
                    UserAgentMetadata.BrandVersion.Builder().setBrand("Not(A:Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
                )
                val meta = UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(uaFullVer)
                    .setMobile(!desktopModeEnabled)
                    .setPlatform(if (desktopModeEnabled) "Linux" else "Android")
                    .setPlatformVersion(if (desktopModeEnabled) "6.0.0" else "${Build.VERSION.RELEASE}.0.0")
                    .build()
                WebSettingsCompat.setUserAgentMetadata(webView.settings, meta)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Media Bridge (AurexMedia) & WebView Setup
    // -------------------------------------------------------------------------
    private inner class WebAppMediaBridge {
        @JavascriptInterface
        fun useAurexPlayer(): Boolean = useAurexPlayerEnabled

        @JavascriptInterface
        fun vstate(state: Int) {
            vstate(state, 0, 0, true, 0.0)
        }

        @JavascriptInterface
        fun vstate(state: Int, w: Int, h: Int, audible: Boolean, dur: Double) {
            pipVideoState = state
            if (w > 0 && h > 0) {
                pipVideoW = w
                pipVideoH = h
            }
            pipVideoAudible = audible
            val durInt = dur.toInt()
            if (durInt > 0) pipVideoDur = durInt
            val playingNow = state == 1
            if (::webView.isInitialized) webView.isMediaPlaying = playingNow
            if (state == 1 || state == 3) {
                if (lastVideoPlayStartAt == 0L) lastVideoPlayStartAt = SystemClock.uptimeMillis()
            } else if (state == 0) {
                lastVideoPlayStartAt = 0L
            }
            uiHandler.post {
                syncLiveUrlFromWebView()
                syncBackgroundMediaFlag()
                refreshSystemPipParams()
                if (bgPlaybackEnabled && playingNow) {
                    ensureMediaHubBackendRegistered()
                }
                updateBgNotificationIfActive()
            }
        }

        @JavascriptInterface
        fun ytVid(videoId: String?) {
            uiHandler.post { triggerYoutubeSponsorBlock(videoId) }
        }

        @JavascriptInterface
        fun sbSkipped(durSec: Double) {
            val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            AurexLiteSponsorBlock.recordSkip(sp, durSec)
        }

        @JavascriptInterface
        fun astate(state: Int, hasNext: Boolean, title: String?, artist: String?, art: String?, dur: Double) {
            pipAudioState = state
            pipHasNext = hasNext
            if (!title.isNullOrBlank()) pipAudioTitle = title.trim()
            if (!artist.isNullOrBlank()) pipAudioArtist = artist.trim()
            if (!art.isNullOrBlank()) pipAudioArt = art.trim()
            uiHandler.post {
                syncLiveUrlFromWebView()
                syncBackgroundMediaFlag()
                refreshSystemPipParams()
                if (bgPlaybackEnabled && state == 1) {
                    ensureMediaHubBackendRegistered()
                }
                updateBgNotificationIfActive()
            }
        }

        @JavascriptInterface
        fun fullscreen() {
            uiHandler.post {
                if (useAurexPlayerEnabled && !AurexAdBlocker.isHandsOffHost(currentPageHost)) {
                    enterInlineAurexPlayer()
                }
            }
        }

        @JavascriptInterface
        fun subData(id: String?, data: String?) {
            // No-op stub so PIP_JS subtitle hooks never throw
        }

        @JavascriptInterface
        fun resumeReady(ok: Boolean, gen: Int) {
            // No-op stub
        }
    }

    /**
     * Hands off fullscreen video playback from a Shortcut App directly to the real unified
     * Aurex Video Player (AurexPlayerActivity -> Flutter VideoPlayerScreen + Media3 + Liquid Glass HUD)
     * instead of a separate fake overlay, preserving exact resume position and poster continuity.
     */
    private fun launchRealAurexVideoPlayer() {
        if (!useAurexPlayerEnabled) return
        if (!::webView.isInitialized || isFinishing || isDestroyed) return
        val fallbackUrl = syncLiveUrlFromWebView().ifBlank { appConfig.url }
        if (!fallbackUrl.startsWith("http", true)) return
        // Suppress WebApp auto-PiP while handing off to Aurex Player
        suppressPipUntilMs = SystemClock.uptimeMillis() + 2_500L
        val js = "(function(){try{" +
            "var vs=Array.prototype.slice.call(document.querySelectorAll('video'));" +
            "var v=vs.find(function(x){return !x.paused&&!x.ended&&x.readyState>=2;})" +
            "||vs.find(function(x){return x.currentTime>0&&x.readyState>=1;})||vs[0];" +
            "var pos=0,dur=0,poster='',vsrc='',subs=[];" +
            "if(v){" +
            "pos=Math.round((v.currentTime||0)*1000);" +
            "dur=isFinite(v.duration)&&v.duration>0?Math.round(v.duration*1000):0;" +
            "poster=(v.poster||'').trim();" +
            "var cs=(v.currentSrc||v.src||'').trim();if(/^https?:/i.test(cs))vsrc=cs;" +
            "var trs=v.querySelectorAll('track[src]');" +
            "for(var i=0;i<trs.length&&i<16;i++){var tr=trs[i];var k=(tr.kind||'').toLowerCase();" +
            "if(k&&k!=='subtitles'&&k!=='captions')continue;" +
            "var tu='';try{tu=new URL(tr.getAttribute('src')||'',location.href).href;}catch(_){}" +
            "if(/^https?:/i.test(tu))subs.push({label:(tr.label||tr.srclang||'Subtitles').trim(),lang:(tr.srclang||'').trim(),url:tu});}" +
            "try{v.pause();}catch(_){}" +
            "}" +
            "if(!poster){var og=document.querySelector('meta[property=\"og:image\"]');if(og)poster=(og.content||'').trim();}" +
            "try{if(document.fullscreenElement&&document.exitFullscreen)document.exitFullscreen();}catch(_){}" +
            "return JSON.stringify({url:location.href||'',title:document.title||'',posMs:pos,durMs:dur,poster:poster,videoSrc:vsrc,subs:subs});" +
            "}catch(e){return '{}';}})();"
        webView.evaluateJavascript(js) { raw ->
            var pageUrl = fallbackUrl
            var title = currentPageTitle.ifBlank { appConfig.title }
            var posMs = 0L
            var durMs = 0L
            var poster = ""
            var domVideoSrc = ""
            val subsArr = JSONArray()
            val seenSubs = HashSet<String>()
            runCatching {
                val unquoted = if (raw != null && raw.startsWith("\"") && raw.endsWith("\"")) {
                    JSONObject("{\"s\":$raw}").optString("s")
                } else raw.orEmpty()
                if (unquoted.startsWith("{")) {
                    val o = JSONObject(unquoted)
                    val u = o.optString("url").trim()
                    if (u.startsWith("http", true)) pageUrl = u
                    val t = o.optString("title").trim()
                    if (t.isNotEmpty()) title = t
                    posMs = o.optLong("posMs", 0L).coerceAtLeast(0L)
                    durMs = o.optLong("durMs", 0L).coerceAtLeast(0L)
                    poster = o.optString("poster").trim()
                    domVideoSrc = o.optString("videoSrc").trim()
                    val domSubs = o.optJSONArray("subs")
                    if (domSubs != null) {
                        for (i in 0 until domSubs.length()) {
                            val so = domSubs.optJSONObject(i) ?: continue
                            val su = so.optString("url").trim()
                            if (su.startsWith("http", true) && seenSubs.add(su)) {
                                subsArr.put(so)
                            }
                        }
                    }
                }
            }
            for (su in sniffedSubtitleUrls) {
                if (su.startsWith("http", true) && seenSubs.add(su)) {
                    subsArr.put(JSONObject().apply {
                        put("label", "")
                        put("lang", "")
                        put("url", su)
                    })
                }
            }
            val isYt = AurexLiteSponsorBlock.isYoutubeHost(pageUrl)
            val chosenStream = if (isYt) "" else lastSniffedStreamUrl.ifBlank { domVideoSrc }
            val chosenIsHls = if (chosenStream == lastSniffedStreamUrl && lastSniffedStreamUrl.isNotEmpty()) {
                lastSniffedStreamIsHls
            } else {
                chosenStream.contains(".m3u8", true)
            }
            val chosenIsDash = if (chosenStream == lastSniffedStreamUrl && lastSniffedStreamUrl.isNotEmpty()) {
                lastSniffedStreamIsDash
            } else {
                chosenStream.contains(".mpd", true)
            }
            val cookie = runCatching { CookieManager.getInstance().getCookie(pageUrl).orEmpty() }.getOrDefault("")
            val ua = lastSniffedStreamUa.ifBlank { runCatching { webView.settings.userAgentString.orEmpty() }.getOrDefault("") }
            val referer = lastSniffedStreamReferer.ifBlank { pageUrl }
            pipVideoState = 2
            webView.backgroundMediaActive = false
            val intent = Intent(this@AurexWebAppActivity, AurexPlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AurexPlayerActivity.EXTRA_PLAY_URL, pageUrl)
                putExtra(AurexPlayerActivity.EXTRA_PLAY_TITLE, title)
                putExtra(AurexPlayerActivity.EXTRA_PLAY_POS_MS, posMs)
                putExtra(AurexPlayerActivity.EXTRA_PLAY_DUR_MS, durMs)
                putExtra(AurexPlayerActivity.EXTRA_PLAY_POSTER, poster)
                putExtra(AurexPlayerActivity.EXTRA_RETURN_TO_WEBAPP, true)
                if (chosenStream.startsWith("http", true)) {
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_STREAM_URL, chosenStream)
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_REFERER, referer)
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_UA, ua)
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_COOKIE, cookie)
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_IS_HLS, chosenIsHls)
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_IS_DASH, chosenIsDash)
                }
                if (subsArr.length() > 0) {
                    putExtra(AurexPlayerActivity.EXTRA_PLAY_SUBTITLES, subsArr.toString())
                }
            }
            runCatching { startActivity(intent) }
        }
    }

    private fun configureWebView() {
        val pkgVer = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        } else null
        uaFullVer = pkgVer?.takeIf { it.contains('.') } ?: "136.0.0.0"
        uaMajor = uaFullVer.substringBefore('.').takeIf { it.toIntOrNull() in 80..400 } ?: "136"

        val sp = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        webView.setBackgroundColor(AurexLiteDark.resolveSurfaceColor(sp, darkWebEnabled, darkPreset))
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching { webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        }
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                val catHigh = View::class.java.getField("REQUESTED_FRAME_RATE_CATEGORY_HIGH").getFloat(null)
                val setReq = View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType)
                setReq.invoke(webView, catHigh)
            }
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= 23) offscreenPreRaster = !PerfTier.low
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        applyUserAgent()

        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, thirdPartyCookiesEnabled)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
            webView.applyPreferredColorScheme(darkWebEnabled)
            if (Build.VERSION.SDK_INT >= 33 && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                @Suppress("DEPRECATION") WebSettingsCompat.setForceDark(webView.settings, WebSettingsCompat.FORCE_DARK_OFF)
            }
            webView.addJavascriptInterface(WebAppMediaBridge(), "AurexMedia")
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun cfg(host: String?): String {
                    val h = host.orEmpty()
                    if (AurexAdBlocker.isHandsOffHost(h)) return "{\"on\":false,\"light\":false,\"nativeDark\":false}"
                    val nativeDark = darkWebEnabled && (darkStrategy == "native" || (darkStrategy == "smart" && AurexLiteDark.isNativeHost(h)))
                    return "{\"on\":$darkWebEnabled,\"light\":${!darkWebEnabled},\"nativeDark\":$nativeDark}"
                }
            }, "AurexDark")
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun css(host: String?): String = AurexDistractionCache.cssFor(applicationContext, host, false)
            }, "AurexHide")
            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun block(blocked: Boolean) {
                    ptrInnerBlocked = blocked
                    if (blocked && ptrPulling) {
                        uiHandler.post {
                            ptrPulling = false
                            ptrTriggered = false
                            hidePtrPill()
                        }
                    }
                }
            }, "AurexPtr")
            webView.addJavascriptInterface(object {
                private val waTabId = 900001 + (appConfig.id.hashCode() and 0x7FFF)
                @JavascriptInterface
                fun blocked(url: String?, kind: Int): Boolean {
                    if (!adblockEnabled || AurexAdBlocker.isHandsOffHost(currentPageHost) || url.isNullOrEmpty() || url.length > 4096) return false
                    return AurexAdBlocker.shouldBlockByType(url, currentPageHost, kind)
                }
                @JavascriptInterface
                fun fpExempt(): Boolean = true
                @JavascriptInterface
                fun netExempt(): Boolean = !adblockEnabled || AurexAdBlocker.isHandsOffHost(currentPageHost) || AurexAdBlocker.isNoCookieReplayHost(currentPageHost)
                @JavascriptInterface
                fun notifPerm(): Int = 0
                @JavascriptInterface
                fun askNotif() {}
                @JavascriptInterface
                fun popup(url: String?, flags: Int): Boolean {
                    if (!adblockEnabled || AurexAdBlocker.isHandsOffHost(currentPageHost) || url.isNullOrEmpty() || url.length > 4096) return false
                    val targetHost = AurexAdBlocker.popupGuard.hostOf(url)
                    val listHit = AurexAdBlocker.blocker?.shouldBlock(url) == true || AurexAdBlocker.popupGuard.knownPopNetwork(url)
                    val isAdultJump = targetHost.isNotEmpty() && !AurexAdBlocker.isAdultHost(currentPageHost) && (AurexAdBlocker.isAdultHost(targetHost) || AurexAdBlocker.isAdultUrl(url))
                    return AurexAdBlocker.popupGuard.assessOpen(url, currentPageHost, flags, listHit, strict = true, adult = isAdultJump).block
                }
                @JavascriptInterface
                fun clicked(href: String?) {
                    if (!href.isNullOrEmpty() && href.length <= 4096) AurexAdBlocker.popupGuard.click(waTabId, href)
                }
                @JavascriptInterface
                fun tappedInteractive() { AurexAdBlocker.popupGuard.interactiveTap(waTabId) }
                @JavascriptInterface
                fun exempt(): Boolean = AurexAdBlocker.popupGuard.isUserTrusted(currentPageHost)
                @JavascriptInterface
                fun note(kind: Int) {}
            }, "AurexAdGuard")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                val gpcPart = if (gpcEnabled) AurexAdBlocker.GPC_JS else ""
                val ptrGuardJs = "(function(){if(window.__axWaPtr)return;window.__axWaPtr=1;" +
                    "function _set(b){try{if(window.AurexPtr&&AurexPtr.block)AurexPtr.block(!!b);}catch(_){}}" +
                    "var _dn=false;" +
                    "window.addEventListener('touchstart',function(ev){_dn=true;var blk=false;try{" +
                    "if((ev.touches&&ev.touches.length>1)||(window.visualViewport&&window.visualViewport.scale>1.04)){blk=true;}" +
                    "var p=location.pathname||'',h=location.hostname||'';" +
                    "if(!blk&&(p.indexOf('/shorts')===0||p.indexOf('/reel')===0||p.indexOf('/stories')===0||h.indexOf('tiktok.com')!==-1||h.indexOf('maps.google.')!==-1)){blk=true;}" +
                    "var sy=window.scrollY||(document.scrollingElement&&document.scrollingElement.scrollTop)||0;if(sy>1)blk=true;" +
                    "var el=ev.target;for(var i=0;i<24&&el&&el.nodeType===1&&!blk;i++,el=el.parentElement){" +
                    "var tg=el.tagName;if(tg==='CANVAS'||tg==='TEXTAREA'||tg==='SELECT'||tg==='VIDEO'||el.isContentEditable){blk=true;break;}" +
                    "if(tg==='INPUT'&&(el.type==='range'||el.type==='color')){blk=true;break;}" +
                    "var rl=el.getAttribute&&el.getAttribute('role');if(rl==='slider'||rl==='dialog'||(el.getAttribute&&el.getAttribute('aria-modal')==='true')||(el.getAttribute&&el.getAttribute('draggable')==='true')){blk=true;break;}" +
                    "var cs=getComputedStyle(el);var ovY=cs.overflowY,obY=cs.overscrollBehaviorY||cs.overscrollBehavior||'',ta=cs.touchAction||'';" +
                    "if(obY==='contain'||obY==='none'||ta==='none'||ta==='pan-x'||ta==='pinch-zoom'){blk=true;break;}" +
                    "if(el!==document.documentElement&&el!==document.body&&el.scrollTop>1){blk=true;break;}" +
                    "if(el!==document.documentElement&&el!==document.body&&(ovY==='auto'||ovY==='scroll'||ovY==='overlay')&&el.scrollHeight>el.clientHeight+4&&(el.scrollTop>0||el.clientHeight<window.innerHeight*0.85)){blk=true;break;}" +
                    "}}catch(_){}_set(blk);},{capture:true,passive:true});" +
                    "window.addEventListener('touchmove',function(ev){if(!_dn)return;try{var sy=window.scrollY||(document.scrollingElement&&document.scrollingElement.scrollTop)||0;if(ev.defaultPrevented||sy>1)_set(true);}catch(_){}},{capture:false,passive:true});" +
                    "document.addEventListener('scroll',function(){if(_dn)_set(true);},{capture:true,passive:true});" +
                    "window.addEventListener('touchend',function(){_dn=false;},{capture:true,passive:true});" +
                    "window.addEventListener('touchcancel',function(){_dn=false;},{capture:true,passive:true});" +
                    "})();"
                val boot = "$APP_NATIVE_FEEL_JS\n;\nif(!${AurexAdBlocker.HANDS_OFF_FRAME_JS}){\nwindow.__axUseAurexPlayer=$useAurexPlayerEnabled;\n$gpcPart\n;\n${AurexAdBlocker.AD_REQUEST_GUARD_JS}\n;\n${AurexAdBlocker.POPUP_GUARD_JS}\n;\n${AurexAdBlocker.ANTI_ADBLOCK_JS}\n;\n${AurexAdBlocker.YT_PRUNE_JS}\n;\n${AurexAdBlocker.genericScript()}\n;\n${AurexDistractionCache.BOOT_JS}\n;\n${AurexPipScripts.PIP_JS}\n;\n${AurexLiteSponsorBlock.WATCHER_JS}\n}\n;\n$ptrGuardJs"
                WebViewCompat.addDocumentStartJavaScript(webView, boot, setOf("*"))
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.isNullOrBlank()) return@setDownloadListener
            val name = runCatching { URLUtil.guessFileName(url, contentDisposition, mimeType) }.getOrNull().orEmpty().ifBlank { "download" }
            Toast.makeText(this, "Opening download in Aurex… ($name)", Toast.LENGTH_SHORT).show()
            openInAurexBrowser(url)
        }

        // Native-app feel: suppress link/image long-press context menus & selection popups,
        // while keeping normal text selection/paste intact inside editable input fields.
        webView.setOnLongClickListener {
            val hit = webView.hitTestResult
            hit.type != WebView.HitTestResult.EDIT_TEXT_TYPE
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentPageTitle = title.trim()
                    playerTitleView?.text = currentPageTitle
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val isHttps = request.origin?.scheme.equals("https", true)
                val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }.toTypedArray()
                if (isHttps && drm.isNotEmpty() && drm.size == request.resources.size) {
                    runOnUiThread { runCatching { request.grant(drm) } }
                } else {
                    runOnUiThread { runCatching { request.deny() } }
                }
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
                    suppressPipUntilMs = SystemClock.uptimeMillis() + 2_500L
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(i, "Choose file"), REQ_FILE_CHOOSER)
                    true
                }.getOrDefault(false)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || callback == null) return
                if (useAurexPlayerEnabled && !AurexAdBlocker.isHandsOffHost(currentPageHost)) {
                    webView.evaluateJavascript(
                        "(function(){try{return (window.__lqPip&&window.__lqPip.enter(true,true))?'1':'0';}catch(e){return '0';}})()"
                    ) { raw ->
                        if (isFinishing || isDestroyed) return@evaluateJavascript
                        if (raw?.contains("1") == true) {
                            runCatching { callback.onCustomViewHidden() }
                            openAurexPlayerOverlay()
                        } else {
                            enterNativeWebFullscreen(view, callback)
                        }
                    }
                    return
                }
                enterNativeWebFullscreen(view, callback)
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
                if (!req.isForMainFrame && url.startsWith("http", true)) {
                    val low = url.lowercase(Locale.US)
                    val path = low.substringBefore('?').substringBefore('#')
                    val isSub = path.endsWith(".vtt") || path.endsWith(".webvtt") || path.endsWith(".srt") ||
                        path.endsWith(".ttml") || path.endsWith(".ass") || low.contains("/api/timedtext") ||
                        low.contains("format=vtt") || low.contains("fmt=vtt")
                    if (isSub) {
                        if (!sniffedSubtitleUrls.contains(url)) {
                            if (sniffedSubtitleUrls.size >= 12) sniffedSubtitleUrls.removeAt(0)
                            sniffedSubtitleUrls.add(url)
                        }
                    } else if (!low.contains("googlevideo.com")) {
                        val isHls = path.endsWith(".m3u8") || low.contains(".m3u8?") || low.contains("format=m3u8")
                        val isDash = path.endsWith(".mpd") || low.contains(".mpd?")
                        val isMp4 = (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")) &&
                            !low.contains("preview") && !low.contains("thumb") && !low.contains("sprite")
                        if (isHls || isDash || isMp4) {
                            // Prefer master playlist / manifest over sub-segments
                            val isSegment = path.endsWith(".ts") || path.endsWith(".m4s")
                            if (!isSegment) {
                                lastSniffedStreamUrl = url
                                lastSniffedStreamIsHls = isHls
                                lastSniffedStreamIsDash = isDash
                                lastSniffedStreamReferer = hdrs?.get("Referer") ?: hdrs?.get("referer") ?: currentUrl
                                lastSniffedStreamUa = hdrs?.get("User-Agent") ?: hdrs?.get("user-agent") ?: ""
                            }
                        }
                    }
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                val scheme = u.scheme?.lowercase(Locale.US) ?: return false
                if (scheme == "http" || scheme == "https") {
                    val urlStr = u.toString()
                    if (externalInBrowserEnabled && request.isForMainFrame && request.hasGesture()) {
                        val targetHost = AurexWebAppStore.canonicalHost(urlStr)
                        val appHost = AurexWebAppStore.canonicalHost(appConfig.host)
                        val isAuthFlow = targetHost.contains("accounts.google") ||
                            targetHost.contains("login.") ||
                            targetHost.contains("auth.") ||
                            targetHost.contains("oauth")
                        if (appHost.isNotEmpty() && targetHost.isNotEmpty() && !isAuthFlow && !AurexWebAppStore.hostsMatch(appHost, targetHost)) {
                            openInAurexBrowser(urlStr)
                            return true
                        }
                    }
                    if (httpsOnlyEnabled && scheme == "http") {
                        loadUrlWithHeaders("https://" + urlStr.substring(7))
                        return true
                    }
                    return false
                }
                if (AurexAdBlocker.isSafeAppScheme(scheme)) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                }
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && url.startsWith("http", true)) {
                    val changed = url != currentUrl
                    currentUrl = url
                    currentPageHost = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
                    if (changed) {
                        lastSniffedStreamUrl = ""
                        lastSniffedStreamIsHls = false
                        lastSniffedStreamIsDash = false
                        sniffedSubtitleUrls.clear()
                        syncBackgroundMediaFlag()
                        refreshSystemPipParams()
                        updateBgNotificationIfActive()
                        if (AurexLiteSponsorBlock.isYoutubeHost(url)) {
                            triggerYoutubeSponsorBlock(url)
                        }
                    }
                }
            }

            private fun injectPageEnhancements(view: WebView?, url: String?) {
                val wv = view ?: return
                wv.evaluateJavascript(APP_NATIVE_FEEL_JS, null)
                injectWebsiteLanguageScript(wv)
                val host = runCatching { Uri.parse(url.orEmpty()).host }.getOrNull()
                if (AurexAdBlocker.isHandsOffHost(host)) return
                val spLocal = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
                wv.evaluateJavascript("try{window.__axUseAurexPlayer=$useAurexPlayerEnabled;}catch(e){}", null)
                wv.evaluateJavascript(AurexLiteDark.standaloneCssJs(spLocal, host, darkWebEnabled, darkPreset, darkStrategy), null)
                if (!AurexAdBlocker.isFpExemptHost(host)) {
                    wv.evaluateJavascript(AurexAdBlocker.FINGERPRINT_SHIELD_JS, null)
                    wv.evaluateJavascript(AurexAdBlocker.WEBRTC_SHIELD_JS, null)
                }
                if (adblockEnabled) {
                    AurexAdBlocker.hostCosmeticJs(host)?.let { wv.evaluateJavascript(it, null) }
                    val hLow = host.orEmpty().lowercase(Locale.US)
                    if (hLow == "youtu.be" || hLow == "youtube.com" || hLow.endsWith(".youtube.com")) wv.evaluateJavascript(AurexAdBlocker.YT_CLEAN_JS, null)
                    val css = AurexAdBlocker.cosmeticCssForHost(host)
                    if (css.isNotEmpty()) {
                        val quoted = JSONObject.quote(css)
                        wv.evaluateJavascript(
                            "(function(){try{var st=document.getElementById('__axCosmetic');if(!st){st=document.createElement('style');st.id='__axCosmetic';(document.head||document.documentElement).appendChild(st);}st.textContent=$quoted;}catch(e){}})()",
                            null
                        )
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                injectPageEnhancements(view, url)
                dismissLaunchCover()
                if (!url.isNullOrBlank() && AurexLiteSponsorBlock.isYoutubeHost(url)) {
                    view?.evaluateJavascript(AurexLiteSponsorBlock.WATCHER_JS, null)
                    triggerYoutubeSponsorBlock(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                dismissLaunchCover()
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    currentPageHost = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
                    injectPageEnhancements(view, url)
                    if (!AurexAdBlocker.isHandsOffHost(currentPageHost)) {
                        view?.evaluateJavascript(
                            "if(!window.__lqPip){${AurexPipScripts.PIP_JS}}else{try{window.__lqPip.report&&window.__lqPip.report();window.__lqPip.reportAudio&&window.__lqPip.reportAudio();}catch(e){}}",
                            null
                        )
                    }
                    if (AurexLiteSponsorBlock.isYoutubeHost(url)) {
                        view?.evaluateJavascript(AurexLiteSponsorBlock.WATCHER_JS, null)
                        triggerYoutubeSponsorBlock(url)
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= 26) detail?.didCrash() == true else false
                AurexCrashVault.recordRendererGone("WebApp", crashed, currentPageHost)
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

    // -------------------------------------------------------------------------
    // Built-in Aurex Cinema Player Overlay (when useAurexPlayerEnabled == true)
    // -------------------------------------------------------------------------
    private fun enterNativeWebFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        exitFullscreen()
        val box = FrameLayout(this@AurexWebAppActivity).apply {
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
        applyImmersiveSystemBars(true)
        applyKeepScreenOn()
        refreshSystemPipParams()
    }

    /**
     * Unified inline Aurex Player inside the Shortcut App's own window — mirrors Aurex Browser's
     * inline web player 1:1 without launching external AurexPlayerActivity or merging tasks.
     */
    private fun enterInlineAurexPlayer() {
        if (!::webView.isInitialized || isFinishing || isDestroyed) return
        if (playerOverlay != null) return
        webView.evaluateJavascript(
            "(function(){try{return (window.__lqPip&&window.__lqPip.enter(true,true))?'1':'0';}catch(e){return '0';}})()"
        ) { raw ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            if (raw?.contains("1") == true) {
                openAurexPlayerOverlay()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun openAurexPlayerOverlay() {
        if (playerOverlay != null) return
        playerLocked = false
        playerHudVisible = true
        playerSpeedIdx = 1
        playerFitIdx = 0
        playerIsPlaying = true
        playerIsMuted = pipMuted

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
        }

        // Double-tap seek feedback badge
        val seekBadge = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(185, 16, 18, 24))
            }
            visibility = View.GONE
        }
        playerSeekBadge = seekBadge
        overlay.addView(
            seekBadge,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                bottomMargin = dp(64)
            }
        )

        val hud = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(110, 0, 0, 0))
        }
        playerHudContainer = hud

        fun makeCircleBtn(symbol: String, sizeDp: Int, textSp: Float, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = symbol
                textSize = textSp
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(150, 20, 24, 34))
                    setStroke(dp(1), Color.argb(65, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                    scheduleHidePlayerHud()
                }
            }

        fun makeHudPill(label: String, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.WHITE)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.argb(155, 20, 24, 34))
                    setStroke(dp(1), Color.argb(55, 255, 255, 255))
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                    scheduleHidePlayerHud()
                }
            }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }
        val closeBtn = makeCircleBtn("✕", 38, 15f) { exitAurexPlayerOverlay() }
        val titleTv = TextView(this).apply {
            text = currentPageTitle.ifBlank { appConfig.title }
            textSize = 14.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(10)
            }
        }
        playerTitleView = titleTv
        val pipBtn = makeHudPill("PiP") { enterBrowserPip() }
        val lockBtn = makeHudPill("Lock") {
            playerLocked = !playerLocked
            playerLockBtn?.text = if (playerLocked) "Unlock" else "Lock"
            if (playerLocked) {
                setPlayerHudVisible(false)
                Toast.makeText(this, "Controls locked — tap screen to unlock", Toast.LENGTH_SHORT).show()
            } else {
                setPlayerHudVisible(true)
            }
        }
        playerLockBtn = lockBtn
        topBar.addView(closeBtn)
        topBar.addView(titleTv)
        topBar.addView(pipBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        topBar.addView(lockBtn)
        hud.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Center Controls (-10s | Play/Pause | +10s)
        val centerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val rwBtn = makeCircleBtn("-10", 48, 13f) { seekPlayerBy(-10) }
        val ppBtn = makeCircleBtn("❚❚", 64, 22f) {
            playerIsPlaying = !playerIsPlaying
            playerPlayBtn?.text = if (playerIsPlaying) "❚❚" else "▶"
            webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.setPlay($playerIsPlaying);}catch(e){}", null)
        }
        playerPlayBtn = ppBtn
        val ffBtn = makeCircleBtn("+10", 48, 13f) { seekPlayerBy(10) }
        centerRow.addView(rwBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(28) })
        centerRow.addView(ppBtn, LinearLayout.LayoutParams(dp(64), dp(64)))
        centerRow.addView(ffBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(28) })
        hud.addView(centerRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Bottom Bar (SeekBar + Time + Speed / Fit / Mute)
        val bottomCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(14))
        }
        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val curTv = TextView(this).apply {
            text = "0:00"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
        }
        playerTimeCur = curTv
        val durTv = TextView(this).apply {
            text = "0:00"
            textSize = 11.5f
            setTextColor(Color.argb(200, 255, 255, 255))
            typeface = Typeface.MONOSPACE
        }
        playerTimeDur = durTv
        val seekBar = SeekBar(this).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && playerDurationSec > 0.0) {
                        val target = (progress / 1000.0) * playerDurationSec
                        playerTimeCur?.text = formatTimeSec(target)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    playerUserSeeking = true
                    uiHandler.removeCallbacks(playerHideHudRunnable)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    playerUserSeeking = false
                    if (playerDurationSec > 0.0 && sb != null) {
                        val target = (sb.progress / 1000.0) * playerDurationSec
                        webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.seekAbs($target);}catch(e){}", null)
                    }
                    scheduleHidePlayerHud()
                }
            })
        }
        playerSeekBar = seekBar
        seekRow.addView(curTv)
        seekRow.addView(seekBar)
        seekRow.addView(durTv)
        bottomCol.addView(seekRow)

        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val speedBtn = makeHudPill("1.0x") {
            playerSpeedIdx = (playerSpeedIdx + 1) % playerSpeeds.size
            val spd = playerSpeeds[playerSpeedIdx]
            playerSpeedBtn?.text = "${spd}x"
            webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.rate($spd);}catch(e){}", null)
        }
        playerSpeedBtn = speedBtn
        val fitBtn = makeHudPill("Fit") {
            playerFitIdx = (playerFitIdx + 1) % playerFitModes.size
            val mode = playerFitModes[playerFitIdx]
            playerFitBtn?.text = playerFitLabels[playerFitIdx]
            webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.fit('$mode',1);}catch(e){}", null)
        }
        playerFitBtn = fitBtn
        val muteBtn = makeHudPill(if (playerIsMuted) "Muted" else "Sound") {
            playerIsMuted = !playerIsMuted
            pipMuted = playerIsMuted
            playerMuteBtn?.text = if (playerIsMuted) "Muted" else "Sound"
            webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.mute($playerIsMuted);}catch(e){}", null)
        }
        playerMuteBtn = muteBtn
        toolsRow.addView(speedBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        toolsRow.addView(fitBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        toolsRow.addView(muteBtn)
        bottomCol.addView(toolsRow)
        hud.addView(bottomCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        overlay.addView(hud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Unlock pill shown when locked & tapped
        val unlockPill = makeHudPill("Unlock Controls") {
            playerLocked = false
            playerLockBtn?.text = "Lock"
            setPlayerHudVisible(true)
        }.apply { visibility = View.GONE }
        overlay.addView(
            unlockPill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(16)
                rightMargin = dp(16)
            }
        )

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (playerLocked) {
                    unlockPill.visibility = if (unlockPill.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    if (unlockPill.visibility == View.VISIBLE) {
                        uiHandler.postDelayed({ if (playerLocked) unlockPill.visibility = View.GONE }, 2600L)
                    }
                    return true
                }
                setPlayerHudVisible(!playerHudVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (playerLocked) return true
                val w = overlay.width.coerceAtLeast(1)
                if (e.x < w * 0.42f) {
                    seekPlayerBy(-10)
                } else if (e.x > w * 0.58f) {
                    seekPlayerBy(10)
                } else {
                    playerIsPlaying = !playerIsPlaying
                    playerPlayBtn?.text = if (playerIsPlaying) "❚❚" else "▶"
                    webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.setPlay($playerIsPlaying);}catch(e){}", null)
                }
                return true
            }
        })
        overlay.setOnTouchListener { _, ev ->
            gestureDetector.onTouchEvent(ev)
            true
        }

        rootContainer.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        playerOverlay = overlay
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        applyImmersiveSystemBars(true)
        applyKeepScreenOn()
        ViewCompat.requestApplyInsets(rootContainer)
        refreshSystemPipParams()
        scheduleHidePlayerHud()
        uiHandler.removeCallbacks(playerPollRunnable)
        uiHandler.post(playerPollRunnable)
    }

    private fun seekPlayerBy(deltaSec: Int) {
        webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.seek($deltaSec);}catch(e){}", null)
        playerSeekBadge?.let { b ->
            b.text = if (deltaSec > 0) "+${deltaSec}s" else "${deltaSec}s"
            b.visibility = View.VISIBLE
            b.alpha = 1f
            b.animate().cancel()
            b.animate().alpha(0f).setStartDelay(550L).setDuration(220L).withEndAction {
                b.visibility = View.GONE
            }.start()
        }
    }

    private fun setPlayerHudVisible(show: Boolean) {
        playerHudVisible = show
        val hud = playerHudContainer ?: return
        uiHandler.removeCallbacks(playerHideHudRunnable)
        if (show) {
            hud.visibility = View.VISIBLE
            hud.animate().alpha(1f).setDuration(150L).start()
            scheduleHidePlayerHud()
        } else {
            hud.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!playerHudVisible) hud.visibility = View.GONE
            }.start()
        }
    }

    private fun scheduleHidePlayerHud() {
        uiHandler.removeCallbacks(playerHideHudRunnable)
        if (playerOverlay != null && playerIsPlaying && !playerUserSeeking) {
            uiHandler.postDelayed(playerHideHudRunnable, 3400L)
        }
    }

    private fun parsePlayerInfoJson(raw: String?) {
        if (raw.isNullOrBlank() || raw == "null" || raw == "\"\"") return
        runCatching {
            val unquoted = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").optString("v")
            } else raw
            if (unquoted.isBlank()) return
            val j = JSONObject(unquoted)
            val t = j.optDouble("t", 0.0)
            val d = j.optDouble("d", 0.0)
            val p = j.optInt("p", 0) == 1
            playerIsPlaying = p
            playerPlayBtn?.text = if (p) "❚❚" else "▶"
            playerDurationSec = d
            if (!playerUserSeeking) {
                playerTimeCur?.text = formatTimeSec(t)
                playerTimeDur?.text = if (d > 0.0) formatTimeSec(d) else "LIVE"
                if (d > 0.0) {
                    playerSeekBar?.progress = ((t / d).coerceIn(0.0, 1.0) * 1000.0).toInt()
                }
            }
        }
    }

    private fun formatTimeSec(sec: Double): String {
        val s = sec.toLong().coerceAtLeast(0L)
        val hrs = s / 3600L
        val mins = (s % 3600L) / 60L
        val rem = s % 60L
        return if (hrs > 0L) String.format(Locale.US, "%d:%02d:%02d", hrs, mins, rem)
        else String.format(Locale.US, "%d:%02d", mins, rem)
    }

    private fun exitAurexPlayerOverlay(exitJsIsolation: Boolean = true) {
        val ov = playerOverlay ?: return
        playerOverlay = null
        playerHudContainer = null
        playerPlayBtn = null
        playerTimeCur = null
        playerTimeDur = null
        playerSeekBar = null
        playerSpeedBtn = null
        playerFitBtn = null
        playerMuteBtn = null
        playerLockBtn = null
        playerTitleView = null
        playerSeekBadge = null
        uiHandler.removeCallbacks(playerPollRunnable)
        uiHandler.removeCallbacks(playerHideHudRunnable)
        (ov.parent as? ViewGroup)?.removeView(ov)
        if (exitJsIsolation && ::webView.isInitialized) {
            webView.evaluateJavascript("try{if(window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null)
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        applyImmersiveSystemBars(false)
        applyKeepScreenOn()
        ViewCompat.requestApplyInsets(rootContainer)
        refreshSystemPipParams()
    }

    private fun applyImmersiveSystemBars(immersive: Boolean) {
        if (immersive) {
            AurexSystemBars.applyImmersive(window)
            window.decorView.post {
                val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
                if ((playerOverlay != null || fullscreenContainer != null) && !inPip) {
                    AurexSystemBars.applyImmersive(window)
                }
            }
        } else {
            AurexSystemBars.applyNormal(window)
        }
    }

    // -------------------------------------------------------------------------
    // Background Playback & Picture-in-Picture (PiP) Engine
    // -------------------------------------------------------------------------

    private fun syncLiveUrlFromWebView(): String {
        if (Looper.myLooper() == Looper.getMainLooper() && ::webView.isInitialized) {
            val live = runCatching { webView.url }.getOrNull().orEmpty().trim()
            if (live.startsWith("http", true) && live != currentUrl) {
                currentUrl = live
                currentPageHost = runCatching { Uri.parse(live).host }.getOrNull().orEmpty()
            }
        }
        return currentUrl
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

    private fun hasActiveMedia(): Boolean {
        val url = syncLiveUrlFromWebView()
        if (isNonVideoFeedPage(url)) return false
        val wvPlaying = ::webView.isInitialized && webView.isMediaPlaying && !webView.isMediaMuted
        return pipVideoState == 1 || pipVideoState == 3 ||
            pipAudioState == 1 || pipAudioState == 3 ||
            fullscreenContainer != null || playerOverlay != null || wvPlaying
    }

    private fun hasActiveVideoForPip(): Boolean {
        if (pipAudioMode) return false
        val url = syncLiveUrlFromWebView()
        if (isNonVideoFeedPage(url)) return false
        if (fullscreenContainer != null || playerOverlay != null) return true
        val wvPlaying = ::webView.isInitialized && webView.isMediaPlaying && !webView.isMediaMuted
        return (!pipMuted && (pipVideoState == 1 || pipVideoState == 3)) || wvPlaying
    }

    private fun syncBackgroundMediaFlag() {
        if (!::webView.isInitialized) return
        syncLiveUrlFromWebView()
        val allowBg = bgPlaybackEnabled && hasActiveMedia() && !AurexAdBlocker.isHandsOffHost(currentPageHost)
        webView.backgroundMediaActive = allowBg
    }

    private fun isThisPipHostActive(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) return true
        return isActivityResumed || playerOverlay != null || fullscreenContainer != null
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
                if (!isThisPipHostActive()) return
                val action = intent?.action ?: return
                if (!PipSupport.acceptTap(action)) return
                when (action) {
                    AurexHostBridge.ACTION_PIP_PLAY_PAUSE -> {
                        val wasPlaying = pipVideoState == 1 || pipVideoState == 3 || webView.isMediaPlaying
                        pipVideoState = if (wasPlaying) 2 else 1
                        webView.togglePlayPauseFromPip()
                        PipSupport.resetSent()
                        refreshSystemPipParams()
                        uiHandler.postDelayed({ refreshSystemPipParams() }, 420L)
                    }
                    AurexHostBridge.ACTION_PIP_NEXT -> {
                        webView.armBackgroundTransition(6_000L, forcePlaying = true)
                        webView.playNextFromPip()
                        uiHandler.postDelayed({ refreshSystemPipParams() }, 1_050L)
                    }
                    AurexHostBridge.ACTION_PIP_AUDIO -> {
                        pipAudioMode = true
                        suppressPipUntilMs = SystemClock.uptimeMillis() + 2_400L
                        webView.pipLowPower = true
                        webView.backgroundMediaActive = true
                        webView.armBackgroundTransition(5_200L, forcePlaying = true)
                        activateBackgroundPlaybackMode()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
                            runCatching { moveTaskToBack(true) }
                            uiHandler.postDelayed({
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
                                    runCatching {
                                        startActivity(Intent(Intent.ACTION_MAIN).apply {
                                            addCategory(Intent.CATEGORY_HOME)
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        })
                                    }
                                }
                            }, 420L)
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
        if (!pipEnabled || pipAudioMode) return false
        val now = SystemClock.uptimeMillis()
        if (now < suppressPipUntilMs) return false
        if (fromPause && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) return false
        if (!PipSupport.isScreenInteractiveAndUnlocked(this)) return false
        if (!hasActiveVideoForPip()) return false
        if (now < pipTrustUntilMs || fullscreenContainer != null || playerOverlay != null || pipVideoDur >= 5) return true
        val started = lastVideoPlayStartAt
        return started == 0L || (now - started) >= 500L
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
        val rect = if (::webView.isInitialized) webView.videoRectInWindow else null
        val viewH = if (::webView.isInitialized) webView.height else 0
        val isStretchedPortrait = rect != null && viewH > 0 &&
            rect.height() > rect.width() &&
            rect.height() >= (viewH * 0.7f).toInt()
        val w: Int
        val h: Int
        var sourceRect: Rect? = null
        if (pipVideoW > 0 && pipVideoH > 0) {
            w = pipVideoW
            h = pipVideoH
            if (rect != null && rect.width() >= 40 && rect.height() >= 40 && !isStretchedPortrait) {
                sourceRect = rect
            }
        } else if (rect != null && rect.width() >= 40 && rect.height() >= 40 && !isStretchedPortrait) {
            w = rect.width()
            h = rect.height()
            sourceRect = rect
        } else {
            w = 16
            h = 9
        }
        val playing = pipVideoState == 1 || pipVideoState == 3 || (::webView.isInitialized && webView.isMediaPlaying)
        val muted = PipSupport.mutedOr((::webView.isInitialized && webView.isMediaMuted) || pipMuted)
        val hasNext = PipSupport.hasNextOr((::webView.isInitialized && webView.hasNextMedia) || pipHasNext)
        builder.setAspectRatio(PipSupport.aspect(w, h))
        if (sourceRect != null) {
            runCatching { builder.setSourceRectHint(sourceRect) }
        }
        builder.setActions(PipSupport.buildActions(this, playing, muted, hasNext))
        PipSupport.applyMeta(
            builder,
            pipAudioTitle.ifBlank { currentPageTitle.ifBlank { appConfig.title } },
            pipAudioArtist.ifBlank { appConfig.host }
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
        if (!hasActiveVideoForPip()) return false
        pipEnterRequestedAtMs = SystemClock.uptimeMillis()
        return runCatching {
            playerOverlay?.visibility = View.GONE
            if (fullscreenContainer == null) {
                webView.armBackgroundTransition(5_200L, forcePlaying = true)
                webView.prepareForPip()
                webView.evaluateJavascript("try{if(window.__lqPip)window.__lqPip.enter(true);}catch(e){}", null)
            }
            PipSupport.resetSent()
            val entered = enterPictureInPictureMode(buildPipParams(allowAutoEnter = false))
            if (!entered) {
                if (playerOverlay != null) {
                    playerOverlay?.visibility = View.VISIBLE
                } else if (fullscreenContainer == null) {
                    webView.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null)
                }
            }
            entered
        }.getOrElse {
            if (playerOverlay != null) playerOverlay?.visibility = View.VISIBLE
            else if (fullscreenContainer == null) {
                runCatching { webView.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null) }
            }
            false
        }
    }

    override fun exitWithPip(): Boolean {
        if (!canTriggerAutoPipNow(fromPause = false)) return false
        return enterBrowserPip()
    }

    override fun suppressAutoPipImmediately() {
        pipVideoState = 0
        lastVideoPlayStartAt = 0L
        suppressPipUntilMs = SystemClock.uptimeMillis() + 1_400L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isFinishing && !isDestroyed) {
            runCatching { setPictureInPictureParams(buildPipParams(allowAutoEnter = false)) }
        }
    }

    override fun syncPipFromBridge(playing: Boolean, muted: Boolean, hasNext: Boolean) {
        pipMuted = muted
        pipHasNext = hasNext
        val liveUrl = syncLiveUrlFromWebView()
        val allow = playing && !muted && !isNonVideoFeedPage(liveUrl)
        if (allow) {
            if (pipVideoState == 0 || pipVideoState == 2) pipVideoState = 1
            if (lastVideoPlayStartAt == 0L) lastVideoPlayStartAt = SystemClock.uptimeMillis()
        } else if (pipVideoState == 1) {
            pipVideoState = 2
            lastVideoPlayStartAt = 0L
        }
        uiHandler.post {
            syncLiveUrlFromWebView()
            syncBackgroundMediaFlag()
            refreshSystemPipParams()
            updateBgNotificationIfActive()
        }
    }

    private fun ensureMediaHubBackendRegistered() {
        if (ownsBgService) return
        ownsBgService = true
        AurexCentralMediaHub.registerBackend(object : MediaBackend {
            override val sourceType: MediaSourceType = MediaSourceType.WEB_APP
            override fun play() {
                uiHandler.post {
                    if (!::webView.isInitialized) return@post
                    webView.backgroundMediaActive = true
                    runCatching { webView.onResume(); webView.resumeTimers() }
                    webView.playFromBg()
                    if (pipVideoState > 0) pipVideoState = 1 else pipAudioState = 1
                    updateBgNotificationIfActive()
                }
            }
            override fun pause() {
                uiHandler.post {
                    if (!::webView.isInitialized) return@post
                    runCatching { webView.onResume(); webView.resumeTimers() }
                    webView.pauseFromBg()
                    if (pipVideoState > 0) pipVideoState = 2 else pipAudioState = 2
                    updateBgNotificationIfActive()
                }
            }
            override fun toggle() {
                uiHandler.post {
                    val playingNow = pipVideoState == 1 || pipAudioState == 1 || (::webView.isInitialized && webView.isMediaPlaying)
                    if (playingNow) pause() else play()
                }
            }
            override fun next() {
                uiHandler.post {
                    if (!::webView.isInitialized) return@post
                    webView.backgroundMediaActive = true
                    runCatching { webView.onResume(); webView.resumeTimers() }
                    webView.armBackgroundTransition(6_000L, forcePlaying = true)
                    webView.playNextFromPip()
                }
            }
            override fun prev() {
                uiHandler.post {
                    if (!::webView.isInitialized) return@post
                    webView.backgroundMediaActive = true
                    runCatching { webView.onResume(); webView.resumeTimers() }
                    webView.armBackgroundTransition(6_000L, forcePlaying = true)
                    webView.playPrevFromPip()
                }
            }
            override fun seekTo(posMs: Long) {
                uiHandler.post {
                    if (!::webView.isInitialized) return@post
                    webView.backgroundMediaActive = true
                    runCatching { webView.onResume(); webView.resumeTimers() }
                    webView.seekToFromBg(posMs / 1000.0)
                }
            }
            override fun stop() {
                uiHandler.post {
                    pauseAllWebMedia()
                    pipVideoState = 0
                    pipAudioState = 0
                    ownsBgService = false
                    if (::webView.isInitialized) webView.backgroundMediaActive = false
                    AurexCentralMediaHub.stopSource(this@AurexWebAppActivity, MediaSourceType.WEB_APP)
                }
            }
        })
    }

    private fun activateBackgroundPlaybackMode() {
        if (!::webView.isInitialized) return
        webView.backgroundMediaActive = true
        webView.armBackgroundTransition(6_000L, forcePlaying = true)
        webView.evaluateJavascript(
            "try{if(window.__lqPip){window.__lqPip.enterAudio&&window.__lqPip.enterAudio();window.__lqPip.resume&&window.__lqPip.resume();}}catch(e){}",
            null
        )
        ensureMediaHubBackendRegistered()
        updateBgNotificationIfActive()
    }

    private fun updateBgNotificationIfActive() {
        if (!ownsBgService) return
        val title = pipAudioTitle.ifBlank { currentPageTitle.ifBlank { appConfig.title } }
        val sub = pipAudioArtist.ifBlank { appConfig.host.ifBlank { "Playing in background" } }
        val playing = pipVideoState == 1 || pipVideoState == 3 || pipAudioState == 1 || pipAudioState == 3 ||
            (::webView.isInitialized && webView.isMediaPlaying)
        AurexCentralMediaHub.updateFromSource(
            ctx = this,
            sourceType = MediaSourceType.WEB_APP,
            sourceId = appConfig.id,
            title = title,
            artist = sub,
            artworkUrl = pipAudioArt,
            isPlaying = playing,
            isVideo = pipVideoState > 0,
            isPrivate = false,
            showNotification = true,
            keepAliveWhenPaused = true
        )
    }

    private fun pauseAllWebMedia() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "try{if(window.__lqPip){window.__lqPip.pause&&window.__lqPip.pause();window.__lqPip.setAudioPlay&&window.__lqPip.setAudioPlay(false);}}catch(e){}",
            null
        )
    }

    private fun exitFullscreen() {
        fullscreenContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        fullscreenContainer = null
        runCatching { fullscreenCallback?.onCustomViewHidden() }
        fullscreenCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        applyImmersiveSystemBars(false)
        applyKeepScreenOn()
        ViewCompat.requestApplyInsets(rootContainer)
        refreshSystemPipParams()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        uiHandler.removeCallbacks(pipCloseCheckRunnable)
        pipAudioMode = false
        if (ownsBgService) {
            ownsBgService = false
            AurexCentralMediaHub.stopSource(this, MediaSourceType.WEB_APP)
            runCatching {
                webView.evaluateJavascript("try{window.__lqPip&&window.__lqPip.exitAudio&&window.__lqPip.exitAudio(false);}catch(e){}", null)
            }
        }
        // Reload config in case user edited this Web App from Aurex Browser Settings
        AurexWebAppStore.getById(this, appConfig.id)?.let { fresh ->
            val darkModeFlipped = fresh.darkMode != darkWebEnabled
            val darkPresetChanged = fresh.darkPreset != darkPreset || fresh.darkStrategy != darkStrategy
            val uaChanged = fresh.desktopMode != desktopModeEnabled
            val adblockChanged = fresh.adblock != adblockEnabled
            val edgeChanged = fresh.edgeToEdge != edgeToEdgeEnabled
            val playerChanged = fresh.useAurexPlayer != useAurexPlayerEnabled
            appConfig = fresh
            syncFieldsFromConfig()
            if (!pullToRefreshEnabled) hidePtrPill()
            applyTaskAppearance()
            applyKeepScreenOn()
            if (darkModeFlipped || darkPresetChanged || edgeChanged) applySystemBarsAndInsets()
            if (darkModeFlipped || darkPresetChanged) applyLiveDarkState(reloadIfNativeFlip = darkModeFlipped)
            if (playerChanged) syncAurexPlayerJsFlag()
            if (uaChanged) {
                applyUserAgent()
                webView.reload()
            } else if (adblockChanged) {
                webView.reload()
            }
        }
        val resumeUrl = syncLiveUrlFromWebView().ifBlank { appConfig.url }
        if (AurexLiteSponsorBlock.isYoutubeHost(resumeUrl)) {
            webView.evaluateJavascript(AurexLiteSponsorBlock.WATCHER_JS, null)
            triggerYoutubeSponsorBlock(resumeUrl, force = true)
        }
        runCatching {
            webView.pipLowPower = false
            webView.onResume()
            webView.resumeTimers()
            if (hasActiveMedia()) webView.reattachVideoSurface()
        }
        syncBackgroundMediaFlag()
        refreshSystemPipParams()
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        // Refresh live SPA URL right before checking PiP / BG playback
        syncLiveUrlFromWebView()
        // Try auto-PiP on Quick Switch / Recents / Home / notification switches
        tryEnterPipOnLeave(fromPause = true)
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!inPip) {
            syncBackgroundMediaFlag()
            if (bgPlaybackEnabled && hasActiveMedia()) {
                // Keep WebView alive and immediately promote to foreground media service
                // so Android never throttles or auto-pauses playback after ~2 seconds.
                webView.backgroundMediaActive = true
                webView.armBackgroundTransition(6_000L, forcePlaying = true)
                if (!ownsBgService) {
                    activateBackgroundPlaybackMode()
                }
            } else {
                runCatching { webView.onPause() }
            }
        }
    }

    override fun onStop() {
        runCatching { CookieManager.getInstance().flush() }
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!inPip && !isFinishing) {
            syncLiveUrlFromWebView()
            if (bgPlaybackEnabled && hasActiveMedia()) {
                if (!ownsBgService) {
                    activateBackgroundPlaybackMode()
                } else {
                    webView.backgroundMediaActive = true
                    webView.armBackgroundTransition(6_000L, forcePlaying = true)
                    updateBgNotificationIfActive()
                }
            } else if (!bgPlaybackEnabled) {
                pauseAllWebMedia()
                runCatching { webView.onPause() }
            } else {
                runCatching { webView.pauseTimers() }
            }
        }
        super.onStop()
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
        } else false
        val inPipNow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (transitioning && hasActiveVideoForPip()) {
            pipTransitioningAtMs = SystemClock.uptimeMillis()
            playerOverlay?.visibility = View.GONE
            if (fullscreenContainer == null) {
                webView.armBackgroundTransition(5_200L, forcePlaying = true)
                webView.prepareForPip()
                webView.evaluateJavascript("try{if(window.__lqPip)window.__lqPip.enter(true);}catch(e){}", null)
            }
        } else if (!inPipNow) {
            if (playerOverlay != null) {
                playerOverlay?.visibility = View.VISIBLE
            } else if (fullscreenContainer == null) {
                webView.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null)
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        ViewCompat.requestApplyInsets(rootContainer)
        if (isInPictureInPictureMode) {
            if (!hasActiveVideoForPip() && !pipEnteredForSession) {
                runCatching { moveTaskToBack(true) }
                return
            }
            pipEnteredForSession = true
            pipAudioMode = false
            PipSupport.resetSent()
            playerOverlay?.visibility = View.GONE
            webView.pipLowPower = true
            webView.backgroundMediaActive = true
            webView.armBackgroundTransition(5_200L, forcePlaying = true)
            webView.prepareForPip()
            if (fullscreenContainer == null) {
                webView.evaluateJavascript(
                    "try{if(window.__lqPip){window.__lqPip.enter(true);window.__lqPip.resume&&window.__lqPip.resume();}}catch(e){}",
                    null
                )
                for (delayMs in longArrayOf(180L, 480L, 1_050L)) {
                    uiHandler.postDelayed({
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode && hasActiveVideoForPip()) {
                            webView.evaluateJavascript("try{if(window.__lqPip&&window.__lqPip.resume)window.__lqPip.resume();}catch(e){}", null)
                        }
                    }, delayMs)
                }
                for (delayMs in longArrayOf(600L, 1_800L)) {
                    uiHandler.postDelayed({
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode && hasActiveVideoForPip()) {
                            webView.evaluateJavascript("try{if(window.__lqPip&&window.__lqPip.revive)window.__lqPip.revive();}catch(e){}", null)
                        }
                    }, delayMs)
                }
            }
            refreshSystemPipParams()
        } else {
            val wasInPip = pipEnteredForSession
            pipEnteredForSession = false
            webView.pipLowPower = pipAudioMode
            if (pipAudioMode) {
                activateBackgroundPlaybackMode()
                return
            }
            if (playerOverlay != null) {
                playerOverlay?.visibility = View.VISIBLE
            }
            val now = SystemClock.uptimeMillis()
            pipTrustUntilMs = now + 4_500L
            if (wasInPip) {
                // Schedule close-by-X check; cancelled immediately if Activity resumes to foreground
                uiHandler.removeCallbacks(pipCloseCheckRunnable)
                uiHandler.postDelayed(pipCloseCheckRunnable, 350L)
            }
            webView.onReturnFromPip(keepTransition = hasActiveMedia())
            if (playerOverlay == null && fullscreenContainer == null) {
                webView.evaluateJavascript("try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}", null)
            }
            runCatching {
                webView.onResume()
                webView.reattachVideoSurface()
            }
        }
    }

    private fun handleBackNavigation() {
        if (playerOverlay != null) {
            exitAurexPlayerOverlay()
            return
        }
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
        if (requestCode == REQ_FILE_CHOOSER) {
            val cb = fileChooserCb
            fileChooserCb = null
            val uri = if (resultCode == RESULT_OK) data?.data else null
            cb?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            return
        }
        if (requestCode == REQ_ICON_PICKER) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            if (uri != null) {
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    val saved = AurexWebAppStore.saveIconBytes(this, appConfig.id, bytes)
                    if (saved != null) {
                        AurexWebAppStore.updatePinnedShortcut(this, appConfig, saved)
                        Toast.makeText(this, "App icon updated", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableHighRefreshRate()
            val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
            if (playerOverlay == null && fullscreenContainer == null && !inPip) {
                applyImmersiveSystemBars(false)
            } else if ((playerOverlay != null || fullscreenContainer != null) && !inPip) {
                applyImmersiveSystemBars(true)
            }
        }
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
        if (wantsLandscape && fullscreenContainer == null && playerOverlay == null) return
        super.setRequestedOrientation(normalized)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (playerOverlay == null && fullscreenContainer == null && !inPip) {
            applyImmersiveSystemBars(false)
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
                    setReq.invoke(window.decorView, best.refreshRate)
                }
            }
        }
    }

    override fun onDestroy() {
        AurexLiteSponsorBlock.clearCache()
        kbSettleRunnable = null
        uiHandler.removeCallbacksAndMessages(null)
        pipReceiver?.let { runCatching { unregisterReceiver(it) } }
        pipReceiver = null
        AurexCentralMediaHub.unregisterBackend(MediaSourceType.WEB_APP)
        if (ownsBgService) {
            ownsBgService = false
            AurexCentralMediaHub.stopSource(this, MediaSourceType.WEB_APP)
        }
        exitAurexPlayerOverlay(exitJsIsolation = false)
        fileChooserCb?.onReceiveValue(null)
        fileChooserCb = null
        runCatching {
            webView.backgroundMediaActive = false
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }
}
