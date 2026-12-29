package com.aurex.browser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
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
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import java.util.Locale

@OptIn(UnstableApi::class)
internal object SeamlessPlayerHandoff {
    data class Parked(
        val exo: ExoPlayer,
        val oldView: PlayerView?,
        val url: String,
        val audioUrl: String,
        val cleanup: Runnable,
        val isPrewarmed: Boolean = false,
        val wasPlaying: Boolean = true
    )

    private val main = Handler(Looper.getMainLooper())
    private var parked: Parked? = null
    private val prewarmPool = ArrayList<Parked>(2)
    private const val PREWARM_TTL_MS = 45_000L

    private fun maxPrewarmSlots(): Int = if (PerfTier.low) 1 else 2

    fun buildFastLoadControl(slowNetwork: Boolean = false): DefaultLoadControl = DefaultLoadControl.Builder()
        .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
        .setBufferDurationsMs(
            when {
                slowNetwork -> 30_000
                PerfTier.low -> 15_000
                else -> 25_000
            },
            when {
                slowNetwork -> 80_000
                PerfTier.low -> 45_000
                else -> 70_000
            },
            if (slowNetwork) 450 else 250,
            if (slowNetwork) 1_100 else 600
        )
        .setBackBuffer(10_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    fun buildLocalLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
        .setBufferDurationsMs(
            if (PerfTier.low) 12_000 else 18_000,
            if (PerfTier.low) 24_000 else 36_000,
            50,
            150
        )
        .setBackBuffer(10_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    fun park(exo: ExoPlayer, oldView: PlayerView, url: String, audioUrl: String) {
        releaseParked()
        val wasPlaying = exo.playWhenReady || exo.isPlaying
        // Detach old PlayerView immediately so Flutter PlatformView disposal never
        // destroys the video surface out from under the incoming PlayerView.
        runCatching {
            oldView.player = null
            exo.clearVideoSurface()
        }
        lateinit var p: Parked
        val cleanup = Runnable {
            if (parked === p) {
                parked = null
                runCatching {
                    p.exo.stop()
                    p.exo.release()
                }
            }
        }
        p = Parked(exo, null, url.trim(), audioUrl.trim(), cleanup, isPrewarmed = false, wasPlaying = wasPlaying)
        parked = p
        main.postDelayed(cleanup, 6_000L)
    }

    private fun disposePrewarmedEntry(entry: Parked) {
        main.removeCallbacks(entry.cleanup)
        prewarmPool.remove(entry)
        runCatching {
            entry.exo.stop()
            entry.exo.release()
        }
    }

    fun prewarm(
        appContext: Context,
        url: String,
        audioUrl: String,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        isHls: Boolean,
        isDash: Boolean,
        startPosMs: Long
    ) {
        val u = url.trim()
        val a = audioUrl.trim()
        if (u.isEmpty()) return
        val isHttp = u.startsWith("http", ignoreCase = true)
        val isLocal = !isHttp && (FragFix.localFile(u) != null || u.startsWith("content://", ignoreCase = true))
        if (!isHttp && !isLocal) return
        main.post {
            val existingIdx = prewarmPool.indexOfFirst { it.url == u && it.audioUrl == a }
            if (existingIdx >= 0) {
                val cur = prewarmPool.removeAt(existingIdx)
                if (cur.exo.playerError == null && cur.exo.playbackState != Player.STATE_IDLE) {
                    if (startPosMs > 0L && kotlin.math.abs(startPosMs - cur.exo.currentPosition) > 3_000L) {
                        runCatching { cur.exo.seekTo(startPosMs) }
                    }
                    main.removeCallbacks(cur.cleanup)
                    main.postDelayed(cur.cleanup, PREWARM_TTL_MS)
                    prewarmPool.add(cur) // promote to MRU
                    return@post
                } else {
                    disposePrewarmedEntry(cur)
                }
            }
            val limit = maxPrewarmSlots()
            while (prewarmPool.size >= limit && prewarmPool.isNotEmpty()) {
                disposePrewarmedEntry(prewarmPool.first())
            }
            runCatching {
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                val renderers = DefaultRenderersFactory(appContext)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                    .setEnableDecoderFallback(true)
                    .forceEnableMediaCodecAsynchronousQueueing()
                    .setAllowedVideoJoiningTimeMs(5_000L)
                val loadControl = if (isLocal) {
                    buildLocalLoadControl()
                } else {
                    buildFastLoadControl(slowNetwork = NetworkAdvisor.isSlowOrDataSaver(appContext))
                }
                val exo = ExoPlayer.Builder(appContext, renderers)
                    .setLoadControl(loadControl)
                    .setAudioAttributes(audioAttrs, false)
                    .setHandleAudioBecomingNoisy(true)
                    .setWakeMode(if (isLocal) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
                    .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                    .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                    .build()
                exo.volume = 0f
                exo.playWhenReady = false
                exo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                val src = buildPrewarmMediaSource(appContext, u, a, ua, referer, origin, cookie, isHls, isDash)
                exo.setMediaSource(src, startPosMs.coerceAtLeast(0L))
                exo.prepare()
                lateinit var p: Parked
                val cleanup = Runnable {
                    if (prewarmPool.contains(p)) {
                        disposePrewarmedEntry(p)
                    }
                }
                p = Parked(exo, null, u, a, cleanup, isPrewarmed = true)
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (prewarmPool.contains(p)) {
                            disposePrewarmedEntry(p)
                        }
                    }
                })
                prewarmPool.add(p)
                main.postDelayed(cleanup, PREWARM_TTL_MS)
            }
        }
    }

