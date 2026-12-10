package com.aurex.browser

import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.Handler
import android.os.Bundle
import android.os.SystemClock
import android.webkit.WebSettings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.SizeTransform
import android.view.SurfaceView
import android.view.PixelCopy
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.FoldingFeature
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Single source of truth for all player control sizes, proportions, thresholds, and colors.
 * Every dimension derives from `S = min(windowWidth, windowHeight)` of the CURRENT window.
 */
private object PlayerSizing {
    const val OUTER_MARGIN_PCT = 0.04f
    const val OUTER_MARGIN_MIN = 12f
    const val OUTER_MARGIN_MAX = 24f

    const val GAP_PCT = 0.02f
    const val GAP_MIN = 8f
    const val GAP_MAX = 12f

    const val BUTTON_PCT = 0.115f
    const val BUTTON_MIN = 44f
    const val BUTTON_MAX = 48f

    const val PLAY_PCT = 0.185f
    const val PLAY_MIN = 56f
    const val PLAY_MAX = 88f

    const val TIME_SP_PCT = 0.031f
    const val TIME_SP_MIN = 12f
    const val TIME_SP_MAX = 14f

    const val TITLE_SP_PCT = 0.038f
    const val TITLE_SP_MIN = 14f
    const val TITLE_SP_MAX = 18f

    const val ICON_FRACTION = 0.45f
    const val PILL_HEIGHT_FRACTION = 0.75f
    const val PILL_HEIGHT_MIN = 32f
    const val PILL_HEIGHT_MAX = 36f
    const val PILL_MIN_WIDTH_FRACTION = 1.26f
    const val PILL_MIN_WIDTH_MIN = 56f
    const val PILL_MIN_WIDTH_MAX = 62f
    const val PILL_HPAD_FRACTION = 1.35f
    const val PILL_HPAD_MIN = 11f
    const val PILL_HPAD_MAX = 14f
    const val SEEK_MIN_ROW_FRACTION = 0.30f
    const val TITLE_MIN_ROW_FRACTION = 0.20f

    val BORDER_WIDTH = 1.dp
    val ROTATE_ICON_SIZE = 24.dp

    val BUTTON_BG = Color(0xD1181C26)            // rgba(24, 28, 38, 0.82)
    val BUTTON_BORDER = Color.White.copy(alpha = 0.16f)
    val SPEED_BG = Color(0xFF1C3558)
    val SPEED_TEXT = Color(0xFFB5D8FF)
    val TOP_BAR_GRADIENT = Brush.verticalGradient(
        listOf(Color.Black.copy(alpha = 0.72f), Color.Black.copy(alpha = 0.28f), Color.Transparent)
    )
    val BOTTOM_BAR_GRADIENT = Brush.verticalGradient(
        listOf(Color.Transparent, Color.Black.copy(alpha = 0.28f), Color.Black.copy(alpha = 0.72f))
    )
}

@Immutable
private data class PlayerMetrics(
    val outerMargin: Dp,
    val gap: Dp,
    val button: Dp,
    val icon: Dp,
    val playButton: Dp,
    val playMin: Dp,
    val timeText: TextUnit,
    val titleText: TextUnit,
    val pillHeight: Dp,
    val pillMinWidth: Dp,
    val pillHorizontalPadding: Dp
) {
    val buttonShape: RoundedCornerShape get() = RoundedCornerShape(button * 0.5f)
    val pillShape: RoundedCornerShape get() = RoundedCornerShape(pillHeight * 0.5f)
    fun iconFor(buttonSize: Dp): Dp = buttonSize * PlayerSizing.ICON_FRACTION

    companion object {
        fun fromWindow(windowWidth: Dp, windowHeight: Dp): PlayerMetrics {
            val s = minOf(windowWidth.value, windowHeight.value).coerceAtLeast(1f)
            val margin = (s * PlayerSizing.OUTER_MARGIN_PCT)
                .coerceIn(PlayerSizing.OUTER_MARGIN_MIN, PlayerSizing.OUTER_MARGIN_MAX).dp
            val gap = (s * PlayerSizing.GAP_PCT)
                .coerceIn(PlayerSizing.GAP_MIN, PlayerSizing.GAP_MAX).dp
            val btn = (s * PlayerSizing.BUTTON_PCT)
                .coerceIn(PlayerSizing.BUTTON_MIN, PlayerSizing.BUTTON_MAX).dp
            val play = (s * PlayerSizing.PLAY_PCT)
                .coerceIn(PlayerSizing.PLAY_MIN, PlayerSizing.PLAY_MAX).dp
            val timeSp = (s * PlayerSizing.TIME_SP_PCT)
                .coerceIn(PlayerSizing.TIME_SP_MIN, PlayerSizing.TIME_SP_MAX).sp
            val titleSp = (s * PlayerSizing.TITLE_SP_PCT)
                .coerceIn(PlayerSizing.TITLE_SP_MIN, PlayerSizing.TITLE_SP_MAX).sp
            val pillH = (btn.value * PlayerSizing.PILL_HEIGHT_FRACTION)
                .coerceIn(PlayerSizing.PILL_HEIGHT_MIN, PlayerSizing.PILL_HEIGHT_MAX).dp
            val pillMinW = (btn.value * PlayerSizing.PILL_MIN_WIDTH_FRACTION)
                .coerceIn(PlayerSizing.PILL_MIN_WIDTH_MIN, PlayerSizing.PILL_MIN_WIDTH_MAX).dp
            val pillHPad = (gap.value * PlayerSizing.PILL_HPAD_FRACTION)
                .coerceIn(PlayerSizing.PILL_HPAD_MIN, PlayerSizing.PILL_HPAD_MAX).dp
            return PlayerMetrics(
                outerMargin = margin,
                gap = gap,
                button = btn,
                icon = btn * PlayerSizing.ICON_FRACTION,
                playButton = play,
                playMin = PlayerSizing.PLAY_MIN.dp,
                timeText = timeSp,
                titleText = titleSp,
                pillHeight = pillH,
                pillMinWidth = pillMinW,
                pillHorizontalPadding = pillHPad
            )
        }
    }
}

