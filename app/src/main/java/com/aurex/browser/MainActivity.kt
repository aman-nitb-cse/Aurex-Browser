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
            if (!::state.isInitialized || Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) return
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_PLAY_PAUSE)) return
                    Haptics.fireDetached(Hx.TAP)
                    if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                        LocalVideoPip.togglePlay()
                        pushPipState(playing = LocalVideoPip.isPlaying)
                        return
                    }
                    val wasPlaying = state.tabs.getOrNull(state.current)?.videoPlaying == true
                    aurexWeb()?.togglePlayPauseFromPip()
                    pushPipState(playing = !wasPlaying)
                    schedulePipReconcile(420L)
                }
                ACTION_PIP_AUDIO -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_AUDIO)) return
                    Haptics.fireDetached(Hx.TAP)
                    if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                        LocalVideoPip.enterAudioOnly()
                        audioMode = true
                        moveTaskToBack(true)
                        return
                    }
                    enterAudioMode()
                }
                ACTION_PIP_NEXT -> {
                    if (!PipSupport.acceptTap(ACTION_PIP_NEXT)) return
                    if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                        if (!LocalVideoPip.hasNext) return
                        Haptics.fireDetached(Hx.TAP)
                        LocalVideoPip.playNext()
                        pushPipState(playing = true)
                        return
                    }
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
                    if (LocalVideoPip.active) {
                        LocalVideoPip.close()
                        moveTaskToBack(true)
                        return
                    }
                    stopForPipClose()
                    moveTaskToBack(true)
                }
            }
        }
    }

    /** Starting one of our own screens also fires onUserLeaveHint; that must not open PiP. */
    private var suppressPip = false
    private var audioMode = false
    private var returningToBrowserFromPip = false
    private var returningToBrowserAtMs = 0L
    private var pendingExpandLocalPipToPlayer = false
    private var dismissingPipForTakeover = false
    private var pipTransitioningAtMs = 0L
    private var pipEnterRequestedAtMs = 0L
    private val clearBlackoutFailsafe = Runnable {
        if (!isDestroyed && ::state.isInitialized) {
            state.playerHandoffBlackout = false
        }
    }
    private val pendingLocalPipCloseRun = Runnable {
        if (!isDestroyed && !isInPictureInPictureMode &&
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            LocalVideoPip.active && !LocalVideoPip.audioOnly && !audioMode
        ) {
            pendingExpandLocalPipToPlayer = false
            if (::state.isInitialized) state.playerHandoffBlackout = false
            LocalVideoPip.markExpandingFromSystemPip(false)
            LocalVideoPip.close()
        }
    }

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

    /** Called by [PipSupport.updatePipState] on video events: updates full PiP params without wiping autoEnterEnabled. */
    internal fun syncPipFromBridge(playing: Boolean, muted: Boolean, hasNext: Boolean) {
        if (Build.VERSION.SDK_INT < 26 || !::state.isInitialized || isDestroyed) return
        pipMuted = muted
        pipHasNext = hasNext
        lastPipKey = ""
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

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

    private var suppressPipToken = 0

    /**
     * Synchronously turns off Android 12+ `setAutoEnterEnabled` BEFORE leaving MainActivity
     * for another Activity/task so WindowManager NEVER auto-PiPs a webpage like Wikipedia!
     */
    internal fun suppressAutoPipImmediately() {
        suppressPip = true
        val tok = ++suppressPipToken
        if (::state.isInitialized) state.pipEntering = false
        lastPipKey = ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                setPictureInPictureParams(
                    PictureInPictureParams.Builder()
                        .setAutoEnterEnabled(false)
                        .build()
                )
            }
        }
        window?.decorView?.postDelayed({
            if (tok == suppressPipToken && !isDestroyed) {
                suppressPip = false
                lastPipKey = ""
                updatePipParams()
            }
        }, 1_400L)
    }

    internal fun dismissOrphanPip() {
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            val hasLocal = LocalVideoPip.active && !LocalVideoPip.audioOnly && !LocalVideoPip.expandingToFull
            val hasWeb = ::state.isInitialized && (state.inlinePlayer || state.tabs.getOrNull(state.current)?.videoPlaying == true)
            if (!hasLocal && !hasWeb) {
                if (::state.isInitialized) {
                    state.pipMode = false
                    state.pipEntering = false
                }
                runCatching { moveTaskToBack(true) }
            }
        }
    }

    /**
     * Called by [MediaCoordinator] whenever Aurex Player (Video / Audio / Vault) starts playback:
     * immediately disables Browser auto-PiP, exits inlinePlayer/PiP CSS, pauses WebView decoders,
     * and tears down any floating Browser Android System PiP window so it NEVER floats over Aurex Player!
     */
    internal fun dismissSystemPipForTakeover() {
        suppressAutoPipImmediately()
        audioMode = false
        pendingExpandLocalPipToPlayer = false
        returningToBrowserFromPip = false
        window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
        if (::state.isInitialized) {
            state.pipMode = false
            state.pipEntering = false
            state.inlinePlayer = false
            state.togglePipVideoFullscreenCss(false)
            state.pipCommand("pause();exit()")
            aurexWeb()?.let { w ->
                w.backgroundMediaActive = false
                w.pipLowPower = false
            }
        }
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            dismissingPipForTakeover = true
            if (::state.isInitialized) state.onPause()
            runCatching { moveTaskToBack(true) }
            // Failsafe for OEM ROMs (HyperOS/One UI) that occasionally ignore moveTaskToBack on a pinned task
            // while another task is foreground: retry once, then finish() cleanly (tabs are already persisted).
            window?.decorView?.postDelayed({
                if (!isDestroyed && !isFinishing && isInPictureInPictureMode &&
                    MediaCoordinator.activeOwner != MediaOwner.BROWSER
                ) {
                    runCatching { moveTaskToBack(true) }
                    window?.decorView?.postDelayed({
                        if (!isDestroyed && !isFinishing && isInPictureInPictureMode &&
                            MediaCoordinator.activeOwner != MediaOwner.BROWSER
                        ) {
                            if (::state.isInitialized) state.onPause()
                            runCatching { finish() }
                        }
                    }, 220L)
                }
            }, 180L)
        }
    }

    /** Called when Aurex Player (`MediaHubActivity`) opens while MainActivity is in System PiP hosting `LocalVideoPip`. */
    internal fun handoffLocalPipToMediaHub(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) return false
        if (!LocalVideoPip.active || LocalVideoPip.audioOnly) return false
        val dv = window?.decorView
        if (dv != null && dv.width > 40 && dv.height > 40) {
            val loc = IntArray(2)
            dv.getLocationOnScreen(loc)
            if (loc[0] != 0 || loc[1] != 0) {
                LocalVideoPip.recordScreenBounds(Rect(loc[0], loc[1], loc[0] + dv.width, loc[1] + dv.height))
            }
        }
        LocalVideoPip.markSilentReuse()
        if (::state.isInitialized) {
            state.pipMode = false
            state.pipEntering = false
        }
        runCatching { moveTaskToBack(true) }
        return true
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        suppressAutoPipImmediately()
        super.startActivity(intent, options)
    }

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        suppressAutoPipImmediately()
        super.startActivityForResult(intent, requestCode, options)
    }

    @Suppress("DEPRECATION")
    override fun startIntentSenderForResult(
        intent: android.content.IntentSender,
        requestCode: Int,
        fillInIntent: Intent?,
        flagsMask: Int,
        flagsValues: Int,
        extraFlags: Int,
        options: Bundle?
    ) {
        suppressAutoPipImmediately()
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Full-page screenshots scroll and stitch (BrowserState.captureFullPage): WebView's slow whole-document
        // draw mode is no longer switched on, so scrolling stays light and no restart is needed.
        super.onCreate(savedInstanceState)
        live = this
        // Rotation / resize: refresh the PiP source rect (cheap: params are only re-sent when the key changes).
        window.decorView.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or2, ob ->
            if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode && LocalVideoPip.active && !LocalVideoPip.audioOnly && v.width > 40 && v.height > 40) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                LocalVideoPip.recordScreenBounds(Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height))
            }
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
                hapticLevel = state.hapticLevel,
                bgGlow = state.bgGlow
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
                LaunchedEffect(vPlaying, vPaused, vw, vh, state.backgroundPlay, state.autoPip, state.current, state.miniPipTabId, state.miniPipAudioOnly, inlineOn, state.toolbarLocked, LocalVideoPip.active, LocalVideoPip.audioOnly, LocalVideoPip.isPlaying, LocalVideoPip.rectVersion) {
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
        if (live === this) live = null
        runCatching { unregisterReceiver(pipReceiver) }
        if (::state.isInitialized) state.release()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val isBrowserOpenIntent =
            (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) ||
            webUrlOf(intent) != null ||
            intent.hasExtra(EXTRA_OPEN)
        if (isBrowserOpenIntent && (isInPictureInPictureMode || pendingExpandLocalPipToPlayer || LocalVideoPip.expandingFromSystemPip || (LocalVideoPip.active && !LocalVideoPip.audioOnly))) {
            // User explicitly tapped Aurex Browser icon / link / notification (NOT PiP Expand): stay in Browser!
            returningToBrowserFromPip = true
            returningToBrowserAtMs = android.os.SystemClock.uptimeMillis()
            pendingExpandLocalPipToPlayer = false
            window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
            window?.decorView?.removeCallbacks(clearBlackoutFailsafe)
            if (::state.isInitialized) state.playerHandoffBlackout = false
            LocalVideoPip.markExpandingFromSystemPip(false)
        }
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
            "player_settings" -> {
                if (state.inlinePlayer) state.exitInlinePlayer()
                state.settingsTab = 20
                state.openPanelRequest = Panel.Settings
            }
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
            "|${state.inlinePlayer}|${dv?.width ?: 0}x${dv?.height ?: 0}" +
            "|${LocalVideoPip.active}|${LocalVideoPip.audioOnly}|${LocalVideoPip.isPlaying}|${LocalVideoPip.rectVersion}|$suppressPip"
    }

    private fun buildPipParams(freshHint: Boolean = false): PictureInPictureParams {
        lastPipKey = pipKey()
        PipSupport.resetSent()
        if (LocalVideoPip.active && !LocalVideoPip.audioOnly && LocalVideoPip.isPlaying && !LocalVideoPip.expandingToFull) {
            val ar = LocalVideoPip.aspectRatio.coerceIn(0.45f, 2.35f)
            val wHint = (ar * 1000f).toInt().coerceAtLeast(450)
            val b = PictureInPictureParams.Builder()
                .setAspectRatio(PipSupport.aspect(wHint, 1000))
                .setActions(PipSupport.buildActions(this, LocalVideoPip.isPlaying, false, LocalVideoPip.hasNext))
            LocalVideoPip.savedScreenRect?.takeIf { it.width() > 40 && it.height() > 40 }?.let { b.setSourceRectHint(it) }
            PipSupport.applyMeta(b, LocalVideoPip.title, "Aurex Player")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                b.setAutoEnterEnabled(!suppressPip && state.effectiveAutoPip)
                b.setSeamlessResizeEnabled(true)
            }
            return b.build()
        }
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
            builder.setAutoEnterEnabled(!suppressPip && !LocalVideoPip.expandingToFull && current != null && autoPipReady(current))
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
        if (ok) pipEnterRequestedAtMs = android.os.SystemClock.uptimeMillis()
        else state.pipEntering = false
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
            if (suppressPip || LocalVideoPip.expandingToFull) {
                state.pipEntering = false
                return
            }
            pipTransitioningAtMs = android.os.SystemClock.uptimeMillis()
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly && LocalVideoPip.isPlaying) {
                state.pipEntering = true
                window?.decorView?.postDelayed({
                    if (!isDestroyed && !isInPictureInPictureMode) state.pipEntering = false
                }, 1_200L)
                return
            }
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
        } else if (!isInPictureInPictureMode) {
            pipTransitioningAtMs = 0L
        }
        val stashedNow = uiState.isStashed
        if (pipWasStashed && !stashedNow && isInPictureInPictureMode) {
            // Waking PiP from screen-edge stash: nudge video frames cleanly so picture never freezes
            state.pipCommand("revive()")
        }
        pipWasStashed = stashedNow
    }

    /** True whenever a real video is playing and Auto PiP is enabled (ready for Home, Quick Switch, or Recents). */
    private fun autoPipReady(tab: Tab): Boolean {
        if (!state.effectiveAutoPip) return false
        if (MediaCoordinator.activeOwner == MediaOwner.PLAYER_VIDEO || MediaCoordinator.activeOwner == MediaOwner.AUDIO_ENGINE) {
            return false
        }
        val webPlaying = (tab.web as? AurexWebView)?.isMediaPlaying == true
        if (state.inlinePlayer) return tab.videoPlaying || webPlaying
        if (isPureAudioSite(tab.url)) return false
        val playing = tab.videoPlaying || (tab.videoActive && webPlaying)
        if (!playing) return false
        val now = System.currentTimeMillis()
        val playedFor = if (tab.videoPlayingStableSince > 0L) now - tab.videoPlayingStableSince else 0L
        return playedFor >= AUTO_PIP_STABLE_MS || tab.videoDurationSec >= 5 || now < state.pipTrustUntil
    }

    /**
     * Unified PiP trigger for EVERY exit/app-switch method (Home swipe, navigation pill Quick Switch,
     * Recents -> another app, notification tap, or Back exit).
     */
    private fun tryEnterPipOnLeave(fromPause: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !::state.isInitialized) return false
        if (suppressPip || DeviceAuth.promptActive || audioMode || dismissingPipForTakeover || LocalVideoPip.expandingToFull) return false
        if (isInPictureInPictureMode || isFinishing || isChangingConfigurations) return false
        if (fromPause && isInMultiWindowMode) return false
        val nowUp = android.os.SystemClock.uptimeMillis()
        if (nowUp - pipEnterRequestedAtMs < 900L) return true
        if (nowUp - pipTransitioningAtMs < 1_200L) return true
        if (fromPause && !PipSupport.isScreenInteractiveAndUnlocked(this)) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false

        if (LocalVideoPip.active && !LocalVideoPip.audioOnly && LocalVideoPip.isPlaying && state.effectiveAutoPip) {
            state.pipEntering = true
            val ok = runCatching { enterPictureInPictureMode(buildPipParams(freshHint = true)) }.getOrDefault(false)
            if (ok) pipEnterRequestedAtMs = nowUp else state.pipEntering = false
            return ok
        }
        val tab = pipTargetTab() ?: return false
        val autoEnter = autoPipReady(tab)
        if (autoEnter) {
            aurexWeb()?.armBackgroundTransition(5_200L, forcePlaying = true)
            return enterBrowserPip()
        }
        if (!fromPause) {
            if (state.backgroundPlay) {
                if (tab.videoPlaying || tab.audioPlaying) aurexWeb()?.armBackgroundTransition(5_200L, forcePlaying = true)
            } else {
                state.pauseActiveMediaForBackground()
            }
        }
        return false
    }

    /**
     * Closing the app with Back (last tab, nothing to go back to) while a video plays: instead of
     * killing the video, the page video goes into PiP. Returns true when that started; the caller
     * finishes the activity only when it returns false.
     */
    fun exitWithPip(): Boolean = tryEnterPipOnLeave(fromPause = false)

    @android.annotation.TargetApi(31)
    override fun onPictureInPictureRequested(): Boolean {
        if (tryEnterPipOnLeave(fromPause = false)) return true
        return super.onPictureInPictureRequested()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        tryEnterPipOnLeave(fromPause = false)
    }

    companion object {
        @Volatile var live: MainActivity? = null
            private set

        fun disableAutoPipNow() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.suppressAutoPipImmediately()
            } else {
                act.runOnUiThread { act.suppressAutoPipImmediately() }
            }
        }

        fun dismissOrphanPipIfNeeded() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.dismissOrphanPip()
            } else {
                act.runOnUiThread { act.dismissOrphanPip() }
            }
        }

        fun dismissSystemPipForMediaTakeover() {
            val act = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.dismissSystemPipForTakeover()
            } else {
                act.runOnUiThread { act.dismissSystemPipForTakeover() }
            }
        }

        fun absorbLocalPipToMediaHub(): Boolean {
            val act = live ?: return false
            return if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                act.handoffLocalPipToMediaHub()
            } else {
                var ok = false
                act.runOnUiThread { ok = act.handoffLocalPipToMediaHub() }
                ok
            }
        }
        /** A video must play this long before leaving the app auto-enters PiP (skips ads / previews). */
        const val AUTO_PIP_STABLE_MS = 600L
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

        val hasLocalPipVideo = LocalVideoPip.active && !LocalVideoPip.audioOnly && !LocalVideoPip.expandingToFull

        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        if (isInPictureInPictureMode) {
            val takenOverByPlayer = MediaCoordinator.activeOwner == MediaOwner.PLAYER_VIDEO ||
                MediaCoordinator.activeOwner == MediaOwner.AUDIO_ENGINE
            val mini = state.miniPipTab
            val hasMiniWebVideo = mini != null && !state.miniPipAudioOnly && state.miniPipHasVideo &&
                (state.isVideoPlayingTab(mini) || state.miniPipPlaying)
            val hasWebVideo = state.inlinePlayer || (state.tabs.getOrNull(state.current)?.videoPlaying == true) || hasMiniWebVideo
            if (takenOverByPlayer || (!hasLocalPipVideo && !hasWebVideo)) {
                // Hard safety guard: NEVER allow a plain webpage or preempted browser video to float in System PiP!
                dismissingPipForTakeover = true
                state.pipMode = false
                state.pipEntering = false
                runCatching { moveTaskToBack(true) }
                return
            }
            state.pipMode = true
            state.pipEntering = false
            if (hasLocalPipVideo) {
                // LocalVideoPip owns System PiP: keep browser tabs cool without injecting WebView PiP CSS!
                returningToBrowserFromPip = false
                pendingExpandLocalPipToPlayer = false
                window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
                state.onAppBackgrounded(keepMedia = true)
                updatePipParams()
                return
            }
            // Safety net for OEM ROMs that skip onPictureInPictureUiStateChanged when leaving from Internal PiP:
            if (!state.inlinePlayer && state.tabs.getOrNull(state.current)?.videoPlaying != true && hasMiniWebVideo) {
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
            state.pipMode = false
            state.pipEntering = false
            if (dismissingPipForTakeover) {
                dismissingPipForTakeover = false
                state.inlinePlayer = false
                state.togglePipVideoFullscreenCss(false)
                state.pipCommand("pause();exit()")
                aurexWeb()?.let { w ->
                    w.backgroundMediaActive = false
                    w.pipLowPower = false
                }
                state.onAppBackgrounded(keepMedia = false)
                lastPipKey = ""
                updatePipParams()
                return
            }
            if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
                if (audioMode) {
                    pendingExpandLocalPipToPlayer = false
                    window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
                    lastPipKey = ""
                    updatePipParams()
                    return
                }
                val recentBrowserIntent = returningToBrowserFromPip ||
                    (android.os.SystemClock.uptimeMillis() - returningToBrowserAtMs) < 700L
                if (recentBrowserIntent) {
                    returningToBrowserFromPip = false
                    pendingExpandLocalPipToPlayer = false
                    window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
                    LocalVideoPip.markExpandingFromSystemPip(false)
                    LocalVideoPip.markSilentReuse()
                    lastPipKey = ""
                    updatePipParams()
                    return
                }
                // User tapped Expand ([ ]) on External System PiP of Aurex Player's video:
                //  1. Lock pure-black blackout veil (`state.playerHandoffBlackout = true`, independent of LocalVideoPip.active)
                //     so Browser/Wikipedia can NEVER appear for even 1 frame during handoff.
                //  2. Arm 340ms X-close detector (canceled immediately when onStart() fires for Expand).
                //  3. Launch PlayerActivity IN-TASK with 0ms cut (`seamlessCut = true`) as soon as STARTED!
                pendingExpandLocalPipToPlayer = true
                state.playerHandoffBlackout = true
                LocalVideoPip.markExpandingFromSystemPip(true)
                lastPipKey = ""
                window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
                window?.decorView?.removeCallbacks(clearBlackoutFailsafe)
                window?.decorView?.postDelayed(pendingLocalPipCloseRun, 340L)
                window?.decorView?.postDelayed(clearBlackoutFailsafe, 1_600L)
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    dispatchPendingLocalPipExpand()
                }
                return
            }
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
            if (closedWithX) {
                if (LocalVideoPip.active) LocalVideoPip.close()
                stopForPipClose()
            }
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

    private fun dispatchPendingLocalPipExpand() {
        window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
        if (!pendingExpandLocalPipToPlayer) return
        pendingExpandLocalPipToPlayer = false
        val recentBrowserIntent = returningToBrowserFromPip ||
            (android.os.SystemClock.uptimeMillis() - returningToBrowserAtMs) < 700L
        if (recentBrowserIntent) {
            returningToBrowserFromPip = false
            if (::state.isInitialized) state.playerHandoffBlackout = false
            LocalVideoPip.markExpandingFromSystemPip(false)
            LocalVideoPip.markSilentReuse()
            lastPipKey = ""
            updatePipParams()
            return
        }
        if (LocalVideoPip.active && !LocalVideoPip.audioOnly) {
            if (::state.isInitialized) state.playerHandoffBlackout = true
            LocalVideoPip.openFullPlayer(this@MainActivity, seamlessCut = true)
        } else {
            if (::state.isInitialized) state.playerHandoffBlackout = false
            LocalVideoPip.markExpandingFromSystemPip(false)
        }
    }

    override fun onStart() {
        super.onStart()
        window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
        if (pendingExpandLocalPipToPlayer && LocalVideoPip.active && !LocalVideoPip.audioOnly) {
            dispatchPendingLocalPipExpand()
        }
    }

    override fun onResume() {
        super.onResume()
        window?.decorView?.removeCallbacks(pendingLocalPipCloseRun)
        suppressPip = false
        dismissingPipForTakeover = false
        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        if (pendingExpandLocalPipToPlayer && LocalVideoPip.active && !LocalVideoPip.audioOnly) {
            dispatchPendingLocalPipExpand()
        } else {
            if (::state.isInitialized && state.playerHandoffBlackout && !LocalVideoPip.expandingToFull) {
                state.playerHandoffBlackout = false
            }
            // Immediately convert any active External System PiP of Aurex Player into Internal In-App PiP!
            if (!PlayerActivity.absorbToInternalPip()) MediaHubActivity.absorbLocalPipToBrowser()
        }
        if (::state.isInitialized) state.pipEntering = false
        if (audioMode && ::state.isInitialized) {
            audioMode = false
            if (!LocalVideoPip.active) {
                aurexWeb()?.pipLowPower = false
                state.pipCommand("exit()")
            }
        }
        if (::state.isInitialized) {
            BrowserState.markLive(state)
            state.pipMode = isInPictureInPictureMode
            state.onAppForegrounded()
            PlayerSync.onHostResumed()
            PerfTier.refreshSystemMotion(this)
            Haptics.refreshSystemSetting(this)
            // Defer non-visual housekeeping off Frame 0 so app-switch & PiP transitions stay locked at 120 FPS!
            window?.decorView?.postDelayed({
                if (!isFinishing && !isDestroyed && ::state.isInitialized) {
                    state.update.check()
                    state.refreshDefaults()
                    state.pruneInactiveTabs()
                    state.pruneUnusedSitePermissions()
                }
            }, 650L)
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
        // Handles navigation-pill Quick Switch, Recents -> other app, & notification switches where Android skips onUserLeaveHint().
        tryEnterPipOnLeave(fromPause = true)
        if (::state.isInitialized) state.onPause() // saves session & prefs only
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        window?.decorView?.removeCallbacks(clearBlackoutFailsafe)
        if (::state.isInitialized && state.playerHandoffBlackout) {
            state.playerHandoffBlackout = false
        }
        if (LocalVideoPip.expandingFromSystemPip) {
            LocalVideoPip.markExpandingFromSystemPip(false)
        }
        // When leaving Aurex with no PiP / background media active, pause idle WebViews so background
        // webpages never burn CPU/battery or heat the phone while minimized or screen-off.
        if (::state.isInitialized) {
            val inPip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
            val keepBgMedia = inPip || audioMode || (state.backgroundPlay && state.tabs.any { it.videoPlaying || it.audioPlaying || (it.web as? AurexWebView)?.backgroundMediaActive == true })
            state.onAppBackgrounded(keepMedia = keepBgMedia)
        }
    }
}
