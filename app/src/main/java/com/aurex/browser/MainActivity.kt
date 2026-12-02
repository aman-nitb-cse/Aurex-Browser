package com.aurex.browser

import android.Manifest
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle

class MainActivity : ComponentActivity() {
    private lateinit var state: BrowserState

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!::state.isInitialized) return
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_PLAY_PAUSE)) return
                    Haptics.fireDetached(Hx.TAP)
                    val wasPlaying = state.tabs.getOrNull(state.current)?.videoPlaying == true
                    aurexWeb()?.togglePlayPauseFromPip()
                    pushPipState(playing = !wasPlaying)
                    schedulePipReconcile(420L)
                }
                ACTION_PIP_AUDIO -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_AUDIO)) return
                    Haptics.fireDetached(Hx.TAP)
                    enterAudioMode()
                }
                ACTION_PIP_NEXT -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_NEXT)) return
                    if (!PipSupport.hasNextOr(pipHasNext)) return
                    Haptics.fireDetached(Hx.TAP)
                    state.pipTrustUntil = maxOf(state.pipTrustUntil, System.currentTimeMillis() + 6_500L)
                    state.allowMediaResume()
                    aurexWeb()?.let { w ->
                        w.backgroundMediaActive = true
                        w.armBackgroundTransition(6_000L, forcePlaying = true)
                        w.playNextFromPip()
                    }
                    pushPipState(playing = true)
                    schedulePipReconcile(1_050L)
                }
                ACTION_PIP_NOOP -> Unit
                ACTION_PIP_CLOSE -> {
                    stopForPipClose()
                    moveTaskToBack(true)
                }
            }
        }
    }

    /** Starting one of our own screens also fires onUserLeaveHint; that must not open PiP. */
    private var suppressPip = false
    private var audioMode = false

    /** Last known mute state of the PiP video (flipped by the left PiP button). */
    private var pipMuted = false

    /** Whether a next video exists; the right PiP button is greyed out while this is false. */
    private var pipHasNext = true

    private fun pipTargetTab(): Tab? {
        val cur = state.tabs.getOrNull(state.current)
        if (cur != null && (state.inlinePlayer || cur.videoPlaying)) return cur
        val mini = state.miniPipTab
        if (mini != null && !state.miniPipAudioOnly && state.miniPipHasVideo &&
            (state.isVideoPlayingTab(mini) || state.miniPipPlaying)
        ) return mini
        return cur
    }

    private fun aurexWeb(): AurexWebView? =
        pipTargetTab()?.web as? AurexWebView

    /** Re-sends just the 3 PiP buttons (mute / play-pause / next) to the system. */
    private fun pushPipState(playing: Boolean? = null, muted: Boolean? = null, hasNext: Boolean? = null) {
        if (Build.VERSION.SDK_INT < 26 || !::state.isInitialized) return
        PipSupport.updatePipState(
            this,
            playing ?: (state.tabs.getOrNull(state.current)?.videoPlaying == true),
            muted ?: PipSupport.mutedOr(pipMuted),
            hasNext ?: PipSupport.hasNextOr(pipHasNext)
        )
    }

    /** One delayed re-read of the REAL state after a tap (replaces the old 3-step polling). Coalesced. */
    private var reconcileToken = 0
    private fun schedulePipReconcile(delayMs: Long) {
        val token = ++reconcileToken
        window?.decorView?.postDelayed({
            if (token != reconcileToken || !isInPictureInPictureMode) return@postDelayed
            aurexWeb()?.let { w -> w.evaluateJavascript("window.__aurexReport&&window.__aurexReport()", null) }
            lastPipKey = ""
            PipSupport.resetSent()
            updatePipParams()
        }, delayMs)
    }

    /**
     * PiP left button ("audio only"): the window goes away but the page video keeps running, so only
     * the sound is heard. The foreground service + wake lock keep it alive; the notification and the
     * next app launch bring the picture back (see onResume).
     */
    private fun enterAudioMode() {
        if (!::state.isInitialized || !state.backgroundPlay) return
        audioMode = true
        state.allowMediaResume()
        aurexWeb()?.let { it.backgroundMediaActive = true; it.pipLowPower = true; it.armBackgroundTransition() }
        state.startMediaService(force = true)
        moveTaskToBack(true)
        val dv = window?.decorView
        // Some launchers keep the PiP window after moveTaskToBack: send the task home as a fallback.
        dv?.postDelayed({
            if (audioMode && isInPictureInPictureMode) {
                runCatching {
                    startActivity(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }, 450L)
        // The system may pause the page while the window closes: nudge it back (the helper never
        // overrides a pause the user made).
        for (d in longArrayOf(500L, 1500L)) {
            dv?.postDelayed({ if (audioMode) state.pipCommand("resume()") }, d)
        }
    }

    private fun stopForPipClose() {
        val cur = state.tabs.getOrNull(state.current)
        (cur?.web as? AurexWebView)?.backgroundMediaActive = false
        cur?.web?.evaluateJavascript(
            "window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;window.__lqNoBg=true;setTimeout(function(){window.__lqNoBg=false},6000)", null
        )
        state.pipCommand("pause()")
        if (!state.backgroundPlay) BrowserMediaService.live?.dismissNow()
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        suppressPip = true
        // If nothing actually opens (no app found), the flag must not stay stuck.
        window?.decorView?.postDelayed({ suppressPip = false }, 1200)
        super.startActivity(intent, options)
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Full-page screenshots scroll and stitch (BrowserState.captureFullPage): WebView's slow whole-document
        // draw mode is no longer switched on, so scrolling stays light and no restart is needed.
        super.onCreate(savedInstanceState)
        // Rotation / resize: refresh the PiP source rect (cheap: params are only re-sent when the key changes).
        window.decorView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
            if (r - l != or2 - ol || b - t != ob - ot) updatePipParams()
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
            if (!sp.getBoolean("notifPermAsked", false)) {
                sp.edit().putBoolean("notifPermAsked", true).apply()
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        state = BrowserState(this)
        state.initialize(webUrlOf(intent))
        if (savedInstanceState == null) handleNotifTap(intent)
        requestHighRefreshRate()
        window.decorView.post {
            requestHighRefreshRate()
            StartupTimer.markFirstFrame(this)
            CrashVault.consumeLastCrashSummary(this)?.let { crashInfo ->
                if (::state.isInitialized) {
                    AppLog.warn("CrashRecovery", "Recovered from previous crash: $crashInfo")
                    state.notify("Recovered from a previous crash · Copy log in Settings → General")
                }
            }
        }

        val pipFilter = IntentFilter().apply {
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_AUDIO)
            addAction(ACTION_PIP_NEXT)
            addAction(ACTION_PIP_CLOSE)
            addAction(ACTION_PIP_NOOP)
        }
        ContextCompat.registerReceiver(
            this, pipReceiver, pipFilter, ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setContent {
            val targetAccent = Color(state.effectiveAccent)
            // A moving accent re-themes the whole tree on every frame, which is what made tab
            // switches and page loads stutter. Land on the colour in a single frame instead.
            val accent = targetAccent
            AurexTheme(
                accent = accent,
                glass = state.glass,
                haptics = state.haptics,
                glow = state.glow,
                mode = state.themeMode,
                hapticLevel = state.hapticLevel
            ) {
                val dark = LocalPalette.current.dark
                LaunchedEffect(dark, state.darkWeb) {
                    state.syncWebTheme(dark)
                }
                // Keep the PiP window shape and its play/pause button in sync with the video.
                val pipTab    = pipTargetTab()
                val vPlaying  = pipTab?.videoPlaying == true
                val vPaused   = pipTab?.videoPaused  == true
                val vw        = pipTab?.videoWidth    ?: 0
                val vh        = pipTab?.videoHeight   ?: 0
                val inlineOn  = state.inlinePlayer
                LaunchedEffect(vPlaying, vPaused, vw, vh, state.backgroundPlay, state.autoPip, state.current, state.miniPipTabId, state.miniPipAudioOnly, inlineOn, state.toolbarLocked) {
                    updatePipParams()
                    // Auto PiP arms itself once the video has played stably for AUTO_PIP_STABLE_MS
                    // (ads / previews never qualify), so the system flag is refreshed right after.
                    if (vPlaying && !inlineOn) {
                        delay(AUTO_PIP_STABLE_MS + 150L)
                        repeat(6) {
                            updatePipParams()
                            val curTab = pipTargetTab()
                            if (curTab == null || autoPipReady(curTab)) return@LaunchedEffect
                            delay(500L)
                        }
                    }
                }
                MainScreen(state)
                // Language change veil + start-up language setup page (LangUi.kt)
                LangOverlayHost()
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        if (::state.isInitialized) state.release()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        webUrlOf(intent)?.let { url ->
            if (::state.isInitialized) {
                state.openPanelRequest = null
                state.closePanelsTick++
                val onlyHome = state.tabs.size == 1 && state.tabs[0].isHome && !state.tabs[0].incognito
                if (onlyHome) state.load(state.tabs[0], url) else state.newTab(url)
            }
        }
        handleNotifTap(intent)
    }

    /** A tap on the download card opens the Downloads list; a tap on the player card opens the page where the video plays. */
    private fun handleNotifTap(i: Intent?) {
        if (i == null || !::state.isInitialized) return
        val what = i.getStringExtra(EXTRA_OPEN) ?: return
        i.removeExtra(EXTRA_OPEN)          // one shot: a later re-delivery of this intent must not reopen it
        when (what) {
            "downloads" -> state.openPanelRequest = Panel.Downloads
            "media" -> state.showMediaPage()
        }
    }

    /**
     * Only web addresses may come in from other apps. An explicit intent can carry any URI
     * (file:, content:, javascript: ...), which the browser would otherwise open in a tab.
     */
    private fun webUrlOf(i: Intent?): String? {
        val d = i?.data ?: return null
        val scheme = d.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https") d.toString() else null
    }

    /** Always 3 buttons, bottom centre: [audio/mute, play/pause, next]. See [PipSupport.buildActions]. */
    private fun pipActions(playing: Boolean): List<RemoteAction> =
        PipSupport.buildActions(this, playing, pipMuted, pipHasNext)

    /** What the PiP window currently shows; params are only re-sent when this really changes. */
    private var lastPipKey = ""

    private fun pipKey(): String {
        val cur = pipTargetTab()
        val a = PipSupport.aspect(cur?.videoWidth ?: 0, cur?.videoHeight ?: 0)
        val dv = window?.decorView
        return "${cur?.videoPlaying == true}|${a.numerator}/${a.denominator}|$pipMuted|$pipHasNext|${cur != null && autoPipReady(cur)}" +
            "|${state.inlinePlayer}|${dv?.width ?: 0}x${dv?.height ?: 0}"
    }

    private fun buildPipParams(freshHint: Boolean = false): PictureInPictureParams {
        lastPipKey = pipKey()
        PipSupport.resetSent()
        val current  = pipTargetTab()
        val isPlaying = current?.videoPlaying == true || (current?.web as? AurexWebView)?.isMediaPlaying == true
        val builder  = PictureInPictureParams.Builder()
            .setAspectRatio(PipSupport.aspect(current?.videoWidth ?: 0, current?.videoHeight ?: 0))
            .setActions(pipActions(isPlaying))
        // Smooth Android 12+ zoom-into-PiP source rect for BOTH InlinePlayer AND normal web videos!
        val srcRect = if (state.inlinePlayer) inlineVideoRect(current) else aurexWeb()?.videoRectInWindow
        srcRect?.let { builder.setSourceRectHint(it) }
        PipSupport.applyMeta(builder, current?.title, current?.url?.let { hostOf(it) })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(current != null && autoPipReady(current))
            builder.setSeamlessResizeEnabled(state.inlinePlayer)
        }
        return builder.build()
    }

    /** Where the letter-boxed video sits inside the window while the built-in player is open (window coordinates). */
    private fun inlineVideoRect(tab: Tab?): Rect? {
        val dv = window?.decorView ?: return null
        val w = dv.width
        val h = dv.height
        if (w <= 0 || h <= 0) return null
        val vw = tab?.videoWidth ?: 0
        val vh = tab?.videoHeight ?: 0
        if (vw <= 0 || vh <= 0) return Rect(0, 0, w, h)
        val ar = vw.toFloat() / vh.toFloat()
        val rw: Int
        val rh: Int
        if (ar > w.toFloat() / h.toFloat()) { rw = w; rh = (w / ar).toInt().coerceAtLeast(1) }
        else { rh = h; rw = (h * ar).toInt().coerceAtLeast(1) }
        val l = (w - rw) / 2
        val t = (h - rh) / 2
        return Rect(l, t, l + rw, t + rh)
    }

    /** Refresh the PiP window (aspect ratio and buttons) while a video plays or changes. */
    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < 26 || !::state.isInitialized) return
        if (pipKey() == lastPipKey) return
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

    /**
     * Thermal-friendly Adaptive Refresh Rate:
     * On Android 11+ (API 30+), letting SurfaceFlinger / LTPO manage refresh rate automatically gives
     * silky 120 FPS during touch/scroll/animations while dropping to 60/30/10 Hz on static pages & video
     * (hard-locking preferredDisplayModeId disabled LTPO and caused continuous display/GPU heat!).
     */
    private fun requestHighRefreshRate() {
        if (Build.VERSION.SDK_INT >= 30) return
        runCatching {
            @Suppress("DEPRECATION")
            val d = windowManager.defaultDisplay ?: return
            val cur = d.mode
            val best = d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight && it.refreshRate <= 120.5f }
                .maxByOrNull { it.refreshRate } ?: return
            val attrs = window.attributes
            attrs.preferredRefreshRate = best.refreshRate
            window.attributes = attrs
        }
    }

    /**
     * The one PiP entry point: toolbar button, menu, floating media button and leaving the app.
     * Works the same for YouTube, Instagram and every other website: the page is reduced to the
     * playing <video> (PIP_JS) and this window becomes the PiP window. Only opens while a real video
     * is playing in the current tab.
     */
    fun enterBrowserPip(): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        if (!state.backgroundPlay) {
            state.notify("Turn on Background playback to use Picture-in-Picture")
            return false
        }
        val mini = state.miniPipTab
        if (!state.inlinePlayer && state.tabs.getOrNull(state.current)?.videoPlaying != true &&
            mini != null && !state.miniPipAudioOnly && state.miniPipHasVideo &&
            (state.isVideoPlayingTab(mini) || state.miniPipPlaying)
        ) {
            state.promoteMiniPipForSystemPip()
        }
        val current = state.tabs.getOrNull(state.current)
        val inline = state.inlinePlayer
        if (inline) { if (current == null) return false }
        else if (current?.videoPlaying != true) return false
        if (isInPictureInPictureMode) return true
        state.allowMediaResume()
        aurexWeb()?.armBackgroundTransition(5_200L, forcePlaying = true)
        if (!inline) state.pipCommand("armTransition(5200);p.enter&&p.enter(true);p.resume&&p.resume()")
        // Controls fade out first so the system animates a clean, video-only frame into the window.
        state.pipEntering = true
        val ok = runCatching { enterPictureInPictureMode(buildPipParams(freshHint = true)) }.getOrDefault(false)
        if (!ok) state.pipEntering = false
        if (!ok && !inline) state.pipCommand("exit()")
        return ok
    }

    /**
     * Android 12+: fired the moment the system starts animating into PiP, also for the automatic
     * Home / gesture entry. Hides the player controls at once so they do not get shrunk into the window.
     */
    private var pipWasStashed = false

    @android.annotation.TargetApi(31)
    override fun onPictureInPictureUiStateChanged(uiState: android.app.PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(uiState)
        if (!::state.isInitialized) return
        if (uiState.isTransitioningToPip) {
            val mini = state.miniPipTab
            if (!state.inlinePlayer && state.tabs.getOrNull(state.current)?.videoPlaying != true &&
                mini != null && !state.miniPipAudioOnly && state.miniPipHasVideo &&
                (state.isVideoPlayingTab(mini) || state.miniPipPlaying)
            ) {
                state.promoteMiniPipForSystemPip()
            }
            // Arm media + reduce page to video BEFORE the Home-swipe PiP animation begins (zero pause / zero chrome flash!)
            state.pipEntering = true
            state.allowMediaResume()
            aurexWeb()?.armBackgroundTransition(5_200L, forcePlaying = true)
            if (!state.inlinePlayer) state.pipCommand("armTransition(5200);p.enter&&p.enter(true);p.resume&&p.resume()")
            window?.decorView?.postDelayed({
                if (!isDestroyed && !isInPictureInPictureMode) {
                    state.pipEntering = false
                    if (!state.inlinePlayer) state.pipCommand("exit()")
                }
            }, 1400L)
        }
        val stashedNow = uiState.isStashed
        if (pipWasStashed && !stashedNow && isInPictureInPictureMode) {
            // Waking PiP from screen-edge stash: nudge video frames cleanly so picture never freezes
            state.pipCommand("revive()")
        }
        pipWasStashed = stashedNow
    }

    /** A video has been playing stably for >= [AUTO_PIP_STABLE_MS] and auto PiP is on: leaving the app keeps it alive. */
    private fun autoPipReady(tab: Tab): Boolean {
        // Downloads / History / Tabs / Settings, the menu, the address editor or the find bar may be open in
        // front of the page: that must NOT block PiP. MainScreen closes all of them the moment PiP starts
        // (pipEntering / pipMode), so the window shows the video and coming back lands on the video page.
        // The built-in player owns the video (the user chose to watch it): no ad / preview filtering, ready at once.
        if (!state.effectiveAutoPip) return false
        if (state.inlinePlayer) return tab.videoPlaying
        if (isPureAudioSite(tab.url)) return false
        val stableSince = tab.videoPlayingStableSince
        val stableEnough = stableSince > 0L && System.currentTimeMillis() - stableSince >= AUTO_PIP_STABLE_MS
        return tab.videoPlaying && stableEnough
    }

    /**
     * Closing the app with Back (last tab, nothing to go back to) while a video plays: instead of
     * killing the video, the page video goes into PiP. Returns true when that started; the caller
     * finishes the activity only when it returns false.
     */
    fun exitWithPip(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !::state.isInitialized) return false
        if (suppressPip || isInPictureInPictureMode) return false
        val tab = pipTargetTab() ?: return false
        val playedFor = if (tab.videoPlayingStableSince > 0L) System.currentTimeMillis() - tab.videoPlayingStableSince else -1L
        if (!(autoPipReady(tab) || (state.effectiveAutoPip && tab.videoPlaying && playedFor >= 1_200L))) return false
        return enterBrowserPip()
    }

    /**
     * Fix 4: On older Android (< 12) where setAutoEnterEnabled is not available,
     * manually enter PiP when the user presses Home / leaves the app.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (suppressPip) return
        if (!::state.isInitialized || isInPictureInPictureMode) return
        val tab = pipTargetTab() ?: return
        // Require the video to have been playing stably for ≥ 3 s before auto-entering PiP.
        // This stops YouTube mid-roll ads (which are real <video> elements) from firing
        // PiP on every home-button press. A genuine watch session always exceeds 3 s.
        val now = System.currentTimeMillis()
        val playedFor = if (tab.videoPlayingStableSince > 0L) now - tab.videoPlayingStableSince else -1L
        // Safety net for the FIRST leave: the strict 3 s clock may have been reset by a buffering gap or an
        // ad -> main video hand-over although the user has been watching. A video playing >= 1.2 s counts.
        // No toolbarLocked check: a panel / menu / address bar in front of the page is closed on PiP entry.
        val autoEnter    = state.effectiveAutoPip && tab.videoPlaying &&
            (autoPipReady(tab) || playedFor >= 1_200L)
        // Hand-over to the background / PiP ONLY when PiP or Background playback is actually enabled!
        if (autoEnter || state.backgroundPlay) {
            if (tab.videoPlaying || tab.audioPlaying) aurexWeb()?.armBackgroundTransition(5_200L, forcePlaying = true)
            if (autoEnter) enterBrowserPip()
        } else {
            // Neither PiP nor Background playback is enabled: pause media cleanly before Android stops the Activity.
            state.pauseActiveMediaForBackground()
        }
    }

    companion object {
        /** A video must play this long before leaving the app auto-enters PiP (skips ads / previews). */
        const val AUTO_PIP_STABLE_MS = 1_800L
        /** String extra of a notification tap: "downloads" (download card) or "media" (player card). */
        const val EXTRA_OPEN = "aurex_open"
        const val ACTION_PIP_PLAY_PAUSE = "com.aurex.browser.BROWSER_PIP_PLAY_PAUSE"
        const val ACTION_PIP_AUDIO      = "com.aurex.browser.BROWSER_PIP_AUDIO"
        const val ACTION_PIP_CLOSE      = "com.aurex.browser.BROWSER_PIP_CLOSE"
        const val ACTION_PIP_NOOP       = "com.aurex.browser.BROWSER_PIP_NOOP"
        const val ACTION_PIP_NEXT       = "com.aurex.browser.BROWSER_PIP_NEXT"
    }

    /**
     * Fix 4: Called by Android whenever the PiP mode changes.
     *
     * Entering PiP:
     *  1. Hides all browser chrome (top bar, address bar, bottom nav) via [state.pipMode].
     *  2. Injects CSS that makes only the <video> visible and fullscreen inside the PiP window.
     *  3. Resumes playback if the video happened to pause during the transition.
     *
     * Leaving PiP:
     *  1. Removes the injected CSS so the page returns to its normal layout.
     *  2. Restores browser chrome.
     *  3. If the Activity is stopping (user closed PiP with X), pauses the video cleanly.
     */
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!::state.isInitialized) return

        // 1. Update Compose state → hides/shows all chrome.
        state.pipMode = isInPictureInPictureMode
        state.pipEntering = false

        if (isInPictureInPictureMode) {
            // Safety net for OEM ROMs that skip onPictureInPictureUiStateChanged when leaving from Internal PiP:
            val mini = state.miniPipTab
            if (!state.inlinePlayer && state.tabs.getOrNull(state.current)?.videoPlaying != true &&
                mini != null && !state.miniPipAudioOnly && state.miniPipHasVideo &&
                (state.isVideoPlayingTab(mini) || state.miniPipPlaying)
            ) {
                state.promoteMiniPipForSystemPip()
            }
            state.allowMediaResume()
            aurexWeb()?.let { w ->
                w.backgroundMediaActive = true
                w.pipLowPower = true
                w.armBackgroundTransition(5_200L, forcePlaying = true)
                w.prepareForPip()
            }
            // Pause all non-PiP background tabs immediately so PiP playback stays cool & battery-efficient!
            state.onAppBackgrounded(keepMedia = true)
            if (!state.inlinePlayer) state.pipCommand("armTransition(5200);p.enter&&p.enter(true)")
            updatePipParams()

            if (!state.inlinePlayer) state.togglePipVideoFullscreenCss(true)

            // Continue smoothly across any WebView detach/re-attach frame (always respects explicit user pause).
            state.pipCommand("resume()")
            for (delayMs in longArrayOf(180L, 480L, 1_050L)) {
                window?.decorView?.postDelayed({
                    if (this@MainActivity.isInPictureInPictureMode) {
                        aurexWeb()?.let { w -> w.onResume(); w.resumeTimers() }
                        state.pipCommand("resume()")
                    }
                }, delayMs)
            }
            for (delayMs in longArrayOf(600L, 1_800L)) {
                window?.decorView?.postDelayed({
                    if (this@MainActivity.isInPictureInPictureMode) state.pipCommand("revive()")
                }, delayMs)
            }
        } else {
            // 2. Remove the PiP CSS so the page renders normally again.
            state.togglePipVideoFullscreenCss(false)
            // Back in the browser. A video that was playing in PiP is trusted content from here on:
            // for 4 s a transient "no video" from the page's re-layout is ignored and the stable-play
            // clock is pre-filled, so Home / the PiP button / auto-enter work again at once.
            val retTab = state.tabs.getOrNull(state.current)
            val wasPlaying = retTab?.videoPlaying == true || aurexWeb()?.isMediaPlaying == true
            if (wasPlaying) {
                state.allowMediaResume()
                state.pipTrustUntil = System.currentTimeMillis() + 4_500L
                retTab?.videoPlayingStableSince = System.currentTimeMillis() - AUTO_PIP_STABLE_MS
                aurexWeb()?.armBackgroundTransition(4_200L, forcePlaying = true)
            }
            aurexWeb()?.let { w ->
                w.pipLowPower = false
                w.onReturnFromPip(keepTransition = wasPlaying)
            }
            lastPipKey = ""
            updatePipParams()
            window?.decorView?.postDelayed({ lastPipKey = ""; updatePipParams() }, 600L)
            window?.decorView?.postDelayed({ lastPipKey = ""; updatePipParams() }, 1800L)

            if (audioMode) return

            val closedWithX = lifecycle.currentState == Lifecycle.State.CREATED
            if (closedWithX) stopForPipClose()
            if (state.inlinePlayer && !closedWithX) {
                if (wasPlaying) {
                    aurexWeb()?.prepareForPip()
                    state.pipCommand("resume()")
                    window?.decorView?.postDelayed({
                        if (!isInPictureInPictureMode && state.inlinePlayer) state.pipCommand("resume()")
                    }, 300L)
                }
                return
            }
            state.inlinePlayer = false
            state.pipCommand("exit()")
            if (!closedWithX && wasPlaying) {
                window?.decorView?.postDelayed({
                    if (!isInPictureInPictureMode && !state.inlinePlayer) state.pipCommand("resume()")
                }, 320L)
            }
            state.releaseMediaIfIdle()
        }
    }

    override fun onResume() {
        if (::state.isInitialized) state.update.check()
        super.onResume()
        suppressPip = false
        if (::state.isInitialized) state.pipEntering = false
        if (audioMode && ::state.isInitialized) {
            audioMode = false
            aurexWeb()?.pipLowPower = false
            state.pipCommand("exit()")
        }
        if (::state.isInitialized) {
            BrowserState.markLive(state)
            state.pipMode = isInPictureInPictureMode
            state.onAppForegrounded()
            PlayerSync.onHostResumed()
            state.refreshDefaults()
            state.pruneInactiveTabs()
            state.pruneUnusedSitePermissions()
            PerfTier.refreshSystemMotion(this)
            state.applySettings()
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && ::state.isInitialized) {
            val ctrl = event.isCtrlPressed
            val alt = event.isAltPressed
            val shift = event.isShiftPressed
            val curTab = state.focusedTab ?: state.tabs.getOrNull(state.current)
            when {
                ctrl && !alt && event.keyCode == android.view.KeyEvent.KEYCODE_T -> {
                    val nt = state.newTab("", incognito = false, defer = false, select = true)
                    state.editTabId = nt.id
                    return true
                }
                ctrl && shift && event.keyCode == android.view.KeyEvent.KEYCODE_N -> {
                    val nt = state.newTab("", incognito = true, defer = false, select = true)
                    state.editTabId = nt.id
                    return true
                }
                ctrl && !alt && event.keyCode == android.view.KeyEvent.KEYCODE_W -> {
                    if (state.tabs.size > 1) state.closeTab(state.current)
                    return true
                }
                ctrl && !alt && event.keyCode == android.view.KeyEvent.KEYCODE_L -> {
                    curTab?.let { state.editTabId = it.id }
                    return true
                }
                ctrl && !alt && event.keyCode == android.view.KeyEvent.KEYCODE_F -> {
                    if (curTab != null && !curTab.isHome) state.findTriggerTick++
                    return true
                }
                (ctrl && !alt && event.keyCode == android.view.KeyEvent.KEYCODE_R) ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_F5 -> {
                    curTab?.web?.reload()
                    return true
                }
                ctrl && event.keyCode == android.view.KeyEvent.KEYCODE_TAB -> {
                    if (state.tabs.size > 1) {
                        val delta = if (shift) -1 else 1
                        val nextIdx = (state.current + delta + state.tabs.size) % state.tabs.size
                        state.selectTab(state.tabs[nextIdx])
                    }
                    return true
                }
                alt && event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (curTab?.web?.canGoBack() == true) { curTab.web?.goBack(); return true }
                }
                alt && event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (curTab?.web?.canGoForward() == true) { curTab.web?.goForward(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Fix 2: Do NOT call webView.onPause() or webView.pauseTimers() here.
     *
     * Android Activities remain in the PAUSED lifecycle state while PiP is active.
     * Calling those methods during onPause() freezes the video and kills all JS
     * timers exactly when the PiP window is trying to play. BrowserState.onPause()
     * only persists settings/session — it never touches the WebView.
     */
    override fun onPause() {
        if (::state.isInitialized) state.onPause() // saves session & prefs only
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // When leaving Aurex with no PiP / background media active, pause idle WebViews so background
        // webpages never burn CPU/battery or heat the phone while minimized or screen-off.
        if (::state.isInitialized) {
            val inPip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
            val keepBgMedia = inPip || audioMode || (state.backgroundPlay && state.tabs.any { it.videoPlaying || it.audioPlaying || (it.web as? AurexWebView)?.backgroundMediaActive == true })
            state.onAppBackgrounded(keepMedia = keepBgMedia)
        }
    }
}