class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var meter: androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
    /** Compose follows a player swap (seamless quality switch) through this. */
    private val playerRef = mutableStateOf<ExoPlayer?>(null)
    private var activeSurfaceView: SurfaceView? = null
    private lateinit var playerListener: Player.Listener
    private var hiResLoad = false
    private var hiResBytes = 0
    private var backgroundPlay = true
    private var autoPip = true
    private var pipRequested = false
    private var suppressPip = false
    private var suppressPipToken = 0
    private var pipTransitioningAtMs = 0L
    private var pipEnterRequestedAtMs = 0L
    private var handoffToInAppPip = false

    private fun suppressAutoPipTemporarily() {
        suppressPip = true
        val tok = ++suppressPipToken
        if (Build.VERSION.SDK_INT >= 31 && !isDestroyed) {
            runCatching {
                setPictureInPictureParams(
                    PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()
                )
            }
        }
        window?.decorView?.postDelayed({
            if (tok == suppressPipToken && !isDestroyed) {
                suppressPip = false
                lastPipSig = ""
                if (::player.isInitialized) refreshPip()
            }
        }, 1_400L)
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        suppressAutoPipTemporarily()
        super.startActivity(intent, options)
    }

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        suppressAutoPipTemporarily()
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
        suppressAutoPipTemporarily()
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }
    private var isVaultVideo = false
    @Volatile private var lastKnownPipRect: android.graphics.Rect? = null
    private val pendingSelfPipCloseRun = Runnable {
        if (!isFinishing && !isDestroyed && !handoffToInAppPip && !audioOnly &&
            (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) &&
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        ) {
            if (::player.isInitialized) runCatching { player.pause() }
            finish()
        }
    }
    private val pipModeState = mutableStateOf(false)
    private val pipExpandSettling = mutableStateOf(false)
    private var silentHandoffFinish = false
    private var pendingPipExpandOrient = false
    private var lastPostPipConfig: Configuration? = null
    private fun desiredFullscreenOrient(): Int {
        val (dw, dh) = if (::player.isInitialized) displayDimsOf(player.videoSize) else (0f to 0f)
        val wantPortrait = when {
            dw > 0f && dh > 0f -> dh > dw
            LocalVideoPip.active -> LocalVideoPip.aspectRatio < 1f
            else -> intent?.getBooleanExtra("landscape", true) == false
        }
        autoLandscape = PlayerPrefs.autoLandscape(this)
        return if (!wantPortrait && autoLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    /** Pre-arms target fullscreen orientation while settled in PiP so Expand goes DIRECTLY PiP -> Landscape! */
    private val pipPrearmOrientRun = Runnable {
        if (!isFinishing && !isDestroyed && Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            requestedOrientation = desiredFullscreenOrient()
        }
    }
    private var pipExpandOrientRun: Runnable? = null
    private var pipExpandClearVeilRun: Runnable? = null
    private var pendingEnterPipAfterPortrait = false
    private var pendingEnterPipFailsafeRun: Runnable? = null
    private var pendingPipSwitchIntent: Intent? = null

    private fun cancelPendingPipOrientRuns() {
        handler.removeCallbacks(pipPrearmOrientRun)
        pipExpandOrientRun?.let { handler.removeCallbacks(it) }
        pipExpandOrientRun = null
        pipExpandClearVeilRun?.let { handler.removeCallbacks(it) }
        pipExpandClearVeilRun = null
        pendingEnterPipAfterPortrait = false
        pendingEnterPipFailsafeRun?.let { handler.removeCallbacks(it) }
        pendingEnterPipFailsafeRun = null
    }

    private fun dispatchPreparedSelfPipNow() {
        pendingEnterPipAfterPortrait = false
        pendingEnterPipFailsafeRun?.let { handler.removeCallbacks(it) }
        pendingEnterPipFailsafeRun = null
        if (isFinishing || isDestroyed || (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode)) return
        val ok = runCatching { enterPictureInPictureMode(buildPipParams()) }.getOrDefault(false)
        pipRequested = ok
        if (ok) pipEnterRequestedAtMs = SystemClock.uptimeMillis()
        else pipModeState.value = false
    }

    /** True rendered dimensions (width, height) after applying pixel aspect ratio & 90°/270° camera rotation. */
    private fun displayDimsOf(vs: androidx.media3.common.VideoSize): Pair<Float, Float> {
        if (vs.width <= 0 || vs.height <= 0) return 0f to 0f
        var w = vs.width * vs.pixelWidthHeightRatio
        var h = vs.height.toFloat()
        if (vs.unappliedRotationDegrees % 180 != 0) { val t = w; w = h; h = t }
        return w to h
    }

    private fun schedulePostPipOrientation(postPipConfig: Configuration, delayMs: Long = 520L) {
        if (handoffToInAppPip || audioOnly) return
        @Suppress("UNUSED_EXPRESSION")
        postPipConfig
        val targetOrient = desiredFullscreenOrient()
        val wantLand = targetOrient == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        cancelPendingPipOrientRuns()
        val dm = resources.displayMetrics
        val minDim = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(320)
        val maxDim = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(480)
        val dv0 = window?.decorView
        val alreadyFull = dv0 != null && minOf(dv0.width, dv0.height) >= (minDim * 0.88f).toInt() && maxOf(dv0.width, dv0.height) >= (maxDim * 0.78f).toInt()
        if (alreadyFull && ((dv0.width > dv0.height) == wantLand)) {
            pipExpandSettling.value = false
            if (requestedOrientation != targetOrient) requestedOrientation = targetOrient
            return
        }
        pipExpandSettling.value = true
        val startMs = SystemClock.uptimeMillis()
        val checkRun = object : Runnable {
            override fun run() {
                if (pipExpandOrientRun !== this) return
                if (isFinishing || isDestroyed || handoffToInAppPip || (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode)) {
                    pipExpandOrientRun = null
                    pipExpandSettling.value = false
                    return
                }
                val dv = window?.decorView
                val elapsed = SystemClock.uptimeMillis() - startMs
                val fullBounds = dv != null && minOf(dv.width, dv.height) >= (minDim * 0.88f).toInt() && maxOf(dv.width, dv.height) >= (maxDim * 0.78f).toInt()
                if (fullBounds && ((dv.width > dv.height) == wantLand) && elapsed >= 180L) {
                    pipExpandOrientRun = null
                    if (requestedOrientation != targetOrient) requestedOrientation = targetOrient
                    pipExpandSettling.value = false
                    return
                }
                val settled = (elapsed >= delayMs && fullBounds && hasWindowFocus()) || elapsed >= (delayMs + 580L)
                if (!settled) {
                    handler.postDelayed(this, 50L)
                    return
                }
                pipExpandOrientRun = null
                val stillNeedsFlip = dv == null || ((dv.width > dv.height) != wantLand)
                if (stillNeedsFlip && requestedOrientation == targetOrient) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                requestedOrientation = targetOrient
                val clearRun = Runnable {
                    pipExpandClearVeilRun = null
                    pipExpandSettling.value = false
                }
                pipExpandClearVeilRun = clearRun
                handler.postDelayed(clearRun, if (stillNeedsFlip) 180L else 40L)
            }
        }
        pipExpandOrientRun = checkRun
        handler.postDelayed(checkRun, 180L)
    }

    // What was asked for
    private var pageUrl: String? = null
    private var introTitle: String = ""
    private var referer: String? = null
    private var userAgent: String? = null
    private var cookie: String? = null
    private var firstUrl = ""
    private var backupStreamUrl: String? = null
    private var backupIsHls = false
    private var forceHlsDirect = false
    private var retriedDirectAsHls = false
    /** 0 = full headers, 1 = keep Referer+UA (drop Origin/cross-host Cookie), 2 = bare UA only. */
    private var directHeaderMode = 0
    private var retriedSeekClamp = false
    private var choiceErrorSkips = 0
    private var fromOnlineWatchSession = false
    private var initialResumeMs = 0L
    private var lastSeekTargetMs = -1L
    private val recovering = mutableStateOf(false)
    private var firstAudio: String? = null

    // Stream resolver (YouTube & co): real links from the page instead of sniffed CDN chunks.
    private val playUrlState = mutableStateOf("")
    private val resolving = mutableStateOf(false)
    /** Length the site reported while resolving: the progress bar knows it before the new stream has loaded. */
    private val knownDurationMs = mutableLongStateOf(0L)
    private val resolveError = mutableStateOf<String?>(null)
    private val resolvedTitle = mutableStateOf("")
    private val choices = mutableStateOf<List<YtDlpEngine.StreamChoice>>(emptyList())
    private val choiceIndex = mutableIntStateOf(-1)
    private val ytAudioTracks = mutableStateOf<List<YtDlpEngine.AudioTrackOption>>(emptyList())
    private val ytAudioIndex = mutableIntStateOf(0)
    private var resolvedUa: String? = null
    private var triedResolve = false
    private var canResolve = false
    /**
     * Any other web page (no site extractor): when the link the browser sniffed will not play (hotlink 403, odd
     * container), the engine gets ONE try at the page itself. Never for decoder or network-drop errors.
     */
    private var engineFallback = false
    private var wantHeight = 0          // quality picked in the in-app player (0 = automatic choice)
    /**
     * True from the exact moment a quality is picked by hand until the new stream shows its first picture.
     * The screen keeps the last frame, dims it a little and shows the buffering spinner AT ONCE (no 700 ms wait).
     */
    private val qualitySwitching = mutableStateOf(false)
    private val switchBackstop = Runnable { qualitySwitching.value = false }
    /** The new quality has drawn its first picture (it is drawn while still pre-rolling, before playback is READY). */
    private var switchFrameSeen = false
    /** Raises the buffer screen. Called FIRST in a hand-picked switch, before any lookup can cost a frame. */
    private fun beginSwitching() {
        switchFrameSeen = false
        qualitySwitching.value = true
        handler.removeCallbacks(switchBackstop)
        handler.postDelayed(switchBackstop, 25_000L)
    }
    private fun endSwitching() {
        handler.removeCallbacks(switchBackstop)
        if (qualitySwitching.value) qualitySwitching.value = false
    }
    private var netRetries = 0          // automatic retries after a network drop (reset once playing)
    /** The automatic retries ran out while the phone was offline: playback resumes by itself the moment a network is back. */
    private var waitingForNet = false
    /** The page lookup (not the stream) failed, e.g. because the phone was offline: it is repeated when a network is back. */
    private var resolveFailed = false
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    /** A quality was picked by hand: the automatic step-down on a slow connection must never override that choice. */
    private var userPickedQuality = false
    private var stallStepDowns = 0
    private var lastReadyAt = 0L        // last moment the stream was READY (0 = never): a stall only counts after real playback
    private var lastSeekAt = 0L
    private var stallAt1 = 0L           // start of the two most recent stalls
    private var stallAt2 = 0L
    private var reResolves = 0          // fresh lookups after an expired / refused stream link (reset once playing)
    private var isLocal = false
    private var isPrivateSession = false
    private var externalContentSize = 0L
    /** True until the orientation was matched to the video (portrait video -> portrait screen, landscape -> landscape). */
    private var needOrient = true
    private var autoLandscape = true
    private val extSubCues = mutableStateOf<List<Subtitles.Cue>>(emptyList())
    private val extSubName = mutableStateOf("")
    private val webSubTracks = mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList())
    private val webSubIndex = mutableIntStateOf(-1)
    private val webSubLoading = mutableStateOf(false)
    private var webSubSeq = 0
    private val subPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val parsed = runCatching { Subtitles.parseUri(this, uri) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (parsed != null && parsed.second.isNotEmpty()) {
                    extSubName.value = parsed.first
                    extSubCues.value = parsed.second
                    Toast.makeText(this, AppLang.translate("Subtitles loaded"), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, AppLang.translate("Unsupported subtitle file"), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun noTransition() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else overridePendingTransition(0, 0)
        }
    }

    private fun orientFor(portrait: Boolean) {
        autoLandscape = PlayerPrefs.autoLandscape(this)
        if (!autoLandscape && !portrait) return
        requestedOrientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** Local files: the real size is known before the first frame, so the screen is turned before the player shows. */
    private fun peekLocalOrientation(url: String) {
        runCatching {
            val r = android.media.MediaMetadataRetriever()
            try {
                if (url.startsWith("file:", true) || url.startsWith("content:", true)) r.setDataSource(this, Uri.parse(url)) else r.setDataSource(url)
                val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (w > 0 && h > 0) {
                    val portrait = if (rot % 180 != 0) w > h else h > w
                    orientFor(portrait); needOrient = false
                }
            } finally { runCatching { r.release() } }
        }
    }
    private var posKey = ""
    private val posCheckpointRun = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || handoffToInAppPip) return
            if (::player.isInitialized && player.isPlaying) savePosition()
            handler.postDelayed(this, 4_000L)
        }
    }
    private var videoQueueUris: List<String> = emptyList()
    private var videoQueueTitles: List<String> = emptyList()
    private var videoQueueSizes: LongArray = LongArray(0)
    private var activeQueueIdx: Int = 0

    // Page <-> player sync (see PlayerSync): on close the page video continues from here.
    private var syncBack = false
    private var syncSeek = true
    private var syncSent = false

    // Seamless hand-over: the page keeps playing (sound goes on) while this player loads silently.
    // 0 = not used, 1 = waiting for the first frame, 2 = aligned seek in progress, 3 = done (player plays, page paused).
    private var handoff = 0
    private var handoffClean = true   // false: the player never had data when the page was paused (error / timeout)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private var handoffArmed = false

    private fun startHandoff() {
        handoff = 1
        // Absolute safety net: never wait forever, even if no stream ever starts loading.
        handler.postDelayed({ if (handoff in 1..2) finishHandoff() }, 45_000L)
    }

    /**
     * The "no picture yet" timeout only starts once a stream really begins to load. It used to start in onCreate,
     * so a slow stream lookup + a 4K start could use it all up: the page was paused while the player still showed
     * nothing. 1440p / 4K / 8K also get more time than the rest.
     */
    private fun armHandoffTimer() {
        if (handoff != 1 || handoffArmed) return
        handoffArmed = true
        val h = choices.value.getOrNull(choiceIndex.intValue)?.let { DeviceCaps.tier(it) } ?: 0
        val hi = MediaTools.plainHeight(wantHeight) >= 1440 || h >= 1440
        handler.postDelayed({ if (handoff in 1..2) finishHandoff() }, if (hi) 20_000L else 9_000L)
    }

    // ---- Smooth quality hand-over --------------------------------------------------------------------------------
    // The page keeps playing at its CURRENT quality (sound never stops) while the new stream loads silently, parked a
    // little ahead of the page ("lead"). The switch happens only when (a) the page has reached the parked point and
    // (b) enough of the new stream is already buffered beyond it. Then the player simply starts: no seek, no stall.
    private var handoffParked = 0L
    private val handoffPoll = Runnable { handoffTick() }

    private fun handoffIsHiRes(): Boolean {
        val h = choices.value.getOrNull(choiceIndex.intValue)?.height ?: 0
        return MediaTools.plainHeight(wantHeight) >= 1440 || h >= 1440
    }

    /** How far ahead of the page the new stream starts: about as long as it needs to load (4K / 8K take longer). */
    private fun handoffLeadMs(): Long =
        if (handoff != 1) 0L else if (MediaTools.plainHeight(wantHeight) >= 1440) 2_000L else 1_000L

    /** Data that must already be buffered beyond the switch point, so nothing can stall right after the switch. */
    private fun handoffAheadMs(): Long = if (handoffIsHiRes()) 2_000L else 1_200L

    /** Player has data: from here the switch waits only for the page to arrive and for the buffer. */
    private fun onHandoffReady() {
        if (handoff != 1) return
        handler.removeCallbacks(handoffPoll)
        handoffTick()
    }

    private fun handoffTick() {
        if (handoff != 1) return
        if (player.playbackState != Player.STATE_READY) { handler.postDelayed(handoffPoll, 150L); return }
        PlayerSync.peek { info ->
            if (handoff != 1) return@peek
            if (info == null || info.ms < 0) { finishHandoff(); return@peek }
            val page = info.ms
            val parked = handoffParked
            val buffered = player.bufferedPosition
            val ahead = handoffAheadMs()
            val ready = when {
                page < parked - 60L -> false                          // page has not reached the parked point: keep playing it
                page <= parked + 250L -> buffered >= parked + ahead   // aligned: switch with no seek at all
                else -> buffered >= page + ahead + 800L               // page ran past: only when the buffer covers that spot
            }
            if (ready) finishHandoff() else handler.postDelayed(handoffPoll, 100L)
        }
    }

    /** Pause the page at its exact position and start here at the same spot: no gap, no overlap. */
    private fun finishHandoff() {
        if (handoff == 3 || handoff == 0) return
        handler.removeCallbacks(handoffPoll)
        handoff = 3
        handoffClean = player.playbackState == Player.STATE_READY
        PlayerSync.take { info ->
            if (info != null && info.ms >= 0) {
                val target = info.ms + 60L
                if (kotlin.math.abs(player.currentPosition - target) > 200L) {
                    // EXACT, not "nearest keyframe": in 4K / 8K the nearest keyframe is seconds away (the old jump)
                    player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
                    player.seekTo(target)
                    player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                }
            }
            player.playWhenReady = true
            player.play()
        }
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val act = intent?.action ?: return
            if (!PipSupport.acceptTap(act)) return   // duplicate / bounced tap
            Haptics.fireDetached(Hx.TAP)
            when (act) {
                ACTION_PIP_TOGGLE -> togglePlayPause()
                ACTION_PIP_AUDIO -> enterAudioOnly()
                ACTION_PIP_NEXT -> {
                    if (player.hasNextMediaItem()) {
                        savePosition(); player.seekToNextMediaItem(); player.play(); refreshPip()
                    }
                }
            }
        }
    }

    /**
     * Landscape: status + navigation bars hidden, the video uses the whole screen.
     * Portrait: bars visible, and the controls sit below / above them (never underneath).
     */
    private fun applySystemBars() {
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) return
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val c = WindowCompat.getInsetsController(window, window.decorView)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
        c.isAppearanceLightStatusBars = false
        c.isAppearanceLightNavigationBars = false
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape) {
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.hide(WindowInsetsCompat.Type.statusBars())
            if (SystemNavBarHelper.isGestureNavigation(this)) {
                c.hide(WindowInsetsCompat.Type.navigationBars())
            } else {
                c.show(WindowInsetsCompat.Type.navigationBars())
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBars()
        if (pendingEnterPipAfterPortrait && newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) {
            pendingEnterPipAfterPortrait = false
            pendingEnterPipFailsafeRun?.let { handler.removeCallbacks(it) }
            pendingEnterPipFailsafeRun = null
            window?.decorView?.post { dispatchPreparedSelfPipNow() }
            return
        }
        if (pipExpandSettling.value && (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode)) {
            val dv = window?.decorView
            val dm = resources.displayMetrics
            val minDim = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(320)
            val maxDim = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(480)
            val fullBounds = dv != null && minOf(dv.width, dv.height) >= (minDim * 0.88f).toInt() && maxOf(dv.width, dv.height) >= (maxDim * 0.78f).toInt()
            val wantLand = desiredFullscreenOrient() == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val nowLand = dv != null && dv.width > dv.height
            if (fullBounds && wantLand == nowLand) {
                cancelPendingPipOrientRuns()
                pipExpandSettling.value = false
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    // ── Notification card for a downloaded video (same card as the page player: play / pause, prev, next, tap) ──
    private var cardUp = false

    private val localCtl = object : MediaNotif.LocalCtl {
        override fun snapshot(): MediaNotif.Snap? = runCatching {
            val d = player.duration
            MediaNotif.Snap(
                player.currentPosition.coerceAtLeast(0L),
                if (d != C.TIME_UNSET && d > 0) d else -1L,
                wantsPlay() && player.playbackState != Player.STATE_ENDED,
                false,
                player.hasNextMediaItem()
            )
        }.getOrNull()

        override fun toggle() = togglePlayPause()

        override fun prev() {
            if (player.currentPosition > 3_000L || !player.hasPreviousMediaItem()) player.seekTo(0L)
            else { savePosition(); player.seekToPreviousMediaItem() }
            MediaNotif.poke()
        }

        override fun next(): Boolean {
            if (!player.hasNextMediaItem()) return false
            savePosition()
            player.seekToNextMediaItem()
            player.play()
            MediaNotif.poke()
            return true
        }

        override fun seekTo(ms: Long) { player.seekTo(ms) }
    }

    /** Shows / updates the unified Dynamic Island & Media Card for ANY video playing in Aurex Player (local OR online). */
    private fun localCard(playing: Boolean) {
        if (isVaultVideo || handoffToInAppPip || isFinishing || isDestroyed) return
        if (!playing && (wantsPlay() || !cardUp)) return        // a buffering dip is not a pause; nothing shown yet = nothing to keep
        if (!playing && !MediaCoordinator.isOwner(MediaOwner.PLAYER_VIDEO)) return
        val name = if (isPrivateSession) "Private video" else resolvedTitle.value.ifBlank { introTitle }.ifBlank {
            runCatching { File(android.net.Uri.parse(firstUrl).path.orEmpty()).nameWithoutExtension }.getOrNull().orEmpty()
        }.ifBlank { "Aurex Player" }
        val artTargetUrl = if (isPrivateSession) "" else if (isLocal) firstUrl else (pageUrl?.takeIf { it.isNotBlank() } ?: firstUrl)
        val hostLabel = if (isPrivateSession) "" else if (isLocal) "Aurex Player" else hostOf(artTargetUrl).ifBlank { "Aurex Player" }
        val i = Intent(this, BrowserMediaService::class.java)
            .putExtra(BrowserMediaService.EXTRA_PLAYING, true)
            .putExtra(BrowserMediaService.EXTRA_PAUSED, !playing)
            .putExtra(BrowserMediaService.EXTRA_LOCAL, true)
            .putExtra(BrowserMediaService.EXTRA_TITLE, name)
            .putExtra(BrowserMediaService.EXTRA_HOST, hostLabel)
            .putExtra(BrowserMediaService.EXTRA_URL, artTargetUrl)
            .putExtra(BrowserMediaService.EXTRA_ART_URL, "")
            .putExtra(BrowserMediaService.EXTRA_ACCENT, 0xFF0A84FF.toInt())
        runCatching {
            if (playing) {
                MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, applicationContext, isSameVideoHandoff = MediaCoordinator.isOwner(MediaOwner.PLAYER_VIDEO))
                MediaNotif.attachLocal(applicationContext, localCtl)
                cardUp = true
                if (Build.VERSION.SDK_INT >= 26) {
                    i.putExtra(BrowserMediaService.EXTRA_EXPECT_FGS, true)
                    startForegroundService(i)
                } else {
                    startService(i)
                }
            } else {
                startService(i)
            }
        }
        MediaNotif.poke()
    }

    private data class ExternalMeta(val title: String, val size: Long)

    private fun queryContentMeta(uri: Uri): ExternalMeta {
        var name = ""
        var size = 0L
        runCatching {
            contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni).orEmpty()
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        }
        val clean = name.substringAfterLast('/').substringBeforeLast('.', name).trim()
        return ExternalMeta(clean, size)
    }

    private fun extractExternalUri(i: Intent?): Uri? {
        if (i == null) return null
        return when (i.action) {
            Intent.ACTION_VIEW -> i.data ?: i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            Intent.ACTION_SEND -> {
                val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    i.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                stream ?: i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: i.data
            }
            else -> null
        }
    }

    private fun externalTitleFor(i: Intent, uri: Uri, contentName: String): String {
        if (contentName.isNotBlank()) return contentName
        val extra = i.getStringExtra(Intent.EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: i.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
        if (extra != null) return extra.trim()
        val seg = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringBeforeLast('.')
        if (seg.isNotBlank() && !seg.all { it.isDigit() }) return seg
        return if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) hostOf(uri.toString()) else "Video"
    }

    private fun bringTaskToFront(targetTaskId: Int): Boolean = runCatching {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return false
        val match = am.appTasks?.firstOrNull { t ->
            val info = t.taskInfo
            val tid = if (Build.VERSION.SDK_INT >= 29) info.taskId else @Suppress("DEPRECATION") info.id
            tid == targetTaskId
        }
        if (match != null) {
            match.moveToFront()
            true
        } else false
    }.getOrDefault(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RECLAIM_PIP, false) && LocalVideoPip.active) {
            setIntent(intent)
            recreate()
            return
        }
        if (intent.getBooleanExtra(EXTRA_FROM_NOTIF, false)) return
        val ext = intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND
        val incomingQueue = intent.getStringArrayListExtra("queueUris")
        val incoming = (if (ext) extractExternalUri(intent)?.toString() else intent.getStringExtra("url"))?.trim()
        val incomingPage = if (ext) null else intent.getStringExtra("pageUrl")?.trim()
        if (incoming.isNullOrBlank()) return
        val sameStream = incoming == firstUrl && !incoming.startsWith("blob:", true) && incomingPage == pageUrl
        if (incomingQueue.isNullOrEmpty() && sameStream && videoQueueUris.isEmpty()) return
        savePosition()
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode) {
            // Defer recreate() until EXIT_PIP completes so switching local videos from PiP never freezes or stays pinned!
            if (::player.isInitialized) runCatching { player.pause() }
            pipExpandSettling.value = true
            pendingPipSwitchIntent = intent
            return
        }
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromNotif = intent?.getBooleanExtra(EXTRA_FROM_NOTIF, false) == true
        val existing = liveInstance
        if (fromNotif && existing != null && existing !== this && !existing.isFinishing && !existing.isDestroyed) {
            bringTaskToFront(existing.taskId)
            finish()
            return
        }
        liveInstance = this
        // 0ms invisible cut during inline-player handoff OR External System PiP expand; unified Liquid Cinema bloom otherwise!
        val isZeroCutOpen = intent.getBooleanExtra("sync", false) ||
            intent.getBooleanExtra("qualitySwitch", false) ||
            intent.getBooleanExtra(EXTRA_SEAMLESS_EXPAND, false)
        if (isZeroCutOpen) {
            noTransition()
        } else if (!PerfTier.low && Build.VERSION.SDK_INT >= 34) {
            val curLandOpen = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val wantLandOpen = getSharedPreferences("liquid", Context.MODE_PRIVATE).getBoolean("autoLandscape", true) &&
                intent.getBooleanExtra("landscape", false)
            val crossOrientOpen = wantLandOpen != curLandOpen
            runCatching {
                overrideActivityTransition(
                    OVERRIDE_TRANSITION_OPEN,
                    if (crossOrientOpen) R.anim.aurex_player_land_enter else R.anim.aurex_player_port_enter,
                    if (crossOrientOpen) R.anim.aurex_player_land_exit else R.anim.aurex_player_port_exit,
                    android.graphics.Color.BLACK
                )
            }
        }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        window.decorView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode && !handoffToInAppPip) {
                capturePipScreenRect()?.let { r ->
                    if (r.left != 0 || r.top != 0) lastKnownPipRect = r
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        isVaultVideo = intent.getBooleanExtra(EXTRA_VAULT_MODE, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        applySystemBars()

        val reclaimFromLocalPip = (intent.getBooleanExtra(EXTRA_RECLAIM_PIP, false) || fromNotif) && LocalVideoPip.active
        MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, applicationContext, keepLocalVideoPip = reclaimFromLocalPip, isSameVideoHandoff = reclaimFromLocalPip, suppressCard = isVaultVideo)
        val isExternalAction = intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND
        val extUri = if (isExternalAction) extractExternalUri(intent) else null
        val rawUrl = when {
            reclaimFromLocalPip -> LocalVideoPip.url.ifBlank { intent.getStringExtra("url") }
            isExternalAction -> extUri?.toString()
            else -> intent.getStringExtra("url")
        }
        val url = rawUrl?.trim()
        if (url.isNullOrBlank()) { finish(); return }
        if (isExternalAction && MediaHubStore.isDefaultProbeUri(url)) {
            Haptics.fire(null, Hx.SUCCESS)
            Toast.makeText(this, AppLang.translate("Aurex Player set as default video player"), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: run { finish(); return }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val allowedScheme = scheme == "content" || scheme == "file" || scheme == "http" || scheme == "https" ||
            (!isExternalAction && scheme == "blob")
        if (!allowedScheme) { finish(); return }

        val contentMeta = if (scheme == "content") queryContentMeta(uri) else ExternalMeta("", 0L)
        externalContentSize = contentMeta.size

        // Quality switched from the in-page / inline player: open in the SAME orientation the screen has right now
        // (landscape stays landscape, portrait stays portrait) and do not re-match it to the video's shape afterwards.
        autoLandscape = getSharedPreferences("liquid", Context.MODE_PRIVATE).getBoolean("autoLandscape", true)
        val keepOrient = !isExternalAction && intent.getBooleanExtra("keepOrient", false)
        isLocal = if (reclaimFromLocalPip) LocalVideoPip.isLocal
            else ((!isExternalAction && intent.getBooleanExtra("local", false)) || scheme == "file" || scheme == "content")
        if (keepOrient) {
            val wantPortrait = !intent.getBooleanExtra("landscape", false)
            requestedOrientation = if (wantPortrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            needOrient = false
        } else if (reclaimFromLocalPip) {
            // Apply target orientation at Frame 0 before setContent -> Direct PiP -> Landscape (zero Portrait stop!)
            val wantPortrait = LocalVideoPip.aspectRatio < 1f
            val wantLand = autoLandscape && !wantPortrait
            needOrient = false
            requestedOrientation = if (wantLand) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else if (!isExternalAction && intent.hasExtra("landscape")) {
            val wantLand = autoLandscape && intent.getBooleanExtra("landscape", false)
            requestedOrientation = if (wantLand) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            needOrient = false
        } else if (isLocal) {
            peekLocalOrientation(url)
        }
        firstUrl = url
        isPrivateSession = !isExternalAction && !isLocal && (intent.getBooleanExtra("incognito", false) || (reclaimFromLocalPip && LocalVideoPip.isPrivate))
        syncBack = !isExternalAction && intent.getBooleanExtra("sync", false)
        syncSeek = !isExternalAction && !intent.getBooleanExtra("syncLive", false)
        if (syncBack && intent.getBooleanExtra("handoff", false)) startHandoff()
        firstAudio = if (isExternalAction) null else intent.getStringExtra("audioUrl")
            ?.takeIf { it.isNotBlank() && it != url && isMediaUrl(it) }
        pageUrl = when {
            reclaimFromLocalPip -> LocalVideoPip.pageUrl?.takeIf { it.isNotBlank() } ?: intent.getStringExtra("pageUrl")?.takeIf { it.isNotBlank() }
            isExternalAction -> null
            else -> intent.getStringExtra("pageUrl")?.takeIf { it.isNotBlank() }
        }
        val title = when {
            reclaimFromLocalPip -> LocalVideoPip.title.ifBlank { intent.getStringExtra("title").orEmpty() }
            isExternalAction -> externalTitleFor(intent, uri, contentMeta.title)
            else -> intent.getStringExtra("title").orEmpty().ifBlank { contentMeta.title }
        }
        introTitle = title
        playUrlState.value = url
        if (!isExternalAction) {
            intent.getLongExtra("durMs", 0L).takeIf { it > 0L }?.let { knownDurationMs.longValue = it }
        }

        val origin = if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank())
            "${uri.scheme}://${uri.host}/" else ""
        userAgent = (if (isExternalAction) null else intent.getStringExtra("ua")?.takeIf { it.isNotBlank() })
            ?: runCatching { sanitizeChromeUa(WebSettings.getDefaultUserAgent(this)) }.getOrNull()?.takeIf { it.isNotBlank() }
        referer = ((if (isExternalAction) null else intent.getStringExtra("referer")?.takeIf { it.isNotBlank() }) ?: origin).takeIf { it.isNotBlank() }
        cookie = if (isLocal || isPrivateSession) null else siteCookie(url)
            ?.takeIf { it.isNotBlank() }
            ?: (if (isExternalAction) null else intent.getStringExtra("cookie")?.takeIf { it.isNotBlank() })
        if (isLocal && !isVaultVideo) {
            Thread {
                val sidecars = Subtitles.findLocalSidecars(url)
                if (sidecars.isNotEmpty()) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && webSubTracks.value.isEmpty()) {
                            webSubTracks.value = sidecars
                        }
                    }
                }
            }.start()
        } else if (!isLocal && !isExternalAction) {
            val passedSubs = intent.getStringArrayListExtra("subUrls").orEmpty()
            if (passedSubs.isNotEmpty()) {
                webSubTracks.value = passedSubs.mapIndexed { idx, su ->
                    Subtitles.SubtitleOption(
                        id = "net:$idx",
                        label = Subtitles.labelFromUrl(su, idx),
                        url = su,
                        source = "net"
                    )
                }
            }
            backupStreamUrl = intent.getStringExtra("backupStreamUrl")?.trim()
                ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            backupIsHls = intent.getBooleanExtra("backupIsHls", false)
            forceHlsDirect = intent.getBooleanExtra("forceHls", false)
            val ytVidId = YtThumb.idOf(pageUrl) ?: YtThumb.idOf(url)
            if (!ytVidId.isNullOrBlank()) {
                Thread {
                    val ytTracks = Subtitles.fetchYoutubeTracks(ytVidId)
                    if (ytTracks.isNotEmpty()) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val merged = ArrayList<Subtitles.SubtitleOption>(ytTracks.size + webSubTracks.value.size)
                            val seenKey = HashSet<String>()
                            for (o in ytTracks) {
                                val k = "${o.lang.replace('_', '-').substringBefore('-').lowercase()}|${if (o.isAuto) 1 else 0}"
                                if (seenKey.add(k)) merged.add(o)
                            }
                            for (o in webSubTracks.value) {
                                if (o.url.contains("/api/timedtext", true) && merged.isNotEmpty()) continue
                                val k = "${o.lang.replace('_', '-').substringBefore('-').lowercase()}|${if (o.isAuto) 1 else 0}"
                                if (seenKey.add(k)) merged.add(o)
                            }
                            webSubTracks.value = merged
                        }
                    }
                }.start()
            }
            if (url.contains(".m3u8", ignoreCase = true) && url.startsWith("http", true)) {
                val uaSnap = userAgent
                val refSnap = referer ?: pageUrl
                val ckSnap = cookie
                Thread {
                    val hlsTracks = Subtitles.parseHlsSubtitles(url, uaSnap, refSnap, ckSnap)
                    if (hlsTracks.isNotEmpty()) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val merged = ArrayList<Subtitles.SubtitleOption>(webSubTracks.value.size + hlsTracks.size)
                            val seenU = HashSet<String>()
                            for (o in webSubTracks.value) if (seenU.add(o.url)) merged.add(o)
                            for (o in hlsTracks) if (seenU.add(o.url)) merged.add(o)
                            webSubTracks.value = merged
                        }
                    }
                }.start()
            }
        }

        // YouTube & co hand out signed, throttled, chunked CDN links. Those are what used to give
        // 403 / "container unsupported", so the page itself is resolved to proper stream links.
        val host = uri.host.orEmpty()
        wantHeight = intent.getIntExtra("height", 0)
        if (wantHeight <= 0 && !isLocal) {
            val savedQ = SiteQualityPrefs.preferredFor(this, pageUrl ?: url)
            if (savedQ > 0) wantHeight = savedQ
        }
        val fromOnlineWatch = !isExternalAction && !isLocal && intent.getBooleanExtra("fromOnlineWatch", false)
        fromOnlineWatchSession = fromOnlineWatch
        val directIsHls = forceHlsDirect || mediaKind(url) == "HLS"
        val cdn = host.endsWith("googlevideo.com") || host.contains("youtube") || YtDlpEngine.isYoutubeUrl(pageUrl) ||
            url.startsWith("blob:") ||
            (wantHeight > 0 && YtDlpEngine.isQualitySite(pageUrl) && !directIsHls) ||
            (fromOnlineWatch && (YtDlpEngine.isItemUrl(pageUrl) || (YtDlpEngine.isQualitySite(pageUrl) && !directIsHls)))
        // A blob: / MSE player (ok.ru, Continue Watching online streams, many embed sites) resolves the page via yt-dlp.
        canResolve = !isLocal && YtDlpEngine.canTry(pageUrl) &&
            (YtDlpEngine.isItemUrl(pageUrl) || (wantHeight > 0 && YtDlpEngine.isQualitySite(pageUrl)) ||
                fromOnlineWatch || url.startsWith("blob:", true))
        engineFallback = !isLocal && !canResolve && YtDlpEngine.canTry(pageUrl) &&
            (VideoDl.enabled || fromOnlineWatch) && !isHandsOffHost(pageUrl)
        posKey = if (isPrivateSession) "" else ("pos2_" + resumeId(url, pageUrl, canResolve, isLocal, title).hashCode())
        // The old key was the same for every video that came through a blob: / generic link, so a new video
        // started where the previous one stopped. Those entries are wrong by design: drop them once.
        getSharedPreferences("liquid", Context.MODE_PRIVATE).let { sp ->
            if (!sp.getBoolean("posMigrated2", false)) {
                val ed = sp.edit()
                sp.all.keys.filter { it.startsWith("pos_") }.forEach { ed.remove(it) }
                ed.putBoolean("posMigrated2", true).apply()
            }
        }

        // Start playing after ~0.8 s of data instead of the 2.5 s default.
        // 1440p / 4K / 8K carry 3-10x the bytes per second of 1080p. 60 s of 8K in memory would run the app out of
        // heap, so those get a short buffer and a hard byte cap; everything else keeps the old long buffer (the
        // cap is only a safety net there: 60 s of 1080p is far below it).
        // Any resolvable page (YouTube & co) can be switched to 1440p / 4K / 8K at any moment - from the quality
        // panel, or by the automatic pick - and the load control cannot be changed after the player exists. So all of
        // them start with the short, byte-capped buffer; the long 60 s buffer stays for plain / local streams.
        hiResLoad = canResolve || MediaTools.plainHeight(wantHeight) >= 1440
        // The byte cap follows the phone's real heap (largeHeap is on): a big-RAM phone keeps ~50 s of 4K ahead,
        // a small one stays safe. More buffered seconds = a longer network dip is absorbed without any visible stall.
        val heapMb = runCatching {
            (getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).largeMemoryClass
        }.getOrDefault(256)
        hiResBytes = (heapMb * 0.40).toInt().coerceIn(96, 220) * 1024 * 1024
        // Pre-warm DNS immediately for stream & page hosts so first socket connect has 0ms DNS overhead!
        if (!isLocal) {
            runCatching { uri.host?.let { AurexDns.prewarm(it) } }
            pageUrl?.let { pg -> runCatching { Uri.parse(pg).host?.let { AurexDns.prewarm(it) } } }
        }
        // Realistic initial bitrate estimate so HLS/DASH starts sharp immediately instead of crawling up from 1 Mbps!
        val initBitrate = if (!isLocal && NetworkAdvisor.isSlowOrDataSaver(this)) 3_500_000L else 12_000_000L
        meter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(this)
            .setInitialBitrateEstimate(initBitrate)
            .build()
        val reclaimed = if (reclaimFromLocalPip) LocalVideoPip.reclaim() else null
        if (reclaimed == null) LocalVideoPip.close()
        player = reclaimed?.player ?: newExo()
        if (reclaimed != null) {
            videoQueueUris = reclaimed.queueUris
            videoQueueTitles = reclaimed.queueTitles
            videoQueueSizes = reclaimed.queueSizes
            activeQueueIdx = reclaimed.queueIndex
            if (reclaimed.contentSize > 0L) externalContentSize = reclaimed.contentSize
            if (reclaimed.posKey.isNotBlank()) posKey = reclaimed.posKey
        }
        playerRef.value = player

        val prefs = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        backgroundPlay = prefs.getBoolean("backgroundPlay", true)
        autoPip = backgroundPlay && prefs.getBoolean("autoPip", true)
        val accent = 0xFF0A84FF.toInt() // fixed Apple system blue

        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_TOGGLE); addAction(ACTION_PIP_AUDIO); addAction(ACTION_PIP_NEXT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(pipReceiver, filter)
        }

        playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    netRetries = 0; reResolves = 0; retriedSeekClamp = false; choiceErrorSkips = 0; recovering.value = false; endSwitching()
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    savePosition()
                }
                refreshPip()
                localCard(isPlaying)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                refreshPip()
                if (cardUp) MediaNotif.poke()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                refreshPip()
                if (cardUp) MediaNotif.poke()
                if (playbackState == Player.STATE_READY) {
                    lastReadyAt = SystemClock.elapsedRealtime()
                    bufferingWatchdogGen++
                    bufferingStuckRecoveries = 0
                    recovering.value = false
                    resolveError.value = null
                } else if (playbackState == Player.STATE_ENDED) {
                    bufferingWatchdogGen++
                    savePosition(clearEnded = true)
                } else if (playbackState == Player.STATE_BUFFERING) {
                    if (lastReadyAt > 0L) onPossibleStall()
                    armBufferingWatchdog()
                }
                if (playbackState == Player.STATE_READY && exactStart) {
                    // the exact start is done: scrubbing is snappy (nearest keyframe) again
                    exactStart = false
                    player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                }
                if (playbackState == Player.STATE_READY && audioOnly) endSwitching()   // no picture to wait for
                if (playbackState == Player.STATE_READY && switchFrameSeen) endSwitching()   // picture is up AND data is there
                if (playbackState == Player.STATE_READY) {
                    if (handoff == 1) onHandoffReady()
                    else if (handoff == 2) finishHandoff()
                }
            }
            override fun onRenderedFirstFrame() {
                // The first picture is drawn while the stream is still pre-rolling. Hiding the buffer screen right here
                // left a frozen picture with NO spinner until the next stall showed one (700 ms later) = the 'jitter'.
                // So: hide it only when playback can really go on (READY); if READY comes later, that callback hides it.
                switchFrameSeen = true
                if (player.playbackState == Player.STATE_READY) endSwitching()
                fireFirstFrame()
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                refreshPip()
                // Match the screen to the video once per video: portrait video -> portrait player, landscape -> landscape.
                if (needOrient && videoSize.width > 0 && videoSize.height > 0) {
                    needOrient = false
                    var w = videoSize.width * videoSize.pixelWidthHeightRatio
                    var h = videoSize.height.toFloat()
                    if (videoSize.unappliedRotationDegrees % 180 != 0) { val x = w; w = h; h = x }
                    orientFor(h > w)
                }
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    lastSeekAt = SystemClock.elapsedRealtime()
                    if (newPosition.positionMs >= 0L) lastSeekTargetMs = newPosition.positionMs
                    savePosition()
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                    needOrient = true
                    if (videoQueueUris.isNotEmpty() && ::player.isInitialized) {
                        val nextIdx = player.currentMediaItemIndex
                        if (nextIdx in videoQueueUris.indices && nextIdx != activeQueueIdx) {
                            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                                savePosition(clearEnded = true)
                            }
                            activeQueueIdx = nextIdx
                            val nextUrl = videoQueueUris[nextIdx]
                            val nextTitle = videoQueueTitles.getOrNull(nextIdx).orEmpty()
                            val nextSize = videoQueueSizes.getOrNull(nextIdx) ?: 0L
                            firstUrl = nextUrl
                            externalContentSize = nextSize
                            introTitle = nextTitle
                            resolvedTitle.value = nextTitle
                            playUrlState.value = nextUrl
                            lastValidPosMs = 0L
                            posKey = "pos2_" + resumeId(nextUrl, null, false, true, nextTitle).hashCode()
                            if (!isVaultVideo) MediaHubStore.recordPlayedUri(this@PlayerActivity, nextUrl)
                            refreshPip()
                            localCard(wantsPlay())
                        }
                    }
                }
                if (cardUp) MediaNotif.poke()
            }
            override fun onPlayerError(error: PlaybackException) {
                lastReadyAt = 0L                      // buffering after an error / retry is not a "stall" for the step-down logic
                endSwitching()
                if (!((canResolve || engineFallbackFor(error.errorCode)) && !triedResolve)) fireFirstFrame()
                // The indexed source could not be read for any reason: play the file the plain way instead of failing.
                if (indexedActive && error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED &&
                    error.errorCode != PlaybackException.ERROR_CODE_DECODING_FAILED &&
                    error.errorCode != PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES &&
                    error.errorCode != PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
                    indexedActive = false
                    recovering.value = true
                    playDirect(player.currentPosition.coerceAtLeast(0L))
                    return
                }
                val livePos = player.currentPosition.takeIf { it > 0L } ?: 0L
                val recentSeekPos = if (SystemClock.elapsedRealtime() - lastSeekAt < 12_000L && lastSeekTargetMs >= 0L) lastSeekTargetMs else -1L
                val resumeTarget = when {
                    recentSeekPos >= 0L -> recentSeekPos
                    livePos > 0L -> livePos
                    else -> initialResumeMs
                }

                // 1. Out-of-range seek (416) or live window edge: clamp cleanly instead of erroring!
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    recovering.value = true
                    player.seekToDefaultPosition()
                    player.prepare()
                    player.playWhenReady = true
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE && !retriedSeekClamp) {
                    retriedSeekClamp = true
                    recovering.value = true
                    val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: knownDurationMs.longValue
                    val clamped = when {
                        dur > 6_000L && resumeTarget >= dur - 3_000L -> (dur - 5_000L).coerceAtLeast(0L)
                        resumeTarget > 3_000L -> (resumeTarget - 2_000L).coerceAtLeast(0L)
                        else -> 0L
                    }
                    player.seekTo(clamped)
                    player.prepare()
                    player.playWhenReady = true
                    return
                }

                // 2. Disguised HLS stream without `.m3u8` extension -> auto-retry once with explicit HLS MIME!
                if (!isLocal && !forceHlsDirect && !retriedDirectAsHls && choices.value.isEmpty() &&
                    (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE)
                ) {
                    retriedDirectAsHls = true
                    forceHlsDirect = true
                    recovering.value = true
                    playDirect(resumeTarget)
                    return
                }

                // 3. Direct non-resolved stream refused by CDN header rules -> cycle clean headers (1: drop Origin/Cookie, 2: bare UA)!
                if (!isLocal && choices.value.isEmpty() && directHeaderMode < 2 && !firstUrl.startsWith("blob:", true) &&
                    (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                ) {
                    directHeaderMode++
                    recovering.value = true
                    playDirect(resumeTarget)
                    return
                }

                // 4. First failure on any resolvable / fallback page -> silently resolve fresh links (preserving seek pos!).
                if (canResolve && !triedResolve) {
                    recovering.value = true
                    startResolve(resumeTarget)
                    return
                }
                if (engineFallbackFor(error.errorCode)) {
                    recovering.value = true
                    startResolve(resumeTarget)
                    return
                }

                when (error.errorCode) {
                    // 5. Decoder rejected codec/4K -> step down one quality cleanly.
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> {
                        recovering.value = true
                        stepDownAfterDecoderError()
                    }
                    // 6. Expired/rejected CDN stream or mid-seek IO error -> re-resolve via yt-dlp OR try alternative choice!
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> {
                        val list = choices.value
                        val curIdx = choiceIndex.intValue
                        if (canResolve && reResolves < 2) {
                            reResolves++
                            recovering.value = true
                            pageUrl?.let { YtDlpEngine.invalidate(it) }
                            list.getOrNull(curIdx)?.height?.takeIf { it > 0 }?.let { wantHeight = it }
                            startResolve(startMs = resumeTarget, forceYtDlp = true)
                        } else if (list.size > 1 && choiceErrorSkips < 2) {
                            // Try next alternative quality / muxed fallback in the resolved list!
                            val altIdx = ((curIdx + 1) until list.size).firstOrNull()
                                ?: (0 until curIdx).firstOrNull()
                            if (altIdx != null) {
                                choiceErrorSkips++
                                recovering.value = true
                                selectChoice(altIdx, resumeTarget)
                            } else {
                                recovering.value = false
                            }
                        } else if (!isLocal && netRetries < 2) {
                            netRetries++
                            recovering.value = true
                            window.decorView.postDelayed({
                                if (!isFinishing && !isDestroyed) {
                                    player.seekTo(resumeTarget.coerceAtLeast(0L))
                                    player.prepare()
                                    player.playWhenReady = true
                                }
                            }, 550L * netRetries)
                        } else {
                            recovering.value = false
                        }
                    }
                    // 7. Short network drop -> fast automatic reconnect!
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> {
                        if (netRetries < 3) {
                            netRetries++
                            recovering.value = true
                            window.decorView.postDelayed({
                                if (!isFinishing && !isDestroyed) {
                                    player.prepare()
                                    player.playWhenReady = true
                                }
                            }, 500L * netRetries)
                        } else {
                            recovering.value = false
                            waitingForNet = true
                        }
                    }
                    else -> {
                        recovering.value = false
                    }
                }
            }
        }
        player.addListener(playerListener)
        watchNetwork()
        // A quality picked in the in-app player: the page was paused on the exact frame (see launchPlayer), this player shows
        // that picture dimmed with the spinner from its very first frame, and continues from the same second.
        // (Before, the screen sat on a frozen picture with no spinner, a play button and a stuck time while the page's
        // sound kept running underneath.)
        if (intent.getBooleanExtra("qualitySwitch", false) && !isLocal) beginSwitching()

        setContent {
            AurexTheme(
                accent = Color(accent),
                glass = prefs.getFloat("glass", 0.86f),
                haptics = prefs.getBoolean("haptics", true),
                glow = prefs.getBoolean("glow", true),
                mode = ThemeModes.DARK,
                manageSystemBars = false
            ) {
                androidx.activity.compose.BackHandler(enabled = !pipModeState.value) {
                    handleBackToPip()
                }
                LaunchedEffect(pipExpandSettling.value) {
                    if (pipExpandSettling.value) {
                        delay(1_400L)
                        pipExpandSettling.value = false
                    }
                }
                PlayerScreen(
                    player = playerRef.value ?: player,
                    title = resolvedTitle.value.ifBlank { title.ifBlank { hostOf(url) } },
                    pageUrl = pageUrl,
                    playUrl = playUrlState.value,
                    pipMode = pipModeState.value || pipExpandSettling.value,
                    resolving = resolving.value || recovering.value,
                    knownDurationMs = knownDurationMs.longValue,
                    resolveError = resolveError.value,
                    canResolve = canResolve,
                    isLocal = isLocal,
                    choices = choices.value,
                    choiceIndex = choiceIndex.intValue,
                    onChoice = { idx ->
                        userPickedQuality = true
                        if (!isLocal && !isPrivateSession) {
                            choices.value.getOrNull(idx)?.let { picked ->
                                val pickedTier = if (picked.height > 0) DeviceCaps.tier(picked) else 0
                                SiteQualityPrefs.setForHost(this@PlayerActivity, pageUrl ?: url, pickedTier)
                            }
                        }
                        selectChoice(idx, player.currentPosition, instant = true)
                    },
                    switching = qualitySwitching.value,
                    onRetry = { retry() },
                    onOpenInBrowser = pageUrl?.takeIf { !isLocal && !isPrivateSession && (it.startsWith("http://", true) || it.startsWith("https://", true)) }?.let { pg ->
                        { openPageInBrowserAt(pg, player.currentPosition.takeIf { it > 0L } ?: initialResumeMs) }
                    },
                    onClose = { handleBackToPip() },
                    onPip = { enterPip() },
                    onDownload = { download() },
                    isVaultVideo = isVaultVideo,
                    isPrivate = isPrivateSession,
                    isReclaimed = reclaimed != null,
                    onSurfaceReady = { activeSurfaceView = it },
                    extSubCues = extSubCues.value,
                    extSubName = extSubName.value,
                    onPickSubFile = {
                        runCatching {
                            subPickerLauncher.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*"))
                        }
                    },
                    onClearExtSub = {
                        webSubSeq++
                        webSubIndex.intValue = -1
                        webSubLoading.value = false
                        extSubCues.value = emptyList()
                        extSubName.value = ""
                    },
                    externalSubTracks = webSubTracks.value,
                    externalSubIndex = webSubIndex.intValue,
                    externalSubLoading = webSubLoading.value,
                    onSelectExternalSub = { idx ->
                        val pick = webSubTracks.value.getOrNull(idx)
                        webSubSeq++
                        val mySeq = webSubSeq
                        if (pick == null) {
                            webSubIndex.intValue = -1
                            webSubLoading.value = false
                            extSubCues.value = emptyList()
                            extSubName.value = ""
                        } else {
                            webSubIndex.intValue = idx
                            webSubLoading.value = true
                            extSubName.value = pick.label
                            val ytVid = YtThumb.idOf(pageUrl) ?: YtThumb.idOf(firstUrl)
                            Thread {
                                var cues = Subtitles.fetchRemote(pick.url, resolvedUa ?: userAgent, referer ?: pageUrl, cookie)
                                if (cues.isEmpty() && !ytVid.isNullOrBlank()) {
                                    cues = Subtitles.fetchYoutubeCues(ytVid, pick.lang, pick.isAuto)
                                }
                                runOnUiThread {
                                    if (isFinishing || isDestroyed || webSubSeq != mySeq) return@runOnUiThread
                                    webSubLoading.value = false
                                    if (cues.isNotEmpty()) {
                                        extSubCues.value = cues
                                    } else {
                                        webSubIndex.intValue = -1
                                        extSubName.value = ""
                                        Toast.makeText(this@PlayerActivity, AppLang.translate("Couldn't load captions"), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }.start()
                        }
                    },
                    externalAudioTracks = ytAudioTracks.value.map { it.label },
                    externalAudioIndex = ytAudioIndex.intValue,
                    onSelectExternalAudio = { idx ->
                        switchExternalAudioSeamlessly(idx)
                    },
                    sponsorBlockEnabled = SponsorBlock.isEnabled(this@PlayerActivity)
                )
            }
        }

        // If reclaimed from in-app PiP / Audio Pill, playerListener is already attached above and ExoPlayer is live!
        handler.removeCallbacks(posCheckpointRun)
        handler.postDelayed(posCheckpointRun, 4_000L)
        if (reclaimed != null) {
            localCard(wantsPlay())
            runCatching { setPictureInPictureParams(buildPipParams()) }
            return
        }
        // Apply saved playback speed & queue auto-next preference right on startup
        player.pauseAtEndOfMediaItems = !PlayerPrefs.autoPlayNext(this)
        if (PlayerPrefs.rememberSpeed(this)) {
            val savedSpd = PlayerPrefs.savedSpeed(this)
            if (abs(savedSpd - 1f) > 0.01f) runCatching { player.setPlaybackSpeed(savedSpd) }
        }
        // An explicit start position (extra "startMs") wins over the saved resume position.
        val resume = if (intent.hasExtra("startMs")) intent.getLongExtra("startMs", 0L) + handoffLeadMs()
        else if (!isPrivateSession && posKey.isNotBlank() && PlayerPrefs.resumePlayback(this)) prefs.getLong(posKey, 0L) else 0L
        initialResumeMs = resume.coerceAtLeast(0L)
        val qUris = if (!isExternalAction) intent.getStringArrayListExtra("queueUris") else null
        if (isLocal && !qUris.isNullOrEmpty() && qUris.size > 1) {
            videoQueueUris = qUris
            videoQueueTitles = intent.getStringArrayListExtra("queueTitles").orEmpty()
            videoQueueSizes = intent.getLongArrayExtra("queueSizes") ?: LongArray(0)
            activeQueueIdx = intent.getIntExtra("queueStart", 0).coerceIn(0, qUris.lastIndex)
            val startUrl = videoQueueUris[activeQueueIdx]
            val startTitle = videoQueueTitles.getOrNull(activeQueueIdx).orEmpty().ifBlank { title }
            val startSize = videoQueueSizes.getOrNull(activeQueueIdx) ?: externalContentSize
            firstUrl = startUrl
            externalContentSize = startSize
            introTitle = startTitle
            resolvedTitle.value = startTitle
            playUrlState.value = startUrl
            posKey = "pos2_" + resumeId(startUrl, null, false, true, startTitle).hashCode()
            val qResume = if (intent.hasExtra("startMs")) intent.getLongExtra("startMs", 0L) else if (PlayerPrefs.resumePlayback(this)) prefs.getLong(posKey, 0L) else 0L
            val df = dataFactory(emptyMap())
            val defExt = localExtractorsFactory()
            val sources = videoQueueUris.map { itemUrl ->
                val lf = FragFix.localFile(itemUrl)
                if (lf != null && FragFix.needsFix(lf)) {
                    ProgressiveMediaSource.Factory(df, ExtractorsFactory { arrayOf<Extractor>(FragIndex.IndexedExtractor(lf)) })
                        .createMediaSource(MediaItem.fromUri(Uri.fromFile(lf)))
                } else {
                    ProgressiveMediaSource.Factory(df, defExt).createMediaSource(MediaItem.fromUri(Uri.parse(itemUrl)))
                }
            }
            applyAdaptiveTrackPref(player)
            if (qResume > 0L) {
                exactStart = true
                player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            }
            player.setMediaSources(sources, activeQueueIdx, qResume.coerceAtLeast(0L))
            player.prepare()
            player.playWhenReady = true
        } else {
            val localFile = if (isLocal) FragFix.localFile(url) else null
            if (localFile != null) {
                val safeResume = if (resume > 0L) {
                    val localDur = MediaTools.probe(localFile)?.durationMs ?: 0L
                    if (localDur > 5_000L && resume >= localDur - 3_000L) 0L else resume
                } else 0L
                if (FragFix.needsFix(localFile)) playIndexed(localFile, safeResume) else playDirect(safeResume)
            } else if (canResolve && cdn) startResolve(resume) else playDirect(resume)
        }
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

    // -- Sources --------------------------------------------------------------------------------

    private fun httpFactory(h: Map<String, String>): androidx.media3.datasource.DataSource.Factory =
        OkHttpStreamDataSource.Factory(h, h["User-Agent"])

    /**
     * http(s) with the page headers, plus file:// for downloaded videos. YouTube's CDN is read in ranged chunks
     * (see [ChunkedDataSource]) so it never throttles a 2K / 4K stream; every other host is untouched.
     */
    private fun dataFactory(h: Map<String, String>): androidx.media3.datasource.DefaultDataSource.Factory {
        if (isLocal && h.isEmpty()) return androidx.media3.datasource.DefaultDataSource.Factory(this)
        val http = httpFactory(h)
        val slowNow = NetworkAdvisor.isSlowOrDataSaver(this)
        return androidx.media3.datasource.DefaultDataSource.Factory(
            this,
            androidx.media3.datasource.DataSource.Factory {
                ChunkedDataSource(http.createDataSource(), http, slowNetwork = slowNow)
            }
        )
    }

    private fun localExtractorsFactory(): ExtractorsFactory =
        androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)

    private fun streamExtractorsFactory(): ExtractorsFactory =
        androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)

    /** Fast, intelligent Media3 retry policy: 0ms fail-fast on 403/404/410/416 (triggers instant re-resolve), 3 quick retries on 5xx/429/IO. */
    private fun streamErrorPolicy(): androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy =
        object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(3) {
            override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val ex = loadErrorInfo.exception
                if (ex is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                    return when (ex.responseCode) {
                        408, 429, 500, 502, 503, 504 -> when (loadErrorInfo.errorCount) {
                            1 -> 200L
                            2 -> 550L
                            else -> 1_100L
                        }
                        else -> C.TIME_UNSET
                    }
                }
                if (ex is androidx.media3.datasource.DataSourceException &&
                    ex.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                ) {
                    return C.TIME_UNSET
                }
                if (ex is androidx.media3.common.ParserException || ex is java.io.FileNotFoundException) {
                    return C.TIME_UNSET
                }
                return when (loadErrorInfo.errorCount) {
                    1 -> 200L
                    2 -> 550L
                    else -> 1_100L
                }
            }
        }

    private fun kindMime(u: String): String? = when (mediaKind(u)) {
        "HLS" -> MimeTypes.APPLICATION_M3U8
        "DASH" -> MimeTypes.APPLICATION_MPD
        else -> null
    }

    private fun buildHlsFactory(df: androidx.media3.datasource.DataSource.Factory): androidx.media3.exoplayer.hls.HlsMediaSource.Factory =
        androidx.media3.exoplayer.hls.HlsMediaSource.Factory(df)
            .setExtractorFactory(
                androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(
                    androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                        androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                    true
                )
            )
            .setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(streamErrorPolicy())

    private fun source(
        videoUrl: String, audioUrl: String?, vHeaders: Map<String, String>, aHeaders: Map<String, String>,
        forceHls: Boolean = false,
        forceMime: String? = null
    ): MediaSource {
        val effMime = kindMime(videoUrl) ?: forceMime ?: if (forceHls) MimeTypes.APPLICATION_M3U8 else null
        val vItem = MediaItem.Builder().setUri(videoUrl).apply {
            effMime?.let { setMimeType(it) }
        }.build()
        val isLocalUri = isLocal || videoUrl.startsWith("file:", true) || videoUrl.startsWith("content:", true)
        if (!isLocalUri) {
            runCatching { Uri.parse(videoUrl).host?.let { AurexDns.prewarm(it) } }
            audioUrl?.let { au -> runCatching { Uri.parse(au).host?.let { AurexDns.prewarm(it) } } }
        }
        val errPolicy = streamErrorPolicy()
        val vSrc: MediaSource = when {
            isLocalUri -> DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(this), localExtractorsFactory())
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(vItem)
            effMime == MimeTypes.APPLICATION_M3U8 -> buildHlsFactory(dataFactory(vHeaders)).createMediaSource(vItem)
            else -> DefaultMediaSourceFactory(dataFactory(vHeaders), streamExtractorsFactory())
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(vItem)
        }
        if (audioUrl == null) return vSrc
        val aMime = kindMime(audioUrl) ?: if (forceHls) MimeTypes.APPLICATION_M3U8 else null
        val aItem = MediaItem.Builder().setUri(audioUrl).apply { aMime?.let { setMimeType(it) } }.build()
        val aSrc: MediaSource = if (aMime == MimeTypes.APPLICATION_M3U8) {
            buildHlsFactory(dataFactory(aHeaders)).createMediaSource(aItem)
        } else {
            DefaultMediaSourceFactory(dataFactory(aHeaders), streamExtractorsFactory())
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(aItem)
        }
        return runCatching { MergingMediaSource(vSrc, aSrc) as MediaSource }.getOrDefault(vSrc)
    }

    /** True from a start at a given position until the first picture: that start must land on the exact frame. */
    private var exactStart = false

    /** Applies global/per-website resolution constraint to adaptive HLS/DASH ExoPlayer tracks. */
    private fun applyAdaptiveTrackPref(exo: ExoPlayer) {
        if (isLocal || choices.value.size > 1) return
        val want = MediaTools.plainHeight(wantHeight)
        if (want <= 0) return
        val b = exo.trackSelectionParameters.buildUpon()
        if (want == SiteQualityPrefs.BEST) {
            b.clearVideoSizeConstraints()
            b.setForceHighestSupportedBitrate(true)
        } else {
            b.setMaxVideoSize(Int.MAX_VALUE, want)
            b.setForceHighestSupportedBitrate(true)
        }
        exo.trackSelectionParameters = b.build()
    }

    private fun begin(src: MediaSource, startMs: Long) {
        // Use frame-exact seek only for local files or seamless in-flight quality switches/handoffs;
        // for online stream open/resume, CLOSEST_SYNC renders the first picture 3-5x faster without decoding invisible P-frames!
        val needExact = startMs > 0L && (isLocal || handoff == 1 || handoff == 2 || qualitySwitching.value)
        if (needExact) {
            exactStart = true
            player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        } else {
            exactStart = false
            player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        }
        applyAdaptiveTrackPref(player)
        player.setMediaSource(src, startMs.coerceAtLeast(0L))
        if (handoff == 1) handoffParked = startMs.coerceAtLeast(0L)
        player.prepare()
        // During a hand-over the page is still playing: load silently, play only when aligned.
        player.playWhenReady = handoff != 1 && handoff != 2
        armHandoffTimer()
    }

    private fun playDirect(startMs: Long = 0L) {
        val h = LinkedHashMap<String, String>()
        val streamHost = runCatching { Uri.parse(firstUrl).host.orEmpty().lowercase() }.getOrDefault("")
        val pageHost = runCatching { Uri.parse(pageUrl.orEmpty()).host.orEmpty().lowercase() }.getOrDefault("")
        when (directHeaderMode) {
            0 -> {
                referer?.let { ref ->
                    h["Referer"] = ref
                    runCatching {
                        val ru = Uri.parse(ref)
                        if (!ru.scheme.isNullOrBlank() && !ru.host.isNullOrBlank()) {
                            h["Origin"] = "${ru.scheme}://${ru.host}"
                        }
                    }
                }
                val streamCk = if (isLocal || isPrivateSession) null else siteCookie(firstUrl)?.takeIf { it.isNotBlank() }
                val safeCk = streamCk ?: if (pageHost.isNotEmpty() && (streamHost == pageHost || streamHost.endsWith(".$pageHost"))) cookie else null
                safeCk?.let { h["Cookie"] = it }
            }
            1 -> {
                // Mode 1: keep Referer + User-Agent only (no Origin, no Cookie — fixes strict hotlink + CORS CDNs!)
                referer?.let { h["Referer"] = it }
            }
            else -> {
                // Mode 2: bare User-Agent only (fixes CDNs that reject cross-domain Referer headers!)
            }
        }
        userAgent?.let { h["User-Agent"] = it }
        val ah = LinkedHashMap<String, String>(h)
        firstAudio?.let { a ->
            val c = siteCookie(a).orEmpty()
            if (c.isNotBlank()) ah["Cookie"] = c
            else if (Uri.parse(a).host != Uri.parse(firstUrl).host) ah.remove("Cookie")
        }
        playUrlState.value = firstUrl
        val extType = intent?.type.orEmpty()
        val extMime = when {
            extType.contains("mpegurl", true) -> MimeTypes.APPLICATION_M3U8
            extType.contains("dash+xml", true) -> MimeTypes.APPLICATION_MPD
            else -> null
        }
        begin(source(firstUrl, firstAudio, h, ah, forceHls = forceHlsDirect, forceMime = extMime), startMs)
    }

    /** True while the current source is the index-less fMP4 file played through [FragIndex]. */
    private var indexedActive = false

    /**
     * Plays a downloaded fragmented MP4 that has no seek index: ExoPlayer's normal parser, but with a seek map built from the
     * file's own fragment headers ([FragIndex]). No waiting, no rewrite of the file, seeking works from the first second.
     */
    private fun playIndexed(f: File, startMs: Long) {
        indexedActive = true
        val src = ProgressiveMediaSource.Factory(
            dataFactory(emptyMap()),
            ExtractorsFactory { arrayOf<Extractor>(FragIndex.IndexedExtractor(f)) }
        ).createMediaSource(MediaItem.fromUri(Uri.fromFile(f)))
        playUrlState.value = firstUrl
        begin(src, startMs)
    }

    private fun engineFallbackFor(code: Int): Boolean = engineFallback && !triedResolve && when (code) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> true
        else -> false
    }

    private fun startResolve(startMs: Long = player.currentPosition, forceYtDlp: Boolean = false) {
        val page = pageUrl ?: return
        triedResolve = true
        resolving.value = true
        resolveError.value = null
        resolveFailed = false
        val cookies = if (isPrivateSession) null else siteCookie(page)
        // Already looked up (prefetch / quality sheet / earlier open)? Skip cache in Private mode or recovery!
        val cached = if (isPrivateSession || forceYtDlp) null else YtDlpEngine.peekCached(page)
        if (cached != null && cached.choices.isNotEmpty()) {
            applyResolved(cached, startMs)
            return
        }
        Thread {
            val result = runCatching {
                if (isPrivateSession) YtDlpEngine.resolveStreams(applicationContext, page, null, forceYtDlp = forceYtDlp)
                else YtDlpEngine.resolveCached(applicationContext, page, cookies, forceYtDlp = forceYtDlp)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                resolving.value = false
                fun tryBackupOrError(msg: String) {
                    val backup = backupStreamUrl
                    if (!backup.isNullOrBlank() && backup != firstUrl) {
                        backupStreamUrl = null
                        firstUrl = backup
                        forceHlsDirect = backupIsHls || mediaKind(backup) == "HLS"
                        playUrlState.value = backup
                        playDirect(startMs.takeIf { it > 0L } ?: initialResumeMs)
                        return
                    }
                    // For Continue Watching streams on Cloudflare/embed sites that yt-dlp cannot extract directly,
                    // seamlessly open & auto-resume at the exact saved second in Aurex Browser!
                    val fallbackPage = pageUrl?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                    if (fromOnlineWatchSession && fallbackPage != null && !YtDlpEngine.isYoutubeUrl(fallbackPage)) {
                        openPageInBrowserAt(fallbackPage, startMs.takeIf { it > 0L } ?: initialResumeMs)
                        return
                    }
                    recovering.value = false
                    endSwitching()
                    resolveFailed = true
                    resolveError.value = msg
                    if (handoff == 1 || handoff == 2) finishHandoff()
                }
                result.onSuccess { r ->
                    if (r.choices.isEmpty()) {
                        tryBackupOrError("No playable stream was found on this page.")
                    } else {
                        applyResolved(r, startMs)
                    }
                }.onFailure {
                    tryBackupOrError(YtDlpEngine.friendlyError(it.message))
                }
            }
        }.start()
    }

    /**
     * True when a hardware decoder handles this stream's codec at its real size and frame rate (smooth playback, no heat).
     * [hardwareOnly] = false: any decoder counts, software included.
     */
    private fun hwDecodes(c: YtDlpEngine.StreamChoice, hardwareOnly: Boolean = true): Boolean =
        DeviceCaps.decodes(c, hardwareOnly)

    private fun applyResolved(r: YtDlpEngine.ResolvedMedia, startMs: Long) {
        resolvedTitle.value = r.title
        if (cardUp) localCard(wantsPlay())
        resolvedUa = r.userAgent
        if (r.durationSec > 0) knownDurationMs.longValue = (r.durationSec * 1000).toLong()
        choices.value = r.choices
        ytAudioTracks.value = r.audioTracks
        ytAudioIndex.intValue = r.audioTracks.indexOfFirst { it.isDefault }.takeIf { it >= 0 } ?: 0
        if (r.subtitles.isNotEmpty()) {
            val merged = ArrayList<Subtitles.SubtitleOption>(webSubTracks.value.size + r.subtitles.size)
            val seenKey = HashSet<String>()
            for (o in webSubTracks.value) {
                val k = "${o.lang.replace('_', '-').substringBefore('-').lowercase()}|${if (o.isAuto) 1 else 0}"
                if (seenKey.add(k)) merged.add(o)
            }
            for (o in r.subtitles) {
                val k = "${o.lang.replace('_', '-').substringBefore('-').lowercase()}|${if (o.isAuto) 1 else 0}"
                if (seenKey.add(k)) merged.add(o)
            }
            webSubTracks.value = merged
        }
        // The 4K / 8K decoder answers are looked up once per stream (MediaCodecList is slow the first time). Do it here,
        // off the main thread, so tapping 4K later costs nothing.
        r.choices.filter { DeviceCaps.tier(it) >= 2160 }.takeIf { it.isNotEmpty() }?.let { warm ->
            Thread { warm.forEach { runCatching { hwDecodes(it); hwDecodes(it, hardwareOnly = false) } } }.start()
        }
        // A quality picked in the in-app player or saved per website wins:
        //  - BEST -> sharpest stream this phone decodes in hardware (up to 4K)
        //  - Explicit height -> exact match, else highest below it, else lowest above it
        val want = MediaTools.plainHeight(wantHeight)
        val wanted = when {
            want == SiteQualityPrefs.BEST ->
                r.choices.indexOfFirst { it.height > 0 && hwDecodes(it) }.takeIf { it >= 0 }
                    ?: r.choices.indexOfFirst { it.height > 0 && hwDecodes(it, hardwareOnly = false) }.takeIf { it >= 0 }
                    ?: 0
            want > 0 ->
                r.choices.indexOfFirst { DeviceCaps.tier(it) == want }.takeIf { it >= 0 }
                    ?: r.choices.withIndex().filter { DeviceCaps.tier(it.value) in 1..want }.maxByOrNull { DeviceCaps.tier(it.value) }?.index
                    ?: r.choices.withIndex().filter { DeviceCaps.tier(it.value) > want }.minByOrNull { DeviceCaps.tier(it.value) }?.index
            else -> null
        }
        resolving.value = false
        if (wanted != null) { selectChoice(wanted, startMs); return }
        // On slow/data-saver connections, start fast at <= 480p instead of stalling on 1080p/4K;
        // on normal connections, start with the sharpest hardware-decoded stream.
        if (NetworkAdvisor.isSlowOrDataSaver(this)) {
            val slowIdx = r.choices.withIndex()
                .filter { DeviceCaps.tier(it.value) in 1..480 && hwDecodes(it.value) }
                .maxByOrNull { DeviceCaps.tier(it.value) }?.index
                ?: r.choices.withIndex()
                    .filter { it.value.height > 0 }
                    .minByOrNull { it.value.height }?.index
                ?: 0
            selectChoice(slowIdx, startMs)
            return
        }
        // Smart Auto default: pick smooth hardware-decoded 1080p (or highest <= 1080p) for instant zero-buffer
        // startup; 1440p/4K remain 1 tap away in Quality (and explicit per-site quality preferences always win above).
        val autoIdx = r.choices.withIndex()
            .filter { DeviceCaps.tier(it.value) in 1..1080 && hwDecodes(it.value) }
            .maxByOrNull { DeviceCaps.tier(it.value) }?.index
            ?: r.choices.indexOfFirst { it.height > 0 && hwDecodes(it) }.takeIf { it >= 0 }
            ?: 0
        selectChoice(autoIdx, startMs)
    }

    @Volatile private var lastValidPosMs: Long = 0L

    private fun safeCurrentPositionMs(): Long {
        val cur = if (::player.isInitialized) runCatching { player.currentPosition }.getOrDefault(0L) else 0L
        if (cur > 0L) {
            lastValidPosMs = cur
            return cur
        }
        return lastValidPosMs.coerceAtLeast(0L)
    }

    /**
     * Switches YouTube multi-language audio track seamlessly with ZERO restart, ZERO black frame, and ZERO spinner:
     *  - While playing (`canHotSwitch()`): spins up the warm standby ExoPlayer ahead of the live frame and
     *    hands over picture + new audio in 1 single frame (`swapNow()`).
     *  - While paused/buffering: applies at the exact preserved timestamp (`SeekParameters.EXACT`) without restarting at 0:00.
     */
    private fun switchExternalAudioSeamlessly(idx: Int) {
        if (idx !in ytAudioTracks.value.indices || idx == ytAudioIndex.intValue) return
        val curChoiceIdx = choiceIndex.intValue
        val c = choices.value.getOrNull(curChoiceIdx) ?: return
        ytAudioIndex.intValue = idx
        val safePos = safeCurrentPositionMs()
        if (canHotSwitch()) {
            standbyTries = 0
            if (startHotSwitch(curChoiceIdx, c, isAudioSwitch = true)) return
        }
        cancelStandby()
        val hadMedia = player.mediaItemCount > 0
        val wasPlayWhenReady = player.playWhenReady
        applyChoice(c, safePos, hadMedia, wasPlayWhenReady)
    }

    private fun selectChoice(index: Int, startMs: Long, instant: Boolean = false) {
        val list = choices.value
        val c = list.getOrNull(index) ?: return
        // A hand-picked quality: the buffer screen goes up in the same frame as the tap - before the decoder checks
        // and the source building below (they used to run first, so the screen reacted a few frames late).
        if (instant && player.mediaItemCount > 0 && !isLocal) beginSwitching()
        // 8K (and some 4K codecs) has no decoder at all on many phones: that would end in DECODER_INIT_FAILED.
        // Take the next sharper quality the phone can decode instead, and say so.
        val cTier = DeviceCaps.tier(c)
        if (cTier >= 2160 && !hwDecodes(c, hardwareOnly = false)) {
            val lower = (index + 1 until list.size).firstOrNull { i ->
                val n = list[i]; val nt = DeviceCaps.tier(n)
                nt in 1 until cTier && (nt < 2160 || hwDecodes(n, hardwareOnly = false))
            }
            if (lower != null) {
                val wasQ = MediaTools.labelForHeight(DeviceCaps.tier(c))
                val nowQ = MediaTools.labelForHeight(DeviceCaps.tier(list[lower]))
                Toast.makeText(
                    this,
                    AppLang.translate("$wasQ can't be played on this phone, playing $nowQ instead"),
                    Toast.LENGTH_LONG
                ).show()
                selectChoice(lower, startMs, instant)
                return
            }
        }
        // Changing quality of a video that is already loaded must not start a paused video.
        val hadMedia = player.mediaItemCount > 0
        val wasPlayWhenReady = player.playWhenReady
        // Playing right now: the old quality keeps playing (picture and sound) while a standby player loads the new one
        // in the background; the two change hands at one exact instant. Nothing stops, nothing is re-buffered.
        // A quality picked by hand is applied at that very instant (no standby wait, no parked lead): [instant].
        val hot = !instant && canHotSwitch()
        choiceIndex.intValue = index
        // 4K / 8K picked by hand on a phone without a hardware decoder for it: say so instead of a silent stutter.
        if (cTier >= 2160 && !hwDecodes(c)) {
            val qLabel = MediaTools.labelForHeight(DeviceCaps.tier(c))
            Toast.makeText(
                this,
                AppLang.translate("$qLabel may stutter: this phone has no hardware decoder for it"),
                Toast.LENGTH_LONG
            ).show()
        }
        if (hot) { standbyTries = 0; if (startHotSwitch(index, c)) return }
        else cancelStandby()
        // (buffer screen is already up, see above) the new stream starts at the exact second of the tap
        applyChoice(c, startMs, hadMedia, wasPlayWhenReady)
    }

    /** The stream for one quality, with the headers its CDN wants. */
    private fun choiceSource(c: YtDlpEngine.StreamChoice): MediaSource {
        val page = Uri.parse(pageUrl ?: firstUrl)
        val effUa = c.vHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: resolvedUa ?: userAgent ?: "Mozilla/5.0"
        val isNativeYtClient = effUa.startsWith("com.google.android.youtube") ||
            effUa.startsWith("com.google.ios.youtube") ||
            effUa.startsWith("com.google.android.apps.youtube")
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = effUa
        if (!isNativeYtClient && !page.scheme.isNullOrBlank() && !page.host.isNullOrBlank()) {
            h["Referer"] = "${page.scheme}://${page.host}/"
        }
        // The engine knows what each CDN wants (exact Referer / Origin / Cookie): those win over the generic ones.
        fun withSite(extra: Map<String, String>): Map<String, String> {
            val m = LinkedHashMap(h)
            extra.forEach { (k, v) ->
                if (v.isNotBlank() && k.lowercase() in SITE_HEADERS) {
                    m.keys.firstOrNull { it.equals(k, true) }?.let { old -> m.remove(old) }
                    m[k] = v
                }
            }
            return m
        }
        val extAud = ytAudioTracks.value.getOrNull(ytAudioIndex.intValue)
        val useAudioUrl = if (c.audio != null && extAud != null && ytAudioTracks.value.size > 1) extAud.url else c.audio
        val useAudioHdr = if (c.audio != null && extAud != null && ytAudioTracks.value.size > 1) extAud.headers else c.aHeaders
        return source(c.video, useAudioUrl, withSite(c.vHeaders), withSite(useAudioHdr), c.hls)
    }

    /** The plain switch: the current player is given the new stream (a short load, same second). */
    private fun applyChoice(c: YtDlpEngine.StreamChoice, startMs: Long, hadMedia: Boolean, wasPlayWhenReady: Boolean) {
        playUrlState.value = c.video
        begin(choiceSource(c), startMs)
        if (hadMedia && handoff != 1 && handoff != 2) player.playWhenReady = wasPlayWhenReady
    }

    // ---- Seamless in-player quality switch ----------------------------------------------------------------------------
    // 1. the picked quality is loaded by a STANDBY player (muted, no screen) a moment ahead of where the video is now;
    //    its decoder is already warm and the first picture is decoded, because it renders into a hidden surface;
    // 2. the visible player keeps playing the old quality the whole time: no pause, no spinner, no black frame;
    // 3. when the video arrives at the parked spot and the standby has enough data ahead, picture + sound change hands
    //    in one step (screen, audio focus, media session, Compose all follow). The old player is then released.
    // Anything that goes wrong (decoder, network, a long seek, 14 s without result) falls back to the plain switch.
    private var standby: ExoPlayer? = null
    private var standbyChoice: YtDlpEngine.StreamChoice? = null
    private var standbyIndex = -1
    private var standbyParked = 0L
    private var standbyStartedAt = 0L
    private var standbyTries = 0
    private var standbyTex: android.graphics.SurfaceTexture? = null
    private var standbySurface: android.view.Surface? = null
    private val standbyPoll = Runnable { standbyTick() }

    private fun canHotSwitch(): Boolean =
        !isLocal && !audioOnly && (handoff == 0 || handoff == 3) && !resolving.value &&
            player.mediaItemCount > 0 && player.playbackState == Player.STATE_READY && player.playWhenReady

    private fun isHi(c: YtDlpEngine.StreamChoice) = MediaTools.plainHeight(c.height) >= 1440

    /** How far ahead of the picture the standby starts: about as long as a (4K) stream needs to get going. */
    private fun hotLeadMs(c: YtDlpEngine.StreamChoice): Long = if (isHi(c)) 2_500L else 1_800L

    /** Data the standby must already hold beyond the switch point, so nothing can run dry right after it. */
    private fun hotAheadMs(c: YtDlpEngine.StreamChoice): Long = if (isHi(c)) 2_000L else 1_200L

    private fun startHotSwitch(index: Int, c: YtDlpEngine.StreamChoice, isAudioSwitch: Boolean = false): Boolean {
        cancelStandby()
        val dur = player.duration
        val lead = if (isAudioSwitch) (if (isHi(c)) 1_800L else 1_250L) else hotLeadMs(c)
        val curPos = safeCurrentPositionMs()
        val park = curPos + lead
        if (dur != C.TIME_UNSET && dur > 0L && park > dur - 2_000L) return false   // last seconds: the plain switch is fine
        return runCatching {
            val sb = newExo(handleAudioFocus = false)
            sb.volume = 0f
            sb.playbackParameters = player.playbackParameters
            sb.repeatMode = player.repeatMode
            sb.pauseAtEndOfMediaItems = player.pauseAtEndOfMediaItems
            sb.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverrides().build()
            // A hidden surface: the decoder starts and decodes the first picture now, not at the moment of the switch.
            runCatching {
                val tex = android.graphics.SurfaceTexture(0)
                standbyTex = tex
                standbySurface = android.view.Surface(tex)
                sb.setVideoSurface(standbySurface)
            }
            sb.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { if (standby === sb) standbyFailed() }
            })
            sb.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            sb.setMediaSource(choiceSource(c), park)
            sb.playWhenReady = false
            sb.prepare()
            standby = sb; standbyChoice = c; standbyIndex = index; standbyParked = park
            standbyStartedAt = SystemClock.uptimeMillis()
            handler.postDelayed(standbyPoll, 50L)
            true
        }.getOrElse { cancelStandby(); false }
    }

    private fun standbyTick() {
        val sb = standby ?: return
        val c = standbyChoice ?: return
        if (isFinishing || isDestroyed) { cancelStandby(); return }
        // Too slow, or nothing left to line up with (paused / ended): the plain switch takes over.
        if (SystemClock.uptimeMillis() - standbyStartedAt > 14_000L ||
            !player.playWhenReady || player.playbackState == Player.STATE_ENDED) { standbyFailed(); return }
        val now = player.currentPosition
        val parked = standbyParked
        // The viewer seeked far away: line up again from the new spot (a few times at most).
        if (now > parked + 3_000L || now < parked - hotLeadMs(c) - 4_000L) {
            if (standbyTries++ < 3 && startHotSwitch(standbyIndex, c)) return
            standbyFailed(); return
        }
        if (sb.playbackState != Player.STATE_READY) { handler.postDelayed(standbyPoll, 40L); return }
        val buffered = sb.bufferedPosition
        val ahead = hotAheadMs(c)
        when {
            // the video has not reached the parked spot yet: wake up right before it
            now < parked - 25L -> handler.postDelayed(standbyPoll, (parked - now - 25L).coerceIn(4L, 40L))
            // standing on the parked spot (within about one frame): switch if the standby has enough data ahead
            now <= parked + 60L ->
                if (buffered >= parked + ahead) swapNow() else handler.postDelayed(standbyPoll, 25L)
            // the video ran past the parked spot (slow start): park again a little ahead of where it is, but only
            // where the standby already holds data; the standby just seeks inside what it has loaded
            else -> {
                if (buffered >= now + 400L + ahead) {
                    standbyParked = now + 400L
                    runCatching { sb.seekTo(standbyParked) }
                }
                handler.postDelayed(standbyPoll, 40L)
            }
        }
    }

    /** Picture + sound change hands, on the main thread, in one step. */
    private fun swapNow() {
        val sb = standby ?: return
        val c = standbyChoice ?: return
        val old = player
        handler.removeCallbacks(standbyPoll)
        standby = null; standbyChoice = null
        val ok = runCatching {
            sb.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            sb.volume = if (old.volume > 0.01f) old.volume else 1f
            old.removeListener(playerListener)
            sb.addListener(playerListener)
            // sound first (the standby is warm: it starts at once), then the old one goes silent
            sb.playWhenReady = true
            old.playWhenReady = false
            old.volume = 0f
            sb.setAudioAttributes(mediaAudioAttributes(), true)      // takes the audio focus over
            player = sb
            activeSurfaceView?.let { sv ->
                runCatching { old.clearVideoSurfaceView(sv) }
                sb.setVideoSurfaceView(sv)
                sv.tag = sb
            }
            playerRef.value = sb                                     // ... and the controls
                playUrlState.value = c.video
            true
        }.getOrDefault(false)
        releaseStandbySurface()
        if (ok) {
            runCatching { old.release() }
            standbyTries = 0
            refreshPip()
        } else {
            // the hand-over itself failed: the old player is still the one on screen, go the plain way
            runCatching { sb.release() }
            runCatching { old.volume = 1f; old.addListener(playerListener) }
            player = old
            applyChoice(c, old.currentPosition, true, true)
        }
    }

    private fun standbyFailed() {
        val c = standbyChoice
        cancelStandby()
        if (c != null && !isFinishing && !isDestroyed) applyChoice(c, safeCurrentPositionMs(), true, player.playWhenReady)
    }

    private fun releaseStandbySurface() {
        runCatching { standbySurface?.release() }
        runCatching { standbyTex?.release() }
        standbySurface = null; standbyTex = null
    }

    private fun cancelStandby() {
        handler.removeCallbacks(standbyPoll)
        val sb = standby
        standby = null; standbyChoice = null
        if (sb != null) runCatching { sb.release() }
        releaseStandbySurface()
    }

    private fun mediaAudioAttributes() = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .setUsage(C.USAGE_MEDIA)
        .build()

    /**
     * One fully configured ExoPlayer: used once at start and once for every seamless quality switch (the standby).
     * Start playing after ~0.8 s of data instead of the 2.5 s default.
     * 1440p / 4K / 8K carry 3-10x the bytes per second of 1080p. 60 s of 8K in memory would run the app out of
     * heap, so those get a short buffer and a hard byte cap; everything else keeps the old long buffer.
     */
    private fun newExo(handleAudioFocus: Boolean = true): ExoPlayer {
        val slowNet = !isLocal && NetworkAdvisor.isSlowOrDataSaver(this)
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .apply {
                val stdBufBytes = when (PerfTier.tier) {
                    PerfTier.TIER_LOW -> 18 * 1024 * 1024
                    PerfTier.TIER_BALANCED -> 64 * 1024 * 1024
                    else -> 144 * 1024 * 1024
                }
                if (isLocal) {
                    setBufferDurationsMs(if (PerfTier.low) 3_000 else 4_000, if (PerfTier.low) 10_000 else 16_000, 50, 100)
                    setBackBuffer(if (PerfTier.low) 2_000 else 8_000, true)
                    setTargetBufferBytes(stdBufBytes)
                    setPrioritizeTimeOverSizeThresholds(true)
                } else if (slowNet) {
                    setBufferDurationsMs(if (PerfTier.low) 15_000 else 25_000, if (PerfTier.low) 28_000 else 60_000, 450, 1_500)
                    setBackBuffer(if (PerfTier.low) 2_500 else 12_000, true)
                    setTargetBufferBytes(stdBufBytes)
                    setPrioritizeTimeOverSizeThresholds(true)
                } else if (hiResLoad) {
                    setBufferDurationsMs(if (PerfTier.low) 12_000 else 20_000, if (PerfTier.low) 24_000 else 60_000, 250, 900)
                    setBackBuffer(if (PerfTier.low) 2_500 else 15_000, true)
                    setTargetBufferBytes(minOf(hiResBytes, stdBufBytes))
                    setPrioritizeTimeOverSizeThresholds(true)
                } else {
                    setBufferDurationsMs(if (PerfTier.low) 12_000 else 20_000, if (PerfTier.low) 24_000 else 60_000, 250, 900)
                    setBackBuffer(if (PerfTier.low) 3_000 else 15_000, true)
                    setTargetBufferBytes(stdBufBytes)
                    setPrioritizeTimeOverSizeThresholds(true)
                }
            }
            .build()
        // A device decoder that fails to start (VP9 / AV1 on weak chips) falls back to the next one
        // instead of ending in a playback error.
        // Asynchronous codec queueing: the decoder is fed from its own thread, so a busy UI thread no longer drops 2K / 4K frames.
        val renderers = androidx.media3.exoplayer.DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .forceEnableMediaCodecAsynchronousQueueing()
        // HLS / DASH adaptive selector: more conservative on slow links to avoid rebuffer oscillations.
        val adaptiveFactory = if (slowNet) {
            androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(10_000, 18_000, 15_000, 0.62f)
        } else {
            androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(4_500, 20_000, 20_000, 0.80f)
        }
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this, adaptiveFactory)
        return ExoPlayer.Builder(this, renderers).setLoadControl(loadControl)
            .setBandwidthMeter(meter).setTrackSelector(trackSelector).build().apply {
            // Snappy scrubbing on streams: seeks land on the nearest keyframe instead of decoding up to the exact frame.
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            // Adaptive streams never pick a picture bigger than the screen (saves data and decoder load).
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setViewportSizeToPhysicalDisplaySize(this@PlayerActivity, true)
                .build()
            setAudioAttributes(mediaAudioAttributes(), handleAudioFocus)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(if (isLocal) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            pauseAtEndOfMediaItems = !PlayerPrefs.autoPlayNext(this@PlayerActivity)
        }
    }

    // ---- Network recovery + slow-connection step-down ----------------------------------------------------------------

    /**
     * Wakes the player up the moment a network is back. Before, three quick retries (1.2 / 2.4 / 3.6 s) were all a dropped
     * connection got: a tunnel or a wifi -> mobile hand-over longer than that ended on an error screen that needed a tap.
     * Healthy playback is never touched: the callback only acts when an error / a failed lookup is actually waiting.
     */
    private fun watchNetwork() {
        if (isLocal || netCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { runOnUiThread { onNetworkBack() } }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) netCallback = cb
    }

    private fun unwatchNetwork() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(cb)
        }
    }

    private fun onNetworkBack() {
        if (isFinishing || isDestroyed) return
        if (resolveFailed && canResolve && !resolving.value) {
            resolveFailed = false
            retry()                                   // the page lookup failed while offline: do it again now
            return
        }
        val err = player.playerError ?: return
        val netError = err.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            err.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        if (netError || waitingForNet) {
            waitingForNet = false
            netRetries = 0
            player.prepare()
            player.playWhenReady = true
        }
    }

    /**
     * A resolved stream (plain MP4 / WebM) has no adaptive bitrate: on a connection too slow for its quality it just stalls
     * again and again. Two stalls within 45 s -> one quality down, same second. Never overrides a quality picked by hand,
     * never counts seeks, and stops after 3 steps.
     */
    private fun onPossibleStall() {
        if (isLocal || audioOnly || userPickedQuality || wantHeight > 0 || stallStepDowns >= 3) return
        if (choices.value.size < 2 || !(handoff == 0 || handoff == 3) || resolving.value) return
        val startedAt = SystemClock.elapsedRealtime()
        handler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            // still waiting for data 1.5 s later, and not because of a seek: a real stall
            if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return@postDelayed
            if (lastSeekAt >= startedAt - 300L) return@postDelayed
            stallAt2 = stallAt1
            stallAt1 = startedAt
            if (stallAt2 > 0L && stallAt1 - stallAt2 <= 45_000L) stepDownForSlowNetwork()
        }, 1_500L)
    }

    private fun stepDownForSlowNetwork() {
        val list = choices.value
        val cur = choiceIndex.intValue
        val now = list.getOrNull(cur) ?: return
        val nowH = MediaTools.plainHeight(now.height)
        if (nowH <= 480) return
        val next = (cur + 1 until list.size).firstOrNull {
            val h = MediaTools.plainHeight(list[it].height)
            h in 1 until nowH
        } ?: return
        stallStepDowns++
        stallAt1 = 0L; stallAt2 = 0L
        lastReadyAt = 0L                              // the new stream's own start-up buffering is not a stall
        val nextQ = MediaTools.playerText(MediaTools.labelForHeight(list[next].height))
        Toast.makeText(this, AppLang.translate("Slow connection, switched to $nextQ"), Toast.LENGTH_SHORT).show()
        selectChoice(next, player.currentPosition)
    }

    private var bufferingWatchdogGen = 0
    private var bufferingStuckRecoveries = 0

    /**
     * Auto-recovers online streams stuck indefinitely in STATE_BUFFERING (dead CDN node / tarpit socket /
     * rejected Referer/Origin headers / expired link) instead of spinning forever.
     */
    private fun armBufferingWatchdog() {
        if (isLocal || resolving.value || resolveError.value != null) return
        val gen = ++bufferingWatchdogGen
        val startPos = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val timeoutMs = if (lastReadyAt == 0L) 7_500L else 10_000L
        handler.postDelayed({
            if (isFinishing || isDestroyed || gen != bufferingWatchdogGen) return@postDelayed
            if (isLocal || resolving.value || !::player.isInitialized) return@postDelayed
            if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return@postDelayed
            val curPos = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            if (curPos > startPos + 400L) return@postDelayed
            if (bufferingStuckRecoveries >= 2) return@postDelayed
            bufferingStuckRecoveries++
            val resumeAt = curPos.takeIf { it > 0L } ?: initialResumeMs
            val list = choices.value
            when {
                list.isEmpty() && directHeaderMode < 2 && !firstUrl.startsWith("blob:", true) -> {
                    directHeaderMode++
                    recovering.value = true
                    playDirect(resumeAt)
                }
                canResolve && reResolves < 2 -> {
                    reResolves++
                    recovering.value = true
                    pageUrl?.let { YtDlpEngine.invalidate(it) }
                    startResolve(startMs = resumeAt, forceYtDlp = true)
                }
                list.size > 1 -> {
                    val curIdx = choiceIndex.intValue
                    val nextIdx = ((curIdx + 1) until list.size).firstOrNull() ?: (0 until curIdx).firstOrNull()
                    if (nextIdx != null) {
                        recovering.value = true
                        selectChoice(nextIdx, resumeAt)
                    }
                }
                else -> {
                    recovering.value = true
                    player.prepare()
                    player.playWhenReady = true
                }
            }
        }, timeoutMs)
    }

    private var decoderStepDowns = 0

    private fun stepDownAfterDecoderError() {
        val list = choices.value
        val cur = choiceIndex.intValue
        val now = list.getOrNull(cur) ?: return
        if (decoderStepDowns >= 4) return
        val nowTier = DeviceCaps.tier(now)
        val next = (cur + 1 until list.size).firstOrNull { DeviceCaps.tier(list[it]) in 1 until nowTier } ?: return
        decoderStepDowns++
        val failedQ = MediaTools.labelForHeight(DeviceCaps.tier(now))
        val nextQ = MediaTools.labelForHeight(DeviceCaps.tier(list[next]))
        Toast.makeText(
            this,
            AppLang.translate("This phone can't decode $failedQ, switched to $nextQ"),
            Toast.LENGTH_LONG
        ).show()
        selectChoice(next, player.currentPosition)
    }

    private fun openPageInBrowserAt(url: String, posMs: Long) {
        if (isPrivateSession) { finish(); return }
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_PLAYER_TRANSITION, true)
            putExtra(MainActivity.EXTRA_OPEN, "resume_video")
            putExtra(MainActivity.EXTRA_RESUME_VIDEO_URL, url)
            putExtra(MainActivity.EXTRA_RESUME_VIDEO_MS, posMs.coerceAtLeast(0L))
        }
        runCatching { startActivity(i) }
        finish()
    }

    private fun retry() {
        resolveError.value = null
        recovering.value = true
        netRetries = 0
        reResolves = 0
        directHeaderMode = 0
        retriedDirectAsHls = false
        retriedSeekClamp = false
        choiceErrorSkips = 0
        val targetPos = player.currentPosition.takeIf { it > 0L } ?: initialResumeMs
        if (canResolve) {
            pageUrl?.let { YtDlpEngine.invalidate(it) }
            triedResolve = true
            startResolve(targetPos, forceYtDlp = true)
        } else {
            player.prepare()
            player.playWhenReady = true
        }
    }

    private fun download() {
        val app = applicationContext as? AurexApp
        val manager = app?.downloads
        if (manager == null) {
            Toast.makeText(this, AppLang.translate("Download manager unavailable"), Toast.LENGTH_SHORT).show(); return
        }
        if (isLocal) {
            Toast.makeText(this, AppLang.translate("Already downloaded"), Toast.LENGTH_SHORT).show(); return
        }
        val page = pageUrl
        val name = resolvedTitle.value.ifBlank { introTitle }.ifBlank { null }
        if (canResolve && page != null) {
            if (!VideoDl.enabled) {
                Toast.makeText(this, AppLang.translate(VideoDl.OFF_HINT), Toast.LENGTH_LONG).show(); return
            }
            // the quality that is playing right now is the quality that gets saved
            val h = choices.value.getOrNull(choiceIndex.intValue)?.height ?: 0
            manager.startUniversal(page, YtQuality.BEST, userAgent, true, title = name, height = h)
        } else {
            manager.start(playUrlState.value, userAgent, null, kindMime(playUrlState.value), referer, title = name)
        }
        Toast.makeText(this, AppLang.translate("Download started"), Toast.LENGTH_SHORT).show()
    }

    // -- Picture in picture ----------------------------------------------------------------------

    private fun wantsPlay(): Boolean =
        player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

    /** Left PiP button: the window goes away, the sound keeps playing (onStop does not pause while this is set). */
    private var audioOnly = false
    private fun enterAudioOnly() {
        if (!backgroundPlay) return
        audioOnly = true
        if (::player.isInitialized && !player.playWhenReady) player.play()
        // Hand off directly to unified LocalVideoPip in Audio-Only mode so Aurex Browser & Aurex Player
        // immediately show the matching Audio Pill (with PiP restore) and Dynamic Island stays live!
        if (handoffToInternalPip(removeTask = true, silentFromExternalPip = false, startAudioOnly = true)) return
        moveTaskToBack(true)
    }

    /** Params are re-sent only when something visible changed (no per-event IPC, no window flicker). */
    private var lastPipSig = ""
    private fun refreshPip() {
        if (!::player.isInitialized || isDestroyed) return
        val sz = player.videoSize
        val sig = "${wantsPlay()}|${player.hasNextMediaItem()}|${sz.width}x${sz.height}|$autoPip|$suppressPip"
        if (sig == lastPipSig) return
        lastPipSig = sig
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

    /** Where the letter-boxed video sits in the window: the system animates exactly from there into the PiP window. */
    private fun pipSourceRect(): android.graphics.Rect? {
        if (!::player.isInitialized) return null
        val dv = window?.decorView ?: return null
        val w = dv.width; val h = dv.height
        val (dw, dh) = displayDimsOf(player.videoSize)
        if (w <= 0 || h <= 0 || dw <= 0f || dh <= 0f) return null
        val ar = dw / dh
        val rw: Int; val rh: Int
        if (ar > w.toFloat() / h) { rw = w; rh = (w / ar).toInt().coerceAtLeast(1) }
        else { rh = h; rw = (h * ar).toInt().coerceAtLeast(1) }
        val l = (w - rw) / 2; val t = (h - rh) / 2
        return android.graphics.Rect(l, t, l + rw, t + rh)
    }

    /**
     * Toggle by INTENT (playWhenReady), not by isPlaying: while buffering isPlaying is false, so the
     * old check turned every "pause" tap in the PiP window into a no-op play().
     */
    private fun togglePlayPause() {
        if (!::player.isInitialized) return
        if (wantsPlay()) player.pause()
        else {
            MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, applicationContext)
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
        refreshPip()
    }

    private fun buildPipParams(): PictureInPictureParams {
        val playing = wantsPlay()
        val (dw, dh) = displayDimsOf(player.videoSize)
        val aspect = PipSupport.aspect(dw.roundToInt(), dh.roundToInt())
        val actions = PipSupport.buildThree(
            this, playing, player.hasNextMediaItem(),
            ACTION_PIP_AUDIO, ACTION_PIP_TOGGLE, ACTION_PIP_NEXT, 10
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(actions)
            .apply {
                pipSourceRect()?.let { setSourceRectHint(it) }
                PipSupport.applyMeta(this, resolvedTitle.value.ifBlank { introTitle }, pageUrl?.let { hostOf(it) })
                if (Build.VERSION.SDK_INT >= 31) {
                    val isPortNow = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
                    setAutoEnterEnabled(!isVaultVideo && !suppressPip && autoPip && playing)
                    setSeamlessResizeEnabled(isPortNow)
                }
            }
            .build()
    }

    /** Android 12+: hide the controls the moment the system starts the PiP animation. */
    @android.annotation.TargetApi(31)
    override fun onPictureInPictureUiStateChanged(uiState: android.app.PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(uiState)
        if (uiState.isTransitioningToPip) {
            pipTransitioningAtMs = SystemClock.uptimeMillis()
            pipModeState.value = true
            window?.decorView?.postDelayed({ if (!isDestroyed) pipModeState.value = isInPictureInPictureMode }, 1500L)
        } else if (!isInPictureInPictureMode) {
            pipTransitioningAtMs = 0L
        }
    }

    private fun enterPip() {
        if (isVaultVideo || Build.VERSION.SDK_INT < 26) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        if (!wantsPlay()) {
            Toast.makeText(this, AppLang.translate("Play the video first to enter Picture-in-Picture"), Toast.LENGTH_SHORT).show()
            return
        }
        Haptics.fire(null, Hx.TAP)
        // Hide controls immediately, and pre-align Landscape phones to Portrait before entering PiP (zero 45° tilt!).
        pipModeState.value = true
        val isPhoneLandscape = resources.configuration.smallestScreenWidthDp < 600 &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isPhoneLandscape) {
            pendingEnterPipAfterPortrait = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            val failRun = Runnable {
                if (pendingEnterPipAfterPortrait) dispatchPreparedSelfPipNow()
            }
            pendingEnterPipFailsafeRun = failRun
            handler.postDelayed(failRun, 340L)
        } else {
            window.decorView.post { dispatchPreparedSelfPipNow() }
        }
    }

    /** Captures exact physical display coordinates of this floating PiP window across all Android/OEM ROMs. */
    private fun capturePipScreenRect(): android.graphics.Rect? = runCatching {
        val dv = window?.decorView
        val locRect = if (dv != null && dv.width > 40 && dv.height > 40) {
            val loc = IntArray(2)
            dv.getLocationOnScreen(loc)
            android.graphics.Rect(loc[0], loc[1], loc[0] + dv.width, loc[1] + dv.height)
        } else null
        val metricsRect = if (Build.VERSION.SDK_INT >= 30) {
            val b = windowManager.currentWindowMetrics.bounds
            if (b.width() > 40 && b.height() > 40) android.graphics.Rect(b) else null
        } else null
        when {
            locRect != null && (locRect.left != 0 || locRect.top != 0) -> locRect
            metricsRect != null && (metricsRect.left != 0 || metricsRect.top != 0) -> metricsRect
            lastKnownPipRect != null -> android.graphics.Rect(lastKnownPipRect)
            locRect != null -> locRect
            else -> metricsRect
        }
    }.getOrNull()

    /** Hands the live ExoPlayer directly to Aurex's internal in-app PiP with ZERO reload or pause. */
    internal fun handoffToInternalPip(removeTask: Boolean = false, silentFromExternalPip: Boolean = false, startAudioOnly: Boolean = false): Boolean {
        if (!::player.isInitialized || handoffToInAppPip || isFinishing || isDestroyed) return false
        if (!wantsPlay() && !player.isPlaying) return false
        val (dw, dh) = displayDimsOf(player.videoSize)
        val aspect = if (dw > 0f && dh > 0f) (dw / dh).coerceIn(0.45f, 2.35f) else 16f / 9f
        savePosition()
        val curTitle = resolvedTitle.value.ifBlank { introTitle.ifBlank { "Aurex Player" } }
        val extRect = if (silentFromExternalPip) capturePipScreenRect() else null
        handoffToInAppPip = true
        silentHandoffFinish = silentFromExternalPip
        runCatching { player.removeListener(playerListener) }
        if (silentFromExternalPip) {
            // Keep External PiP painting until Internal PiP's TextureView binds & draws Frame 1 -> ZERO black blink!
            LocalVideoPip.attach(
                ctx = applicationContext,
                exo = player,
                videoUrl = firstUrl,
                videoTitle = curTitle,
                local = isLocal,
                aspect = aspect,
                privateSession = isPrivateSession,
                qUris = videoQueueUris,
                qTitles = videoQueueTitles,
                qSizes = videoQueueSizes,
                qIdx = activeQueueIdx,
                sourcePageUrl = pageUrl,
                resumePosKey = posKey,
                sourceSizeBytes = externalContentSize,
                startAudioOnly = startAudioOnly,
                preservedScreenRect = extRect,
                silent = true,
                onInternalSurfaceReady = {
                    if (!isFinishing && !isDestroyed) {
                        if (removeTask) runCatching { finishAndRemoveTask() }.onFailure { finish() }
                        else finish()
                    }
                }
            )
        } else {
            runCatching { player.clearVideoSurface() }
            LocalVideoPip.attach(
                ctx = applicationContext,
                exo = player,
                videoUrl = firstUrl,
                videoTitle = curTitle,
                local = isLocal,
                aspect = aspect,
                privateSession = isPrivateSession,
                qUris = videoQueueUris,
                qTitles = videoQueueTitles,
                qSizes = videoQueueSizes,
                qIdx = activeQueueIdx,
                sourcePageUrl = pageUrl,
                resumePosKey = posKey,
                sourceSizeBytes = externalContentSize,
                startAudioOnly = startAudioOnly,
                preservedScreenRect = null,
                silent = false
            )
            if (removeTask) runCatching { finishAndRemoveTask() }.onFailure { finish() }
            else finish()
        }
        return true
    }

    /** Back press while video is playing hands off smoothly to in-app PiP! */
    private fun handleBackToPip() {
        if (!isVaultVideo && !pipModeState.value && handoffToInternalPip(removeTask = false, silentFromExternalPip = false)) return
        Haptics.fire(null, Hx.WINDOW_CLOSE)
        finish()
    }

    /**
     * Unified PiP trigger for EVERY exit/app-switch method (Home swipe, navigation pill Quick Switch,
     * Recents -> another app, notification tap).
     */
    private fun tryEnterPipOnLeave(fromPause: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < 26 || isVaultVideo || handoffToInAppPip || audioOnly) return false
        if (suppressPip || DeviceAuth.promptActive || isFinishing || isChangingConfigurations) return false
        if (isInPictureInPictureMode || (fromPause && isInMultiWindowMode)) return false
        if (!::player.isInitialized || !autoPip || !wantsPlay()) return false
        val nowUp = SystemClock.uptimeMillis()
        if (pipRequested || nowUp - pipEnterRequestedAtMs < 900L) return true
        if (nowUp - pipTransitioningAtMs < 1_200L) return true
        if (fromPause && !PipSupport.isScreenInteractiveAndUnlocked(this)) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        val ok = runCatching { enterPictureInPictureMode(buildPipParams()) }.getOrDefault(false)
        if (ok) {
            pipRequested = true
            pipEnterRequestedAtMs = nowUp
        }
        return ok
    }

    @android.annotation.TargetApi(31)
    override fun onPictureInPictureRequested(): Boolean {
        if (tryEnterPipOnLeave(fromPause = false)) return true
        return super.onPictureInPictureRequested()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        tryEnterPipOnLeave(fromPause = false)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        pipModeState.value = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            handler.removeCallbacks(pendingSelfPipCloseRun)
            cancelPendingPipOrientRuns()
            pendingPipExpandOrient = false
            lastPostPipConfig = null
            pipExpandSettling.value = false
            // Wait 320ms for PiP shrink to settle, then pre-arm desired fullscreen orientation for direct PiP -> Landscape!
            handler.postDelayed(pipPrearmOrientRun, 320L)
        } else {
            cancelPendingPipOrientRuns()
            pipRequested = false
            val switchIntent = pendingPipSwitchIntent
            if (switchIntent != null) {
                pendingPipSwitchIntent = null
                setIntent(switchIntent)
                handler.post { if (!isFinishing && !isDestroyed) recreate() }
                return
            }
            if (!handoffToInAppPip && !audioOnly) {
                lastPostPipConfig = Configuration(newConfig)
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    handler.removeCallbacks(pendingSelfPipCloseRun)
                    pendingPipExpandOrient = false
                    schedulePostPipOrientation(newConfig)
                } else {
                    // HyperOS can dip through CREATED during Expand: defer BOTH X-close check AND post-PiP orientation to onStart!
                    pendingPipExpandOrient = true
                    handler.removeCallbacks(pendingSelfPipCloseRun)
                    handler.postDelayed(pendingSelfPipCloseRun, 340L)
                }
            }
        }
        refreshPip()
    }

    /**
     * Identity of THE video (not of the player), used to remember where it stopped. Every video must
     * get its own id, otherwise a new video would open at the previous video's position.
     */
    private fun resumeId(url: String, page: String?, resolvable: Boolean, local: Boolean, title: String): String = when {
        // a downloaded file: its path + size (a re-download under the same name is a different video)
        local -> url + "|" + (if (url.startsWith("content:", true)) externalContentSize else (runCatching { java.io.File(Uri.parse(url).path.orEmpty()).length() }.getOrNull() ?: 0L))
        // YouTube & co: the page address names the video
        resolvable && !page.isNullOrBlank() -> page
        // blob: links (and our "blob:aurex-page" placeholder) are the same for every video: page + title tell them apart
        url.startsWith("blob:", true) -> page.orEmpty() + "|" + title
        // plain stream / file: the link without its changing tokens, on its page
        else -> page.orEmpty() + "|" + url.substringBefore('#').substringBefore('?')
    }

    private fun savePosition(clearEnded: Boolean = false) {
        if (isVaultVideo || isPrivateSession || !::player.isInitialized || posKey.isBlank()) return
        val d = player.duration
        if (d == C.TIME_UNSET || d <= 0L) return
        val p = if (clearEnded) d else player.currentPosition
        if (!clearEnded && p > 0L) lastValidPosMs = p
        MediaHubStore.saveResumePos(this, posKey, p, d)
        if (isLocal) {
            if (!clearEnded && p > 1_500L && firstUrl.isNotBlank()) {
                MediaHubStore.touchPlayedUri(this, firstUrl)
            }
        } else {
            val bestSavedStream = backupStreamUrl
                ?: firstUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?: playUrlState.value.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            val streamHls = forceHlsDirect || backupIsHls || (bestSavedStream != null && mediaKind(bestSavedStream) == "HLS")
            val (dw, dh) = displayDimsOf(player.videoSize)
            MediaHubStore.recordOnlineWatch(
                ctx = this,
                pageUrl = pageUrl,
                streamUrl = bestSavedStream,
                title = resolvedTitle.value.ifBlank { introTitle },
                positionMs = p,
                durationMs = d,
                referer = referer,
                isPrivate = false,
                isHls = streamHls,
                videoWidth = dw.roundToInt(),
                videoHeight = dh.roundToInt(),
                trustedByPlayer = true
            )
        }
    }

    /** Hands the final position / play state back to the page video, once. */
    private fun publishSync() {
        if (syncSent || !syncBack || !::player.isInitialized) return
        syncSent = true
        // Closed before the hand-over finished: the page was never paused, so just leave it playing.
        // (Or the player never loaded anything: its position means nothing, the page just continues.)
        if (handoff == 1 || handoff == 2 || (handoff == 3 && !handoffClean)) { PlayerSync.release(-1L, true, false); return }
        val d = player.duration
        val ended = player.playbackState == Player.STATE_ENDED
        val pos = if (ended && d != C.TIME_UNSET && d > 0) d else player.currentPosition
        PlayerSync.release(pos, wantsPlay(), syncSeek)
    }

    private fun applyCloseTransitionBeforeFinish(isLand: Boolean, zeroCut: Boolean) {
        if (Build.VERSION.SDK_INT < 34) return
        runCatching {
            if (zeroCut || PerfTier.low) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                val enterRes = if (isLand) R.anim.aurex_player_land_close_enter else R.anim.aurex_player_port_close_enter
                val exitRes = if (isLand) R.anim.aurex_player_land_close_exit else R.anim.aurex_player_port_close_exit
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, enterRes, exitRes, android.graphics.Color.BLACK)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyCloseTransitionAfterFinishLegacy(isLand: Boolean, zeroCut: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) return
        runCatching {
            if (zeroCut || PerfTier.low) {
                overridePendingTransition(0, 0)
            } else {
                val enterRes = if (isLand) R.anim.aurex_player_land_close_enter else R.anim.aurex_player_port_close_enter
                val exitRes = if (isLand) R.anim.aurex_player_land_close_exit else R.anim.aurex_player_port_close_exit
                overridePendingTransition(enterRes, exitRes)
            }
        }
    }

    override fun finish() {
        val isLandNow = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val zeroCut = silentHandoffFinish || syncBack
        publishSync()
        if (isLandNow && !zeroCut && resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        // Android 14+ (API 34+) requires overrideActivityTransition BEFORE super.finish(); API < 34 requires overridePendingTransition AFTER.
        applyCloseTransitionBeforeFinish(isLandNow, zeroCut)
        super.finish()
        applyCloseTransitionAfterFinishLegacy(isLandNow, zeroCut)
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(pendingSelfPipCloseRun)
        audioOnly = false   // back on screen: video mode again
        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        backgroundPlay = sp.getBoolean("backgroundPlay", true)
        autoPip = backgroundPlay && sp.getBoolean("autoPip", true)
        PipSupport.resetSent()
        suppressPip = false
        pipTransitioningAtMs = 0L
        pipEnterRequestedAtMs = 0L
        if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) pipRequested = false
        lastPipSig = ""
        if (::player.isInitialized) refreshPip()
        if (pendingPipExpandOrient && !handoffToInAppPip && (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode)) {
            pendingPipExpandOrient = false
            val cfg = lastPostPipConfig ?: resources.configuration
            lastPostPipConfig = null
            schedulePostPipOrientation(cfg)
        }
    }

    override fun onPause() {
        savePosition()
        // Handles navigation-pill Quick Switch, Recents -> other app, & notification switches where Android skips onUserLeaveHint().
        tryEnterPipOnLeave(fromPause = true)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (standby != null) standbyFailed()      // leaving the screen: finish the switch the plain way, free the standby
        savePosition()
        if (isVaultVideo && !isChangingConfigurations && !isFinishing) {
            // User pressed Home / switched apps / locked screen while viewing a hidden video -> lock Vault & exit!
            if (::player.isInitialized) runCatching { player.pause() }
            MediaHubActivity.lockVaultNow()
            finish()
            return
        }
        if (!backgroundPlay && !handoffToInAppPip && ::player.isInitialized && !audioOnly && (Build.VERSION.SDK_INT < 26 || (!isInPictureInPictureMode && !pipRequested))) {
            runCatching { player.pause() }
        }
    }

    override fun onDestroy() {
        if (liveInstance === this) liveInstance = null
        fireFirstFrame()
        publishSync()
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(pipReceiver) }
        unwatchNetwork()
        if (cardUp) {
            cardUp = false
            MediaNotif.detachLocal(localCtl)
            if (!handoffToInAppPip && MediaCoordinator.isOwner(MediaOwner.PLAYER_VIDEO)) {
                BrowserMediaService.live?.dismissNow()
            }
        }
        if (!handoffToInAppPip) {
            MediaCoordinator.releaseIfOwner(MediaOwner.PLAYER_VIDEO)
        }
        cancelStandby()
        if (!handoffToInAppPip && ::player.isInitialized) runCatching { player.release() }
        super.onDestroy()
    }

    companion object {
        private val SITE_HEADERS = setOf("referer", "origin", "cookie", "user-agent", "authorization")
        private const val ACTION_PIP_TOGGLE = "com.aurex.browser.PLAYER_PIP_TOGGLE"
        private const val ACTION_PIP_AUDIO = "com.aurex.browser.PLAYER_PIP_AUDIO"
        private const val ACTION_PIP_NEXT = "com.aurex.browser.PLAYER_PIP_NEXT"
        const val EXTRA_FROM_NOTIF = "aurex_player_from_notif"
        const val EXTRA_RECLAIM_PIP = "aurex_player_reclaim_pip"
        const val EXTRA_SEAMLESS_EXPAND = "aurex_player_seamless_expand"
        const val EXTRA_VAULT_MODE = "aurex_player_vault"
        @Volatile private var liveInstance: PlayerActivity? = null

        /**
         * If PlayerActivity is currently floating in Android's External System PiP when the user
         * opens Aurex Browser or Aurex Player, absorb its live ExoPlayer seamlessly into Aurex's
         * Internal In-App PiP (`LocalVideoPip`) and dismiss the external PiP window!
         */
        fun absorbToInternalPip(): Boolean {
            val pa = liveInstance ?: return false
            if (pa.isFinishing || pa.isDestroyed) return false
            val inSysPip = Build.VERSION.SDK_INT >= 26 && pa.isInPictureInPictureMode
            if (!inSysPip) return false
            return pa.handoffToInternalPip(removeTask = true, silentFromExternalPip = true)
        }

        fun isActivelyPlaying(): Boolean {
            val pa = liveInstance ?: return false
            if (pa.isFinishing || pa.isDestroyed || !pa::player.isInitialized) return false
            return runCatching { pa.player.isPlaying || pa.wantsPlay() }.getOrDefault(false)
        }

        /**
         * Called by [MediaCoordinator] when another media owner (Browser tab or AudioEngine) takes focus:
         * pauses fullscreen/multi-window PlayerActivity immediately, and closes it if it was floating in System PiP!
         */
        fun pauseOrDismissForFocusLoss() {
            val pa = liveInstance ?: return
            if (pa.isFinishing || pa.isDestroyed) return
            pa.runOnUiThread {
                if (pa.isFinishing || pa.isDestroyed) return@runOnUiThread
                if (pa::player.isInitialized) runCatching { pa.player.pause() }
                if (pa.cardUp) {
                    pa.cardUp = false
                    MediaNotif.detachLocal(pa.localCtl)
                }
                if (Build.VERSION.SDK_INT >= 26 && pa.isInPictureInPictureMode) {
                    runCatching { pa.finishAndRemoveTask() }.onFailure { pa.finish() }
                }
            }
        }

        // The in-app (inline) player that started this one stays on screen until this player has its first
        // picture (or failed / closed / 25 s passed): the browser page and a portrait flip never show in between.
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        private var firstFrameCb: (() -> Unit)? = null
        private val firstFrameTimeout = Runnable { fireFirstFrame() }

        fun whenFirstFrame(cb: () -> Unit) {
            fireFirstFrame()                     // an older, never-finished wait is released first
            firstFrameCb = cb
            mainHandler.postDelayed(firstFrameTimeout, 25_000L)
        }

        fun fireFirstFrame() {
            val cb = firstFrameCb ?: return
            firstFrameCb = null
            mainHandler.removeCallbacks(firstFrameTimeout)
            cb()
        }
    }
}