    private fun buildPrewarmMediaSource(
        appContext: Context,
        url: String,
        audioUrl: String,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        forceHls: Boolean,
        forceDash: Boolean
    ): MediaSource {
        val localFile = FragFix.localFile(url)
        if (localFile != null) {
            val localExtractors = DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)
            if (AurexVaultCrypto.isEncryptedVaultFile(localFile)) {
                val vaultDf = DataSource.Factory { AurexVaultDataSource(appContext) }
                return ProgressiveMediaSource.Factory(vaultDf, localExtractors)
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(localFile)))
            }
            val localBase = DefaultDataSource.Factory(appContext)
            val localDf = DataSource.Factory { BufferedLocalDataSource(localBase.createDataSource()) }
            return if (FragFix.needsFix(localFile)) {
                ProgressiveMediaSource.Factory(
                    localDf,
                    ExtractorsFactory { arrayOf<Extractor>(FragIndex.IndexedExtractor(localFile)) }
                )
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(localFile)))
            } else {
                ProgressiveMediaSource.Factory(localDf, localExtractors)
                    .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(localFile)))
            }
        }
        if (url.startsWith("content://", ignoreCase = true)) {
            val contentUri = Uri.parse(url)
            val resolvedMime = runCatching { appContext.contentResolver.getType(contentUri) }
                .getOrNull()
                ?.takeIf { (it.startsWith("video/") || it.startsWith("audio/")) && it != "video/*" }
            val localDf = DataSource.Factory { BufferedLocalDataSource(ChannelContentDataSource(appContext)) }
            val localExtractors = DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)
            val itemBuilder = MediaItem.Builder().setUri(contentUri)
            if (!resolvedMime.isNullOrBlank()) itemBuilder.setMimeType(resolvedMime)
            return ProgressiveMediaSource.Factory(localDf, localExtractors)
                .setContinueLoadingCheckIntervalBytes(2 * 1024 * 1024)
                .createMediaSource(itemBuilder.build())
        }
        fun mkFactory(targetUrl: String): DefaultDataSource.Factory {
            val h = HashMap<String, String>(6)
            val isGv = targetUrl.contains("googlevideo.com", ignoreCase = true)
            val isNativeYt = ua.startsWith("com.google.android.", true) || ua.startsWith("com.google.ios.", true)
            val dropRef = isGv && isNativeYt
            if (ua.isNotBlank()) h["User-Agent"] = ua
            if (referer.isNotBlank() && !dropRef) h["Referer"] = referer
            if (!isGv && !dropRef && origin.isNotBlank()) h["Origin"] = origin
            if (cookie.isNotBlank() && !isGv) h["Cookie"] = cookie
            val http = OkHttpStreamDataSource.Factory(h, h["User-Agent"])
            val slowNow = NetworkAdvisor.isSlowOrDataSaver(appContext)
            return DefaultDataSource.Factory(appContext, DataSource.Factory {
                ChunkedDataSource(http.createDataSource(), http, slowNetwork = slowNow)
            })
        }
        fun mkSingle(targetUrl: String, hls: Boolean, dash: Boolean): MediaSource {
            val df = mkFactory(targetUrl)
            val low = targetUrl.lowercase(Locale.US)
            val isHlsUrl = hls || low.contains(".m3u8") || low.contains("format=m3u8") || low.contains("mpegurl")
            val isDashUrl = dash || low.contains(".mpd") || low.contains("format=mpd") || low.contains("dash+xml")
            return when {
                isHlsUrl -> HlsMediaSource.Factory(df)
                    .setExtractorFactory(
                        DefaultHlsExtractorFactory(
                            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                            true
                        )
                    )
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(MediaItem.Builder().setUri(Uri.parse(targetUrl)).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                isDashUrl -> DashMediaSource.Factory(df)
                    .createMediaSource(MediaItem.Builder().setUri(Uri.parse(targetUrl)).setMimeType(MimeTypes.APPLICATION_MPD).build())
                else -> DefaultMediaSourceFactory(df, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
                    .createMediaSource(MediaItem.Builder().setUri(Uri.parse(targetUrl)).build())
            }
        }
        val vSrc = mkSingle(url, forceHls, forceDash)
        return if (audioUrl.isNotEmpty()) {
            val aSrc = mkSingle(audioUrl, false, false)
            runCatching { MergingMediaSource(vSrc, aSrc) as MediaSource }.getOrDefault(vSrc)
        } else vSrc
    }

    fun claim(url: String, audioUrl: String): Parked? {
        val u = url.trim()
        val a = audioUrl.trim()
        val p = parked
        if (p != null && u.isNotEmpty() && p.url == u && p.audioUrl == a) {
            main.removeCallbacks(p.cleanup)
            parked = null
            releasePrewarmed()
            return p
        }
        val idx = prewarmPool.indexOfFirst { u.isNotEmpty() && it.url == u && it.audioUrl == a }
        if (idx >= 0) {
            val w = prewarmPool.removeAt(idx)
            main.removeCallbacks(w.cleanup)
            // Free remaining prewarmed players immediately so hardware decoder slots go to active playback.
            releasePrewarmed()
            if (w.exo.playerError != null || w.exo.playbackState == Player.STATE_IDLE) {
                runCatching {
                    w.exo.stop()
                    w.exo.release()
                }
                return null
            }
            return w
        }
        return null
    }

    fun releaseParked() {
        val p = parked ?: return
        parked = null
        main.removeCallbacks(p.cleanup)
        runCatching {
            p.oldView?.player = null
            p.exo.stop()
            p.exo.release()
        }
    }

    fun releasePrewarmed() {
        if (prewarmPool.isEmpty()) return
        val snapshot = prewarmPool.toList()
        prewarmPool.clear()
        for (w in snapshot) {
            main.removeCallbacks(w.cleanup)
            runCatching {
                w.exo.stop()
                w.exo.release()
            }
        }
    }
}
