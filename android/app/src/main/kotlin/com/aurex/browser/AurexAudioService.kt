package com.aurex.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class AudioQueueTrack(
    val uri: String,
    val title: String,
    val artist: String = "",
    val ua: String = "",
    val referer: String = "",
    val origin: String = "",
    val cookie: String = "",
    val isHls: Boolean = false,
    val isDash: Boolean = false
)

@OptIn(UnstableApi::class)
object AurexAudioEngine {
    const val CH_AUDIO = "aurex_audio_player"
    const val NOTIF_ID = 4901
    const val ACT_PREV = "com.aurex.browser.AUDIO_PREV"
    const val ACT_TOGGLE = "com.aurex.browser.AUDIO_TOGGLE"
    const val ACT_NEXT = "com.aurex.browser.AUDIO_NEXT"
    const val ACT_CLOSE = "com.aurex.browser.AUDIO_CLOSE"

    private val main = Handler(Looper.getMainLooper())
    private val artGen = AtomicInteger(0)
    private var appCtx: Context? = null
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private val queue = ArrayList<AudioQueueTrack>()
    private var cachedQueuePayload: List<Map<String, String>> = emptyList()
    private var currentIdx = 0
    private var shuffleOn = false
    private var repeatMode = Player.REPEAT_MODE_OFF
    private var speed = 1.0f
    private var eqPreset = 0
    private var sleepEndMs = 0L
    private var sleepEndOfTrack = false
    private var active = false
    private var tickScheduled = false
    private var currentArt: Bitmap? = null
    private var lastErrorMessage: String = ""
    private var lastErrorExpired: Boolean = false
    private var lastErrorUri: String = ""
    @Volatile private var channelReady: Boolean = false
    @Volatile var onStateChanged: ((Map<String, Any?>) -> Unit)? = null

    private fun clearError() {
        lastErrorMessage = ""
        lastErrorExpired = false
        lastErrorUri = ""
    }