// ----------------------------------------------------------------------------------------------
// UI
// ----------------------------------------------------------------------------------------------

private const val AUTO_HIDE_MS = 3_200L
private const val SPEED_STEP = 0.25f
private const val SPEED_MIN = 0.25f
private val PLAYER_SPEEDS = listOf(0.5f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val SLEEP_OPTIONS = listOf(0, 5, 10, 15, 30, 45, 60, 90)
/**
 * Picture resize modes cycled by the top-right resize button and selectable in the More menu:
 *  - Fit: whole video inside screen (letterbox/pillarbox as needed)
 *  - Crop: fills screen preserving aspect ratio (trims edges)
 *  - Fill (Stretch): stretches edge-to-edge to fill 100% of the screen
 */
private const val RESIZE_FIT = 0
private const val RESIZE_ZOOM = 1
private const val RESIZE_FILL = 2
private val ASPECTS = listOf(
    "Fit" to RESIZE_FIT,
    "Crop" to RESIZE_ZOOM,
    "Fill" to RESIZE_FILL
)

private fun aspectIcon(mode: Int) = when (mode) {
    RESIZE_ZOOM -> AppleIcons.Crop
    RESIZE_FILL -> AppleIcons.FillScreen
    else -> AppleIcons.FitScreen
}

private enum class PlayerPanel { SPEED, QUALITY, AUDIO, SUBS, SLEEP, MORE }

private class TrackOpt(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean, val sort: Int)

private fun snapSpeed(s: Float): Float =
    ((s / SPEED_STEP).roundToInt() * SPEED_STEP).coerceAtLeast(SPEED_MIN)

private fun speedLabel(s: Float): String {
    val q = (s * 100f).roundToInt()
    return when {
        q % 100 == 0 -> "${q / 100}x"
        q % 10 == 0 -> "${q / 100}.${(q / 10) % 10}x"
        else -> "${q / 100}.${(q % 100).toString().padStart(2, '0')}x"
    }
}

private fun trackOptions(tracks: Tracks, type: Int): List<TrackOpt> {
    val out = ArrayList<TrackOpt>()
    tracks.groups.forEach { g ->
        if (g.type != type) return@forEach
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val tier = if (type == C.TRACK_TYPE_VIDEO) DeviceCaps.tierOf(f.width, f.height) else 0
            if (type == C.TRACK_TYPE_VIDEO && tier > 0 && !DeviceCaps.supportsHeight(tier)) continue
            val label = if (type == C.TRACK_TYPE_VIDEO) {
                if (tier > 0) MediaTools.heightText(tier)
                else "Video ${out.size + 1}"
            } else {
                f.label?.takeIf { it.isNotBlank() }
                    ?: f.language?.let { l -> runCatching { java.util.Locale(l).displayLanguage }.getOrNull() }?.takeIf { it.isNotBlank() }
                    ?: "Track ${out.size + 1}"
            }
            out.add(TrackOpt(label, g, i, g.isTrackSelected(i), if (tier > 0) tier else f.height))
        }
    }
    return if (type == C.TRACK_TYPE_VIDEO) {
        out.groupBy { it.sort }
            .map { (_, list) -> list.firstOrNull { it.selected } ?: list.first() }
            .sortedByDescending { it.sort }
    } else out
}

