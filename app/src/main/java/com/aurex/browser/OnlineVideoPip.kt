package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Unified In-App PiP holder for online videos launched from Aurex Player / Continue Watching:
 * Mirrors [LocalVideoPip] 1:1 so Local and Online videos have the EXACT same Internal PiP inside
 * Aurex Player (`MediaHubActivity`) and only enter Android External System PiP when leaving the app!
 */
internal object OnlineVideoPip {
    private val mainHandler = Handler(Looper.getMainLooper())

    var ownerState: BrowserState? = null
        private set
    var tab: Tab? = null
        private set
    var webView: AurexWebView? = null
        private set
    @Volatile var tabId: Int = -1
        private set

    var active by mutableStateOf(false)
        private set
    var audioOnly by mutableStateOf(false)
    var isPlaying by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var url by mutableStateOf("")
        private set
    var hostLabel by mutableStateOf("")
        private set
    var aspectRatio by mutableFloatStateOf(16f / 9f)
        private set
    var thumbBmp by mutableStateOf<Bitmap?>(null)
        private set

    @Volatile var savedScreenRect: Rect? = null
        private set
    @Volatile var savedWidthDp: Float = 0f
        private set
    @Volatile var savedDockedRight: Boolean = true
        private set
    @Volatile var savedStashedSide: Int = 0
        private set
    var rectVersion by mutableIntStateOf(0)
        private set
    var attachToken by mutableIntStateOf(0)
        private set

    @Volatile var expandingToFull: Boolean = false
        private set
    private val clearExpandingRun = Runnable { expandingToFull = false }
    private val clearBufferingRun = Runnable { isBuffering = false }
    private var pendingThumbRun: Runnable? = null

    @Volatile var wantPlaying: Boolean = true
        private set
    @Volatile var lastReclaimedWantPlay: Boolean = false
        private set
    @Volatile private var silentAdoptPending: Boolean = false
    @Volatile private var stateLockUntilMs: Long = 0L
    private var appCtx: Context? = null

    fun ownsTab(id: Int): Boolean = active && tabId >= 0 && tabId == id

    fun ownsWebView(w: WebView?): Boolean = active && w != null && webView === w

    fun matchesUrl(targetUrl: String): Boolean {
        if (!active || targetUrl.isBlank()) return false
        val st = ownerState
        if (st != null && url.isNotBlank()) return st.sameVideoOrPage(url, targetUrl)
        val ytA = YtThumb.idOf(url)
        val ytB = YtThumb.idOf(targetUrl)
        if (ytA != null && ytB != null) return ytA == ytB
        return url.substringBefore('#').trimEnd('/') == targetUrl.substringBefore('#').trimEnd('/')
    }

    fun attach(
        ctx: Context,
        state: BrowserState,
        targetTab: Tab,
        preservedScreenRect: Rect? = null,
        startAudioOnly: Boolean = false,
        silent: Boolean = false
    ): Boolean {
        if (targetTab.incognito) return false
        val aw = targetTab.web as? AurexWebView ?: return false
        appCtx = ctx.applicationContext
        if (LocalVideoPip.active) LocalVideoPip.close(dismissCard = false)

        val liveUrl = runCatching { aw.url }.getOrNull()?.takeIf { it.startsWith("http", true) } ?: targetTab.url
        val cleanTitle = VideoPage.clean(targetTab.title).ifBlank {
            runCatching { Uri.parse(liveUrl).host.orEmpty().removePrefix("www.") }.getOrDefault("Online video")
        }
        val cleanHost = runCatching { Uri.parse(liveUrl).host.orEmpty().removePrefix("www.") }.getOrDefault("Online")
        val ar = if (targetTab.videoWidth > 16 && targetTab.videoHeight > 16) {
            (targetTab.videoWidth.toFloat() / targetTab.videoHeight.toFloat()).coerceIn(0.45f, 2.35f)
        } else {
            val isShort = liveUrl.contains("/shorts/", ignoreCase = true) || liveUrl.contains("/reel/", ignoreCase = true)
            if (isShort) 9f / 16f else 16f / 9f
        }

        ownerState = state
        tab = targetTab
        webView = aw
        tabId = targetTab.id
        url = liveUrl
        title = cleanTitle
        hostLabel = cleanHost
        aspectRatio = ar
        val playingAtAttach = targetTab.videoPlaying || aw.isMediaPlaying || (!targetTab.videoPaused && lastReclaimedWantPlay)
        wantPlaying = playingAtAttach
        isPlaying = playingAtAttach
        isBuffering = false
        stateLockUntilMs = SystemClock.uptimeMillis() + 1_400L
        hasNext = targetTab.mediaHasNext || aw.hasNextMedia || YtDlpEngine.isYoutubeUrl(liveUrl)
        audioOnly = startAudioOnly
        expandingToFull = false
        mainHandler.removeCallbacks(clearExpandingRun)

        if (preservedScreenRect != null && preservedScreenRect.width() > 40 && preservedScreenRect.height() > 40) {
            savedScreenRect = Rect(preservedScreenRect)
            rectVersion++
        } else if (!silent) {
            savedScreenRect = null
            savedStashedSide = 0
        }
        silentAdoptPending = silent
        attachToken++
        active = true

        runCatching {
            aw.armSeamlessReparent(4_500L)
            aw.settings.mediaPlaybackRequiresUserGesture = false
            aw.backgroundMediaActive = true
            aw.armBackgroundTransition(5_200L, forcePlaying = wantPlaying)
            aw.onResume()
            aw.resumeTimers()
            aw.evaluateJavascript(
                "(function(){try{var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(5200);p.enter&&p.enter(true);" +
                    (if (wantPlaying) "p.resume&&p.resume();" else "") +
                    "}}catch(e){}})()",
                null
            )
        }
        loadThumb(ctx.applicationContext, liveUrl)
        return true
    }