    private fun findHttpStatusCode(t: Throwable?): Int {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is HttpDataSource.InvalidResponseCodeException) return cur.responseCode
            cur = cur.cause
            depth++
        }
        return 0
    }

    private fun audioErrorPolicy(): LoadErrorHandlingPolicy =
        object : DefaultLoadErrorHandlingPolicy(2) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val ex = loadErrorInfo.exception
                if (ex is HttpDataSource.InvalidResponseCodeException) {
                    return when (ex.responseCode) {
                        408, 429, 500, 502, 503, 504 -> if (loadErrorInfo.errorCount == 1) 200L else 500L
                        else -> C.TIME_UNSET
                    }
                }
                if (ex is DataSourceException && ex.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
                    return C.TIME_UNSET
                }
                if (ex is ParserException || ex is FileNotFoundException) return C.TIME_UNSET
                return if (loadErrorInfo.errorCount == 1) 200L else 500L
            }
        }

    private fun isNativeYtUa(ua: String): Boolean {
        val low = ua.lowercase(Locale.US)
        return low.contains("com.google.android.apps.youtube") ||
            low.contains("com.google.ios.youtube") ||
            low.contains("com.google.android.youtube")
    }

    private fun originFromReferer(referer: String): String {
        val u = runCatching { Uri.parse(referer.trim()) }.getOrNull() ?: return ""
        val scheme = u.scheme?.lowercase(Locale.US).orEmpty()
        val host = u.host.orEmpty()
        if ((scheme != "http" && scheme != "https") || host.isEmpty()) return ""
        val port = u.port
        val defaultPort = port <= 0 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (defaultPort) "$scheme://$host" else "$scheme://$host:$port"
    }

    private fun buildTrackMediaSource(ctx: Context, tr: AudioQueueTrack): MediaSource {
        val u = tr.uri.trim()
        val parsedUri = if (u.startsWith("/")) Uri.fromFile(File(u)) else Uri.parse(u)
        val isHttp = u.startsWith("http://", true) || u.startsWith("https://", true)
        val extractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
        if (!isHttp) {
            val localDf = DefaultDataSource.Factory(ctx)
            return DefaultMediaSourceFactory(localDf, extractors)
                .createMediaSource(MediaItem.Builder().setUri(parsedUri).build())
        }
        val headers = HashMap<String, String>(6)
        val isGv = u.contains("googlevideo.com", ignoreCase = true)
        val dropRef = isGv && isNativeYtUa(tr.ua)
        if (tr.ua.isNotBlank()) headers["User-Agent"] = tr.ua
        if (tr.referer.isNotBlank() && !dropRef) headers["Referer"] = tr.referer
        if (!isGv && !dropRef) {
            val effOrigin = tr.origin.trim().takeIf { it.startsWith("http", true) }
                ?: if (tr.referer.isNotBlank()) originFromReferer(tr.referer) else ""
            if (effOrigin.isNotEmpty()) headers["Origin"] = effOrigin
        }
        if (tr.cookie.isNotBlank() && !isGv) headers["Cookie"] = tr.cookie
        val httpFactory = OkHttpStreamDataSource.Factory(headers, headers["User-Agent"])
        val df = DefaultDataSource.Factory(ctx, httpFactory)
        val errPolicy = audioErrorPolicy()
        val low = u.lowercase(Locale.US)
        val isHls = tr.isHls || low.contains(".m3u8") || low.contains("format=m3u8") || low.contains("mpegurl")
        val isDash = tr.isDash || low.contains(".mpd") || low.contains("format=mpd") || low.contains("dash+xml")
        return when {
            isHls -> HlsMediaSource.Factory(df)
                .setExtractorFactory(
                    DefaultHlsExtractorFactory(
                        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                            DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
                        true
                    )
                )
                .setLoadErrorHandlingPolicy(errPolicy)
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.Builder().setUri(parsedUri).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            isDash -> DashMediaSource.Factory(df)
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(MediaItem.Builder().setUri(parsedUri).setMimeType(MimeTypes.APPLICATION_MPD).build())
            else -> DefaultMediaSourceFactory(df, extractors)
                .setLoadErrorHandlingPolicy(errPolicy)
                .createMediaSource(MediaItem.Builder().setUri(parsedUri).build())
        }
    }

    private fun rebuildQueuePayload() { cachedQueuePayload = queue.map { mapOf("uri" to it.uri, "title" to it.title, "artist" to it.artist) } }
    private fun syncTicker() {
        val isBuf = player?.playbackState == Player.STATE_BUFFERING
        val shouldTick = active && (player?.isPlaying == true || isBuf || sleepEndMs > 0L)
        if (shouldTick && !tickScheduled) { tickScheduled = true; main.postDelayed(tickRunnable, if (player?.isPlaying == true || isBuf) 500L else 1000L) }
        else if (!shouldTick && tickScheduled) { tickScheduled = false; main.removeCallbacks(tickRunnable) }
    }
    private val tickRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false; if (!active) return
            if (sleepEndMs > 0L && System.currentTimeMillis() >= sleepEndMs) { sleepEndMs = 0L; player?.pause(); syncNotif() }
            emitState(); syncTicker()
        }
    }
    internal fun ensureChannel(ctx: Context) {
        if (channelReady) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CH_AUDIO) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_AUDIO, "Aurex Audio Player", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
        channelReady = true
    }
    private fun ensurePlayer(ctx: Context): ExoPlayer {
        appCtx = ctx.applicationContext; player?.let { return it }
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
            .setBufferDurationsMs(15_000, 50_000, 250, 600)
            .setBackBuffer(10_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val exo = ExoPlayer.Builder(ctx.applicationContext)
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { syncNotif(); emitState(); syncTicker() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (sleepEndOfTrack && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) { sleepEndOfTrack = false; exo.pause() }
                currentIdx = exo.currentMediaItemIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
                clearError()
                loadCurrentArtworkAsync(); syncNotif(); emitState()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    clearError()
                    applyEqPreset(eqPreset)
                }
                if (playbackState == Player.STATE_ENDED) {
                    if (sleepEndOfTrack) sleepEndOfTrack = false
                    syncNotif()
                }
                emitState(); syncTicker()
            }
            override fun onPlayerError(error: PlaybackException) {
                val httpCode = findHttpStatusCode(error)
                val expired = httpCode == 401 || httpCode == 403 || httpCode == 404 || httpCode == 410 || httpCode == 416
                val rootCause = generateSequence<Throwable>(error.cause) { it.cause }.lastOrNull()
                val rootMsg = rootCause?.let { " · ${it.javaClass.simpleName}: ${it.message ?: ""}" }.orEmpty()
                lastErrorMessage = "${error.errorCodeName}${if (httpCode > 0) " · HTTP $httpCode" else ""}$rootMsg".take(160)
                lastErrorExpired = expired
                lastErrorUri = queue.getOrNull(currentIdx)?.uri.orEmpty()
                AurexCrashVault.recordMediaError("AudioPlayer", error.errorCodeName, lastErrorMessage)
                syncNotif()
                emitState()
                syncTicker()
            }
        })
        player = exo
        ensureHubRegistered()
        return exo
    }
    private val hubBackend = object : MediaBackend {
        override val sourceType: MediaSourceType = MediaSourceType.AUDIO
        override fun play() { this@AurexAudioEngine.play() }
        override fun pause() { this@AurexAudioEngine.pause() }
        override fun toggle() { togglePlayPause() }
        override fun next() { this@AurexAudioEngine.next() }
        override fun prev() { previous() }
        override fun seekTo(posMs: Long) { this@AurexAudioEngine.seekTo(posMs) }
        override fun stop() { stopAndRelease() }
    }
    private fun ensureHubRegistered() { AurexCentralMediaHub.registerBackend(hubBackend) }
    fun isActive(): Boolean = active
    fun play() { val p = player ?: return; if (!p.isPlaying) p.play(); syncNotif(); emitState(); syncTicker() }
    fun pause() { val p = player ?: return; if (p.isPlaying) p.pause(); syncNotif(); emitState(); syncTicker() }
    fun playQueue(ctx: Context, tracks: List<AudioQueueTrack>, startIndex: Int, shuffle: Boolean, startPositionMs: Long = 0L) {
        if (tracks.isEmpty()) return
        val app = ctx.applicationContext
        val exo = ensurePlayer(app); queue.clear(); queue.addAll(tracks); rebuildQueuePayload()
        currentIdx = startIndex.coerceIn(0, queue.lastIndex); shuffleOn = shuffle; active = true
        clearError()
        val sources = queue.map { buildTrackMediaSource(app, it) }
        exo.setMediaSources(sources, currentIdx, startPositionMs.coerceAtLeast(0L))
        exo.shuffleModeEnabled = shuffleOn; exo.repeatMode = repeatMode; exo.playbackParameters = PlaybackParameters(speed)
        exo.prepare(); exo.playWhenReady = true
        loadCurrentArtworkAsync(); syncNotif(); emitState(); syncTicker()
    }
    fun togglePlayPause() { val p = player ?: return; if (p.isPlaying) p.pause() else p.play(); syncNotif(); emitState(); syncTicker() }
    fun next() { val p = player ?: return; clearError(); if (p.hasNextMediaItem()) p.seekToNextMediaItem() else if (queue.isNotEmpty()) p.seekTo(0, 0L); p.play(); syncNotif(); emitState() }
    fun previous() { val p = player ?: return; clearError(); if (p.currentPosition > 3500L) p.seekTo(0L) else if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem() else p.seekTo(0L); syncNotif(); emitState() }
    fun seekTo(posMs: Long) { player?.seekTo(posMs.coerceAtLeast(0L)); syncNotif(); emitState() }
    fun jumpToIndex(idx: Int) { val p = player ?: return; if (idx !in queue.indices) return; clearError(); currentIdx = idx; p.seekTo(idx, 0L); p.play(); loadCurrentArtworkAsync(); syncNotif(); emitState() }
    fun removeFromQueue(idx: Int) {
        val p = player ?: return; if (idx !in queue.indices) return
        if (queue.size <= 1) { stopAndRelease(); return }
        queue.removeAt(idx); rebuildQueuePayload(); p.removeMediaItem(idx); currentIdx = p.currentMediaItemIndex.coerceIn(0, queue.lastIndex); syncNotif(); emitState()
    }
    fun toggleShuffle() { shuffleOn = !shuffleOn; player?.shuffleModeEnabled = shuffleOn; emitState() }
    fun cycleRepeat() { repeatMode = when (repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }; player?.repeatMode = repeatMode; emitState() }
    fun setSpeed(nextSpeed: Float) { speed = nextSpeed.coerceIn(0.5f, 2.5f); player?.playbackParameters = PlaybackParameters(speed); emitState() }
    fun setSleepTimer(minutes: Int, endOfTrack: Boolean) { sleepEndOfTrack = endOfTrack; sleepEndMs = if (!endOfTrack && minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L; emitState(); syncTicker() }
    fun setEqPreset(preset: Int) { eqPreset = preset.coerceIn(0, 3); applyEqPreset(eqPreset); emitState() }
    private fun applyEqPreset(preset: Int) {
        val sid = player?.audioSessionId ?: return; if (sid == C.AUDIO_SESSION_ID_UNSET || sid == 0) return
        runCatching {
            if (equalizer == null) equalizer = Equalizer(0, sid)
            if (bassBoost == null) bassBoost = BassBoost(0, sid)
            val eq = equalizer ?: return@runCatching; val bb = bassBoost ?: return@runCatching
            eq.enabled = preset != 0; bb.enabled = preset == 1 || preset == 3
            val bands = eq.numberOfBands.toInt().coerceAtLeast(1); val minLvl = eq.bandLevelRange[0].toInt(); val maxLvl = eq.bandLevelRange[1].toInt()
            for (b in 0 until bands) {
                val frac = if (bands == 1) 0.5f else b.toFloat() / (bands - 1)
                val t = when (preset) { 1 -> if (frac < 0.35f) 500 else if (frac > 0.7f) 150 else 0; 2 -> if (frac in 0.25f..0.75f) 420 else -180; 3 -> if (frac < 0.3f || frac > 0.75f) 380 else 120; else -> 0 }
                eq.setBandLevel(b.toShort(), t.coerceIn(minLvl, maxLvl).toShort())
            }
            if (bb.strengthSupported) bb.setStrength(if (preset == 1) 700.toShort() else if (preset == 3) 400.toShort() else 0.toShort())
        }
    }
    private fun decodeSampledArtwork(bytes: ByteArray, maxDim: Int = 256): Bitmap? {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, b)
        var s = 1; val m = maxOf(b.outWidth, b.outHeight); while (m / (s * 2) >= maxDim) s *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })
    }
    private fun loadCurrentArtworkAsync() {
        val ctx = appCtx ?: return; val uriStr = queue.getOrNull(currentIdx)?.uri ?: return; val gen = artGen.incrementAndGet()
        Thread({
            val bmp = runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    if (uriStr.startsWith("content://")) mmr.setDataSource(ctx, Uri.parse(uriStr)) else if (uriStr.startsWith("/")) mmr.setDataSource(uriStr) else return@runCatching null
                    mmr.embeddedPicture?.let { decodeSampledArtwork(it, 256) }
                } finally { runCatching { mmr.release() } }
            }.getOrNull()
            main.post {
                if (gen != artGen.get() || !active) return@post
                // Never manually recycle() bitmaps on Android 10+ — NotificationManager/MediaSession Binder parcels them asynchronously
                currentArt = bmp
                syncNotif()
            }
        }, "aurex-audio-art").apply { isDaemon = true; start() }
    }
    fun stopAndRelease() {
        active = false; tickScheduled = false; artGen.incrementAndGet(); sleepEndMs = 0L; sleepEndOfTrack = false; main.removeCallbacks(tickRunnable)
        clearError()
        runCatching { equalizer?.release() }; runCatching { bassBoost?.release() }; equalizer = null; bassBoost = null
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        queue.clear(); cachedQueuePayload = emptyList(); currentIdx = 0
        currentArt = null
        appCtx?.let { ctx ->
            AurexCentralMediaHub.stopSource(ctx, MediaSourceType.AUDIO)
            runCatching { ctx.stopService(Intent(ctx, AurexAudioService::class.java)) }
            runCatching { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID) }
        }
        emitState()
    }
    fun currentTitle(): String = queue.getOrNull(currentIdx)?.title.orEmpty().ifBlank { "Aurex Audio" }
    fun currentArtist(): String = queue.getOrNull(currentIdx)?.artist.orEmpty().ifBlank { "Aurex Player" }
    fun isPlaying(): Boolean = player?.isPlaying == true
    fun artwork(): Bitmap? = currentArt?.takeIf { !it.isRecycled }
    fun snapshotState(): Map<String, Any?> {
        val p = player; val tr = queue.getOrNull(currentIdx)
        val rem = if (sleepEndMs > 0L) ((sleepEndMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L) else 0L
        val isBuf = active && p?.playbackState == Player.STATE_BUFFERING
        return mapOf(
            "active" to active,
            "playing" to (p?.isPlaying == true),
            "buffering" to isBuf,
            "title" to (tr?.title ?: ""),
            "artist" to (tr?.artist ?: ""),
            "uri" to (tr?.uri ?: ""),
            "index" to currentIdx,
            "positionMs" to (p?.currentPosition?.coerceAtLeast(0L) ?: 0L),
            "durationMs" to (p?.duration?.coerceAtLeast(0L) ?: 0L),
            "shuffle" to shuffleOn,
            "repeatMode" to repeatMode,
            "speed" to speed.toDouble(),
            "eqPreset" to eqPreset,
            "sleepRemainingSec" to rem,
            "sleepEndOfTrack" to sleepEndOfTrack,
            "errorMessage" to lastErrorMessage,
            "errorExpired" to lastErrorExpired,
            "errorUri" to lastErrorUri,
            "queue" to cachedQueuePayload
        )
    }
    private fun emitState() { val snap = snapshotState(); main.post { onStateChanged?.invoke(snap) } }
    private fun syncNotif() {
        val ctx = appCtx ?: return
        if (!active) {
            AurexCentralMediaHub.stopSource(ctx, MediaSourceType.AUDIO)
            runCatching { ctx.stopService(Intent(ctx, AurexAudioService::class.java)) }
            return
        }
        ensureHubRegistered()
        val p = player
        val tr = queue.getOrNull(currentIdx)
        val posMs = p?.currentPosition?.coerceAtLeast(0L) ?: -1L
        val durMs = p?.duration?.takeIf { it > 0L } ?: -1L
        val effPlaying = p?.isPlaying == true || (p?.playWhenReady == true && p.playbackState == Player.STATE_BUFFERING)
        AurexCentralMediaHub.updateFromSource(
            ctx = ctx,
            sourceType = MediaSourceType.AUDIO,
            sourceId = tr?.uri.orEmpty(),
            title = currentTitle(),
            artist = currentArtist(),
            artBitmap = artwork(),
            isPlaying = effPlaying,
            positionMs = posMs,
            durationMs = durMs,
            rate = speed,
            canNext = queue.size > 1,
            canPrev = true,
            isVideo = false,
            isPrivate = false,
            showNotification = true,
            keepAliveWhenPaused = true
        )
    }
}