private fun applyTrack(player: Player, type: Int, opt: TrackOpt?) {
    val b = player.trackSelectionParameters.buildUpon()
    if (type == C.TRACK_TYPE_VIDEO) {
        // Clear any previous per-website cap so Auto or a higher manual pick takes effect immediately.
        b.clearVideoSizeConstraints()
        b.setForceHighestSupportedBitrate(false)
    }
    if (opt == null) {
        b.clearOverridesOfType(type)
        if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(type, true)
    } else {
        b.setTrackTypeDisabled(type, false)
        b.setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.index))
    }
    player.trackSelectionParameters = b.build()
}

private fun Modifier.glassTouchShield(onTouch: () -> Unit): Modifier = composed {
    if (!LocalWindowInteractive.current) return@composed this
    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed || it.previousPressed }) onTouch()
                }
            }
        }
        .pointerInput(Unit) { detectTapGestures { } }
}

/**
 * Simple, consistent Apple iOS 27 Liquid Glass surface for all video player buttons & pills:
 * uses the exact same `.liquidGlass(...)` material, live blur radius, and subtle specular edge
 * as the 3-dot Menu and Download Quality windows (no extra cyan glow or thick borders).
 */
private fun Modifier.playerLiquidGlass(
    shape: Shape = Capsule,
    active: Boolean = false,
    level: Float = 1.05f
): Modifier = composed {
    val accent = LocalGlassStyle.current.accent
    this
        .liquidGlass(
            shape = shape,
            level = level,
            extraOpacity = 0.04f,
            reactive = false,
            optical = true
        )
        .then(if (active) Modifier.background(accent.copy(alpha = 0.20f), shape) else Modifier)
}