    private fun loadThumb(app: Context, targetUrl: String) {
        val cached = MediaThumbCache.peek("o:$targetUrl") ?: MediaThumbCache.peek(targetUrl)
        if (cached != null && !cached.isRecycled) {
            thumbBmp = cached
            return
        }
        thumbBmp = null
        val ytId = YtThumb.idOf(targetUrl) ?: return
        val cachedYt = MediaThumbCache.peek("yt:$ytId")
        if (cachedYt != null && !cachedYt.isRecycled) {
            thumbBmp = cachedYt
            return
        }
        MediaThumbCache.prefetchOnlineThumbs(app, listOf(targetUrl), diskOnly = false)
        pendingThumbRun?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingThumbRun = null
            if (!active || url != targetUrl) return@Runnable
            val hit = MediaThumbCache.peek("o:$targetUrl") ?: MediaThumbCache.peek("yt:$ytId")
            if (hit != null && !hit.isRecycled) thumbBmp = hit
        }
        pendingThumbRun = r
        mainHandler.postDelayed(r, 550L)
    }

    fun syncVideoState(t: Tab, vState: Int, width: Int, height: Int) {
        if (!ownsTab(t.id)) return
        val up = SystemClock.uptimeMillis()
        when (vState) {
            3 -> {
                isBuffering = true
                isPlaying = true
            }
            1 -> {
                isBuffering = false
                isPlaying = true
            }
            2 -> if (up >= stateLockUntilMs) {
                isBuffering = false
                isPlaying = false
            }
        }
        if (width > 16 && height > 16) {
            val cand = (width.toFloat() / height.toFloat()).coerceIn(0.45f, 2.35f)
            if (kotlin.math.abs(cand - aspectRatio) / aspectRatio.coerceAtLeast(0.45f) > 0.08f) {
                aspectRatio = cand
            }
        }
        val cleanTitle = VideoPage.clean(t.title)
        if (cleanTitle.isNotBlank()) title = cleanTitle
        if (t.url.startsWith("http", true)) {
            url = t.url
            hostLabel = runCatching { Uri.parse(t.url).host.orEmpty().removePrefix("www.") }.getOrDefault(hostLabel)
        }
        hasNext = t.mediaHasNext || webView?.hasNextMedia == true || YtDlpEngine.isYoutubeUrl(url)
    }

    fun onWebMediaState(playing: Boolean, muted: Boolean, next: Boolean) {
        @Suppress("UNUSED_EXPRESSION")
        muted
        if (!active) return
        val up = SystemClock.uptimeMillis()
        if (up >= stateLockUntilMs) {
            isPlaying = playing
            if (playing) isBuffering = false
        }
        hasNext = next || tab?.mediaHasNext == true || YtDlpEngine.isYoutubeUrl(url)
    }

    fun consumeSilentAdopt(): Boolean {
        val v = silentAdoptPending
        silentAdoptPending = false
        return v
    }

    fun markSilentReuse() {
        silentAdoptPending = true
    }

    fun recordScreenBounds(rect: Rect, widthDp: Float = 0f, dockedRight: Boolean? = null, stashedSide: Int? = null) {
        if (rect.width() > 40 && rect.height() > 40) {
            savedScreenRect = Rect(rect)
            rectVersion++
        }
        if (widthDp > 40f) savedWidthDp = widthDp
        if (dockedRight != null) savedDockedRight = dockedRight
        if (stashedSide != null) savedStashedSide = stashedSide
    }

    fun togglePlay() {
        val w = webView ?: return
        val t = tab ?: return
        val st = ownerState
        val want = !isPlaying
        wantPlaying = want
        isPlaying = want
        isBuffering = false
        stateLockUntilMs = SystemClock.uptimeMillis() + 900L
        if (want) {
            st?.claimMediaFocus(t)
            st?.startMediaService(t, force = true)
        } else {
            st?.pauseMediaService(t)
        }
        val js = "(function(){try{" +
            "window.__aurexBgTransitionUntil=0;" +
            "window.__aurexExplicitUserPause=" + (!want) + ";" +
            "var p=window.__lqPip;" +
            "if(p&&p.setPlay){p.setPlay($want);}" +
            "else{" +
                "var mp=document.getElementById('movie_player');" +
                "var v=(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video');" +
                "if($want){if(mp&&mp.playVideo)mp.playVideo();if(v){var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}}" +
                "else{if(mp&&mp.pauseVideo)mp.pauseVideo();if(v)v.pause();}" +
            "}" +
            "window.__aurexReport&&window.__aurexReport();" +
            "}catch(e){}})()"
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            w.backgroundMediaActive = true
            w.onResume()
            w.resumeTimers()
            w.evaluateJavascript(js, null)
        }
    }

    fun playNext() {
        val w = webView ?: return
        stateLockUntilMs = SystemClock.uptimeMillis() + 900L
        isBuffering = true
        runCatching {
            w.evaluateJavascript(
                "(function(){try{var p=window.__lqPip;if(p&&p.next)p.next();}catch(e){}})()",
                null
            )
        }
        mainHandler.removeCallbacks(clearBufferingRun)
        mainHandler.postDelayed(clearBufferingRun, 1_200L)
    }

    fun enterAudioOnly() {
        if (!active) return
        val keepPlay = wantPlaying || isPlaying
        stateLockUntilMs = SystemClock.uptimeMillis() + 1_800L
        val w = webView
        if (w != null && keepPlay) {
            w.armSeamlessReparent(4_500L)
            w.armBackgroundTransition(5_200L, forcePlaying = true)
        }
        audioOnly = true
        if (w == null) return
        val resumeJs = "(function(){try{var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(5200);p.resume&&p.resume();}}catch(e){}})()"
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            w.backgroundMediaActive = true
            w.onResume()
            w.resumeTimers()
            if (keepPlay) w.evaluateJavascript(resumeJs, null)
        }
        if (keepPlay) {
            for (dMs in longArrayOf(80L, 260L, 550L)) {
                mainHandler.postDelayed({
                    if (!active || !audioOnly || !wantPlaying || webView !== w) return@postDelayed
                    runCatching {
                        w.onResume()
                        w.resumeTimers()
                        w.evaluateJavascript(resumeJs, null)
                    }
                }, dMs)
            }
        }
    }

    fun restoreVideoPip() {
        if (!active) return
        audioOnly = false
        attachToken++
        val w = webView ?: return
        stateLockUntilMs = SystemClock.uptimeMillis() + 1_200L
        w.armSeamlessReparent(3_500L)
        w.ensureSeamlessPlayAfterAttach(wasPlaying = wantPlaying)
    }

    fun openFullPlayer(ctx: Context, seamlessCut: Boolean = false) {
        val w = webView ?: return
        if (!active || tab == null) return
        expandingToFull = true
        lastReclaimedWantPlay = wantPlaying
        stateLockUntilMs = SystemClock.uptimeMillis() + 1_500L
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.postDelayed(clearExpandingRun, 1_500L)
        // Arm JS + WebView reparent guards BEFORE leaving MediaHubActivity so audio & video never pause!
        w.armSeamlessReparent(4_500L)
        w.armBackgroundTransition(5_200L, forcePlaying = wantPlaying)
        runCatching {
            w.evaluateJavascript(
                "(function(){try{var p=window.__lqPip;if(p&&p.armTransition)p.armTransition(5200);}catch(e){}})()",
                null
            )
        }
        MainActivity.disableAutoPipNow()
        val wantLand = PlayerPrefs.autoLandscape(ctx) && aspectRatio >= 1.0f
        val i = Intent(ctx, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(MainActivity.EXTRA_OPEN, "reclaim_online_pip")
            putExtra(MainActivity.EXTRA_PLAYER_TRANSITION, !seamlessCut)
            putExtra(MainActivity.EXTRA_RESUME_PREFER_LANDSCAPE, wantLand)
        }
        val opts = if (seamlessCut) {
            android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()
        } else {
            MediaHubStore.playerOpenAnimBundle(ctx, wantLand)
        }
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }

    fun reclaim(): Tab? {
        if (!active) return null
        val t = tab
        lastReclaimedWantPlay = wantPlaying
        expandingToFull = false
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.removeCallbacks(clearBufferingRun)
        pendingThumbRun?.let { mainHandler.removeCallbacks(it) }
        pendingThumbRun = null
        active = false
        audioOnly = false
        silentAdoptPending = false
        tab = null
        webView = null
        tabId = -1
        ownerState = null
        // Do NOT detach w here! Let MainActivity's WebHost atomically move w (removeView -> addView) in ONE frame!
        return t
    }

    /** Seamlessly transfers an active online Internal PiP from Aurex Player into Aurex Browser's Mini-PiP. */
    fun handoffToBrowser(state: BrowserState): Boolean {
        if (!active || expandingToFull) return false
        val t = reclaim() ?: return false
        if (t !in state.tabs) return false
        val cur = state.tabs.getOrNull(state.current)
        val sameTab = cur != null && cur.id == t.id
        if (sameTab) {
            // User already has this video's webpage open in Browser -> exit PiP CSS and resume cleanly inside the webpage!
            val keepPlay = lastReclaimedWantPlay
            (t.web as? AurexWebView)?.let { w ->
                w.pipLowPower = false
                w.armSeamlessReparent(3_500L)
                w.armBackgroundTransition(4_200L, forcePlaying = keepPlay)
                w.onResume()
                w.resumeTimers()
            }
            t.web?.evaluateJavascript(
                "(function(){try{var p=window.__lqPip;if(p){p.exit&&p.exit();" +
                    (if (keepPlay) "p.resume&&p.resume();" else "") +
                    "}}catch(e){}})()",
                null
            )
        } else {
            // Keep the already-playing floating video alive seamlessly in Browser Mini-PiP until the user closes it!
            state.enterMiniPip(t, forceVideo = true)
        }
        return true
    }

    fun close(pauseVideo: Boolean = true, dismissCard: Boolean = true) {
        val t = tab
        val w = webView
        val st = ownerState
        if (t != null && st != null && !t.incognito) {
            st.snapshotInlineBrowserWatch(t)
        }
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.removeCallbacks(clearBufferingRun)
        pendingThumbRun?.let { mainHandler.removeCallbacks(it) }
        pendingThumbRun = null
        expandingToFull = false
        active = false
        audioOnly = false
        wantPlaying = false
        lastReclaimedWantPlay = false
        isPlaying = false
        isBuffering = false
        hasNext = false
        thumbBmp = null
        silentAdoptPending = false
        savedStashedSide = 0
        tab = null
        webView = null
        tabId = -1
        ownerState = null
        if (w != null) {
            runCatching { (w.parent as? ViewGroup)?.removeView(w) }
            if (pauseVideo) {
                w.backgroundMediaActive = false
                runCatching {
                    w.evaluateJavascript(
                        "(function(){try{window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;window.__lqNoBg=true;var p=window.__lqPip;if(p){p.pause&&p.pause();p.exit&&p.exit();}var mp=document.getElementById('movie_player');if(mp&&mp.pauseVideo)mp.pauseVideo();var ms=document.querySelectorAll('video,audio');for(var i=0;i<ms.length;i++){try{if(!ms[i].paused)ms[i].pause();}catch(e){}}}catch(e){}})()",
                        null
                    )
                }
            }
        }
        if (t != null && pauseVideo) {
            t.videoActive = false
            t.videoPlaying = false
            t.videoPaused = true
            if (dismissCard && st != null && st.mediaTab === t) {
                st.stopMediaService(t)
            }
        }
        if (st != null && st.inlinePlayer) {
            st.restoreBrowserTabAfterPipClose()
        }
        MediaHubActivity.dismissOrphanPipIfNeeded()
    }
}