/**
 * Legacy forwarding stub kept for manifest compatibility. All media FGS + MediaSession
 * ownership is centralized in [AurexCentralMediaHub] + [AurexBackgroundMediaService].
 */
class AurexAudioService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AurexAudioEngine.ensureChannel(this)
        val minimal = Notification.Builder(this, AurexAudioEngine.CH_AUDIO)
            .setSmallIcon(R.drawable.ic_stat_aurex)
            .setContentTitle(AurexAudioEngine.currentTitle())
            .setContentText(AurexAudioEngine.currentArtist())
            .setOnlyAlertOnce(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(AurexAudioEngine.NOTIF_ID, minimal, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(AurexAudioEngine.NOTIF_ID, minimal)
            }
        }
        when (intent?.action) {
            AurexAudioEngine.ACT_PREV -> AurexCentralMediaHub.dispatchCommand(applicationContext, "prev")
            AurexAudioEngine.ACT_TOGGLE -> AurexCentralMediaHub.dispatchCommand(applicationContext, "toggle")
            AurexAudioEngine.ACT_NEXT -> AurexCentralMediaHub.dispatchCommand(applicationContext, "next")
            AurexAudioEngine.ACT_CLOSE -> AurexCentralMediaHub.dispatchCommand(applicationContext, "stop")
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf(startId)
        return START_NOT_STICKY
    }

}