private fun Modifier.playerControlSurface(
    shape: Shape = CircleShape,
    background: Color = PlayerSizing.BUTTON_BG
): Modifier = this
    .clip(shape)
    .background(background, shape)
    .border(PlayerSizing.BORDER_WIDTH, PlayerSizing.BUTTON_BORDER, shape)

/** Circular player control button scaled from [PlayerMetrics] (icon = 45% of button). */
@Composable
private fun PlayerGlassOrb(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    size: Dp,
    iconSize: Dp = size * PlayerSizing.ICON_FRACTION,
    haptic: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val iconTint = if (active) PlayerSizing.SPEED_TEXT else Color.White
    PlayerRoundButton(
        onClick = onClick,
        size = size,
        active = active,
        haptic = haptic,
        modifier = modifier
    ) {
        Icon(icon, contentDescription, tint = iconTint, modifier = Modifier.size(iconSize))
    }
}

/** Unified round player control button: rgba(24,28,38,0.82) fill + 1dp rgba(255,255,255,0.16) border, centered content. */
@Composable
private fun PlayerRoundButton(
    onClick: () -> Unit,
    size: Dp,
    active: Boolean = false,
    haptic: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val bg = if (active) PlayerSizing.SPEED_BG else PlayerSizing.BUTTON_BG
    GlowPress(
        onClick = onClick,
        haptic = haptic,
        shape = CircleShape,
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .playerControlSurface(CircleShape, bg),
        content = content
    )
}

/** Sleek capsule pill button for Speed and Quality (true pill aspect ratio, never circular). */
@Composable
private fun PlayerPillButton(
    text: String,
    metrics: PlayerMetrics,
    background: Color = PlayerSizing.BUTTON_BG,
    textColor: Color = Color.White,
    haptic: Boolean = true,
    onClick: () -> Unit
) {
    val shape = metrics.pillShape
    GlowPress(
        onClick = onClick,
        haptic = haptic,
        shape = shape,
        modifier = Modifier
            .defaultMinSize(minWidth = metrics.pillMinWidth)
            .height(metrics.pillHeight)
            .playerControlSurface(shape, background)
            .padding(horizontal = metrics.pillHorizontalPadding)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = metrics.timeText,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center
        )
    }
}

/** One option inside the player's floating menu. [sub] is a small value shown on the right. */
@Composable
private fun PlayerStaggerRow(index: Int, content: @Composable () -> Unit) {
    if (PerfTier.low) { content(); return }
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay((index.coerceAtMost(6) * 10L))
        p.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 680f))
    }
    Box(
        Modifier.graphicsLayer {
            val v = p.value
            alpha = v.coerceIn(0f, 1f)
            translationY = (1f - v) * 8.dp.toPx()
        }
    ) { content() }
}

/** Short resolution tag matching QualityUi.kt (8K / UHD / QHD / FHD / HD / SD / Low). */
private fun playerQualityTag(label: String): String {
    val clean = label.trim().uppercase()
    if (clean == "AUTO") return "SMART"
    val base = clean.substringBefore(' ')
    val h = base.removeSuffix("P").toIntOrNull() ?: when {
        base == "8K" -> 4320
        base == "4K" -> 2160
        base == "2K" -> 1440
        else -> 0
    }
    return when {
        h >= 4320 -> "8K"
        h >= 2160 -> "UHD"
        h >= 1440 -> "QHD"
        h >= 1080 -> "FHD"
        h >= 720 -> "HD"
        h >= 480 -> "SD"
        h > 0 -> "Low"
        else -> ""
    }
}

/**
 * Unified floating popover header matching QualitySheetHost (QualityUi.kt) pixel-for-pixel:
 * glossy 25dp tinted orb (or back orb) + bold 13sp title + 10sp subtitle + 24dp close orb.
 */
@Composable
private fun PlayerSheetHeader(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    val accent = LocalGlassStyle.current.accent
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            GlassIconButton(
                AppleIcons.ArrowBack, "Back",
                onClick = onBack,
                size = 25.dp, iconSize = 13.5.dp
            )
        } else {
            Box(
                Modifier
                    .size(25.dp)
                    .tintedGlass(CircleShape, accent, swell = 0.06f),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(13.5.dp))
            }
        }
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = TextSecondary, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(5.dp))
        GlassIconButton(
            AppleIcons.Close, "Close",
            onClick = onClose,
            size = 24.dp, iconSize = 12.dp
        )
    }
}

/**
 * Compact 2-column smoked Liquid Glass option chip matching QualityGridChip (QualityUi.kt):
 * smoked dark glassTile when unselected; vibrant accent glass + crisp rim when selected.
 */
@Composable
private fun PlayerOptionChip(
    label: String,
    tag: String = "",
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val accent = LocalGlassStyle.current.accent
    val brightAccent = androidx.compose.ui.graphics.lerp(accent, Color.White, 0.38f)
    val shape = RoundedCornerShape(13.dp)
    val rim = Brush.verticalGradient(
        0f to accent.copy(alpha = 0.72f),
        1f to accent.copy(alpha = 0.25f)
    )
    GlowPress(
        onClick = onClick,
        shape = shape,
        modifier = modifier.then(
            if (selected) {
                Modifier
                    .clip(shape)
                    .background(Color(0xFF0A0D16).copy(alpha = 0.50f), shape)
                    .background(
                        Brush.linearGradient(listOf(accent.copy(alpha = 0.34f), accent.copy(alpha = 0.16f))),
                        shape
                    )
                    .border(0.95.dp, rim, shape)
            } else {
                Modifier.glassTile(shape, 0.11f)
            }
        )
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                label,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (selected) {
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(16.dp).background(accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppleIcons.Check, null, tint = Color.White, modifier = Modifier.size(10.5.dp))
                }
            } else if (tag.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                Text(
                    tag,
                    color = brightAccent,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Menu row matching BrowserMenu's MenuRow (Ui.kt) 1-for-1:
 * 30dp CircleShape smoked glassTile icon orb, luminous sky-blue tint, 13.5sp label, dark-backed Capsule badge.
 */
@Composable
private fun PanelRow(
    label: String,
    selected: Boolean,
    sub: String? = null,
    icon: ImageVector? = null,
    chevron: Boolean = false,
    onClick: () -> Unit
) {
    val accent = LocalGlassStyle.current.accent
    val brightAccent = androidx.compose.ui.graphics.lerp(accent, Color.White, 0.34f)
    val rowShape = RoundedCornerShape(13.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .then(
                if (selected && !chevron) Modifier
                    .background(accent.copy(alpha = 0.22f), rowShape)
                    .border(0.75.dp, brightAccent.copy(alpha = 0.45f), rowShape)
                else Modifier
            )
            .clickableHaptic(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            PanelIconTile(icon, selected || !chevron)
            Spacer(Modifier.width(10.dp))
        } else {
            Spacer(Modifier.width(4.dp))
        }
        Text(
            label,
            color = TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = if (selected && !chevron) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (sub != null) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .clip(Capsule)
                    .background(
                        if (selected) accent else Color(0xFF0A0D16).copy(alpha = 0.56f),
                        Capsule
                    )
                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
            ) {
                Text(
                    sub,
                    color = if (selected) Color.White else TextPrimary,
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                )
            }
        }
        if (chevron) {
            Spacer(Modifier.width(4.dp))
            Icon(AppleIcons.ChevronRight, null, tint = TextSecondary, modifier = Modifier.size(15.dp))
        } else if (selected && icon == null) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(18.dp).background(accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.Check, null, tint = Color.White, modifier = Modifier.size(11.5.dp))
            }
        }
    }
}

@Composable
private fun PanelIconTile(icon: ImageVector, active: Boolean) {
    val accent = LocalGlassStyle.current.accent
    val brightAccent = androidx.compose.ui.graphics.lerp(accent, Color.White, 0.48f)
    Box(
        Modifier.size(31.dp).glassTile(CircleShape, 0.20f, if (active) accent else Color.White),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = if (active) brightAccent else TextPrimary, modifier = Modifier.size(17.dp))
    }
}

/** Thin separator matching QualityUi.kt & BrowserMenu. */
@Composable
private fun PanelDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp).height(0.5.dp).background(Separator))
}

