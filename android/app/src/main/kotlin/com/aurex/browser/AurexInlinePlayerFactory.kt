package com.aurex.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.io.File
import android.graphics.Typeface
import android.util.TypedValue
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import java.util.Locale
import java.util.concurrent.Executors

private val RESUME_EXEC = Executors.newSingleThreadExecutor { r ->
    Thread(r, "aurex-vid-resume").apply { isDaemon = true }
}

class AurexInlinePlayerFactory(
    private val messenger: BinaryMessenger
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {

    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        @Suppress("UNCHECKED_CAST")
        val params = (args as? Map<String, Any?>) ?: emptyMap()
        return AurexInlinePlatformPlayer(context, messenger, viewId, params)
    }
}

@OptIn(UnstableApi::class)
class AurexInlinePlatformPlayer(
    private val appContext: Context,
    messenger: BinaryMessenger,
    viewId: Int,
    params: Map<String, Any?>
) : PlatformView, MethodChannel.MethodCallHandler {

    private val main = Handler(Looper.getMainLooper())
    private val channel = MethodChannel(messenger, AurexBridgeContracts.inlinePlayerChannel(viewId))
    private val useSurfaceView: Boolean = (params["useSurfaceView"] as? Boolean) ?: false
    private val allowPip: Boolean = (params["allowPip"] as? Boolean) ?: true
    private var currentTitle: String = (params["title"] as? String).orEmpty()
    private var currentResizeMode: Int = (params["resizeMode"] as? Number)?.toInt() ?: 2
    private var currentVideoAspectRatio: Float = 0f
    private val playerView = (runCatching {
        val layoutRes = if (useSurfaceView) R.layout.aurex_surface_player_view else R.layout.aurex_texture_player_view
        LayoutInflater.from(appContext).inflate(layoutRes, null, false) as PlayerView
    }.getOrElse { PlayerView(appContext) }).apply {
        useController = false
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        clipChildren = true
        clipToPadding = true
        setKeepContentOnPlayerReset(true)
        setShutterBackgroundColor(Color.TRANSPARENT)
        setOnTouchListener { _, _ -> false }
        setBackgroundColor(Color.BLACK)
        subtitleView?.apply {
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
        }
        // On TextureView, keep the underlying SurfaceTexture fixed at MATCH_PARENT (RESIZE_MODE_FILL)
        // and apply Fit/Crop/Fill via GPU scaleX/scaleY on exo_content_frame. Resizing TextureView
        // bounds on Fit -> Crop causes a 1-frame stale-buffer snap before the new SurfaceTexture arrives.
        resizeMode = if (!useSurfaceView) {
            AspectRatioFrameLayout.RESIZE_MODE_FILL
        } else {
            when (currentResizeMode) {
                0 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                1 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
        }
    }
    private val freezeOverlay = ImageView(appContext).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_XY
        isClickable = false
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)
    }
    private val rootContainer = FrameLayout(appContext).apply {
        setBackgroundColor(Color.BLACK)
        clipChildren = true
        clipToPadding = true
        addView(
            playerView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addView(
            freezeOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (!disposed && (r - l != or_ - ol || b - t != ob - ot)) {
                if (!useSurfaceView) applyTextureAspectScale(animate = false)
                ActiveInlinePlayerRegistry.notifyStateChanged()
            }
        }
    }
    private var freezeBitmap: Bitmap? = null
    private var freezeClearRunnable: Runnable? = null
    private var switchReadyReleaseRunnable: Runnable? = null
    private var pendingResizePreDraw: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private var player: ExoPlayer? = null
    private var resumeKey: String = (params["resumeKey"] as? String).orEmpty()
    private var currentUrl: String = (params["url"] as? String).orEmpty().trim()
    private var currentFallbackPath: String = (params["fallbackPath"] as? String).orEmpty().trim()
    private var currentFileName: String = (params["fileName"] as? String).orEmpty().trim()
    private var currentAudioUrl: String = (params["audioUrl"] as? String).orEmpty().trim()
    private var currentSubtitleUrl: String = (params["subtitleUrl"] as? String).orEmpty()
    private var currentUa: String = (params["ua"] as? String).orEmpty()
    private var currentReferer: String = (params["referer"] as? String).orEmpty()
    private var currentOrigin: String = (params["origin"] as? String).orEmpty()
    private var currentCookie: String = (params["cookie"] as? String).orEmpty()
    private var currentIsHls: Boolean = (params["isHls"] as? Boolean) ?: false
    private var currentIsDash: Boolean = (params["isDash"] as? Boolean) ?: false
    private var currentOmitOrigin: Boolean = false
    private var currentTriedHlsFallback: Boolean = false
    private var currentBypassChunked: Boolean = false
    private var disposed = false
    private var handedOff = false
    private var playerListener: Player.Listener? = null
    private var tickScheduled = false
    private var lastEmitSig: String = ""
    private var videoTrackGroups: List<Tracks.Group> = emptyList()
    private var audioTrackGroups: List<Tracks.Group> = emptyList()
    private var textTrackGroups: List<Tracks.Group> = emptyList()
    private var subtitlesEnabled: Boolean = true
    private fun isLocalSource(url: String): Boolean = AurexPlayerMediaHelpers.isLocalSource(url)
    private var isLocalCurrent: Boolean = isLocalSource(currentUrl)
    private var localDecoderRecovered: Boolean = false
    private var localNotFoundRecovered: Boolean = false
    private var localBufferingSinceMs: Long = 0L
    private var qualitySwitchActive: Boolean = false
    private var qualitySwitchExpectsFirstFrame: Boolean = false
    private var pendingSwitchPosMs: Long = -1L
    private var pendingSwitchBufMs: Long = 0L
    private var pendingSwitchPlaying: Boolean = false
    private var qualitySwitchStartedAtMs: Long = 0L
    private var lastKnownDurationMs: Long = 0L
    private val localBufRecheck = Runnable { if (!disposed) emitProgressNow(force = true) }

    private fun beginQualitySwitchLock(
        targetPosMs: Long,
        targetPlaying: Boolean,
        curBufMs: Long,
        expectsFirstFrame: Boolean = true
    ) {
        switchReadyReleaseRunnable?.let { main.removeCallbacks(it) }
        switchReadyReleaseRunnable = null
        qualitySwitchActive = true
        qualitySwitchExpectsFirstFrame = expectsFirstFrame
        pendingSwitchPosMs = targetPosMs.coerceAtLeast(0L)
        pendingSwitchBufMs = curBufMs.coerceAtLeast(pendingSwitchPosMs)
        pendingSwitchPlaying = targetPlaying
        qualitySwitchStartedAtMs = SystemClock.elapsedRealtime()
        emitProgressNow(force = true)
    }

    private fun endQualitySwitchLock(resetSeekParams: Boolean = true) {
        switchReadyReleaseRunnable?.let { main.removeCallbacks(it) }
        switchReadyReleaseRunnable = null
        if (qualitySwitchActive || pendingSwitchPosMs >= 0L) {
            qualitySwitchActive = false
            pendingSwitchPosMs = -1L
            pendingSwitchBufMs = 0L
            if (resetSeekParams) {
                runCatching { player?.setSeekParameters(SeekParameters.CLOSEST_SYNC) }
            }
        }
    }

    private fun clearFreezeFrame(animated: Boolean) {
        freezeClearRunnable?.let { main.removeCallbacks(it) }
        freezeClearRunnable = null
        freezeOverlay.animate().cancel()
        if (freezeOverlay.visibility != View.VISIBLE) {
            freezeBitmap?.let { if (!it.isRecycled) it.recycle() }
            freezeBitmap = null
            return
        }
        val disposeBmp = {
            freezeOverlay.visibility = View.GONE
            freezeOverlay.alpha = 1f
            freezeOverlay.setImageDrawable(null)
            freezeBitmap?.let { if (!it.isRecycled) it.recycle() }
            freezeBitmap = null
        }
        if (animated && !disposed) {
            freezeOverlay.animate()
                .alpha(0f)
                .setDuration(140L)
                .withEndAction { disposeBmp() }
                .start()
        } else {
            disposeBmp()
        }
    }

    private fun updateVideoAspectRatio(videoSize: VideoSize) {
        if (videoSize.width <= 0 || videoSize.height <= 0) return
        var ar = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
        @Suppress("DEPRECATION")
        val rot = videoSize.unappliedRotationDegrees
        if (ar > 0f && (rot == 90 || rot == 270)) {
            ar = 1f / ar
        }
        if (ar > 0f) {
            currentVideoAspectRatio = ar
            if (!useSurfaceView) applyTextureAspectScale(animate = false)
        }
    }

    private fun applyTextureAspectScale(animate: Boolean) {
        if (disposed || useSurfaceView) return
        val contentFrame: View = (playerView.videoSurfaceView?.parent as? AspectRatioFrameLayout) ?: playerView
        val containerW = (if (contentFrame.width > 1) contentFrame.width else playerView.width).toFloat()
        val containerH = (if (contentFrame.height > 1) contentFrame.height else playerView.height).toFloat()
        if (containerW <= 1f || containerH <= 1f) return
        val videoAr = currentVideoAspectRatio
        if (videoAr <= 0f) return
        val containerAr = containerW / containerH
        val targetSx: Float
        val targetSy: Float
        when (currentResizeMode) {
            1 -> { // Fill (Stretch)
                targetSx = 1f
                targetSy = 1f
            }
            2 -> { // Crop (Zoom to Fill)
                if (videoAr < containerAr) {
                    targetSx = 1f
                    targetSy = (containerAr / videoAr).coerceIn(1f, 12f)
                } else {
                    targetSx = (videoAr / containerAr).coerceIn(1f, 12f)
                    targetSy = 1f
                }
            }
            else -> { // Fit (Letterbox / Pillarbox)
                if (videoAr < containerAr) {
                    targetSx = (videoAr / containerAr).coerceIn(0.05f, 1f)
                    targetSy = 1f
                } else {
                    targetSx = 1f
                    targetSy = (containerAr / videoAr).coerceIn(0.05f, 1f)
                }
            }
        }
        contentFrame.animate().cancel()
        contentFrame.pivotX = containerW * 0.5f
        contentFrame.pivotY = containerH * 0.5f
        if (!animate || !contentFrame.isAttachedToWindow) {
            contentFrame.scaleX = targetSx
            contentFrame.scaleY = targetSy
            return
        }
        val curSx = contentFrame.scaleX
        val curSy = contentFrame.scaleY
        val sameBounds = kotlin.math.abs(targetSx - curSx) < 0.008f && kotlin.math.abs(targetSy - curSy) < 0.008f
        if (sameBounds) {
            contentFrame.scaleX = targetSx * 0.985f
            contentFrame.scaleY = targetSy * 0.985f
        }
        contentFrame.animate()
            .scaleX(targetSx)
            .scaleY(targetSy)
            .setDuration(if (sameBounds) 200L else 320L)
            .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f))
            .start()
    }

    private fun showFreezeBitmap(bmp: Bitmap, surfaceView: View) {
        if (disposed) {
            if (!bmp.isRecycled) bmp.recycle()
            return
        }
        freezeOverlay.animate().cancel()
        val rootLoc = IntArray(2)
        val svLoc = IntArray(2)
        rootContainer.getLocationInWindow(rootLoc)
        surfaceView.getLocationInWindow(svLoc)
        val cf: View = (playerView.videoSurfaceView?.parent as? AspectRatioFrameLayout) ?: playerView
        val totalScaleX = if (cf !== playerView) cf.scaleX * playerView.scaleX else playerView.scaleX
        val totalScaleY = if (cf !== playerView) cf.scaleY * playerView.scaleY else playerView.scaleY
        val scaledW = (surfaceView.width * totalScaleX).toInt().coerceAtLeast(1)
        val scaledH = (surfaceView.height * totalScaleY).toInt().coerceAtLeast(1)
        val lp = FrameLayout.LayoutParams(scaledW, scaledH, Gravity.TOP or Gravity.START).apply {
            leftMargin = svLoc[0] - rootLoc[0]
            topMargin = svLoc[1] - rootLoc[1]
        }
        val prev = freezeBitmap
        freezeBitmap = bmp
        freezeOverlay.layoutParams = lp
        freezeOverlay.setImageBitmap(bmp)
        freezeOverlay.alpha = 1f
        freezeOverlay.visibility = View.VISIBLE
        freezeOverlay.bringToFront()
        if (prev != null && prev !== bmp && !prev.isRecycled) prev.recycle()
        freezeClearRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable { if (!disposed) clearFreezeFrame(animated = true) }
        freezeClearRunnable = r
        main.postDelayed(r, 4500L)
    }

    private fun captureFreezeFrameAndRun(action: () -> Unit) {
        // If a valid freeze frame is already covering the surface (rapid back-to-back quality switches),
        // keep it intact rather than sampling a mid-switch blank frame.
        if (freezeOverlay.visibility == View.VISIBLE && freezeBitmap?.isRecycled == false) {
            action()
            return
        }
        val sv = playerView.videoSurfaceView
        if (sv == null || sv.width <= 0 || sv.height <= 0) {
            action()
            return
        }
        if (sv is TextureView && sv.isAvailable) {
            val bmp = runCatching { sv.bitmap }.getOrNull()
            if (bmp != null) showFreezeBitmap(bmp, sv)
            action()
            return
        }
        if (sv is SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && sv.holder.surface?.isValid == true) {
            val scale = if (sv.width > 1280) 1280f / sv.width.toFloat() else 1f
            val bw = (sv.width * scale).toInt().coerceAtLeast(2)
            val bh = (sv.height * scale).toInt().coerceAtLeast(2)
            val bmp = runCatching { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }.getOrNull()
            if (bmp == null) {
                action()
                return
            }
            var fired = false
            val proceed = { ok: Boolean ->
                if (!fired) {
                    fired = true
                    if (ok && !disposed) {
                        showFreezeBitmap(bmp, sv)
                    } else if (!bmp.isRecycled) {
                        bmp.recycle()
                    }
                    if (!disposed) action()
                }
            }
            main.postDelayed({ proceed(false) }, 75L)
            try {
                PixelCopy.request(sv, bmp, { copyResult ->
                    proceed(copyResult == PixelCopy.SUCCESS)
                }, main)
            } catch (_: Throwable) {
                proceed(false)
            }
            return
        }
        action()
    }

    private fun emitProgressNow(force: Boolean = false) {
        if (disposed) return
        val exo = player ?: return
        val nowMs = SystemClock.elapsedRealtime()
        if (qualitySwitchActive && (nowMs - qualitySwitchStartedAtMs) >= 5000L) {
            endQualitySwitchLock(resetSeekParams = true)
            clearFreezeFrame(animated = true)
        }
        val rawDur = exo.duration.coerceAtLeast(0L)
        if (rawDur > 0L) lastKnownDurationMs = rawDur
        val dur = if (rawDur > 0L) rawDur else if (qualitySwitchActive || pendingSwitchPosMs >= 0L) lastKnownDurationMs else 0L
        val rawPos = exo.currentPosition.coerceAtLeast(0L)
        val pos = if (qualitySwitchActive && pendingSwitchPosMs >= 0L) {
            pendingSwitchPosMs
        } else if (pendingSwitchPosMs >= 0L && rawPos == 0L) {
            pendingSwitchPosMs
        } else {
            rawPos
        }
        val rawBuf = exo.bufferedPosition.coerceAtLeast(0L)
        val buf = if (qualitySwitchActive) maxOf(pendingSwitchBufMs, rawBuf) else rawBuf
        val playing = if (qualitySwitchActive) pendingSwitchPlaying else exo.isPlaying
        val rawBuffering = exo.playbackState == Player.STATE_BUFFERING
        val buffering = if (qualitySwitchActive) {
            (nowMs - qualitySwitchStartedAtMs) >= 350L
        } else if (rawBuffering && isLocalCurrent) {
            if (localBufferingSinceMs == 0L) {
                localBufferingSinceMs = nowMs
                main.removeCallbacks(localBufRecheck)
                main.postDelayed(localBufRecheck, 420L)
            }
            (nowMs - localBufferingSinceMs) >= 400L
        } else {
            if (localBufferingSinceMs != 0L) {
                localBufferingSinceMs = 0L
                main.removeCallbacks(localBufRecheck)
            }
            rawBuffering
        }
        val ended = exo.playbackState == Player.STATE_ENDED
        val sig = "$playing|$buffering|$ended|${pos / 250L}|${buf / 1000L}|$dur"
        if (!force && sig == lastEmitSig) return
        lastEmitSig = sig
        runCatching {
            channel.invokeMethod(
                "onProgress",
                mapOf(
                    "playing" to playing,
                    "buffering" to buffering,
                    "ended" to ended,
                    "positionMs" to pos,
                    "bufferedMs" to buf,
                    "durationMs" to dur
                )
            )
        }
    }

    private fun syncProgressTicker() {
        if (disposed) return
        val exo = player ?: return
        val shouldTick = exo.isPlaying || exo.playbackState == Player.STATE_BUFFERING
        if (shouldTick && !tickScheduled) {
            tickScheduled = true
            main.postDelayed(progressTick, 450L)
        } else if (!shouldTick && tickScheduled) {
            tickScheduled = false
            main.removeCallbacks(progressTick)
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (disposed) return
            emitProgressNow()
            syncProgressTicker()
        }
    }

    private fun buildSingleSource(
        url: String,
        subtitleUrl: String,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        forceHls: Boolean,
        forceDash: Boolean,
        omitOrigin: Boolean,
        errPolicy: LoadErrorHandlingPolicy,
        bypassChunked: Boolean = false
    ): MediaSource {
        val localFile = FragFix.localFile(url)
        if (localFile != null) {
            if (AurexVaultCrypto.isEncryptedVaultFile(localFile)) {
                val vaultDf = DataSource.Factory { AurexVaultDataSource(appContext) }
                val item = AurexPlayerMediaHelpers.buildMediaItem(Uri.fromFile(localFile), subtitleUrl, null)
                return ProgressiveMediaSource.Factory(vaultDf, AurexPlayerMediaHelpers.localExtractorsFactory())
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(item)
            }
            val localBase = DefaultDataSource.Factory(appContext)
            val localDf = DataSource.Factory { BufferedLocalDataSource(localBase.createDataSource()) }
            val playFile = resolvePlayableLocalFile(localFile)
            val item = AurexPlayerMediaHelpers.buildMediaItem(Uri.fromFile(playFile), subtitleUrl, null)
            return if (FragFix.needsFix(playFile)) {
                ProgressiveMediaSource.Factory(
                    localDf,
                    ExtractorsFactory { arrayOf<Extractor>(FragIndex.IndexedExtractor(playFile)) }
                )
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(item)
            } else {
                ProgressiveMediaSource.Factory(localDf, AurexPlayerMediaHelpers.localExtractorsFactory())
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(item)
            }
        }
        if (url.startsWith("content://", ignoreCase = true)) {
            val contentUri = Uri.parse(url)
            val resolvedMime = runCatching { appContext.contentResolver.getType(contentUri) }
                .getOrNull()
                ?.takeIf { (it.startsWith("video/") || it.startsWith("audio/")) && it != "video/*" }
            val localDf = DataSource.Factory { BufferedLocalDataSource(ChannelContentDataSource(appContext)) }
            val item = AurexPlayerMediaHelpers.buildMediaItem(contentUri, subtitleUrl, resolvedMime)
            return ProgressiveMediaSource.Factory(localDf, AurexPlayerMediaHelpers.localExtractorsFactory())
                .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                .createMediaSource(item)
        }

        val df = AurexPlayerMediaHelpers.dataFactory(appContext, url, ua, referer, origin, cookie, omitOrigin, bypassChunked)
        return when {
            forceHls || AurexPlayerMediaHelpers.isHlsUrl(url) -> HlsMediaSource.Factory(df)
                .setExtractorFactory(
                    DefaultHlsExtractorFactory(
                        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                            DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                        true
                    )
                )
                .setLoadErrorHandlingPolicy(errPolicy)
                .setAllowChunklessPreparation(true)
                .createMediaSource(AurexPlayerMediaHelpers.buildMediaItem(Uri.parse(url), subtitleUrl, MimeTypes.APPLICATION_M3U8))
            forceDash || AurexPlayerMediaHelpers.isDashUrl(url) -> DashMediaSource.Factory(df)
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(AurexPlayerMediaHelpers.buildMediaItem(Uri.parse(url), subtitleUrl, MimeTypes.APPLICATION_MPD))
            else -> DefaultMediaSourceFactory(df, AurexPlayerMediaHelpers.streamExtractorsFactory())
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(AurexPlayerMediaHelpers.buildMediaItem(Uri.parse(url), subtitleUrl, null))
        }
    }

    fun isPipAllowed(): Boolean = allowPip
    fun currentTitle(): String = currentTitle
    fun isCurrentlyPlaying(): Boolean = runCatching {
        val p = player ?: return@runCatching false
        p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
    }.getOrDefault(false)
    fun isCurrentlyMuted(): Boolean = runCatching { (player?.volume ?: 1f) <= 0.01f }.getOrDefault(false)
    fun currentVideoWidth(): Int = runCatching { player?.videoSize?.width ?: 0 }.getOrDefault(0)
    fun currentVideoHeight(): Int = runCatching { player?.videoSize?.height ?: 0 }.getOrDefault(0)

    fun currentVideoRectInWindow(): Rect? = runCatching {
        if (disposed || !playerView.isAttachedToWindow) return null
        val vw = playerView.width
        val vh = playerView.height
        if (vw < 40 || vh < 40) return null
        val loc = IntArray(2)
        playerView.getLocationInWindow(loc)
        val x = loc[0]
        val y = loc[1]
        if (x < 0 || y < 0) return null
        val vidW = currentVideoWidth()
        val vidH = currentVideoHeight()
        if (vidW > 16 && vidH > 16 && currentResizeMode == 0) {
            val viewRatio = vw.toFloat() / vh.toFloat()
            val vidRatio = if (currentVideoAspectRatio > 0f) currentVideoAspectRatio else vidW.toFloat() / vidH.toFloat()
            if (vidRatio > viewRatio) {
                val fittedH = (vw / vidRatio).toInt().coerceIn(40, vh)
                val top = y + (vh - fittedH) / 2
                return Rect(x, top, x + vw, top + fittedH)
            } else {
                val fittedW = (vh * vidRatio).toInt().coerceIn(40, vw)
                val left = x + (vw - fittedW) / 2
                return Rect(left, y, left + fittedW, y + vh)
            }
        }
        Rect(x, y, x + vw, y + vh)
    }.getOrNull()

    fun requestRelayoutForPip() {
        if (disposed) return
        main.post {
            if (disposed) return@post
            runCatching {
                playerView.requestLayout()
                playerView.invalidate()
                rootContainer.requestLayout()
                rootContainer.invalidate()
            }
        }
    }
    private fun syncCentralMediaHub() {
        if (disposed || handedOff) return
        val exo = player ?: return
        val playingNow = if (qualitySwitchActive) {
            pendingSwitchPlaying
        } else {
            exo.isPlaying || (exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING)
        }
        val posMs = if (qualitySwitchActive && pendingSwitchPosMs >= 0L) {
            pendingSwitchPosMs
        } else {
            exo.currentPosition.coerceAtLeast(0L)
        }
        val durMs = if (exo.duration > 0L) exo.duration else lastKnownDurationMs
        val rate = exo.playbackParameters.speed.coerceIn(0.25f, 3.0f)
        AurexCentralMediaHub.updateFromSource(
            ctx = appContext,
            sourceType = MediaSourceType.EXO_VIDEO,
            sourceId = currentUrl,
            title = currentTitle.ifBlank { "Aurex Player" },
            artist = "Aurex Player",
            artworkUrl = "",
            isPlaying = playingNow,
            positionMs = posMs,
            durationMs = durMs,
            rate = rate,
            canNext = false,
            canPrev = false,
            isVideo = true,
            isPrivate = false,
            showNotification = true,
            keepAliveWhenPaused = true
        )
    }
    fun playExternal(): Boolean {
        val exo = player ?: return false
        main.post {
            if (disposed) return@post
            runCatching {
                if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0L)
                exo.play()
                syncCentralMediaHub()
            }
        }
        return true
    }
    fun pauseExternal(): Boolean {
        val exo = player ?: return false
        main.post {
            if (disposed) return@post
            runCatching {
                exo.pause()
                syncCentralMediaHub()
            }
        }
        return true
    }
    fun togglePlayPauseExternal(): Boolean {
        val exo = player ?: return false
        main.post {
            if (disposed) return@post
            runCatching {
                if (exo.isPlaying) exo.pause() else {
                    if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0L)
                    exo.play()
                }
                syncCentralMediaHub()
            }
        }
        return true
    }
    fun toggleMuteExternal(): Boolean {
        val exo = player ?: return false
        main.post {
            if (disposed) return@post
            runCatching { exo.volume = if (exo.volume <= 0.01f) 1f else 0f }
            ActiveInlinePlayerRegistry.notifyStateChanged()
        }
        return true
    }
    fun seekToExternal(posMs: Long): Boolean {
        val exo = player ?: return false
        main.post {
            if (disposed) return@post
            runCatching {
                val dur = exo.duration.coerceAtLeast(0L)
                val target = if (dur > 0L) posMs.coerceIn(0L, dur) else posMs.coerceAtLeast(0L)
                exo.seekTo(target)
                emitProgressNow(force = true)
                syncCentralMediaHub()
            }
        }
        return true
    }

    init {
        ActiveInlinePlayerRegistry.register(this)
        channel.setMethodCallHandler(this)
        val allowResume = (params["resumePlayback"] as? Boolean) ?: true
        val rawStartPosMs = ((params["startPosMs"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
        val startPosMs = if (rawStartPosMs > 0L) {
            rawStartPosMs
        } else if (allowResume && resumeKey.isNotEmpty()) {
            AurexMediaHub.getLocalResumePos(appContext, resumeKey)
        } else {
            0L
        }
        val initialSpeed = ((params["speed"] as? Number)?.toFloat() ?: 1.0f).coerceIn(0.25f, 3.0f)
        val claimed = SeamlessPlayerHandoff.claim(currentUrl, currentAudioUrl)

        val exo = if (claimed != null) {
            claimed.exo
        } else {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            val loadControl = if (isLocalCurrent) {
                SeamlessPlayerHandoff.buildLocalLoadControl()
            } else {
                SeamlessPlayerHandoff.buildFastLoadControl(
                    slowNetwork = NetworkAdvisor.isSlowOrDataSaver(appContext)
                )
            }
            val renderers = DefaultRenderersFactory(appContext)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true)
                .forceEnableMediaCodecAsynchronousQueueing()
                .setAllowedVideoJoiningTimeMs(5_000L)

            ExoPlayer.Builder(appContext, renderers)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttrs, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(if (isLocalCurrent) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                .build()
        }

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying && !qualitySwitchActive) persistResume()
                ActiveInlinePlayerRegistry.notifyStateChanged()
                main.post {
                    if (disposed) return@post
                    syncCentralMediaHub()
                    if (qualitySwitchActive && !isPlaying) {
                        emitProgressNow(force = true)
                        return@post
                    }
                    emitProgressNow(force = true)
                    syncProgressTicker()
                    runCatching {
                        channel.invokeMethod(
                            "onState",
                            mapOf(
                                "playing" to (if (qualitySwitchActive) pendingSwitchPlaying else isPlaying),
                                "positionMs" to (if (qualitySwitchActive && pendingSwitchPosMs >= 0L) pendingSwitchPosMs else exo.currentPosition.coerceAtLeast(0L)),
                                "durationMs" to (if (exo.duration > 0L) exo.duration else lastKnownDurationMs)
                            )
                        )
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                emitTracks(tracks)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                main.post {
                    if (disposed) return@post
                    updateVideoAspectRatio(videoSize)
                    ActiveInlinePlayerRegistry.notifyStateChanged()
                    runCatching {
                        channel.invokeMethod(
                            "onVideoSize",
                            mapOf("width" to videoSize.width, "height" to videoSize.height)
                        )
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                main.post {
                    if (disposed) return@post
                    endQualitySwitchLock(resetSeekParams = true)
                    clearFreezeFrame(animated = true)
                    emitProgressNow(force = true)
                    runCatching { channel.invokeMethod("onFirstFrame", null) }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && qualitySwitchActive) {
                    // When switching MediaSource (URL/DASH/HLS), ALWAYS wait for onRenderedFirstFrame()
                    // so the freeze frame never fades onto a blank black frame before the new video
                    // keyframe paints (use a generous 2800ms safety fallback only). For same-source
                    // track overrides where the decoder reuses the surface, 600ms gives the new
                    // keyframe time to render cleanly.
                    switchReadyReleaseRunnable?.let { main.removeCallbacks(it) }
                    val fallbackDelay = if (qualitySwitchExpectsFirstFrame) 2800L else 600L
                    val r = Runnable {
                        if (disposed) return@Runnable
                        endQualitySwitchLock(resetSeekParams = true)
                        clearFreezeFrame(animated = true)
                        emitProgressNow(force = true)
                        runCatching { channel.invokeMethod("onFirstFrame", null) }
                    }
                    switchReadyReleaseRunnable = r
                    main.postDelayed(r, fallbackDelay)
                }
                if (playbackState == Player.STATE_READY) {
                    ActiveInlinePlayerRegistry.notifyStateChanged()
                    syncCentralMediaHub()
                }
                if (playbackState == Player.STATE_ENDED) {
                    persistResume()
                    syncCentralMediaHub()
                }
                emitProgressNow(force = true)
                syncProgressTicker()
            }

            override fun onPlayerError(error: PlaybackException) {
                endQualitySwitchLock(resetSeekParams = true)
                clearFreezeFrame(animated = false)
                val httpCode = AurexPlayerMediaHelpers.findHttpStatusCode(error)
                if (httpCode == 403 &&
                    !currentOmitOrigin &&
                    (currentReferer.isNotBlank() || currentOrigin.isNotBlank()) &&
                    currentUrl.isNotEmpty() &&
                    !currentUrl.contains("googlevideo.com", ignoreCase = true) &&
                    !isLocalSource(currentUrl)
                ) {
                    currentOmitOrigin = true
                    val keepPos = exo.currentPosition.coerceAtLeast(0L)
                    main.post {
                        if (disposed) return@post
                        val liveExo = player ?: return@post
                        loadMedia(
                            liveExo,
                            currentUrl,
                            currentAudioUrl,
                            currentSubtitleUrl,
                            keepPos,
                            currentUa,
                            currentReferer,
                            currentOrigin,
                            currentCookie,
                            currentIsHls,
                            currentIsDash,
                            omitOrigin = true,
                            exactSeek = true
                        )
                        syncProgressTicker()
                    }
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
                    !currentIsHls &&
                    !currentIsDash &&
                    !currentTriedHlsFallback &&
                    currentUrl.startsWith("http", true) &&
                    !currentUrl.contains("googlevideo.com", ignoreCase = true) &&
                    !isLocalSource(currentUrl)
                ) {
                    currentTriedHlsFallback = true
                    currentIsHls = true
                    val keepPos = exo.currentPosition.coerceAtLeast(0L)
                    main.post {
                        if (disposed) return@post
                        val liveExo = player ?: return@post
                        loadMedia(
                            liveExo,
                            currentUrl,
                            currentAudioUrl,
                            currentSubtitleUrl,
                            keepPos,
                            currentUa,
                            currentReferer,
                            currentOrigin,
                            currentCookie,
                            forceHls = true,
                            forceDash = false,
                            omitOrigin = currentOmitOrigin,
                            exactSeek = true
                        )
                        syncProgressTicker()
                    }
                    return
                }
                val isHttpExpiredOrAuth = httpCode == 401 || httpCode == 403 || httpCode == 404 || httpCode == 410 || httpCode == 416
                if (!isHttpExpiredOrAuth &&
                    !currentBypassChunked &&
                    currentUrl.startsWith("http", true) &&
                    !isLocalSource(currentUrl)
                ) {
                    currentBypassChunked = true
                    val keepPos = exo.currentPosition.coerceAtLeast(0L)
                    main.post {
                        if (disposed) return@post
                        val liveExo = player ?: return@post
                        loadMedia(
                            liveExo,
                            currentUrl,
                            currentAudioUrl,
                            currentSubtitleUrl,
                            keepPos,
                            currentUa,
                            currentReferer,
                            currentOrigin,
                            currentCookie,
                            currentIsHls,
                            currentIsDash,
                            omitOrigin = currentOmitOrigin,
                            exactSeek = true,
                            bypassChunked = true
                        )
                        syncProgressTicker()
                    }
                    return
                }
                val isDecoderErr = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED
                if (isLocalSource(currentUrl) && isDecoderErr && !localDecoderRecovered) {
                    localDecoderRecovered = true
                    val curDur = exo.duration.coerceAtLeast(0L)
                    val nextPos = (exo.currentPosition.coerceAtLeast(0L) + 500L).let {
                        if (curDur > 1_000L) it.coerceAtMost(curDur - 500L) else it
                    }
                    main.post {
                        if (disposed) return@post
                        val liveExo = player ?: return@post
                        runCatching {
                            liveExo.setSeekParameters(SeekParameters.NEXT_SYNC)
                            liveExo.prepare()
                            liveExo.seekTo(nextPos)
                            liveExo.playWhenReady = true
                        }
                        syncProgressTicker()
                    }
                    return
                }
                val isFileNotFoundErr = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                    generateSequence<Throwable>(error.cause) { it.cause }.any { it is java.io.FileNotFoundException }
                if ((isLocalSource(currentUrl) || currentFallbackPath.isNotEmpty()) && isFileNotFoundErr) {
                    if (!localNotFoundRecovered) {
                        localNotFoundRecovered = true
                        val failedUrl = currentUrl
                        val fbPath = currentFallbackPath
                        val fName = currentFileName
                        val titleNow = currentTitle
                        val keepPos = exo.currentPosition.coerceAtLeast(0L)
                        RESUME_EXEC.execute {
                            val resolved = runCatching {
                                AurexMediaHub.resolvePlayableLocalSource(appContext, failedUrl, fbPath, fName, titleNow)
                            }.getOrNull()
                            main.post {
                                if (disposed) return@post
                                val liveExo = player ?: return@post
                                if (!resolved.isNullOrBlank() && resolved != failedUrl) {
                                    currentUrl = resolved
                                    loadMedia(
                                        liveExo,
                                        resolved,
                                        currentAudioUrl,
                                        currentSubtitleUrl,
                                        keepPos,
                                        currentUa,
                                        currentReferer,
                                        currentOrigin,
                                        currentCookie,
                                        forceHls = false,
                                        forceDash = false,
                                        omitOrigin = false,
                                        exactSeek = true
                                    )
                                    syncProgressTicker()
                                } else {
                                    AurexMediaHub.invalidateScanCache()
                                    emitProgressNow(force = true)
                                    runCatching {
                                        channel.invokeMethod(
                                            "onError",
                                            mapOf(
                                                "code" to error.errorCode,
                                                "httpStatus" to httpCode,
                                                "isExpired" to false,
                                                "isFileMissing" to true,
                                                "message" to "Video file was moved or deleted from device"
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        return
                    }
                    AurexMediaHub.invalidateScanCache()
                    main.post {
                        if (disposed) return@post
                        emitProgressNow(force = true)
                        runCatching {
                            channel.invokeMethod(
                                "onError",
                                mapOf(
                                    "code" to error.errorCode,
                                    "httpStatus" to httpCode,
                                    "isExpired" to false,
                                    "isFileMissing" to true,
                                    "message" to "Video file was moved or deleted from device"
                                )
                            )
                        }
                    }
                    return
                }
                val isExpired = httpCode == 401 || httpCode == 403 || httpCode == 410 || httpCode == 404 || httpCode == 416
                val rootCause = generateSequence<Throwable>(error.cause) { it.cause }.lastOrNull()
                val rootMsg = rootCause?.let { " · ${it.javaClass.simpleName}: ${it.message ?: ""}" }.orEmpty()
                val diagMsg = "${error.errorCodeName}${if (httpCode > 0) " · HTTP $httpCode" else ""}$rootMsg".take(160)
                AurexCrashVault.recordMediaError("VideoPlayer", error.errorCodeName, diagMsg)
                main.post {
                    if (disposed) return@post
                    emitProgressNow(force = true)
                    runCatching {
                        channel.invokeMethod(
                            "onError",
                            mapOf(
                                "code" to error.errorCode,
                                "httpStatus" to httpCode,
                                "isExpired" to isExpired,
                                "message" to diagMsg
                            )
                        )
                    }
                }
            }
        }
        playerListener = listener
        exo.addListener(listener)
        player = exo

        if (claimed != null) {
            // Zero-pause, zero-rebuffer native surface handoff or instant prewarmed claim.
            exo.playbackParameters = PlaybackParameters(initialSpeed)
            exo.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            exo.volume = 1f
            playerView.player = exo
            if (claimed.isPrewarmed && startPosMs > 0L && kotlin.math.abs(startPosMs - exo.currentPosition) > 1_500L) {
                exo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                exo.seekTo(startPosMs)
            }
            exo.playWhenReady = claimed.wasPlaying
            if (claimed.wasPlaying && exo.playbackState == Player.STATE_READY) {
                runCatching { exo.play() }
            }
            // Immediately notify Flutter of live video dimensions & first frame so
            // VideoPlayerScreen clears any bridge frame without waiting for a new decode.
            main.post {
                if (disposed) return@post
                val vs = exo.videoSize
                if (vs.width > 0 && vs.height > 0) {
                    updateVideoAspectRatio(vs)
                    runCatching {
                        channel.invokeMethod("onVideoSize", mapOf("width" to vs.width, "height" to vs.height))
                    }
                }
                if (exo.playbackState == Player.STATE_READY || vs.width > 0) {
                    runCatching { channel.invokeMethod("onFirstFrame", null) }
                }
                emitProgressNow(force = true)
                syncProgressTicker()
            }
            main.post {
                if (disposed) return@post
                if (exo.playbackState == Player.STATE_READY) {
                    runCatching { channel.invokeMethod("onFirstFrame", null) }
                }
                emitProgressNow(force = true)
                emitTracks(exo.currentTracks)
                val vs = exo.videoSize
                if (vs.width > 0 && vs.height > 0) {
                    runCatching {
                        channel.invokeMethod(
                            "onVideoSize",
                            mapOf("width" to vs.width, "height" to vs.height)
                        )
                    }
                }
                runCatching {
                    channel.invokeMethod(
                        "onState",
                        mapOf(
                            "playing" to exo.isPlaying,
                            "positionMs" to exo.currentPosition.coerceAtLeast(0L),
                            "durationMs" to exo.duration.coerceAtLeast(0L)
                        )
                    )
                }
            }
        } else {
            exo.playbackParameters = PlaybackParameters(initialSpeed)
            playerView.player = exo
            if (currentUrl.isNotEmpty()) {
                loadMedia(
                    exo,
                    currentUrl,
                    currentAudioUrl,
                    currentSubtitleUrl,
                    startPosMs,
                    currentUa,
                    currentReferer,
                    currentOrigin,
                    currentCookie,
                    currentIsHls,
                    currentIsDash,
                    omitOrigin = false,
                    exactSeek = false
                )
            }
        }
        syncProgressTicker()
    }

    private fun loadMedia(
        exo: ExoPlayer,
        url: String,
        audioUrl: String,
        subtitleUrl: String,
        startPosMs: Long,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        forceHls: Boolean,
        forceDash: Boolean,
        omitOrigin: Boolean,
        exactSeek: Boolean,
        bypassChunked: Boolean = false,
        playWhenReady: Boolean = true
    ) {
        val directLocalOk = FragFix.localFile(url)?.isFile == true
        val effectiveUrl = if (!directLocalOk && (isLocalSource(url) || (url.isEmpty() && currentFallbackPath.isNotEmpty()))) {
            val resolved = runCatching {
                AurexMediaHub.resolvePlayableLocalSource(appContext, url, currentFallbackPath, currentFileName, currentTitle)
            }.getOrNull()
            if (!resolved.isNullOrBlank()) {
                if (resolved != currentUrl) currentUrl = resolved
                resolved
            } else {
                url
            }
        } else {
            url
        }
        val errPolicy = AurexPlayerMediaHelpers.streamErrorPolicy()
        val vSrc = buildSingleSource(effectiveUrl, subtitleUrl, ua, referer, origin, cookie, forceHls, forceDash, omitOrigin, errPolicy, bypassChunked)
        val finalSrc: MediaSource = if (audioUrl.isNotEmpty() && !isLocalSource(effectiveUrl)) {
            val aSrc = buildSingleSource(audioUrl, "", ua, referer, origin, cookie, forceHls = false, forceDash = false, omitOrigin = omitOrigin, errPolicy = errPolicy, bypassChunked = bypassChunked)
            runCatching { MergingMediaSource(vSrc, aSrc) as MediaSource }.getOrDefault(vSrc)
        } else {
            vSrc
        }
        val isLocal = isLocalSource(effectiveUrl)
        isLocalCurrent = isLocal
        localDecoderRecovered = false
        val seekParams = when {
            isLocal -> SeekParameters.CLOSEST_SYNC
            exactSeek -> SeekParameters(500_000L, 500_000L)
            else -> SeekParameters.CLOSEST_SYNC
        }
        exo.setSeekParameters(seekParams)
        exo.setMediaSource(finalSrc, startPosMs.coerceAtLeast(0L))
        exo.prepare()
        exo.playWhenReady = playWhenReady
        maybeRemuxLocalTsAsync(exo, effectiveUrl, subtitleUrl)
    }

    private fun tsRemuxCacheFile(src: File): File {
        val dir = File(appContext.cacheDir, "ts_remux")
        val key = "${src.absolutePath}_${src.length()}_${src.lastModified()}".hashCode().toUInt().toString(16)
        return File(dir, "ts_$key.mp4")
    }

    private fun resolvePlayableLocalFile(localFile: File): File {
        val ext = localFile.extension.lowercase(Locale.US)
        if (ext == "ts" || ext == "m2ts") {
            val cached = tsRemuxCacheFile(localFile)
            if (cached.isFile && cached.length() > (localFile.length() * 0.45).toLong()) {
                return cached
            }
        }
        return localFile
    }

    private fun maybeRemuxLocalTsAsync(exo: ExoPlayer, url: String, subtitleUrl: String) {
        val localFile = FragFix.localFile(url) ?: return
        val ext = localFile.extension.lowercase(Locale.US)
        if (ext != "ts" && ext != "m2ts") return
        val cached = tsRemuxCacheFile(localFile)
        if (cached.isFile && cached.length() > (localFile.length() * 0.45).toLong()) return
        Thread {
            val ok = runCatching { AurexDownloadService.remuxToMp4(localFile.absolutePath, cached.absolutePath) }.getOrDefault(false)
            if (!ok || !cached.isFile || cached.length() < 4096L) return@Thread
            main.post {
                if (disposed || player !== exo) return@post
                val curPos = exo.currentPosition.coerceAtLeast(0L)
                // Never jarringly re-prepare mid-playback once the video is already playing smoothly;
                // the cached remuxed MP4 will be picked up automatically on the next open.
                if (curPos > 3_000L && exo.isPlaying) return@post
                val wasPlaying = exo.playWhenReady
                val localBase = DefaultDataSource.Factory(appContext)
                val localDf = DataSource.Factory { BufferedLocalDataSource(localBase.createDataSource()) }
                val item = AurexPlayerMediaHelpers.buildMediaItem(Uri.fromFile(cached), subtitleUrl, null)
                val mp4Src = ProgressiveMediaSource.Factory(localDf, AurexPlayerMediaHelpers.streamExtractorsFactory())
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(item)
                exo.setMediaSource(mp4Src, curPos)
                exo.prepare()
                exo.playWhenReady = wasPlaying
            }
        }.apply { isDaemon = true; name = "aurex-ts-remux" }.start()
    }

    private fun emitTracks(tracks: Tracks) {
        if (disposed) return
        val vGroups = mutableListOf<Tracks.Group>()
        val aGroups = mutableListOf<Tracks.Group>()
        val tGroups = mutableListOf<Tracks.Group>()
        val vList = mutableListOf<Map<String, Any>>()
        val aList = mutableListOf<Map<String, Any>>()
        val tList = mutableListOf<Map<String, Any>>()
        var activeQuality = "Auto"
        var activeAudio = "Default"
        var activeSub = "Off"

        for (grp in tracks.groups) {
            when (grp.type) {
                C.TRACK_TYPE_VIDEO -> {
                    val gIdx = vGroups.size
                    vGroups.add(grp)
                    for (i in 0 until grp.length) {
                        val fmt = grp.getTrackFormat(i)
                        var effH = fmt.height
                        var badge = AurexPlayerMediaHelpers.resBadge(fmt.width, fmt.height)
                        if (badge.isEmpty()) {
                            val rawLabel = (fmt.label ?: "").lowercase()
                            val m = Regex("(2160|1440|1080|720|540|480|360|240|144)p?").find(rawLabel)
                            val inferredH = when {
                                m != null -> m.groupValues[1].toIntOrNull() ?: 0
                                rawLabel.contains("4k") || rawLabel.contains("uhd") -> 2160
                                rawLabel.contains("2k") || rawLabel.contains("qhd") -> 1440
                                rawLabel.contains("fhd") || rawLabel.contains("full hd") -> 1080
                                Regex("\\bhd\\b").containsMatchIn(rawLabel) -> 720
                                fmt.bitrate >= 12_000_000 -> 2160
                                fmt.bitrate >= 7_500_000 -> 1440
                                fmt.bitrate >= 3_800_000 -> 1080
                                fmt.bitrate >= 1_800_000 -> 720
                                fmt.bitrate >= 800_000 -> 480
                                fmt.bitrate > 0 -> 360
                                else -> 0
                            }
                            if (inferredH >= 144) {
                                effH = inferredH
                                badge = AurexPlayerMediaHelpers.resBadge(0, inferredH)
                            }
                        }
                        val kbps = if (fmt.bitrate > 0) "${fmt.bitrate / 1000} kbps" else ""
                        val label = when {
                            badge.isNotEmpty() && kbps.isNotEmpty() -> "$badge · $kbps"
                            badge.isNotEmpty() -> badge
                            kbps.isNotEmpty() -> kbps
                            else -> "Track ${vList.size + 1}"
                        }
                        val sel = grp.isTrackSelected(i)
                        if (sel && badge.isNotEmpty()) activeQuality = badge
                        vList.add(
                            mapOf(
                                "groupIndex" to gIdx,
                                "trackIndex" to i,
                                "label" to label,
                                "height" to effH,
                                "bitrate" to fmt.bitrate,
                                "selected" to sel
                            )
                        )
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    val gIdx = aGroups.size
                    aGroups.add(grp)
                    for (i in 0 until grp.length) {
                        val fmt = grp.getTrackFormat(i)
                        val base = fmt.label?.takeIf { it.isNotBlank() } ?: AurexPlayerMediaHelpers.langLabel(fmt.language, "Audio ${aList.size + 1}")
                        val ch = when {
                            fmt.channelCount >= 8 -> " · 7.1"
                            fmt.channelCount >= 6 -> " · 5.1"
                            fmt.channelCount == 2 -> " · Stereo"
                            else -> ""
                        }
                        val codecTag = when (fmt.sampleMimeType) {
                            MimeTypes.AUDIO_AC3 -> " · AC3"
                            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> " · EAC3"
                            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> " · DTS"
                            MimeTypes.AUDIO_TRUEHD -> " · TrueHD"
                            MimeTypes.AUDIO_OPUS -> " · Opus"
                            MimeTypes.AUDIO_FLAC -> " · FLAC"
                            MimeTypes.AUDIO_VORBIS -> " · Vorbis"
                            MimeTypes.AUDIO_AAC -> " · AAC"
                            else -> ""
                        }
                        val supported = grp.isTrackSupported(i)
                        val unsupportedTag = if (supported) "" else " · Unsupported"
                        val label = "$base$ch$codecTag$unsupportedTag"
                        val sel = grp.isTrackSelected(i)
                        if (sel) activeAudio = base
                        aList.add(
                            mapOf(
                                "groupIndex" to gIdx,
                                "trackIndex" to i,
                                "label" to label,
                                "language" to (fmt.language ?: ""),
                                "supported" to supported,
                                "selected" to sel
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    val gIdx = tGroups.size
                    tGroups.add(grp)
                    for (i in 0 until grp.length) {
                        val fmt = grp.getTrackFormat(i)
                        val base = fmt.label?.takeIf { it.isNotBlank() } ?: AurexPlayerMediaHelpers.langLabel(fmt.language, "CC ${tList.size + 1}")
                        val subTag = when (fmt.sampleMimeType) {
                            MimeTypes.TEXT_SSA -> " · ASS"
                            MimeTypes.APPLICATION_SUBRIP -> " · SRT"
                            MimeTypes.TEXT_VTT -> " · VTT"
                            MimeTypes.APPLICATION_PGS -> " · PGS"
                            MimeTypes.APPLICATION_VOBSUB -> " · VobSub"
                            else -> ""
                        }
                        val supported = grp.isTrackSupported(i)
                        val unsupportedTag = if (supported) "" else " · Unsupported"
                        val label = "$base$subTag$unsupportedTag"
                        val sel = subtitlesEnabled && grp.isTrackSelected(i)
                        if (sel) activeSub = base
                        tList.add(
                            mapOf(
                                "groupIndex" to gIdx,
                                "trackIndex" to i,
                                "label" to label,
                                "language" to (fmt.language ?: ""),
                                "supported" to supported,
                                "selected" to sel
                            )
                        )
                    }
                }
            }
        }
        vList.sortByDescending { ((it["height"] as? Int) ?: 0) * 10000 + (((it["bitrate"] as? Int) ?: 0) / 1000) }
        videoTrackGroups = vGroups
        audioTrackGroups = aGroups
        textTrackGroups = tGroups
        main.post {
            if (disposed) return@post
            runCatching {
                channel.invokeMethod(
                    "onTracks",
                    mapOf(
                        "videoTracks" to vList,
                        "audioTracks" to aList,
                        "subtitleTracks" to tList,
                        "activeQuality" to activeQuality,
                        "activeAudio" to activeAudio,
                        "activeSubtitle" to activeSub
                    )
                )
            }
        }
    }

    private fun persistResume() {
        val key = resumeKey
        val exo = player ?: return
        if (key.isEmpty()) return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val rawDur = exo.duration.coerceAtLeast(0L)
        val dur = if (rawDur > 0L) rawDur else lastKnownDurationMs
        if (dur > 10_000L) {
            val ctx = appContext
            RESUME_EXEC.execute { runCatching { AurexMediaHub.saveLocalResume(ctx, key, pos, dur) } }
        }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val p = player
        when (call.method) {
            "toggle" -> {
                AurexCentralMediaHub.clearOptimisticHold()
                if (p != null) {
                    if (p.isPlaying) {
                        p.pause()
                        emitProgressNow(force = true)
                        syncCentralMediaHub()
                        result.success(false)
                    } else {
                        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                        p.play()
                        emitProgressNow(force = true)
                        syncCentralMediaHub()
                        result.success(true)
                    }
                } else {
                    result.success(false)
                }
            }
            "play" -> {
                AurexCentralMediaHub.clearOptimisticHold()
                if (p != null) {
                    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                    p.play()
                    emitProgressNow(force = true)
                    syncCentralMediaHub()
                }
                result.success(null)
            }
            "pause" -> {
                AurexCentralMediaHub.clearOptimisticHold()
                p?.pause()
                syncCentralMediaHub()
                result.success(null)
            }
            "seekTo" -> {
                AurexCentralMediaHub.clearOptimisticHold()
                val posMs = (call.argument<Number>("positionMs")?.toLong()) ?: 0L
                if (p != null) {
                    val dur = p.duration.coerceAtLeast(0L)
                    p.seekTo(if (dur > 0L) posMs.coerceIn(0L, dur) else posMs.coerceAtLeast(0L))
                    emitProgressNow(force = true)
                    syncCentralMediaHub()
                }
                result.success(null)
            }
            "seekBy" -> {
                AurexCentralMediaHub.clearOptimisticHold()
                val deltaMs = (call.argument<Number>("deltaMs")?.toLong()) ?: 0L
                if (p != null) {
                    val next = (p.currentPosition + deltaMs).coerceAtLeast(0L)
                    p.seekTo(if (p.duration > 0L) next.coerceAtMost(p.duration) else next)
                    emitProgressNow(force = true)
                    syncCentralMediaHub()
                }
                result.success(null)
            }
            "setSpeed" -> {
                val sp = (call.argument<Number>("speed")?.toFloat() ?: 1.0f).coerceIn(0.25f, 3.0f)
                p?.playbackParameters = PlaybackParameters(sp)
                syncCentralMediaHub()
                result.success(null)
            }
            "setZoom" -> {
                val z = (call.argument<Number>("zoom")?.toFloat() ?: 1.0f).coerceIn(1.0f, 4.0f)
                playerView.scaleX = z
                playerView.scaleY = z
                result.success(null)
            }
            "setResizeMode" -> {
                val mode = (call.argument<Number>("mode")?.toInt()) ?: 0
                val animate = (call.argument<Boolean>("animate")) ?: true
                val normalizedMode = when (mode) {
                    1 -> 1
                    2 -> 2
                    else -> 0
                }
                if (!useSurfaceView) {
                    if (currentResizeMode != normalizedMode) {
                        currentResizeMode = normalizedMode
                        applyTextureAspectScale(animate = animate)
                    }
                } else {
                    currentResizeMode = normalizedMode
                    val nextMode = when (normalizedMode) {
                        1 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                    if (playerView.resizeMode != nextMode) {
                        val contentFrame: View = (playerView.videoSurfaceView?.parent as? AspectRatioFrameLayout) ?: playerView
                        pendingResizePreDraw?.let { listener ->
                            if (contentFrame.viewTreeObserver.isAlive) {
                                contentFrame.viewTreeObserver.removeOnPreDrawListener(listener)
                            }
                            pendingResizePreDraw = null
                        }
                        contentFrame.animate().cancel()
                        if (!animate || contentFrame.width <= 0 || contentFrame.height <= 0 || !contentFrame.isAttachedToWindow) {
                            contentFrame.scaleX = 1f
                            contentFrame.scaleY = 1f
                            contentFrame.resetPivot()
                            playerView.resizeMode = nextMode
                        } else {
                            val curVisW = contentFrame.width.toFloat() * contentFrame.scaleX
                            val curVisH = contentFrame.height.toFloat() * contentFrame.scaleY
                            playerView.resizeMode = nextMode
                            val vto = contentFrame.viewTreeObserver
                            if (vto.isAlive) {
                                val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
                                    override fun onPreDraw(): Boolean {
                                        if (contentFrame.viewTreeObserver.isAlive) {
                                            contentFrame.viewTreeObserver.removeOnPreDrawListener(this)
                                        }
                                        if (pendingResizePreDraw === this) { pendingResizePreDraw = null }
                                        if (disposed) return true
                                        val newW = contentFrame.width.toFloat()
                                        val newH = contentFrame.height.toFloat()
                                        if (newW > 1f && newH > 1f) {
                                            val sx = (curVisW / newW).coerceIn(0.25f, 4.0f)
                                            val sy = (curVisH / newH).coerceIn(0.25f, 4.0f)
                                            contentFrame.pivotX = newW * 0.5f
                                            contentFrame.pivotY = newH * 0.5f
                                            val sameBounds = kotlin.math.abs(sx - 1f) < 0.008f && kotlin.math.abs(sy - 1f) < 0.008f
                                            contentFrame.scaleX = if (sameBounds) 0.985f else sx
                                            contentFrame.scaleY = if (sameBounds) 0.985f else sy
                                            contentFrame.animate()
                                                .scaleX(1f)
                                                .scaleY(1f)
                                                .setDuration(if (sameBounds) 200L else 320L)
                                                .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f))
                                                .withEndAction { if (!disposed) contentFrame.resetPivot() }
                                                .start()
                                        }
                                        return true
                                    }
                                }
                                pendingResizePreDraw = preDraw
                                vto.addOnPreDrawListener(preDraw)
                            }
                        }
                    }
                }
                result.success(null)
            }
            "selectVideoTrack" -> {
                val gIdx = (call.argument<Number>("groupIndex")?.toInt()) ?: -1
                val tIdx = (call.argument<Number>("trackIndex")?.toInt()) ?: -1
                if (p != null) {
                    val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    if (gIdx in videoTrackGroups.indices && tIdx >= 0) {
                        val grp = videoTrackGroups[gIdx]
                        if (tIdx < grp.length) {
                            b.setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, listOf(tIdx)))
                        }
                    }
                    val nextParams = b.build()
                    val curPos = p.currentPosition.coerceAtLeast(0L)
                    val curBuf = p.bufferedPosition.coerceAtLeast(curPos)
                    val wasPlaying = p.playWhenReady
                    val shouldExactSeek = !isLocalCurrent && !p.isCurrentMediaItemLive && curPos > 0L
                    beginQualitySwitchLock(curPos, wasPlaying, curBuf, expectsFirstFrame = false)
                    captureFreezeFrameAndRun {
                        val liveExo = player ?: return@captureFreezeFrameAndRun
                        liveExo.trackSelectionParameters = nextParams
                        if (shouldExactSeek) {
                            liveExo.setSeekParameters(SeekParameters.EXACT)
                            liveExo.seekTo(curPos)
                        }
                    }
                }
                result.success(null)
            }
            "selectAudioTrack" -> {
                val gIdx = (call.argument<Number>("groupIndex")?.toInt()) ?: -1
                val tIdx = (call.argument<Number>("trackIndex")?.toInt()) ?: -1
                if (p != null && gIdx in audioTrackGroups.indices && tIdx >= 0) {
                    val grp = audioTrackGroups[gIdx]
                    if (tIdx < grp.length) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                            .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, listOf(tIdx)))
                            .build()
                    }
                }
                result.success(null)
            }
            "selectSubtitleTrack" -> {
                val gIdx = (call.argument<Number>("groupIndex")?.toInt()) ?: -1
                val tIdx = (call.argument<Number>("trackIndex")?.toInt()) ?: -1
                if (p != null) {
                    val b = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    if (gIdx < 0 || tIdx < 0 || gIdx !in textTrackGroups.indices) {
                        subtitlesEnabled = false
                        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    } else {
                        val grp = textTrackGroups[gIdx]
                        subtitlesEnabled = true
                        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        if (tIdx < grp.length) {
                            b.setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, listOf(tIdx)))
                        }
                    }
                    p.trackSelectionParameters = b.build()
                }
                result.success(null)
            }
            "setSubtitlesEnabled" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                subtitlesEnabled = enabled
                if (p != null) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
                        .build()
                }
                result.success(null)
            }
            "setSubtitleStyle" -> {
                val sizeSp = (call.argument<Number>("sizeSp")?.toFloat() ?: 16.0f).coerceIn(11f, 30f)
                val fgColor = (call.argument<Number>("colorArgb")?.toInt()) ?: Color.WHITE
                val bgAlpha = (call.argument<Number>("bgAlpha")?.toDouble() ?: 0.68).coerceIn(0.0, 1.0)
                val posIdx = (call.argument<Number>("posIdx")?.toInt() ?: 1).coerceIn(0, 2)
                val bold = call.argument<Boolean>("bold") ?: true
                val subView = playerView.subtitleView
                if (subView != null) {
                    val bgA = (bgAlpha * 255.0).toInt().coerceIn(0, 255)
                    val bgColor = if (bgA <= 2) Color.TRANSPARENT else Color.argb(bgA, 0, 0, 0)
                    val edgeType = if (bgA <= 2) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                    val style = CaptionStyleCompat(
                        fgColor,
                        bgColor,
                        Color.TRANSPARENT,
                        edgeType,
                        Color.BLACK,
                        if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    )
                    subView.setStyle(style)
                    subView.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                    subView.setApplyEmbeddedStyles(false)
                    subView.setApplyEmbeddedFontSizes(false)
                    subView.setBottomPaddingFraction(when (posIdx) {
                        0 -> 0.04f
                        2 -> 0.19f
                        else -> 0.10f
                    })
                }
                result.success(null)
            }
            "loadSource" -> {
                val url = call.argument<String>("url").orEmpty().trim()
                val audioUrl = call.argument<String>("audioUrl").orEmpty().trim()
                val sub = call.argument<String>("subtitleUrl").orEmpty()
                val rawStartPos = (call.argument<Number>("startPosMs")?.toLong() ?: 0L).coerceAtLeast(0L)
                val newResume = call.argument<String>("resumeKey").orEmpty()
                val exactSeek = call.argument<Boolean>("exactSeek") ?: false
                val isQualitySwitch = call.argument<Boolean>("isQualitySwitch") ?: false
                val allowResume = call.argument<Boolean>("resumePlayback") ?: true
                val startPos = if (rawStartPos > 0L || isQualitySwitch) {
                    rawStartPos
                } else if (allowResume && newResume.isNotEmpty()) {
                    AurexMediaHub.getLocalResumePos(appContext, newResume)
                } else {
                    0L
                }
                val preservePlayState = call.argument<Boolean>("preservePlayState") ?: isQualitySwitch
                val requestedSpeed = call.argument<Number>("speed")?.toFloat()?.coerceIn(0.25f, 3.0f)
                val isHls = call.argument<Boolean>("isHls") ?: false
                val isDash = call.argument<Boolean>("isDash") ?: false
                call.argument<String>("title")?.let { currentTitle = it }
                call.argument<String>("fallbackPath")?.let { currentFallbackPath = it.trim() } ?: run { if (!isQualitySwitch) currentFallbackPath = "" }
                call.argument<String>("fileName")?.let { currentFileName = it.trim() } ?: run { if (!isQualitySwitch) currentFileName = "" }
                call.argument<String>("ua")?.let { if (it.isNotEmpty()) currentUa = it }
                call.argument<String>("referer")?.let { currentReferer = it }
                call.argument<String>("origin")?.let { currentOrigin = it }
                call.argument<String>("cookie")?.let { currentCookie = it }
                if (!isQualitySwitch) persistResume()
                resumeKey = newResume
                if (p != null && (url.isNotEmpty() || currentFallbackPath.isNotEmpty())) {
                    val targetPlayWhenReady = if (preservePlayState) p.playWhenReady else true
                    val keepSpeed = requestedSpeed ?: p.playbackParameters.speed
                    val curBuf = p.bufferedPosition.coerceAtLeast(startPos)
                    val doLoad = {
                        val liveExo = player
                        if (liveExo != null && !disposed) {
                            if (isQualitySwitch) {
                                liveExo.trackSelectionParameters = liveExo.trackSelectionParameters.buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                    .build()
                            } else {
                                endQualitySwitchLock(resetSeekParams = false)
                                clearFreezeFrame(animated = false)
                                lastKnownDurationMs = 0L
                                localDecoderRecovered = false
                                localNotFoundRecovered = false
                            }
                            currentUrl = url
                            currentAudioUrl = audioUrl
                            currentSubtitleUrl = sub
                            currentIsHls = isHls
                            currentIsDash = isDash
                            currentOmitOrigin = false
                            currentTriedHlsFallback = false
                            currentBypassChunked = false
                            lastEmitSig = ""
                            loadMedia(
                                liveExo,
                                url,
                                audioUrl,
                                sub,
                                startPos,
                                currentUa,
                                currentReferer,
                                currentOrigin,
                                currentCookie,
                                isHls,
                                isDash,
                                omitOrigin = false,
                                exactSeek = exactSeek || isQualitySwitch,
                                playWhenReady = targetPlayWhenReady
                            )
                            if (keepSpeed != 1.0f) { liveExo.playbackParameters = PlaybackParameters(keepSpeed) }
                            syncProgressTicker()
                        }
                    }
                    if (isQualitySwitch) {
                        beginQualitySwitchLock(startPos, targetPlayWhenReady, curBuf)
                        captureFreezeFrameAndRun(doLoad)
                    } else {
                        doLoad()
                    }
                }
                result.success(null)
            }
            "getPositionMs" -> {
                result.success(p?.currentPosition?.coerceAtLeast(0L) ?: 0L)
            }
            "prepareHandoff" -> {
                val exo = p
                val pos = exo?.currentPosition?.coerceAtLeast(0L) ?: 0L
                val playingNow = exo?.isPlaying == true
                val vw = exo?.videoSize?.width ?: 0
                val vh = exo?.videoSize?.height ?: 0
                if (exo != null && !handedOff && currentUrl.isNotEmpty()) {
                    handedOff = true
                    tickScheduled = false
                    main.removeCallbacksAndMessages(null)
                    playerListener?.let { runCatching { exo.removeListener(it) } }
                    playerListener = null
                    SeamlessPlayerHandoff.park(exo, playerView, currentUrl, currentAudioUrl)
                    player = null
                }
                result.success(
                    mapOf(
                        "positionMs" to pos,
                        "playing" to playingNow,
                        "width" to vw,
                        "height" to vh
                    )
                )
            }
            else -> result.notImplemented()
        }
    }

    override fun getView(): View = rootContainer

    override fun dispose() {
        disposed = true
        ActiveInlinePlayerRegistry.unregister(this)
        tickScheduled = false
        val cf: View = (playerView.videoSurfaceView?.parent as? AspectRatioFrameLayout) ?: playerView
        cf.animate().cancel()
        pendingResizePreDraw?.let { listener ->
            if (cf.viewTreeObserver.isAlive) cf.viewTreeObserver.removeOnPreDrawListener(listener)
            pendingResizePreDraw = null
        }
        endQualitySwitchLock(resetSeekParams = false)
        clearFreezeFrame(animated = false)
        main.removeCallbacksAndMessages(null)
        if (!handedOff) {
            persistResume()
            AurexCentralMediaHub.stopSource(appContext, MediaSourceType.EXO_VIDEO)
        }
        channel.setMethodCallHandler(null)
        videoTrackGroups = emptyList()
        audioTrackGroups = emptyList()
        textTrackGroups = emptyList()
        if (!handedOff) {
            runCatching {
                playerListener?.let { l -> player?.removeListener(l) }
                playerListener = null
                playerView.player = null
                player?.stop()
                player?.release()
                player = null
            }
        }
    }
}