@Composable
internal fun PlayerScreen(
    player: Player,
    title: String,
    pageUrl: String?,
    playUrl: String,
    pipMode: Boolean,
    resolving: Boolean,
    knownDurationMs: Long = 0L,
    resolveError: String?,
    canResolve: Boolean,
    isLocal: Boolean,
    choices: List<YtDlpEngine.StreamChoice>,
    choiceIndex: Int,
    onChoice: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenInBrowser: (() -> Unit)? = null,
    onClose: () -> Unit,
    onPip: () -> Unit,
    onDownload: () -> Unit,
    isVaultVideo: Boolean = false,
    isPrivate: Boolean = false,
    isReclaimed: Boolean = false,
    // true from the tap on a quality until the new stream's first picture: spinner at once, last frame dimmed, no jitter
    switching: Boolean = false,
    // overlay = drawn over the page's own <video> (WebVideoPlayer): transparent, no SurfaceView, fit / zoom go to the page
    overlay: Boolean = false,
    onFit: ((Int, Float) -> Unit)? = null,
    onSurfaceReady: ((SurfaceView?) -> Unit)? = null,
    extSubCues: List<Subtitles.Cue> = emptyList(),
    extSubName: String = "",
    onPickSubFile: (() -> Unit)? = null,
    onClearExtSub: (() -> Unit)? = null,
    externalSubTracks: List<Subtitles.SubtitleOption> = emptyList(),
    externalSubIndex: Int = -1,
    externalSubLoading: Boolean = false,
    liveCaptionLines: List<String> = emptyList(),
    onSelectExternalSub: ((Int) -> Unit)? = null,
    externalAudioTracks: List<String> = emptyList(),
    externalAudioIndex: Int = 0,
    onSelectExternalAudio: ((Int) -> Unit)? = null,
    sponsorBlockEnabled: Boolean = true,
    externalSkipEvent: InlineSkipEvent? = null,
    topLeftPip: Boolean = false
) {
    // A seamless quality switch hands the screen to another ExoPlayer: every handler / loop below reads the current one.
    @Suppress("NAME_SHADOWING")
    val player by rememberUpdatedState(player)
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val maxVolume = remember { audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1 }
    val accent = LocalGlassStyle.current.accent

    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var playWhenReady by remember { mutableStateOf(player.playWhenReady) }
    val knownDur = rememberUpdatedState(knownDurationMs)
    var duration by remember {
        mutableLongStateOf(player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: knownDurationMs)
    }
    // A quality switch opens at the second the page was paused on: the time and the bar are right from the first frame
    // (they started at 0 and the thumb swept across the bar to catch up).
    var position by remember {
        mutableLongStateOf(
            if (overlay) 0L
            else (context as? android.app.Activity)?.intent?.getLongExtra("startMs", 0L)?.coerceAtLeast(0L) ?: 0L
        )
    }
    var bufferedPosition by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(player.playbackParameters.speed) }
    var holding by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
    var error by remember { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var unlockVisible by remember { mutableStateOf(false) }
    // Where the lock button is on screen: the unlock button appears exactly there, so it does not jump to the side.
    var lockAt by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var rootAt by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // Quality switch from the in-app player: that player's picture sat lower on screen (its page starts under the status
    // bar). The full player used to show it dead-centre, so the picture jumped up the moment 4K / 2K was picked. Now it
    // starts exactly where the old picture was and STAYS there: a quality switch changes the quality and nothing else
    // (no jump, no glide to the centre afterwards).
    val srcCenterY = remember {
        if (overlay) -1f else (context as? android.app.Activity)?.intent?.getFloatExtra("srcCenterY", -1f) ?: -1f
    }
    val hostView = LocalView.current
    var shiftPx by remember { mutableFloatStateOf(0f) }
    var shiftSet by remember { mutableStateOf(false) }
    // screen shape (wide / tall) when the shift was taken, and now: a different shape (rotation) or the small picture-in-picture
    // window cannot use that pixel offset
    var shiftWide by remember { mutableStateOf(false) }
    var rootWide by remember { mutableStateOf(false) }
    var hud by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    // Fit / Crop is remembered SEPARATELY for landscape and for portrait (and kept for the next video too):
    // choosing Crop in landscape does not touch the portrait choice, and coming back to landscape restores Crop.
    val aspectPrefs = remember { context.getSharedPreferences("liquid", android.content.Context.MODE_PRIVATE) }
    val pCfg = remember(PlayerPrefs.version) { PlayerPrefs.config(context) }
    var aspectLand by remember { mutableIntStateOf(aspectPrefs.getInt("aspectLand", 0).coerceIn(0, ASPECTS.lastIndex)) }
    var aspectPort by remember { mutableIntStateOf(aspectPrefs.getInt("aspectPort", 0).coerceIn(0, ASPECTS.lastIndex)) }
    val screenLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val aspectIndex = if (screenLandscape) aspectLand else aspectPort
    var sleepMinutes by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var nightMode by remember { mutableStateOf(aspectPrefs.getBoolean("playerNightMode", false)) }
    var showRemaining by remember { mutableStateOf(false) }
    var dblTapSide by remember { mutableIntStateOf(0) } // -1 left, +1 right, 0 hidden
    var dblTapAccSec by remember { mutableIntStateOf(0) }
    var dblTapToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(dblTapToken) {
        if (dblTapToken == 0) return@LaunchedEffect
        delay(680)
        dblTapSide = 0
        dblTapAccSec = 0
    }

    // The picture the in-app player showed when it handed over to this one (a quality switch such as 4K): it stays on
    // screen until the new stream renders its first frame, so the swap never shows a black screen ('player opens again').
    val bridge = remember { if (overlay) null else PlayerSync.takeBridge() }
    val bridgeImage = remember(bridge) { bridge?.asImageBitmap() }
    var bridgeUp by remember { mutableStateOf(bridge != null) }
    LaunchedEffect(bridgeUp) {
        // backstop: never stuck on a frozen picture (first-frame callback missed, or the stream never starts)
        var waited = 0L
        while (bridgeUp && waited < 30_000L) {
            delay(250L); waited += 250L
            if (player.isPlaying && player.videoSize.width > 0) bridgeUp = false
        }
        bridgeUp = false
    }
    LaunchedEffect(resolveError) { if (resolveError != null) bridgeUp = false }
    var tracks by remember { mutableStateOf(player.currentTracks) }
    var videoH by remember { mutableIntStateOf(player.videoSize.height) }
    var subtitleLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var extSubLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var subOffsetMs by remember { mutableLongStateOf(0L) }
    var subSizeIdx by remember { mutableIntStateOf(Subtitles.textSizeIdx(context)) }
    var subColorIdx by remember { mutableIntStateOf(Subtitles.colorIdx(context)) }
    var subBgIdx by remember { mutableIntStateOf(Subtitles.bgIdx(context)) }
    val sbCfg = remember(SponsorBlock.version, sponsorBlockEnabled) {
        SponsorBlock.config(context).let { if (sponsorBlockEnabled) it else it.copy(enabled = false) }
    }
    var sbSegments by remember(pageUrl, sbCfg.enabled) { mutableStateOf<List<SponsorBlock.Segment>>(emptyList()) }
    val sbSkipped = remember(pageUrl) { HashSet<Int>() }
    var sbManualSeg by remember(pageUrl) { mutableStateOf<SponsorBlock.Segment?>(null) }
    var sbUndoSeg by remember(pageUrl) { mutableStateOf<SponsorBlock.Segment?>(null) }
    var videoW by remember { mutableIntStateOf(player.videoSize.width) }
    var lastTouchAt by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    fun touch() { lastTouchAt = SystemClock.uptimeMillis() }

    val resolvingNow by rememberUpdatedState(resolving)
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(p: Boolean) {
                isPlaying = p
                if (p) error = null
            }
            override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) { playWhenReady = play }
            override fun onPlaybackStateChanged(state: Int) {
                player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { duration = it }   // keep the old length while the new stream loads
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) controlsVisible = true
                if (state == Player.STATE_READY || (state == Player.STATE_BUFFERING && resolvingNow)) error = null
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            // a new stream was set (automatic step down after a decoder error, quality switch): the old error no longer applies
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !timeline.isEmpty) error = null
            }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) { videoH = v.height; videoW = v.width }
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                subtitleLines = cueGroup.cues.mapNotNull { it.text?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            }
            override fun onRenderedFirstFrame() { bridgeUp = false }
            override fun onPlayerError(e: PlaybackException) {
                // If PlayerActivity already engaged silent auto-recovery (re-resolve, header retry, seek clamp),
                // keep the spinner up instead of flashing an error popup over a recovering video!
                if (resolvingNow) {
                    error = null
                    buffering = true
                    return
                }
                buffering = false
                error = when (e.errorCode) {
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                        "The site refused this stream (it is protected or has expired)."
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                        "This link is not a playable video file."
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        "Network problem. Check the connection and retry."
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                        "This phone can't decode this video (an unsupported codec, or too sharp). " +
                            "Play a lower quality, such as 4K or FHD."
                    else -> e.errorCodeName
                }
            }
        }
        val pl = player
        pl.addListener(l)
        // a swapped-in player is already playing: catch the controls up with it
        isPlaying = pl.isPlaying; playWhenReady = pl.playWhenReady
        buffering = pl.playbackState == Player.STATE_BUFFERING
        tracks = pl.currentTracks; videoH = pl.videoSize.height; videoW = pl.videoSize.width
        speed = pl.playbackParameters.speed
        onDispose { pl.removeListener(l) }
    }
    LaunchedEffect(resolving, resolveError) { if (resolving) error = null }
    LaunchedEffect(sleepMinutes) {
        if (sleepMinutes <= 0) return@LaunchedEffect
        delay(sleepMinutes * 60_000L)
        player.pause(); hud = "Sleep timer - paused"; sleepMinutes = 0
    }
    LaunchedEffect(hud) {
        val h = hud ?: return@LaunchedEffect
        val ms = if (h.startsWith("Skipped") || h.startsWith("Undo")) 2_400L else 1_100L
        delay(ms)
        hud = null
    }
    LaunchedEffect(externalSkipEvent?.id) {
        val ev = externalSkipEvent ?: return@LaunchedEffect
        if (android.os.SystemClock.uptimeMillis() - ev.id > 5_000L) return@LaunchedEffect
        Haptics.fire(hostView, Hx.TICK)
        if (ev.showToast) hud = "Skipped ${ev.label}"
        val sec = ev.backToMs / 1000.0
        sbUndoSeg = SponsorBlock.Segment(sec, sec + 1.0, "sponsor")
    }
    LaunchedEffect(unlockVisible) { if (unlockVisible) { delay(2500); unlockVisible = false } }
    LaunchedEffect(controlsVisible, isPlaying, locked, buffering, error, dragging, panel) {
        if (!controlsVisible || locked || !isPlaying || buffering || error != null || dragging || panel != null) return@LaunchedEffect
        lastTouchAt = SystemClock.uptimeMillis()
        while (isActive) {
            val left = AUTO_HIDE_MS - (SystemClock.uptimeMillis() - lastTouchAt)
            if (left <= 0L) { controlsVisible = false; break }
            delay(left)
        }
    }

    fun brightnessNow(): Float {
        val b = activity?.window?.attributes?.screenBrightness ?: -1f
        return if (b < 0f) 0.5f else b
    }
    fun setBrightness(v: Float) {
        val w = activity?.window ?: return
        val a = w.attributes; a.screenBrightness = v.coerceIn(0.02f, 1f); w.attributes = a
    }
    fun volumeNow(): Float = (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / maxVolume
    fun setVolume(v: Float) {
        val am = audio ?: return
        val i = (v.coerceIn(0f, 1f) * maxVolume).roundToInt().coerceIn(0, maxVolume)
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, i, 0) }
        if (i > 0 && player.volume < 0.01f) player.volume = 1f
    }
    LaunchedEffect(Unit) {
        if (pCfg.rememberSpeed && abs(pCfg.savedSpeed - 1f) > 0.01f && abs(player.playbackParameters.speed - 1f) < 0.01f) {
            speed = pCfg.savedSpeed
            runCatching { player.setPlaybackSpeed(pCfg.savedSpeed) }
        }
        if (pCfg.rememberBrightness && pCfg.savedBrightness >= 0.02f) {
            setBrightness(pCfg.savedBrightness)
        }
        if (!isReclaimed && pCfg.rememberVolume && pCfg.savedVolume >= 0f) {
            setVolume(pCfg.savedVolume)
        }
    }
    LaunchedEffect(pCfg.autoPlayNext, player) {
        runCatching { (player as? ExoPlayer)?.pauseAtEndOfMediaItems = !pCfg.autoPlayNext }
    }
    fun seekBy(delta: Long) {
        val d = player.duration
        var t = player.currentPosition + delta
        t = if (d != C.TIME_UNSET && d > 0L) t.coerceIn(0L, d) else t.coerceAtLeast(0L)
        player.seekTo(t); position = t
    }
    fun togglePlay() {
        val wants = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        if (wants) player.pause()
        else {
            if (!overlay) {
                MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, context.applicationContext, suppressCard = isVaultVideo)
            }
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    // Clean rotation & controls choreography (token-guarded so rapid double-taps never race)
    val uiScope = rememberCoroutineScope()
    var rotateHidingControls by remember { mutableStateOf(false) }
    var rotateToken by remember { mutableIntStateOf(0) }
    var didInitialPlayMorph by remember { mutableStateOf(PerfTier.low) }
    var lastOrientLand by remember { mutableStateOf(screenLandscape) }
    var manualRotatePending by remember { mutableStateOf(false) }
    LaunchedEffect(screenLandscape) {
        if (screenLandscape == lastOrientLand) return@LaunchedEffect
        lastOrientLand = screenLandscape
        val wasManual = manualRotatePending
        manualRotatePending = false
        rotateHidingControls = false
        if (wasManual) Haptics.fire(hostView, Hx.TICK)
    }
    fun performSmoothRotate() {
        touch()
        Haptics.fire(hostView, Hx.PRESS)
        if (PerfTier.low) {
            rotate(activity)
            return
        }
        val tok = ++rotateToken
        manualRotatePending = true
        rotateHidingControls = true
        uiScope.launch {
            delay(75L)
            if (tok != rotateToken) return@launch
            rotate(activity)
            delay(440L)
            if (tok == rotateToken) {
                rotateHidingControls = false
                manualRotatePending = false
            }
        }
    }
    val barsVisible = controlsVisible && !rotateHidingControls && !locked && error == null && !resolving
    // Poll timeline ONLY while bars are visible (0 recompositions/sec while watching full-screen video!)
    LaunchedEffect(barsVisible, pipMode) {
        if (!barsVisible || pipMode) return@LaunchedEffect
        while (isActive) {
            if (!dragging) {
                val d = player.duration
                if (d != C.TIME_UNSET && d > 0) duration = d
                else if (duration <= 0L && knownDur.value > 0L) duration = knownDur.value
                val p = player.currentPosition.coerceAtLeast(0)
                if (!(p == 0L && position > 1_000L && player.playbackState != Player.STATE_READY)) position = p
            }
            bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
            delay(250)
        }
    }
    LaunchedEffect(extSubName, extSubCues) { subOffsetMs = 0L }
    // Lightweight 120ms ticker ONLY when an external SRT / VTT file is loaded (0 overhead otherwise!)
    LaunchedEffect(extSubCues, subOffsetMs, isPlaying) {
        if (extSubCues.isEmpty()) {
            extSubLines = emptyList()
            return@LaunchedEffect
        }
        while (isActive) {
            extSubLines = Subtitles.activeLinesAt(extSubCues, player.currentPosition.coerceAtLeast(0L), subOffsetMs)
            delay(if (isPlaying) 120L else 400L)
        }
    }
    // SponsorBlock for BOTH standalone PlayerActivity AND in-app fullscreen InlinePlayer (colored seekbar + pills)
    LaunchedEffect(pageUrl, playUrl, sbCfg) {
        if (!sbCfg.enabled) {
            sbSegments = emptyList()
            sbManualSeg = null
            sbUndoSeg = null
            return@LaunchedEffect
        }
        val vid = YtThumb.idOf(pageUrl) ?: YtThumb.idOf(playUrl)
            ?: run { sbSegments = emptyList(); return@LaunchedEffect }
        SponsorBlock.fetch(context, vid) { segs -> sbSegments = segs }
    }
    LaunchedEffect(sbUndoSeg) {
        if (sbUndoSeg != null) {
            delay(4_500L)
            sbUndoSeg = null
        }
    }
    LaunchedEffect(sbSegments, isPlaying, overlay, sbCfg) {
        if (sbSegments.isEmpty() || !isPlaying) {
            sbManualSeg = null
            return@LaunchedEffect
        }
        while (isActive) {
            val posMs = player.currentPosition
            var foundManual: SponsorBlock.Segment? = null
            for (i in sbSegments.indices) {
                val seg = sbSegments[i]
                if (seg.action == SbAction.SHOW || seg.action == SbAction.OFF) continue
                if (posMs in seg.startMs until (seg.endMs - 350L)) {
                    if (seg.action == SbAction.SKIP && !overlay) {
                        if (sbCfg.skipOnce && i in sbSkipped) continue
                        sbSkipped.add(i)
                        val savedSec = ((seg.endMs - posMs).coerceAtLeast(0L)) / 1000.0
                        player.seekTo(seg.endMs)
                        SponsorBlock.recordSkip(context, savedSec)
                        Haptics.fire(hostView, Hx.TICK)
                        if (sbCfg.showToast) hud = "Skipped ${seg.label()}"
                        sbUndoSeg = seg
                        sbManualSeg = null
                        break
                    } else if (seg.action == SbAction.MANUAL) {
                        foundManual = seg
                        break
                    }
                }
            }
            sbManualSeg = foundManual
            delay(300L)
        }
    }
    val videoOpts = remember(tracks) { trackOptions(tracks, C.TRACK_TYPE_VIDEO) }
    val audioOpts = remember(tracks) { trackOptions(tracks, C.TRACK_TYPE_AUDIO) }
    val isYoutubeVideo = remember(pageUrl, playUrl) {
        YtDlpEngine.isYoutubeUrl(pageUrl) || YtDlpEngine.isYoutubeUrl(playUrl)
    }
    val hasYtAudioTracks = isYoutubeVideo && (externalAudioTracks.size > 1 || audioOpts.size > 1)
    val textOpts = remember(tracks) { trackOptions(tracks, C.TRACK_TYPE_TEXT) }
    val embeddedSubsOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || textOpts.none { it.selected }
    val extSubActive = extSubCues.isNotEmpty() || externalSubIndex >= 0 || liveCaptionLines.isNotEmpty()
    val subsOff = !extSubActive && embeddedSubsOff
    val hasVideoSubtitles = externalSubTracks.isNotEmpty() || textOpts.isNotEmpty() || extSubActive
    val curChoice = choices.getOrNull(choiceIndex)
    val qualityLabel = when {
        choices.size > 1 && curChoice != null ->
            if (curChoice.height > 0) MediaTools.heightText(DeviceCaps.tier(curChoice))
            else MediaTools.playerText(curChoice.label)
        videoH > 0 -> MediaTools.heightText(DeviceCaps.tierOf(videoW, videoH))
        else -> "Auto"
    }
    val isAutoQuality = qualityLabel.startsWith("Auto", ignoreCase = true)
    // Single canonical resolution class (identical in Quality sheet, Current header & bottom badge!):
    // - Manual pick: always matches the picked StreamChoice tier (2K -> 2K, 4K -> 4K)
    // - Auto mode: reflects the live playing frame's canonical tier via DeviceCaps.tierOf(videoW, videoH)
    val activeTier = when {
        !isAutoQuality && curChoice != null && curChoice.height > 0 -> DeviceCaps.tier(curChoice)
        videoH > 0 -> DeviceCaps.tierOf(videoW, videoH)
        curChoice != null && curChoice.height > 0 -> DeviceCaps.tier(curChoice)
        else -> 0
    }
    val qualityPillText = if (activeTier > 0) MediaTools.heightText(activeTier)
                          else qualityLabel.removePrefix("Auto").trim().ifBlank { "Auto" }
    // Live foldable hinge tracking (updates immediately on fold/unfold/rotate without restarting playback)
    var foldingFeature by remember { mutableStateOf<FoldingFeature?>(null) }
    LaunchedEffect(activity) {
        val act = activity ?: return@LaunchedEffect
        runCatching {
            WindowInfoTracker.getOrCreate(act).windowLayoutInfo(act).collect { info ->
                foldingFeature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            }
        }
    }

    LaunchedEffect(aspectIndex, zoom) { if (overlay) onFit?.invoke(aspectIndex, zoom) }

    val fitMode = ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].second == RESIZE_FIT
    val ownedPlayerBackdrop = remember { GlassBackdrop() }
    var videoSurfaceRef by remember { mutableStateOf<SurfaceView?>(null) }
    val copyHandler = remember { Handler(Looper.getMainLooper()) }
    val copyLoc = remember { IntArray(2) }
    val copyPool = remember { arrayOfNulls<Bitmap>(2) }
    var copySlot by remember { mutableIntStateOf(0) }
    var copyInFlight by remember { mutableStateOf(false) }
    val hudActive = hud != null
    val errActive = resolveError != null || error != null

    DisposableEffect(ownedPlayerBackdrop) {
        onDispose {
            ownedPlayerBackdrop.setCustomFrame(null)
            copyPool[0] = null
            copyPool[1] = null
        }
    }

    fun requestVideoGlassFrame() {
        if (copyInFlight || PerfTier.low || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!overlay) {
            val vs = videoSurfaceRef
            if (vs != null && vs.holder.surface.isValid && vs.width > 16 && vs.height > 16) {
                runCatching {
                    val aspect = vs.width.toFloat() / vs.height.toFloat().coerceAtLeast(1f)
                    val bw = if (aspect >= 1f) 200 else (200f * aspect).roundToInt().coerceIn(80, 200)
                    val bh = if (aspect >= 1f) (200f / aspect).roundToInt().coerceIn(80, 200) else 200
                    val slot = copySlot and 1
                    copySlot = slot xor 1
                    val existing = copyPool[slot]
                    val bmp = if (existing != null && !existing.isRecycled && existing.width == bw && existing.height == bh) {
                        existing
                    } else {
                        Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565).also { copyPool[slot] = it }
                    }
                    vs.getLocationInWindow(copyLoc)
                    val bounds = androidx.compose.ui.geometry.Rect(
                        copyLoc[0].toFloat(), copyLoc[1].toFloat(),
                        (copyLoc[0] + vs.width).toFloat(), (copyLoc[1] + vs.height).toFloat()
                    )
                    copyInFlight = true
                    PixelCopy.request(vs, bmp, { res ->
                        copyInFlight = false
                        if (res == PixelCopy.SUCCESS) {
                            ownedPlayerBackdrop.setCustomFrame(bmp, bounds)
                        }
                    }, copyHandler)
                }.onFailure { copyInFlight = false }
            }
        } else {
            val win = activity?.window ?: return
            val decor = win.decorView
            val vw = decor.width
            val vh = decor.height
            if (vw < 32 || vh < 32) return
            runCatching {
                val aspect = vw.toFloat() / vh.toFloat().coerceAtLeast(1f)
                val bw = if (aspect >= 1f) 240 else (240f * aspect).roundToInt().coerceIn(80, 240)
                val bh = if (aspect >= 1f) (240f / aspect).roundToInt().coerceIn(80, 240) else 240
                val slot = copySlot and 1
                copySlot = slot xor 1
                val existing = copyPool[slot]
                val bmp = if (existing != null && !existing.isRecycled && existing.width == bw && existing.height == bh) {
                    existing
                } else {
                    Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565).also { copyPool[slot] = it }
                }
                val bounds = androidx.compose.ui.geometry.Rect(0f, 0f, vw.toFloat(), vh.toFloat())
                PixelCopy.request(win, bmp, { res ->
                    if (res == PixelCopy.SUCCESS) {
                        ownedPlayerBackdrop.setCustomFrame(bmp, bounds)
                    }
                }, copyHandler)
            }
        }
    }

    // Live video glass pump:
    //  - Standalone PlayerActivity: ~5 Hz live video refraction while panel/HUD/error is open, 1 frame when bars open, 0 Hz idle!
    //  - InlinePlayer: captures clean hardware video frame whenever bars are up and panel is closed (0 feedback loop!).
    LaunchedEffect(barsVisible, panel, hudActive, dblTapSide, errActive, overlay, pipMode) {
        if (pipMode || PerfTier.low || PerfTier.thermalWarm || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            ownedPlayerBackdrop.setAmbientVideoFrame(null)
            return@LaunchedEffect
        }
        val panelOpenNow = panel != null
        val anyOverlay = panelOpenNow || hudActive || dblTapSide != 0 || errActive
        if (!overlay) {
            if (!barsVisible && !anyOverlay) return@LaunchedEffect
            requestVideoGlassFrame()
            if (!panelOpenNow && !errActive) return@LaunchedEffect
            val liveMs = if (PerfTier.balanced) 650L else 420L
            while (isActive && !PerfTier.thermalWarm && (panelOpenNow || errActive)) {
                delay(liveMs)
                requestVideoGlassFrame()
            }
        } else {
            // InlinePlayer: 0 Hz PixelCopy while controls are hidden (prevents GPU heating during movies!).
            if (!barsVisible && !anyOverlay) {
                ownedPlayerBackdrop.setAmbientVideoFrame(null)
                return@LaunchedEffect
            } else {
                if (ownedPlayerBackdrop.customBitmap == null) requestVideoGlassFrame()
                val win = activity?.window ?: return@LaunchedEffect
                val decor = win.decorView
                val ambPool = arrayOfNulls<Bitmap>(2)
                var ambSlot = 0
                var ambInFlight = false
                val liveMs = if (PerfTier.balanced) 750L else 520L
                try {
                    while (isActive && !PerfTier.thermalWarm) {
                        val vw = decor.width
                        val vh = decor.height
                        if (!ambInFlight && vw > 100 && vh > 100) {
                            runCatching {
                                // Strictly unobstructed video strip (below top bar, above center Play orb, left of right popover!)
                                val rightEdge = if (panelOpenNow) {
                                    (vw - (256f * context.resources.displayMetrics.density).toInt()).coerceIn((vw * 0.28f).toInt(), (vw * 0.62f).toInt())
                                } else {
                                    (vw * 0.86f).toInt()
                                }
                                val leftEdge = if (panelOpenNow) 0 else (vw * 0.14f).toInt()
                                val srcRect = android.graphics.Rect(leftEdge, (vh * 0.20f).toInt(), rightEdge, (vh * 0.36f).toInt())
                                val bw = 120
                                val bh = 72
                                val slot = ambSlot and 1
                                ambSlot = slot xor 1
                                val ex = ambPool[slot]
                                val bmp = if (ex != null && !ex.isRecycled && ex.width == bw && ex.height == bh) ex
                                          else Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565).also { ambPool[slot] = it }
                                ambInFlight = true
                                PixelCopy.request(win, srcRect, bmp, { res ->
                                    ambInFlight = false
                                    if (res == PixelCopy.SUCCESS) ownedPlayerBackdrop.setAmbientVideoFrame(bmp)
                                }, copyHandler)
                            }.onFailure { ambInFlight = false }
                        }
                        delay(liveMs)
                    }
                } finally {
                    ownedPlayerBackdrop.setAmbientVideoFrame(null)
                }
            }
        }
    }

    val shownShift = if (fitMode && !pipMode && rootWide == shiftWide) shiftPx else 0f
    val skipInnerBloom = PerfTier.low || pipMode || overlay || isReclaimed || bridgeImage != null
    val cinemaBloom = remember { Animatable(if (skipInnerBloom) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!skipInnerBloom) {
            cinemaBloom.animateTo(1f, tween(175, easing = AurexMotion.EaseApple))
        }
    }
    CompositionLocalProvider(LocalGlassBackdrop provides ownedPlayerBackdrop) {
    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer {
        val p = cinemaBloom.value
        if (p < 0.999f && !pipMode) {
            alpha = p.coerceIn(0f, 1f)
            val sc = 0.962f + 0.038f * p
            scaleX = sc
            scaleY = sc
        }
    }.onGloballyPositioned {
        rootAt = it.positionInRoot()
        rootWide = it.size.width > it.size.height
        if (!shiftSet && srcCenterY >= 0f && it.size.height > 0) {
            shiftSet = true
            shiftWide = rootWide
            val loc = IntArray(2)
            hostView.getLocationOnScreen(loc)
            val mine = loc[1] + rootAt.y + it.size.height / 2f
            shiftPx = (srcCenterY - mine).coerceIn(-it.size.height * 0.1f, it.size.height * 0.1f)
        }
    }.then(if (overlay) Modifier else Modifier.background(Color.Black))) {
        val winW = maxWidth
        val winH = maxHeight
        val metrics = remember(winW, winH) { PlayerMetrics.fromWindow(winW, winH) }
        val density = LocalDensity.current
        val layoutDir = LocalLayoutDirection.current
        val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val safeStart = with(density) { safeInsets.getLeft(density, layoutDir).toDp() }
        val safeEnd = with(density) { safeInsets.getRight(density, layoutDir).toDp() }
        val safeTop = with(density) { safeInsets.getTop(density).toDp() }
        val safeBottom = with(density) { safeInsets.getBottom(density).toDp() }

        // Foldable hinge geometry in current-window dp coordinates
        val fold = foldingFeature
        val foldLeftDp = if (fold != null) with(density) { (fold.bounds.left - rootAt.x).coerceAtLeast(0f).toDp() } else 0.dp
        val foldTopDp = if (fold != null) with(density) { (fold.bounds.top - rootAt.y).coerceAtLeast(0f).toDp() } else 0.dp
        val foldRightDp = if (fold != null) with(density) { (fold.bounds.right - rootAt.x).coerceIn(0f, winW.toPx()).toDp() } else 0.dp
        val foldBottomDp = if (fold != null) with(density) { (fold.bounds.bottom - rootAt.y).coerceIn(0f, winH.toPx()).toDp() } else 0.dp

        val isTabletop = !pipMode && fold != null &&
            fold.orientation == FoldingFeature.Orientation.HORIZONTAL &&
            fold.state == FoldingFeature.State.HALF_OPENED &&
            foldTopDp > 48.dp && (winH - foldBottomDp) > 48.dp
        val isFlatHorizHinge = !pipMode && !isTabletop && fold != null &&
            fold.orientation == FoldingFeature.Orientation.HORIZONTAL &&
            fold.isSeparating &&
            foldTopDp > 0.dp && foldBottomDp < winH
        val isVertHinge = !pipMode && fold != null &&
            fold.orientation == FoldingFeature.Orientation.VERTICAL &&
            (fold.isSeparating || fold.state == FoldingFeature.State.HALF_OPENED) &&
            foldLeftDp > 48.dp && (winW - foldRightDp) > 48.dp

        val useRightHalf = isVertHinge && (winW - foldRightDp) >= foldLeftDp
        val ctrlBoxOffsetX = if (isVertHinge && useRightHalf) foldRightDp else 0.dp
        val ctrlBoxOffsetY = if (isTabletop) foldBottomDp else 0.dp
        val ctrlBoxW = when {
            isVertHinge -> if (useRightHalf) (winW - foldRightDp).coerceAtLeast(0.dp) else foldLeftDp
            else -> winW
        }
        val ctrlBoxH = when {
            isTabletop -> (winH - foldBottomDp).coerceAtLeast(0.dp)
            else -> winH
        }
        val ctrlSafeStart = if (isVertHinge && useRightHalf) 0.dp else safeStart
        val ctrlSafeEnd = if (isVertHinge && !useRightHalf) 0.dp else safeEnd
        val ctrlSafeTop = if (isTabletop) 0.dp else safeTop
        val ctrlSafeBottom = safeBottom

        // Include status bar / cutout INSIDE the outer margin & mirror horizontal margins
        // so left and right controls stay perfectly symmetrical in landscape and portrait.
        val maxHorizInset = maxOf(ctrlSafeStart, ctrlSafeEnd)
        val symHorizEdge = if (maxHorizInset > 0.dp) maxOf(metrics.outerMargin, maxHorizInset + 4.dp) else metrics.outerMargin
        val edgeStart = if (isVertHinge) {
            if (ctrlSafeStart > 0.dp) maxOf(metrics.outerMargin, ctrlSafeStart + 4.dp) else metrics.outerMargin
        } else symHorizEdge
        val edgeEnd = if (isVertHinge) {
            if (ctrlSafeEnd > 0.dp) maxOf(metrics.outerMargin, ctrlSafeEnd + 4.dp) else metrics.outerMargin
        } else symHorizEdge
        val edgeTop = if (ctrlSafeTop > 0.dp) maxOf(metrics.outerMargin, ctrlSafeTop + 4.dp) else metrics.outerMargin
        val edgeBottom = if (ctrlSafeBottom > 0.dp) maxOf(metrics.outerMargin, ctrlSafeBottom + 4.dp) else metrics.outerMargin

        // Content measurement (respects user fontScale automatically via rememberTextMeasurer)
        val textMeasurer = rememberTextMeasurer()
        val timeTextStyle = remember(metrics.timeText) {
            TextStyle(
                fontSize = metrics.timeText,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum"
            )
        }
        val pillTextStyle = remember(metrics.timeText) {
            TextStyle(
                fontSize = metrics.timeText,
                fontWeight = FontWeight.SemiBold
            )
        }
        val speedText = remember(speed) { speedLabel(speed) }
        val durDisplay = when {
            duration <= 0L -> "0:00"
            showRemaining -> "-" + formatDuration((duration - position).coerceAtLeast(0L))
            else -> formatDuration(duration)
        }
        val curDisplayWhenNoTotal = if (showRemaining && duration > 0L) {
            "-" + formatDuration((duration - position).coerceAtLeast(0L))
        } else {
            formatDuration(position)
        }

        val availRowW = (ctrlBoxW - edgeStart - edgeEnd).coerceAtLeast(0.dp)
        val availCtrlH = (ctrlBoxH - edgeTop - edgeBottom).coerceAtLeast(0.dp)

        // Bottom-row adaptation: hide total time if seek bar would get < 30% of bottom row
        val timeTemplate = when {
            duration >= 36_000_000L -> "88:88:88"
            duration >= 3_600_000L -> "8:88:88"
            else -> "88:88"
        }
        val curSample = if (showRemaining) "-$timeTemplate" else timeTemplate
        val curTextW = remember(curSample, timeTextStyle, density) {
            with(density) {
                textMeasurer.measure(curSample, style = timeTextStyle, maxLines = 1).size.width.toDp()
            }
        }
        val totTextW = remember(timeTemplate, timeTextStyle, density) {
            with(density) {
                textMeasurer.measure(timeTemplate, style = timeTextStyle, maxLines = 1).size.width.toDp()
            }
        }
        val speedPillW = remember(speedText, pillTextStyle, metrics.pillMinWidth, metrics.pillHorizontalPadding, density) {
            with(density) {
                val tw = textMeasurer.measure(speedText, style = pillTextStyle, maxLines = 1).size.width.toDp()
                maxOf(metrics.pillMinWidth, tw + metrics.pillHorizontalPadding * 2)
            }
        }
        val qualityPillW = remember(isLocal, qualityPillText, pillTextStyle, metrics.pillMinWidth, metrics.pillHorizontalPadding, density) {
            if (!isLocal) {
                with(density) {
                    val tw = textMeasurer.measure(qualityPillText, style = pillTextStyle, maxLines = 1).size.width.toDp()
                    maxOf(metrics.pillMinWidth, tw + metrics.pillHorizontalPadding * 2)
                }
            } else 0.dp
        }
        val fullBottomGaps = metrics.gap * (if (!isLocal) 4 else 3)
        val seekWWithTotal = availRowW - curTextW - totTextW - speedPillW - qualityPillW - fullBottomGaps
        val hideTotalTime = duration <= 0L || seekWWithTotal < availRowW * PlayerSizing.SEEK_MIN_ROW_FRACTION

        // Top-row adaptation: move Fit and Lock into More if title would get < 20% of top row
        val titleWWithFullPill = availRowW - metrics.button - (metrics.button * 4) - (metrics.gap * 2)
        val moveFitLockToMore = titleWWithFullPill < availRowW * PlayerSizing.TITLE_MIN_ROW_FRACTION

        // Center overlap adaptation: hide Rotate first, then shrink Play to minimum
        val clearCenterH = availCtrlH - (metrics.button * 2) - (metrics.gap * 2)
        val rowsOverlapNominalPlay = clearCenterH < metrics.playButton
        val effectivePlaySize = if (rowsOverlapNominalPlay) metrics.playMin else metrics.playButton
        val effectivePlayIcon = metrics.iconFor(effectivePlaySize)
        val effTopPad = if (clearCenterH < effectivePlaySize) {
            (edgeTop - (effectivePlaySize - clearCenterH) * 0.5f).coerceIn(ctrlSafeTop, edgeTop)
        } else edgeTop
        val effBottomPad = if (clearCenterH < effectivePlaySize) {
            (edgeBottom - (effectivePlaySize - clearCenterH) * 0.5f).coerceIn(ctrlSafeBottom, edgeBottom)
        } else edgeBottom
        val hasPlaylist = !overlay && player.mediaItemCount > 1
        val showPlaylistBtns = hasPlaylist &&
            availRowW >= effectivePlaySize + (metrics.button * 2) + (metrics.gap * 2)
        val centerClusterHalfW = if (showPlaylistBtns) {
            effectivePlaySize * 0.5f + metrics.gap + metrics.button
        } else {
            effectivePlaySize * 0.5f
        }
        val rotateOverlapsCenter = (ctrlBoxW * 0.5f) + centerClusterHalfW + metrics.gap >
            (ctrlBoxW - edgeEnd - metrics.button)
        val showRotateButton = !rowsOverlapNominalPlay &&
            clearCenterH >= metrics.button &&
            !rotateOverlapsCenter

        val centerOffsetY = if (isFlatHorizHinge) {
            val midY = ctrlBoxH * 0.5f
            val halfH = maxOf(effectivePlaySize, metrics.button) * 0.5f
            val hitsHinge = (midY + halfH) > (foldTopDp - metrics.gap) && (midY - halfH) < (foldBottomDp + metrics.gap)
            if (!hitsHinge) 0.dp
            else {
                val topSpace = (foldTopDp - effTopPad - metrics.button - metrics.gap).coerceAtLeast(0.dp)
                val botSpace = (ctrlBoxH - effBottomPad - metrics.button - metrics.gap - foldBottomDp).coerceAtLeast(0.dp)
                if (botSpace >= topSpace) {
                    val targetY = foldBottomDp + metrics.gap + halfH
                    (targetY - midY).coerceAtLeast(0.dp)
                } else {
                    val targetY = foldTopDp - metrics.gap - halfH
                    (targetY - midY).coerceAtMost(0.dp)
                }
            }
        } else 0.dp

        if (!overlay) {
            DisposableEffect(Unit) {
                onDispose {
                    val sv = videoSurfaceRef
                    if (sv != null) {
                        runCatching { (sv.tag as? Player)?.clearVideoSurfaceView(sv) }
                        sv.tag = null
                    }
                    videoSurfaceRef = null
                    onSurfaceReady?.invoke(null)
                }
            }
            BoxWithConstraints(
                Modifier
                    .then(
                        if (isTabletop) Modifier.align(Alignment.TopCenter).fillMaxWidth().height(foldTopDp)
                        else Modifier.fillMaxSize()
                    )
                    .clipToBounds(),
                contentAlignment = Alignment.Center
            ) {
                val resizeMode = ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].second
                val surfaceModifier = if (resizeMode == RESIZE_FILL) {
                    Modifier.fillMaxSize()
                } else if (videoW > 0 && videoH > 0 && maxWidth > 0.dp && maxHeight > 0.dp) {
                    val vAr = videoW.toFloat() / videoH.toFloat()
                    val sAr = maxWidth.value / maxHeight.value
                    val (tw, th) = if (resizeMode == RESIZE_FIT) {
                        if (vAr > sAr) maxWidth to (maxWidth / vAr) else (maxHeight * vAr) to maxHeight
                    } else {
                        if (vAr > sAr) (maxHeight * vAr) to maxHeight else maxWidth to (maxWidth / vAr)
                    }
                    Modifier.requiredSize(tw, th)
                } else {
                    Modifier.fillMaxSize()
                }
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            videoSurfaceRef = this
                            onSurfaceReady?.invoke(this)
                            player.setVideoSurfaceView(this)
                            tag = player
                        }
                    },
                    modifier = surfaceModifier.graphicsLayer {
                        scaleX = zoom; scaleY = zoom
                        translationY = shownShift
                    },
                    update = { sv ->
                        videoSurfaceRef = sv
                        onSurfaceReady?.invoke(sv)
                        if (sv.tag !== player) {
                            runCatching { (sv.tag as? Player)?.clearVideoSurfaceView(sv) }
                            player.setVideoSurfaceView(sv)
                            sv.tag = player
                        }
                    }
                )
            }
        }

        val bridgeAlphaState = animateFloatAsState(
            targetValue = if (!overlay && bridgeUp && bridgeImage != null) 1f else 0f,
            animationSpec = tween(durationMillis = if (PerfTier.low) 60 else 140, easing = AurexMotion.EaseEmphasizedStd),
            label = "playerBridgeFade"
        )
        val showBridge by remember { derivedStateOf { bridgeAlphaState.value > 0.005f } }
        if (!overlay && bridgeImage != null && showBridge) Image(
            bitmap = bridgeImage,
            contentDescription = null,
            contentScale = when (ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].second) {
                RESIZE_ZOOM -> ContentScale.Crop
                RESIZE_FILL -> ContentScale.FillBounds
                else -> ContentScale.Fit
            },
            modifier = (if (isTabletop) Modifier.align(Alignment.TopCenter).fillMaxWidth().height(foldTopDp) else Modifier.fillMaxSize())
                .graphicsLayer {
                    alpha = bridgeAlphaState.value.coerceIn(0f, 1f)
                    scaleX = zoom; scaleY = zoom
                    translationY = shownShift
                }
        )

        val shownSubLines = when {
            extSubCues.isNotEmpty() -> extSubLines
            liveCaptionLines.isNotEmpty() -> liveCaptionLines
            !embeddedSubsOff -> subtitleLines
            else -> emptyList()
        }
        if (shownSubLines.isNotEmpty()) {
            val subBgA = Subtitles.bgAlpha(subBgIdx)
            val subTextColor = Subtitles.textColor(subColorIdx)
            val subSp = Subtitles.fontSizeSp(subSizeIdx).sp
            Column(
                Modifier
                    .align(if (isTabletop) Alignment.TopCenter else Alignment.BottomCenter)
                    .then(
                        if (isTabletop) Modifier
                            .padding(top = (foldTopDp - 56.dp).coerceAtLeast(safeTop))
                            .padding(horizontal = metrics.outerMargin)
                        else Modifier
                            .padding(start = edgeStart, end = edgeEnd)
                            .padding(bottom = if (pipMode) 8.dp else if (barsVisible) effBottomPad + metrics.button + metrics.gap else edgeBottom)
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                shownSubLines.forEach { line ->
                    Text(
                        line,
                        color = subTextColor,
                        fontSize = subSp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (subBgA > 0f) Modifier.background(Color.Black.copy(alpha = subBgA), RoundedCornerShape(8.dp))
                                else Modifier
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (!pipMode) {
            // ---- gesture surface: tap / double-tap / long-press, swipe seek-brightness-volume, pinch ----
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(locked, pCfg.swipeGestures) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (locked) return@awaitEachGesture
                            val startX = down.position.x
                            val startY = down.position.y
                            val edgeX = 36.dp.toPx()
                            val edgeTop = 36.dp.toPx()
                            val edgeBottom = 48.dp.toPx()
                            if (startX < edgeX || startX > size.width - edgeX ||
                                startY < edgeTop || startY > size.height - edgeBottom
                            ) return@awaitEachGesture
                            var mode = 0 // 1 seek, 2 brightness, 3 volume, 4 pinch
                            var tx = 0f; var ty = 0f
                            val slop = viewConfiguration.touchSlop
                            val startPos = player.currentPosition
                            val dur = player.duration
                            val startB = brightnessNow(); val startV = volumeNow()
                            var target = startPos
                            val seekStepMs = if (dur != C.TIME_UNSET && dur in 1L..30_000L) 1_000L else 2_500L
                            var lastStep = Int.MIN_VALUE
                            do {
                                val ev = awaitPointerEvent()
                                val pressed = ev.changes.count { it.pressed }
                                if (pressed >= 2) {
                                    mode = 4
                                    val z = ev.calculateZoom()
                                    if (z != 1f) zoom = (zoom * z).coerceIn(1f, 4f)
                                    ev.changes.forEach { it.consume() }
                                    continue
                                }
                                val c = ev.changes.firstOrNull() ?: break
                                if (mode == 4) continue
                                val d = c.positionChange()
                                tx += d.x; ty += d.y
                                if (mode == 0 && pCfg.swipeGestures && (abs(tx) > slop * 2 || abs(ty) > slop * 2)) {
                                    mode = if (abs(tx) > abs(ty)) 1 else if (startX < size.width / 2f) 2 else 3
                                    dragging = mode == 1
                                    if (mode == 1) lastStep = (startPos / seekStepMs).toInt()
                                    Haptics.fire(null, Hx.DRAG_START)
                                }
                                when (mode) {
                                    1 -> if (dur != C.TIME_UNSET && dur > 0) {
                                        target = (startPos + (tx / size.width * 90_000f).toLong()).coerceIn(0L, dur)
                                        position = target
                                        hud = "${formatDuration(target)}  (${if (target >= startPos) "+" else "-"}${abs(target - startPos) / 1000}s)"
                                        val st = (target / seekStepMs).toInt()
                                        if (st != lastStep) {
                                            lastStep = st
                                            Haptics.fire(null, if (target <= 0L || target >= dur) Hx.THRESHOLD else Hx.TICK)
                                        }
                                    }
                                    2 -> {
                                        val v = (startB - ty / size.height * 1.4f).coerceIn(0.02f, 1f); setBrightness(v); hud = "Brightness ${(v * 100).roundToInt()}%"
                                        val st = (v * 20f).roundToInt()
                                        if (st != lastStep) { lastStep = st; Haptics.fire(null, if (v <= 0.02f || v >= 1f) Hx.THRESHOLD else Hx.TICK) }
                                    }
                                    3 -> {
                                        val v = (startV - ty / size.height * 1.4f).coerceIn(0f, 1f); setVolume(v); hud = "Volume ${(v * 100).roundToInt()}%"
                                        val st = (v * 20f).roundToInt()
                                        if (st != lastStep) { lastStep = st; Haptics.fire(null, if (v <= 0f || v >= 1f) Hx.THRESHOLD else Hx.TICK) }
                                    }
                                }
                                if (mode in 1..3) c.consume()
                            } while (ev.changes.any { it.pressed })
                            when (mode) {
                                1 -> if (dur != C.TIME_UNSET && dur > 0) {
                                    player.seekTo(target)
                                    Haptics.fire(null, Hx.DRAG_END)
                                }
                                2 -> PlayerPrefs.saveBrightnessIfEnabled(context, brightnessNow())
                                3 -> PlayerPrefs.saveVolumeIfEnabled(context, volumeNow())
                            }
                            dragging = false
                        }
                    }
                    .pointerInput(locked, speed, pCfg.doubleTapSeekSec, pCfg.holdSpeed) {
                        var lastTapAt = 0L
                        var lastTapX = 0f
                        var before = controlsVisible
                        val stepSec = pCfg.doubleTapSeekSec
                        val stepMs = stepSec * 1_000L
                        val holdSpd = pCfg.holdSpeed
                        val holdLbl = PlayerPrefs.holdSpeedLabel(holdSpd)
                        detectTapGestures(
                            onTap = { o ->
                                if (locked) { unlockVisible = true; return@detectTapGestures }
                                val now = SystemClock.uptimeMillis()
                                if (lastTapAt != 0L && now - lastTapAt < 280L && abs(o.x - lastTapX) < 140f) {
                                    lastTapAt = 0L; controlsVisible = before
                                    if (player.duration > 0) {
                                        val left = o.x < size.width / 2f
                                        val side = if (left) -1 else 1
                                        Haptics.fire(null, Hx.TAP)
                                        seekBy(if (left) -stepMs else stepMs)
                                        dblTapAccSec = if (dblTapSide == side) dblTapAccSec + stepSec else stepSec
                                        dblTapSide = side
                                        dblTapToken++
                                    }
                                } else {
                                    before = controlsVisible
                                    controlsVisible = !controlsVisible; panel = null
                                    Haptics.fire(null, Hx.TICK)
                                    lastTapAt = now; lastTapX = o.x
                                }
                            },
                            onLongPress = {
                                if (!locked && error == null) { Haptics.fire(null, Hx.HOLD); player.setPlaybackSpeed(holdSpd); holding = true; hud = "$holdLbl - release for normal" }
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (holding) { Haptics.fire(null, Hx.DRAG_END); player.setPlaybackSpeed(speed); holding = false; hud = null }
                            }
                        )
                    }
            )

            // ---- HUD (Mirror Liquid Glass Pill + Fluid Spring Pop) ----
            AnimatedVisibility(
                hud != null,
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp),
                enter = fadeIn(tween(120)) + scaleIn(spring(dampingRatio = 0.66f, stiffness = 520f), initialScale = 0.84f),
                exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.90f)
            ) {
                val hudText = hud.orEmpty()
                val isSbHud = hudText.startsWith("Skipped") || hudText.startsWith("Undo")
                Row(
                    Modifier
                        .liquidGlass(Capsule, 1.15f, 0.02f, reactive = false)
                        .padding(horizontal = 15.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isSbHud) {
                        Box(Modifier.size(8.dp).background(Color(0xFF00D400), CircleShape))
                    }
                    Text(hudText, color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // ---- Double-Tap Side Seek Pill (positioned cleanly above center so it NEVER overlaps Rotate or Play/Pause) ----
            AnimatedVisibility(
                visible = dblTapSide != 0 && dblTapAccSec > 0,
                modifier = Modifier
                    .align(if (dblTapSide < 0) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(
                        start = if (dblTapSide < 0) 40.dp else 0.dp,
                        end = if (dblTapSide > 0) 40.dp else 0.dp,
                        bottom = 132.dp
                    ),
                enter = fadeIn(tween(110)) + scaleIn(spring(dampingRatio = 0.66f, stiffness = 540f), initialScale = 0.80f),
                exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.88f)
            ) {
                Row(
                    Modifier
                        .playerLiquidGlass(Capsule, level = 1.16f)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (dblTapSide < 0) {
                        Icon(AppleIcons.ArrowBack, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    Text(
                        if (dblTapSide < 0) "-${dblTapAccSec}s" else "+${dblTapAccSec}s",
                        color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
                    )
                    if (dblTapSide > 0) {
                        Icon(AppleIcons.ArrowForward, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Quality switch: the buffer screen is there in the same frame as the tap (last picture stays, slightly dimmed,
            // spinner on top). Any other wait still shows the spinner only once it is noticeable.
            var showSpin by remember { mutableStateOf(false) }
            LaunchedEffect(buffering, resolving, switching) {
                if (switching || resolving) showSpin = true
                else if (buffering) { delay(550); showSpin = true }
                else showSpin = false
            }
            val dimState = animateFloatAsState(if (switching) 0.38f else 0f, tween(if (switching) 90 else 160), label = "switchDim")
            Box(Modifier.fillMaxSize().drawBehind {
                val d = dimState.value.coerceIn(0f, 1f)
                if (d > 0.001f) drawRect(Color.Black.copy(alpha = d))
            })
            // `switching` shows the spinner in the SAME frame (no wait for the effect above to run first)
            var showSlowOpenBtn by remember(resolving) { mutableStateOf(false) }
            LaunchedEffect(resolving, overlay) {
                showSlowOpenBtn = false
                if (resolving && overlay && onOpenInBrowser != null) {
                    delay(10_000L)
                    showSlowOpenBtn = true
                }
            }
            if (switching || (showSpin && (buffering || resolving))) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp, modifier = Modifier.size(34.dp))
                    if (resolving) {
                        Text(
                            "Loading stream…",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (showSlowOpenBtn && onOpenInBrowser != null) {
                            Spacer(Modifier.height(4.dp))
                            PlayerPillButton(
                                text = "Open website",
                                metrics = metrics,
                                background = PlayerSizing.BUTTON_BG,
                                textColor = Color.White
                            ) { onOpenInBrowser() }
                        }
                    }
                }
            }
            // ---- Hinge-safe, window-adaptive controls container ----
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = ctrlBoxOffsetX, y = ctrlBoxOffsetY)
                    .size(width = ctrlBoxW, height = ctrlBoxH)
            ) {
                if (resolving && !barsVisible) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = edgeStart, top = effTopPad)
                    ) {
                        PlayerGlassOrb(
                            icon = AppleIcons.Close,
                            contentDescription = "Close",
                            size = metrics.button,
                            iconSize = metrics.icon
                        ) { onClose() }
                    }
                }

                // ---- TOP ROW: Ultra-snappy 145ms EaseEmphasizedStd (0ms stagger) ----
                val exitDur = if (rotateHidingControls) 65 else if (PerfTier.low) 70 else 105
                AnimatedVisibility(
                    barsVisible,
                    Modifier.align(Alignment.TopCenter),
                    enter = fadeIn(tween(if (PerfTier.low) 75 else 145, easing = AurexMotion.EaseEmphasizedStd)) +
                        slideInVertically(tween(if (PerfTier.low) 75 else 145, easing = AurexMotion.EaseEmphasizedStd)) { -it / 6 },
                    exit = fadeOut(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) +
                        slideOutVertically(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) { -it / 6 }
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(PlayerSizing.TOP_BAR_GRADIENT)
                            .glassTouchShield { touch() }
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = edgeStart,
                                    end = edgeEnd,
                                    top = effTopPad,
                                    bottom = metrics.gap * 2
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(metrics.gap)
                        ) {
                            val topLeftIsPip = ((!overlay && !isVaultVideo) || topLeftPip) && playWhenReady && error == null
                            PlayerGlassOrb(
                                icon = if (topLeftIsPip) AppleIcons.PictureInPictureAlt else AppleIcons.Close,
                                contentDescription = if (topLeftIsPip) "Minimize to PiP" else "Close",
                                size = metrics.button,
                                iconSize = metrics.icon
                            ) { onClose() }

                            Text(
                                text = title,
                                color = Color.White,
                                fontSize = metrics.titleText,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )

                            Row(
                                Modifier
                                    .height(metrics.button)
                                    .playerControlSurface(metrics.buttonShape, PlayerSizing.BUTTON_BG),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!moveFitLockToMore) {
                                    GlowPress(
                                        onClick = {
                                            touch()
                                            val next = (aspectIndex + 1) % ASPECTS.size
                                            if (screenLandscape) { aspectLand = next; aspectPrefs.edit().putInt("aspectLand", next).apply() }
                                            else { aspectPort = next; aspectPrefs.edit().putInt("aspectPort", next).apply() }
                                            zoom = 1f
                                            panel = null
                                            hud = ASPECTS[next].first
                                        },
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .size(metrics.button)
                                            .then(if (aspectIndex != 0) Modifier.background(PlayerSizing.SPEED_BG.copy(alpha = 0.72f), CircleShape) else Modifier)
                                    ) {
                                        Icon(
                                            aspectIcon(ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].second),
                                            "Aspect mode",
                                            tint = if (aspectIndex != 0) PlayerSizing.SPEED_TEXT else Color.White,
                                            modifier = Modifier.size(metrics.icon)
                                        )
                                    }
                                    Box(Modifier.onGloballyPositioned { lockAt = it.positionInRoot() }) {
                                        GlowPress(
                                            onClick = {
                                                Haptics.fire(null, Hx.TOGGLE_ON)
                                                locked = true; unlockVisible = true; controlsVisible = false; panel = null; hud = "Locked"
                                            },
                                            shape = CircleShape,
                                            haptic = false,
                                            modifier = Modifier.size(metrics.button)
                                        ) {
                                            Icon(AppleIcons.Lock, "Lock screen", tint = Color.White, modifier = Modifier.size(metrics.icon))
                                        }
                                    }
                                }
                                val ccLit = panel == PlayerPanel.SUBS || !subsOff
                                GlowPress(
                                    onClick = {
                                        touch()
                                        panel = if (panel == PlayerPanel.SUBS) null else PlayerPanel.SUBS
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(metrics.button)
                                        .then(if (ccLit) Modifier.background(PlayerSizing.SPEED_BG.copy(alpha = 0.72f), CircleShape) else Modifier)
                                ) {
                                    Icon(
                                        AppleIcons.ClosedCaption,
                                        "Subtitles",
                                        tint = when {
                                            ccLit -> PlayerSizing.SPEED_TEXT
                                            hasVideoSubtitles || onPickSubFile != null -> Color.White
                                            else -> Color.White.copy(alpha = 0.50f)
                                        },
                                        modifier = Modifier.size(metrics.icon)
                                    )
                                }
                                val moreLit = panel == PlayerPanel.MORE ||
                                    ((hasYtAudioTracks || audioOpts.size > 1) && panel == PlayerPanel.AUDIO) ||
                                    sleepMinutes > 0 || nightMode || (moveFitLockToMore && aspectIndex != 0)
                                GlowPress(
                                    onClick = { panel = if (panel == PlayerPanel.MORE) null else PlayerPanel.MORE },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(metrics.button)
                                        .then(if (moreLit) Modifier.background(PlayerSizing.SPEED_BG.copy(alpha = 0.72f), CircleShape) else Modifier)
                                ) {
                                    Icon(
                                        AppleIcons.MoreVert,
                                        "More options",
                                        tint = if (moreLit) PlayerSizing.SPEED_TEXT else Color.White,
                                        modifier = Modifier.size(metrics.icon)
                                    )
                                }
                            }
                        }
                    }
                }

                // ---- CENTER: Play/Pause circle (centered inside safe area, off hinge, shrinks to min if tight) ----
                AnimatedVisibility(
                    barsVisible && !buffering && !switching,
                    Modifier
                        .align(Alignment.Center)
                        .padding(
                            start = edgeStart,
                            end = edgeEnd,
                            top = effTopPad,
                            bottom = effBottomPad
                        )
                        .offset(y = centerOffsetY),
                    enter = fadeIn(tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 45, easing = AurexMotion.EaseEmphasizedStd)) +
                        scaleIn(initialScale = 0.90f, animationSpec = tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 45, easing = AurexMotion.EaseEmphasizedStd)),
                    exit = fadeOut(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) +
                        scaleOut(targetScale = 0.88f, animationSpec = tween(exitDur, easing = AurexMotion.EaseEmphasizedStd))
                ) {
                    val on = playWhenReady && player.playbackState != Player.STATE_ENDED
                    if (showPlaylistBtns) {
                        val canPrev = player.hasPreviousMediaItem()
                        val canNext = player.hasNextMediaItem()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(metrics.gap * 2)
                        ) {
                            PlayerGlassOrb(
                                icon = AppleIcons.SkipPrevious,
                                contentDescription = "Previous",
                                active = false,
                                size = metrics.button,
                                iconSize = metrics.icon,
                                modifier = Modifier.graphicsLayer { alpha = if (canPrev) 1f else 0.36f }
                            ) {
                                touch()
                                if (canPrev) {
                                    player.seekToPreviousMediaItem()
                                    player.play()
                                } else {
                                    player.seekTo(0L)
                                }
                            }
                            PlayPauseDisc(
                                on = on,
                                accent = accent,
                                diameter = effectivePlaySize,
                                iconSize = effectivePlayIcon,
                                runInitialMorph = !didInitialPlayMorph,
                                onInitialMorphDone = { didInitialPlayMorph = true }
                            ) { touch(); togglePlay() }
                            PlayerGlassOrb(
                                icon = AppleIcons.SkipNext,
                                contentDescription = "Next",
                                active = false,
                                size = metrics.button,
                                iconSize = metrics.icon,
                                modifier = Modifier.graphicsLayer { alpha = if (canNext) 1f else 0.36f }
                            ) {
                                touch()
                                if (canNext) {
                                    player.seekToNextMediaItem()
                                    player.play()
                                }
                            }
                        }
                    } else {
                        PlayPauseDisc(
                            on = on,
                            accent = accent,
                            diameter = effectivePlaySize,
                            iconSize = effectivePlayIcon,
                            runInitialMorph = !didInitialPlayMorph,
                            onInitialMorphDone = { didInitialPlayMorph = true }
                        ) { touch(); togglePlay() }
                    }
                }

                // ---- CENTER RIGHT: Rotate button (hidden first if rows/center would overlap) ----
                AnimatedVisibility(
                    barsVisible && showRotateButton,
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(
                            end = edgeEnd,
                            top = effTopPad,
                            bottom = effBottomPad
                        )
                        .offset(y = centerOffsetY),
                    enter = fadeIn(tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 45, easing = AurexMotion.EaseEmphasizedStd)) +
                        scaleIn(initialScale = 0.90f, animationSpec = tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 45, easing = AurexMotion.EaseEmphasizedStd)),
                    exit = fadeOut(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) +
                        scaleOut(targetScale = 0.88f, animationSpec = tween(exitDur, easing = AurexMotion.EaseEmphasizedStd))
                ) {
                    PlayerRoundButton(
                        onClick = { performSmoothRotate() },
                        size = metrics.button,
                        haptic = false
                    ) {
                        RotateToggleIcon(tint = Color.White, iconSize = PlayerSizing.ROTATE_ICON_SIZE)
                    }
                }

                // ---- BOTTOM ROW: Stagger +60ms · 240ms EaseEmphasizedStd · translateY(+12dp -> 0) ----
                AnimatedVisibility(
                    barsVisible,
                    Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 25, easing = AurexMotion.EaseEmphasizedStd)) +
                        slideInVertically(tween(if (PerfTier.low) 75 else 145, delayMillis = if (PerfTier.low) 0 else 25, easing = AurexMotion.EaseEmphasizedStd)) { it / 6 },
                    exit = fadeOut(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) +
                        slideOutVertically(tween(exitDur, easing = AurexMotion.EaseEmphasizedStd)) { it / 6 }
                ) {
                    val sliderSbSegments = remember(sbSegments, duration, sbCfg.showSeekbar) {
                        if (!sbCfg.showSeekbar || sbSegments.isEmpty() || duration <= 0L) emptyList()
                        else sbSegments.map { seg ->
                            Triple(
                                (seg.startMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f),
                                (seg.endMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f),
                                Color(seg.colorArgb)
                            )
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(PlayerSizing.BOTTOM_BAR_GRADIENT)
                            .glassTouchShield { touch() }
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = edgeStart,
                                    end = edgeEnd,
                                    top = metrics.gap * 2,
                                    bottom = effBottomPad
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(metrics.gap)
                        ) {
                            Text(
                                text = if (hideTotalTime) curDisplayWhenNoTotal else formatDuration(position),
                                color = Color.White,
                                style = timeTextStyle,
                                maxLines = 1,
                                softWrap = false,
                                modifier = if (duration > 0L) Modifier.clickableHaptic { showRemaining = !showRemaining } else Modifier
                            )
                            GlassSlider(
                                value = if (duration > 0L) position.toFloat().coerceIn(0f, duration.toFloat()) else 0f,
                                onValueChange = { if (duration > 0L) { dragging = true; position = it.toLong() }; touch() },
                                modifier = Modifier.weight(1f),
                                valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                                bufferedFraction = if (duration > 0) (bufferedPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                                segments = sliderSbSegments,
                                touchHeight = metrics.button,
                                onValueChangeFinished = { player.seekTo(position); dragging = false },
                                onValueChangeCancelled = { dragging = false; position = player.currentPosition }
                            )
                            if (!hideTotalTime) {
                                Text(
                                    text = durDisplay,
                                    color = Color.White,
                                    style = timeTextStyle,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.clickableHaptic { showRemaining = !showRemaining }
                                )
                            }
                            PlayerPillButton(
                                text = speedText,
                                metrics = metrics,
                                background = PlayerSizing.SPEED_BG,
                                textColor = PlayerSizing.SPEED_TEXT
                            ) {
                                panel = if (panel == PlayerPanel.SPEED) null else PlayerPanel.SPEED
                            }
                            if (!isLocal) {
                                PlayerPillButton(
                                    text = qualityPillText,
                                    metrics = metrics,
                                    background = if (panel == PlayerPanel.QUALITY) PlayerSizing.SPEED_BG else PlayerSizing.BUTTON_BG,
                                    textColor = if (panel == PlayerPanel.QUALITY) PlayerSizing.SPEED_TEXT else Color.White
                                ) {
                                    panel = if (panel == PlayerPanel.QUALITY) null else PlayerPanel.QUALITY
                                }
                            }
                        }
                    }
                }

                // ---- SponsorBlock Floating Pill (Manual Skip OR 4.5s Undo Skip) ----
                val activeSbManual = sbManualSeg
                val activeSbUndo = if (activeSbManual == null) sbUndoSeg else null
                AnimatedVisibility(
                    visible = !pipMode && !locked && (activeSbManual != null || activeSbUndo != null),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(
                            end = edgeEnd,
                            bottom = if (barsVisible) effBottomPad + metrics.button + metrics.gap else edgeBottom
                        ),
                    enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.90f),
                    exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.92f)
                ) {
                    val seg = activeSbManual ?: activeSbUndo
                    if (seg != null) {
                        val isManualPill = activeSbManual != null
                        val dotC = Color(seg.colorArgb)
                        Row(
                            Modifier
                                .clip(metrics.buttonShape)
                                .background(PlayerSizing.BUTTON_BG, metrics.buttonShape)
                                .border(PlayerSizing.BORDER_WIDTH, dotC.copy(alpha = 0.65f), metrics.buttonShape)
                                .clickableHaptic(kind = Hx.TAP) {
                                    if (isManualPill) {
                                        val savedSec = ((seg.endMs - player.currentPosition).coerceAtLeast(0L)) / 1000.0
                                        player.seekTo(seg.endMs)
                                        SponsorBlock.recordSkip(context, savedSec)
                                        sbManualSeg = null
                                        if (sbCfg.showToast) hud = "Skipped ${seg.label()}"
                                    } else {
                                        player.seekTo(seg.startMs)
                                        sbUndoSeg = null
                                        hud = "Undo skip"
                                    }
                                }
                                .padding(horizontal = metrics.pillHorizontalPadding, vertical = metrics.gap),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(metrics.gap)
                        ) {
                            Box(Modifier.size(8.dp).background(dotC, CircleShape))
                            Text(
                                if (isManualPill) "Skip ${seg.label()}" else "Undo ${seg.label()}",
                                color = Color.White,
                                fontSize = metrics.timeText,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // ---- options panel (100% unified LiquidFloatingWindow — exact same look, size, animation & feel as outside!) ----
            var lastPanel by remember { mutableStateOf<PlayerPanel?>(null) }
            if (panel != null) lastPanel = panel
            LaunchedEffect(panel) {
                if (panel == null && lastPanel != null) {
                    delay(105)
                    lastPanel = null
                }
            }
            val shownPanel = panel ?: lastPanel
            val panelOpen = panel != null
            val fromTop = shownPanel == PlayerPanel.MORE || shownPanel == PlayerPanel.SLEEP || shownPanel == PlayerPanel.SUBS || (hasYtAudioTracks && shownPanel == PlayerPanel.AUDIO)
            val endMargin = edgeEnd

            if (shownPanel != null) {
                LiquidFloatingWindow(
                    visible = panelOpen,
                    onDismiss = { panel = null },
                    fromTop = fromTop,
                    edgeMargin = endMargin,
                    anchorOffset = (if (fromTop) effTopPad else effBottomPad) + metrics.button + metrics.gap,
                    sheenKey = shownPanel,
                    immersive = screenLandscape,
                    contentModifier = Modifier.glassTouchShield { touch() }
                ) {
                    AnimatedContent(
                        targetState = shownPanel,
                        transitionSpec = {
                            ((fadeIn(tween(180, delayMillis = 25)) + scaleIn(tween(180), initialScale = 0.96f)) togetherWith
                                (fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.97f))).using(
                                SizeTransform(clip = true) { _, _ -> spring(dampingRatio = 0.82f, stiffness = 480f) })
                        },
                        label = "playerPanelMorph",
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                    ) { curPanel ->
                        Column(Modifier.fillMaxWidth()) {
                            when (curPanel) {
                                PlayerPanel.QUALITY -> {
                                    val qSubtitle = if (isAutoQuality && !qualityPillText.equals("Auto", true)) "Auto ($qualityPillText)" else qualityPillText
                                    PlayerSheetHeader("Quality", "Current · $qSubtitle", AppleIcons.HighQuality, onClose = { panel = null })
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        if (choices.size > 1) {
                                            choices.withIndex().toList().chunked(2).forEachIndexed { rIdx, pair ->
                                                PlayerStaggerRow(rIdx) {
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        pair.forEach { (i, c) ->
                                                            val lbl = if (c.height > 0) MediaTools.heightText(DeviceCaps.tier(c)) else MediaTools.playerText(c.label)
                                                            PlayerOptionChip(
                                                                label = lbl,
                                                                tag = playerQualityTag(lbl),
                                                                selected = i == choiceIndex,
                                                                modifier = Modifier.weight(1f)
                                                            ) { onChoice(i); panel = null }
                                                        }
                                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                                    }
                                                }
                                            }
                                        } else {
                                            val allOpts = listOf<TrackOpt?>(null) + videoOpts
                                            allOpts.chunked(2).forEachIndexed { rIdx, pair ->
                                                PlayerStaggerRow(rIdx) {
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        pair.forEach { o ->
                                                            val lbl = o?.label ?: "Auto"
                                                            val isSel = if (o == null) (videoOpts.none { it.selected } || videoOpts.size < 2)
                                                                        else (o.selected && videoOpts.size > 1)
                                                            PlayerOptionChip(
                                                                label = lbl,
                                                                tag = playerQualityTag(lbl),
                                                                selected = isSel,
                                                                modifier = Modifier.weight(1f)
                                                            ) {
                                                                if (!isLocal && !isPrivate) {
                                                                    SiteQualityPrefs.setForHost(context, pageUrl ?: playUrl, o?.sort ?: 0)
                                                                }
                                                                applyTrack(player, C.TRACK_TYPE_VIDEO, o)
                                                                panel = null
                                                            }
                                                        }
                                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                PlayerPanel.SPEED -> {
                                    val accent = LocalGlassStyle.current.accent
                                    val canDec = speed > SPEED_MIN + 0.01f
                                    fun applySpeed(target: Float, closeAfter: Boolean = false) {
                                        val next = snapSpeed(target)
                                        speed = next
                                        runCatching { player.setPlaybackSpeed(next) }
                                        PlayerPrefs.saveSpeedIfEnabled(context, next)
                                        touch()
                                        if (closeAfter) panel = null
                                    }
                                    PlayerSheetHeader("Playback speed", "Step ±0.25x · ${speedLabel(speed)}", AppleIcons.Speed, onClose = { panel = null })
                                    Column(
                                        Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        // Fine stepper row: [- 0.25x]  [ Current Speed (tap to reset 1x) ]  [+ 0.25x]
                                        PlayerStaggerRow(0) {
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .glassTile(RoundedCornerShape(14.dp), 0.13f)
                                                    .padding(4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                GlowPress(
                                                    onClick = {
                                                        Haptics.fire(hostView, Hx.TICK)
                                                        applySpeed(speed - SPEED_STEP)
                                                    },
                                                    enabled = canDec,
                                                    haptic = false,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier
                                                        .size(34.dp)
                                                        .graphicsLayer { alpha = if (canDec) 1f else 0.34f }
                                                        .glassTile(RoundedCornerShape(10.dp), 0.18f)
                                                ) {
                                                    Icon(AppleIcons.Remove, "Decrease speed by 0.25x", tint = Color.White, modifier = Modifier.size(16.dp))
                                                }
                                                GlowPress(
                                                    onClick = {
                                                        Haptics.fire(hostView, Hx.TAP)
                                                        applySpeed(1f)
                                                    },
                                                    enabled = abs(speed - 1f) > 0.01f,
                                                    haptic = false,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier.weight(1f).height(34.dp)
                                                ) {
                                                    AnimatedContent(
                                                        targetState = speedLabel(speed),
                                                        transitionSpec = {
                                                            (fadeIn(tween(110)) + scaleIn(initialScale = 0.88f)) togetherWith
                                                                (fadeOut(tween(80)) + scaleOut(targetScale = 0.90f))
                                                        },
                                                        label = "speedStepperVal"
                                                    ) { lbl ->
                                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                            Text(
                                                                lbl,
                                                                color = if (abs(speed - 1f) > 0.01f) accent else Color.White,
                                                                fontSize = 14.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                maxLines = 1
                                                            )
                                                            if (abs(speed - 1f) > 0.01f) {
                                                                Text(
                                                                    "Tap for 1x",
                                                                    color = TextSecondary,
                                                                    fontSize = 8.5.sp,
                                                                    maxLines = 1
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                GlowPress(
                                                    onClick = {
                                                        Haptics.fire(hostView, Hx.TICK)
                                                        applySpeed(speed + SPEED_STEP)
                                                    },
                                                    haptic = false,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier
                                                        .size(34.dp)
                                                        .glassTile(RoundedCornerShape(10.dp), 0.18f)
                                                ) {
                                                    Icon(AppleIcons.Add, "Increase speed by 0.25x", tint = Color.White, modifier = Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                        // Most usable presets (6 clean chips in 3 compact rows, zero scrolling)
                                        PLAYER_SPEEDS.chunked(2).forEachIndexed { rIdx, pair ->
                                            PlayerStaggerRow(rIdx + 1) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                    pair.forEach { v ->
                                                        PlayerOptionChip(
                                                            label = speedLabel(v),
                                                            tag = if (v == 1f) "Normal" else "",
                                                            selected = abs(speed - v) < 0.01f,
                                                            modifier = Modifier.weight(1f)
                                                        ) { applySpeed(v, closeAfter = true) }
                                                    }
                                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    }
                                }
                                PlayerPanel.AUDIO -> {
                                    val useExtAudio = externalAudioTracks.size > 1 && onSelectExternalAudio != null
                                    val audioCount = if (useExtAudio) externalAudioTracks.size else audioOpts.size
                                    PlayerSheetHeader(
                                        "Audio track",
                                        "$audioCount available",
                                        AppleIcons.Audiotrack,
                                        onClose = { panel = null },
                                        onBack = if (hasYtAudioTracks) ({ panel = PlayerPanel.MORE }) else null
                                    )
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (useExtAudio) {
                                            externalAudioTracks.forEachIndexed { i, lbl ->
                                                PlayerStaggerRow(i) {
                                                    PanelRow(lbl, i == externalAudioIndex) {
                                                        Haptics.fire(hostView, Hx.TICK)
                                                        if (i != externalAudioIndex) {
                                                            onSelectExternalAudio?.invoke(i)
                                                            hud = "Audio · $lbl"
                                                        }
                                                        panel = null
                                                    }
                                                }
                                            }
                                        } else {
                                            audioOpts.forEachIndexed { i, o ->
                                                PlayerStaggerRow(i) {
                                                    PanelRow(o.label, o.selected) { applyTrack(player, C.TRACK_TYPE_AUDIO, o); panel = null }
                                                }
                                            }
                                        }
                                    }
                                }
                                PlayerPanel.SUBS -> {
                                    val activeWebSub = externalSubTracks.getOrNull(externalSubIndex)
                                    val subStatus = when {
                                        externalSubLoading -> "Loading…"
                                        activeWebSub != null -> activeWebSub.label
                                        extSubCues.isNotEmpty() -> extSubName.ifBlank { "External" }
                                        !embeddedSubsOff -> "On"
                                        else -> "Off"
                                    }
                                    PlayerSheetHeader("Subtitles", subStatus, AppleIcons.ClosedCaption, onClose = { panel = null })
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(max = 268.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        var rowIdx = 0
                                        if (onPickSubFile != null) {
                                            PlayerStaggerRow(rowIdx++) {
                                                val isLocalExt = extSubCues.isNotEmpty() && externalSubIndex < 0
                                                PanelRow(
                                                    if (isLocalExt) "Change .srt / .vtt" else "Load .srt / .vtt",
                                                    isLocalExt,
                                                    if (isLocalExt) "${extSubCues.size}" else null,
                                                    icon = AppleIcons.Article
                                                ) { onPickSubFile(); panel = null }
                                            }
                                        }
                                        PlayerStaggerRow(rowIdx++) {
                                            PanelRow("Off", subsOff) {
                                                onClearExtSub?.invoke()
                                                applyTrack(player, C.TRACK_TYPE_TEXT, null)
                                                panel = null
                                            }
                                        }
                                        if (onSelectExternalSub != null) {
                                            externalSubTracks.forEachIndexed { i, opt ->
                                                val sel = i == externalSubIndex
                                                PlayerStaggerRow(rowIdx++) {
                                                    PanelRow(
                                                        opt.label,
                                                        sel,
                                                        if (sel && externalSubLoading) "…" else if (opt.isAuto) "CC" else null
                                                    ) {
                                                        applyTrack(player, C.TRACK_TYPE_TEXT, null)
                                                        onSelectExternalSub(i)
                                                        panel = null
                                                    }
                                                }
                                            }
                                        }
                                        textOpts.forEach { o ->
                                            PlayerStaggerRow(rowIdx++) {
                                                PanelRow(o.label, !extSubActive && !embeddedSubsOff && o.selected) {
                                                    onClearExtSub?.invoke()
                                                    applyTrack(player, C.TRACK_TYPE_TEXT, o)
                                                    panel = null
                                                }
                                            }
                                        }
                                        if (externalSubTracks.isEmpty() && textOpts.isEmpty() && onPickSubFile == null) {
                                            Text(
                                                "No captions available for this video",
                                                color = TextSecondary,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                            )
                                        }
                                        // Sync offset controls for external SRT/VTT files
                                        if (extSubCues.isNotEmpty()) {
                                            PanelDivider()
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text("Sync", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                Text(Subtitles.formatOffset(subOffsetMs), color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                listOf("-0.5s" to -500L, "-0.1s" to -100L, "0s" to 0L, "+0.1s" to 100L, "+0.5s" to 500L).forEach { (lbl, delta) ->
                                                    GlowPress(
                                                        onClick = {
                                                            Haptics.fire(hostView, Hx.TICK)
                                                            subOffsetMs = if (delta == 0L) 0L else (subOffsetMs + delta).coerceIn(-60_000L, 60_000L)
                                                            touch()
                                                        },
                                                        haptic = false,
                                                        shape = RoundedCornerShape(9.dp),
                                                        modifier = Modifier.weight(1f).glassTile(RoundedCornerShape(9.dp), 0.14f)
                                                    ) {
                                                        Text(
                                                            lbl,
                                                            color = Color.White,
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            modifier = Modifier.padding(vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        // Subtitle appearance customization (Size, Color, Background)
                                        PanelDivider()
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            listOf("S", "M", "L", "XL").forEachIndexed { idx, lbl ->
                                                PlayerOptionChip(
                                                    label = lbl,
                                                    selected = subSizeIdx == idx,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    subSizeIdx = idx
                                                    Subtitles.setTextSizeIdx(context, idx)
                                                    touch()
                                                }
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            listOf("White", "Yellow", "Cyan").forEachIndexed { idx, lbl ->
                                                PlayerOptionChip(
                                                    label = lbl,
                                                    selected = subColorIdx == idx,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    subColorIdx = idx
                                                    Subtitles.setColorIdx(context, idx)
                                                    touch()
                                                }
                                            }
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            listOf("Dark", "Soft", "Clear").forEachIndexed { idx, lbl ->
                                                PlayerOptionChip(
                                                    label = lbl,
                                                    selected = subBgIdx == idx,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    subBgIdx = idx
                                                    Subtitles.setBgIdx(context, idx)
                                                    touch()
                                                }
                                            }
                                        }
                                    }
                                }
                                PlayerPanel.SLEEP -> {
                                    PlayerSheetHeader(
                                        "Sleep timer",
                                        if (sleepMinutes > 0) "$sleepMinutes min active" else "Auto pause playback",
                                        AppleIcons.Bedtime,
                                        onClose = { panel = null },
                                        onBack = { panel = PlayerPanel.MORE }
                                    )
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        SLEEP_OPTIONS.chunked(2).forEachIndexed { rIdx, pair ->
                                            PlayerStaggerRow(rIdx) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                    pair.forEach { m ->
                                                        PlayerOptionChip(
                                                            label = if (m == 0) "Off" else "${m}m",
                                                            tag = if (m == 0) "" else "min",
                                                            selected = sleepMinutes == m,
                                                            modifier = Modifier.weight(1f)
                                                        ) { sleepMinutes = m; panel = null }
                                                    }
                                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    }
                                }
                                PlayerPanel.MORE -> {
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(max = 276.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        var idx = 0
                                        if (moveFitLockToMore) {
                                            PlayerStaggerRow(idx++) {
                                                PanelRow(
                                                    "Aspect ratio",
                                                    aspectIndex != 0,
                                                    ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].first,
                                                    icon = aspectIcon(ASPECTS[aspectIndex.coerceIn(0, ASPECTS.lastIndex)].second)
                                                ) {
                                                    touch()
                                                    val next = (aspectIndex + 1) % ASPECTS.size
                                                    if (screenLandscape) { aspectLand = next; aspectPrefs.edit().putInt("aspectLand", next).apply() }
                                                    else { aspectPort = next; aspectPrefs.edit().putInt("aspectPort", next).apply() }
                                                    zoom = 1f
                                                    panel = null
                                                    hud = ASPECTS[next].first
                                                }
                                            }
                                            PlayerStaggerRow(idx++) {
                                                PanelRow(
                                                    "Lock screen",
                                                    false,
                                                    icon = AppleIcons.Lock
                                                ) {
                                                    Haptics.fire(null, Hx.TOGGLE_ON)
                                                    locked = true; unlockVisible = true; controlsVisible = false; panel = null; hud = "Locked"
                                                }
                                            }
                                        }
                                        if (!showRotateButton) {
                                            PlayerStaggerRow(idx++) {
                                                PanelRow(
                                                    "Rotate screen",
                                                    false,
                                                    icon = if (screenLandscape) AppleIcons.RotateToPortrait else AppleIcons.RotateToLandscape
                                                ) {
                                                    panel = null
                                                    performSmoothRotate()
                                                }
                                            }
                                        }
                                        if (hasYtAudioTracks || audioOpts.size > 1) {
                                            val curAudioLbl = if (externalAudioTracks.size > 1) {
                                                externalAudioTracks.getOrNull(externalAudioIndex).orEmpty()
                                            } else {
                                                audioOpts.firstOrNull { it.selected }?.label.orEmpty()
                                            }
                                            PlayerStaggerRow(idx++) {
                                                PanelRow(
                                                    "Audio track", false,
                                                    curAudioLbl.ifBlank { "Default" },
                                                    icon = AppleIcons.Audiotrack, chevron = true
                                                ) { panel = PlayerPanel.AUDIO }
                                            }
                                        }
                                        PlayerStaggerRow(idx++) {
                                            PanelRow(
                                                "Night mode", nightMode, if (nightMode) "On" else "Off",
                                                icon = AppleIcons.DarkMode
                                            ) {
                                                nightMode = !nightMode
                                                aspectPrefs.edit().putBoolean("playerNightMode", nightMode).apply()
                                                hud = if (nightMode) "Night mode on · Extra dim" else "Night mode off"
                                                panel = null
                                            }
                                        }
                                        PlayerStaggerRow(idx++) {
                                            PanelRow(
                                                "Sleep timer", sleepMinutes > 0, if (sleepMinutes > 0) "$sleepMinutes min" else "Off",
                                                icon = AppleIcons.Bedtime, chevron = true
                                            ) { panel = PlayerPanel.SLEEP }
                                        }
                                        if (!isLocal || overlay) {
                                            PanelDivider()
                                            PlayerStaggerRow(idx++) {
                                                PanelRow("Download", false, icon = AppleIcons.Download) { panel = null; onDownload() }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ---- locked: one small unlock button ----
            // The unlock button takes the place of the lock button (same spot, same size, lit), so a locked player
            // keeps its one button exactly where the finger just was.
            val at = lockAt
            AnimatedVisibility(
                locked && unlockVisible,
                (if (at != null) Modifier.align(Alignment.TopStart)
                    .offset { IntOffset((at.x - rootAt.x).roundToInt(), (at.y - rootAt.y).roundToInt()) }
                else Modifier.align(Alignment.CenterStart).padding(start = edgeStart)),
                enter = fadeIn(tween(140)), exit = fadeOut(tween(200))
            ) {
                PlayerGlassOrb(AppleIcons.LockOpen, "Unlock screen", active = true, size = metrics.button, iconSize = metrics.icon, haptic = false) {
                    Haptics.fire(null, Hx.TOGGLE_OFF)
                    locked = false; controlsVisible = true; hud = "Unlocked"
                }
            }

            // ---- Night mode: warm extra-dim optical veil for dark-room viewing (0 touch interception!) ----
            val nightDimState = animateFloatAsState(
                targetValue = if (nightMode) 1f else 0f,
                animationSpec = tween(260),
                label = "playerNightDim"
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val a = nightDimState.value.coerceIn(0f, 1f)
                        if (a > 0.004f) {
                            drawRect(Color(0xFF0A0602).copy(alpha = 0.50f * a))
                        }
                    }
            )

            // ---- error / resolver failure (Mirror Liquid Glass) ----
            val problem = resolveError ?: error
            if (problem != null && !resolving) {
                Column(
                    Modifier.align(Alignment.Center).padding(28.dp).widthIn(max = 320.dp)
                        .liquidWindowDrag(maxPullDp = 44.dp)
                        .liquidGlass(FloatingPopoverShape, 1.18f, 0.02f, reactive = true)
                        .liquidEntranceSheen(problem)
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(AppleIcons.ErrorOutline, null, tint = Bad, modifier = Modifier.size(30.dp))
                    Text("Can't play this video", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    Text(problem, color = TextSecondary, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassPillButton("Retry", { error = null; onRetry() }, icon = AppleIcons.Refresh, accent = true)
                        if (onOpenInBrowser != null) {
                            GlassPillButton("Browser", onOpenInBrowser, icon = AppleIcons.Language)
                        } else {
                            GlassPillButton("Close", onClose)
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * Rotation toggle symbol: it shows the orientation a tap switches TO (sideways phone in portrait, upright phone in
 * landscape). When the orientation flips, the old symbol spins out and the new one spins in (about half a second).
 */
/** The main button: accent-tinted glass, the icon morphs between play and pause with a little pop. */
@Composable
private fun PlayPauseDisc(
    on: Boolean,
    accent: Color,
    diameter: Dp,
    iconSize: Dp = diameter * PlayerSizing.ICON_FRACTION,
    runInitialMorph: Boolean = false,
    onInitialMorphDone: () -> Unit = {},
    onClick: () -> Unit
) {
    @Suppress("UNUSED_EXPRESSION")
    accent
    val view = LocalView.current
    val pop = remember { Animatable(1f) }
    val morph = remember { Animatable(if (on && !runInitialMorph) 1f else 0f) }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(on) {
        val target = if (on) 1f else 0f
        if (!initialized) {
            initialized = true
            if (on && runInitialMorph && !PerfTier.low) {
                onInitialMorphDone()
                delay(140L)
                morph.animateTo(1f, tween(durationMillis = 180, easing = AurexMotion.EaseEmphasizedStd))
            } else {
                morph.snapTo(target)
            }
        } else {
            pop.snapTo(0.90f)
            pop.animateTo(1f, spring(dampingRatio = 0.52f, stiffness = 560f))
        }
    }
    LaunchedEffect(on, initialized) {
        if (!initialized) return@LaunchedEffect
        val target = if (on) 1f else 0f
        if (morph.targetValue != target && morph.value != target) {
            morph.animateTo(
                target,
                tween(durationMillis = if (PerfTier.low) 80 else 180, easing = AurexMotion.EaseEmphasizedStd)
            )
        }
    }
    val shape = RoundedCornerShape(diameter * 0.5f)
    GlowPress(
        onClick = { performToggle(view, !on); onClick() },
        modifier = Modifier
            .size(diameter)
            .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
            .playerControlSurface(shape, PlayerSizing.BUTTON_BG),
        shape = shape,
        haptic = false,
        glassBody = false
    ) {
        val showPlayIcon by remember { derivedStateOf { morph.value < 0.995f } }
        val showPauseIcon by remember { derivedStateOf { morph.value > 0.005f } }
        Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
            if (showPlayIcon) {
                Icon(
                    AppleIcons.PlayArrow,
                    "Play",
                    tint = Color.White,
                    modifier = Modifier
                        .size(iconSize)
                        .padding(start = 2.dp)
                        .graphicsLayer {
                            val t = morph.value.coerceIn(0f, 1f)
                            alpha = (1f - t).coerceIn(0f, 1f)
                            val sc = 1f - 0.6f * t
                            scaleX = sc
                            scaleY = sc
                            rotationZ = 60f * t
                        }
                )
            }
            if (showPauseIcon) {
                Icon(
                    AppleIcons.Pause,
                    "Pause",
                    tint = Color.White,
                    modifier = Modifier
                        .size(iconSize)
                        .graphicsLayer {
                            val t = morph.value.coerceIn(0f, 1f)
                            alpha = t
                            val sc = 0.4f + 0.6f * t
                            scaleX = sc
                            scaleY = sc
                            rotationZ = -60f * (1f - t)
                        }
                )
            }
        }
    }
}

@Composable
private fun RotateToggleIcon(tint: Color = Color.White, iconSize: Dp = PlayerSizing.ROTATE_ICON_SIZE) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var prev by remember { mutableStateOf(landscape) }
    val swap = remember { Animatable(1f) }
    LaunchedEffect(landscape) {
        if (landscape == prev) { swap.snapTo(1f); return@LaunchedEffect }
        swap.snapTo(0f)
        swap.animateTo(1f, tween(if (PerfTier.low) 100 else 260, easing = AurexMotion.EaseEmphasizedStd))
        prev = landscape
    }
    val showPrev by remember { derivedStateOf { swap.value < 0.995f } }
    val s = if (landscape) -1f else 1f
    fun symbol(l: Boolean) = if (l) AppleIcons.RotateToPortrait else AppleIcons.RotateToLandscape
    Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
        if (showPrev) Icon(
            symbol(prev), null, tint = tint,
            modifier = Modifier.size(iconSize).graphicsLayer {
                val e = swap.value.coerceIn(0f, 1f)
                rotationZ = s * 90f * e
                alpha = (1f - e * 1.4f).coerceIn(0f, 1f)
                val sc = 1f - 0.25f * e
                scaleX = sc; scaleY = sc
            }
        )
        Icon(
            symbol(landscape), if (landscape) "Switch to portrait" else "Switch to landscape", tint = tint,
            modifier = Modifier.size(iconSize).graphicsLayer {
                val e = swap.value.coerceIn(0f, 1f)
                rotationZ = -s * 90f * (1f - e)
                alpha = ((e - 0.15f) / 0.85f).coerceIn(0f, 1f)
                val sc = 0.75f + 0.25f * e
                scaleX = sc; scaleY = sc
            }
        )
    }
}

private fun rotate(activity: ComponentActivity?) {
    val a = activity ?: return
    a.requestedOrientation = if (a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0 || ms == C.TIME_UNSET) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s) else String.format(java.util.Locale.US, "%02d:%02d", m, s)
}
