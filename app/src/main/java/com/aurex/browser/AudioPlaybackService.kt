package com.aurex.browser

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.util.concurrent.Executors

internal data class AudioTrackItem(
    val uri: String,
    val title: String,
    val file: File? = null,
    val formatTag: String = "",
    val sizeBytes: Long = 0L,
    val sourceUrl: String = "",
    val artist: String = ""
)

internal data class AudioTrackMeta(
    val title: String,
    val artist: String,
    val album: String,
    val formatTag: String,
    val artBmp: Bitmap?,
    val ambientColor: Color
)

/**
 * Process-wide persistent Music Engine backed by [AudioPlaybackService] (true `mediaPlayback` Foreground Service).
 *
 * Pressing Back in [AudioPlayerActivity] closes only the UI — music keeps playing continuously in the background,
 * inside [MediaHubActivity]'s floating Now Playing bar, on Lockscreen, and in Dynamic Island / HyperOS Super Island,
 * exactly like Spotify / Apple Music / Musicolet.
 */
internal object AudioEngine {
    const val CH_AUDIO = "aurex_audio_player"
    const val NOTIF_ID = 4901
    const val ACT_SYNC = "com.aurex.browser.AUDIO_SVC_SYNC"
    const val ACT_PREV = "com.aurex.browser.AUDIO_PREV"
    const val ACT_TOGGLE = "com.aurex.browser.AUDIO_TOGGLE"
    const val ACT_NEXT = "com.aurex.browser.AUDIO_NEXT"
    const val ACT_CLOSE = "com.aurex.browser.AUDIO_CLOSE"
    const val EXTRA_EXPECT_FGS = "aurex_audio_expect_fgs"

    private val main = Handler(Looper.getMainLooper())
    private val metaExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aurex-audio-meta").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private var appCtx: Context? = null
    private var exo: ExoPlayer? = null
    private var httpKey: String = ""
    internal var mediaSession: MediaSession? = null
        private set

    val queue = mutableStateListOf<AudioTrackItem>()
    var currentIndex by mutableIntStateOf(0)
    var isPlaying by mutableStateOf(false)
    var isBuffering by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var shuffleOn by mutableStateOf(false)
    var sleepEndsAtMs by mutableLongStateOf(0L)
    var activeMeta by mutableStateOf<AudioTrackMeta?>(null)
    var errorText by mutableStateOf<String?>(null)
    var accentColorInt by mutableIntStateOf(0xFF0A84FF.toInt())

    val hasTrack: Boolean get() = queue.isNotEmpty()
    val currentTrack: AudioTrackItem? get() = queue.getOrNull(currentIndex)
    val isCurrentRemote: Boolean get() = currentTrack?.uri?.startsWith("http", true) == true

    private var tickerRunning = false
    private var lastSessionMetaKey = ""
    private var cachedFallbackArt: Bitmap? = null

    private val ticker = object : Runnable {
        override fun run() {
            val p = exo
            if (p == null || queue.isEmpty()) {
                tickerRunning = false
                return
            }
            val cur = p.currentPosition.coerceAtLeast(0L)
            val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
            positionMs = cur
            if (dur > 0L) durationMs = dur

            if (sleepEndsAtMs > 0L && System.currentTimeMillis() >= sleepEndsAtMs) {
                sleepEndsAtMs = 0L
                p.pause()
            }
            main.postDelayed(this, if (isPlaying) 300L else 900L)
        }
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    private fun stopTicker() {
        tickerRunning = false
        main.removeCallbacks(ticker)
    }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        NotifIsland.init(app)
        ensureMediaSession(app)
    }

    fun openPlayerPendingIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx.applicationContext,
        4900,
        Intent(ctx.applicationContext, AudioPlayerActivity::class.java)
            .putExtra(AudioPlayerActivity.EXTRA_FROM_NOTIF, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun ensureMediaSession(ctx: Context): MediaSession? {
        mediaSession?.let { return it }
        return runCatching {
            val ms = MediaSession(ctx.applicationContext, "AurexAudioPlayer")
            @Suppress("DEPRECATION")
            ms.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            ms.setSessionActivity(openPlayerPendingIntent(ctx))
            ms.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { main.post { resume() } }
                override fun onPause() { main.post { pause() } }
                override fun onSkipToNext() { main.post { skipNext() } }
                override fun onSkipToPrevious() { main.post { skipPrevious() } }
                override fun onSeekTo(pos: Long) { main.post { seekTo(pos) } }
                override fun onFastForward() { main.post { seekBy(10_000L) } }
                override fun onRewind() { main.post { seekBy(-10_000L) } }
                override fun onStop() { main.post { stopAndClear(ctx) } }
            })
            ms.isActive = true
            mediaSession = ms
            ms
        }.getOrNull()
    }

    private fun ensurePlayer(ctx: Context, ua: String?, cookie: String?, referer: String?): ExoPlayer {
        val key = "${ua.orEmpty()}|${cookie.orEmpty()}|${referer.orEmpty()}"
        val existing = exo
        if (existing != null && key == httpKey) return existing
        if (existing != null) {
            runCatching { existing.release() }
            exo = null
        }
        httpKey = key
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .apply {
                if (!ua.isNullOrBlank()) setUserAgent(ua)
                val hdrs = HashMap<String, String>()
                if (!cookie.isNullOrBlank()) hdrs["Cookie"] = cookie
                if (!referer.isNullOrBlank()) hdrs["Referer"] = referer
                if (hdrs.isNotEmpty()) setDefaultRequestProperties(hdrs)
            }
        val dsFactory = DefaultDataSource.Factory(ctx.applicationContext, httpFactory)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val p = ExoPlayer.Builder(ctx.applicationContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) {
                    MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, appCtx)
                }
                syncService()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    val d = p.duration
                    if (d > 0L && d != C.TIME_UNSET) durationMs = d
                    errorText = null
                    syncService()
                } else if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                    syncService()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = p.currentMediaItemIndex
                if (idx in queue.indices) {
                    currentIndex = idx
                    refreshTrackMeta(queue[idx])
                    appCtx?.let { MediaHubStore.recordPlayedUri(it, queue[idx].uri) }
                    syncService()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                isBuffering = false
                isPlaying = false
                errorText = error.localizedMessage ?: "Couldn't play this audio file"
                syncService()
            }
        })
        exo = p
        return p
    }

    fun playQueue(
        ctx: Context,
        items: List<AudioTrackItem>,
        startIdx: Int,
        shuffleStart: Boolean? = null,
        ua: String? = null,
        cookie: String? = null,
        referer: String? = null,
        accent: Int? = null
    ) {
        if (items.isEmpty()) return
        init(ctx)
        if (accent != null) accentColorInt = accent
        if (shuffleStart != null) shuffleOn = shuffleStart
        errorText = null
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, ctx)

        queue.clear()
        queue.addAll(items)
        currentIndex = startIdx.coerceIn(0, items.lastIndex)
        positionMs = 0L
        durationMs = 0L

        val p = ensurePlayer(ctx, ua, cookie, referer)
        p.setMediaItems(items.map { MediaItem.fromUri(it.uri) }, currentIndex, 0L)
        p.repeatMode = repeatMode
        p.shuffleModeEnabled = shuffleOn
        p.setPlaybackSpeed(speed)
        p.prepare()
        p.play()
        refreshTrackMeta(items[currentIndex])
        MediaHubStore.recordPlayedUri(ctx, items[currentIndex].uri)
        startTicker()
        startOrUpdateService(ctx)
    }

    fun playTrackAt(index: Int) {
        if (index !in queue.indices) return
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, appCtx)
        currentIndex = index
        errorText = null
        val p = exo ?: return
        p.seekTo(index, 0L)
        p.play()
        refreshTrackMeta(queue[index])
        appCtx?.let { MediaHubStore.recordPlayedUri(it, queue[index].uri) }
        syncService()
    }

    fun resume() {
        val p = exo ?: return
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, appCtx)
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
        p.play()
        syncService()
    }

    fun pause() {
        exo?.pause()
        syncService()
    }

    fun togglePlayPause() {
        val p = exo ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, appCtx)
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
            p.play()
        }
        syncService()
    }

    fun skipNext() {
        val p = exo ?: return
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
            p.play()
        } else if (queue.size > 1) {
            playTrackAt((currentIndex + 1) % queue.size)
        }
        syncService()
    }

    fun skipPrevious() {
        val p = exo ?: return
        if (p.currentPosition > 3_500L) {
            p.seekTo(0L)
        } else if (p.hasPreviousMediaItem()) {
            p.seekToPreviousMediaItem()
            p.play()
        } else if (queue.size > 1) {
            playTrackAt((currentIndex - 1 + queue.size) % queue.size)
        } else {
            p.seekTo(0L)
        }
        syncService()
    }

    fun seekBy(deltaMs: Long) {
        val p = exo ?: return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = (p.currentPosition + deltaMs).coerceIn(0L, dur)
        p.seekTo(target)
        positionMs = target
        syncService()
    }

    fun seekTo(posMs: Long) {
        val p = exo ?: return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = posMs.coerceIn(0L, dur)
        p.seekTo(target)
        positionMs = target
        syncService()
    }

    fun toggleShuffle(): Boolean {
        shuffleOn = !shuffleOn
        exo?.shuffleModeEnabled = shuffleOn
        return shuffleOn
    }

    fun cycleRepeatMode(): Int {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        exo?.repeatMode = repeatMode
        return repeatMode
    }

    fun updateSpeed(nextSpeed: Float) {
        val clamped = nextSpeed.coerceIn(0.25f, 3f)
        speed = clamped
        runCatching { exo?.setPlaybackSpeed(clamped) }
        syncService()
    }

    fun setSleepMinutes(mins: Int) {
        sleepEndsAtMs = if (mins <= 0) 0L else System.currentTimeMillis() + mins * 60_000L
    }

    fun stopAndClear(ctx: Context? = appCtx) {
        MediaCoordinator.releaseIfOwner(MediaOwner.AUDIO_ENGINE)
        stopTicker()
        runCatching { exo?.pause() }
        runCatching { exo?.stop() }
        runCatching { exo?.clearMediaItems() }
        runCatching { exo?.release() }
        exo = null
        httpKey = ""
        isPlaying = false
        isBuffering = false
        positionMs = 0L
        durationMs = 0L
        sleepEndsAtMs = 0L
        errorText = null
        activeMeta = null
        queue.clear()
        currentIndex = 0
        lastSessionMetaKey = ""
        runCatching { mediaSession?.isActive = false; mediaSession?.release() }
        mediaSession = null
        AudioPlaybackService.live?.stopAndDismiss()
        val c = ctx ?: appCtx
        if (c != null) {
            runCatching { c.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
        }
    }

    private fun startOrUpdateService(ctx: Context) {
        val app = ctx.applicationContext
        val intent = Intent(app, AudioPlaybackService::class.java).setAction(ACT_SYNC)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent.putExtra(EXTRA_EXPECT_FGS, true)
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
        }
    }

    internal fun syncService() {
        val svc = AudioPlaybackService.live
        if (svc != null) {
            svc.refreshNow()
        } else if (queue.isNotEmpty() && isPlaying) {
            appCtx?.let { startOrUpdateService(it) }
        }
    }

    /** Produces a crisp 1:1 square artwork bitmap so Dynamic Island / Lockscreen cards never stretch or letterbox. */
    private fun squareCrop(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0 || kotlin.math.abs(w - h) <= 4) return src
        val side = minOf(w, h)
        val x = (w - side) / 2
        val y = (h - side) / 2
        return runCatching { Bitmap.createBitmap(src, x, y, side, side) }.getOrDefault(src)
    }

    /** Crisp 512x512 full-bleed Aurex Player emblem used whenever a song has no embedded album art. */
    internal fun fallbackArtwork(ctx: Context): Bitmap? {
        cachedFallbackArt?.takeIf { !it.isRecycled }?.let { return it }
        val bmp = runCatching {
            val sz = 512
            val out = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(out)
            ContextCompat.getDrawable(ctx, R.drawable.ic_media_launcher_background)?.apply {
                setBounds(0, 0, sz, sz)
                draw(canvas)
            }
            ContextCompat.getDrawable(ctx, R.drawable.ic_media_launcher_foreground)?.apply {
                setBounds(0, 0, sz, sz)
                draw(canvas)
            }
            out
        }.getOrNull() ?: runCatching {
            BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_media_player_logo)
        }.getOrNull()
        cachedFallbackArt = bmp
        return bmp
    }

    private var cachedRawArtId: Int = 0
    private var cachedSquareArt: Bitmap? = null

    internal fun activeArtwork(ctx: Context): Bitmap? {
        val raw = activeMeta?.artBmp?.takeIf { !it.isRecycled } ?: return fallbackArtwork(ctx)
        val id = System.identityHashCode(raw)
        val existing = cachedSquareArt
        if (id == cachedRawArtId && existing != null && !existing.isRecycled) return existing
        val cropped = squareCrop(raw)
        cachedRawArtId = id
        cachedSquareArt = cropped
        return cropped
    }

    internal fun syncMediaSessionMetadata(ctx: Context) {
        val item = currentTrack ?: return
        val ms = ensureMediaSession(ctx) ?: return
        val meta = activeMeta
        val title = meta?.title?.ifBlank { item.title } ?: item.title
        val artist = meta?.artist.orEmpty().ifBlank { "Aurex Player" }
        val album = meta?.album.orEmpty().ifBlank { "Aurex Player" }
        val art = activeArtwork(ctx)
        val p = exo
        val playing = p?.isPlaying == true || isPlaying
        val buffering = isBuffering
        val pos = p?.currentPosition?.coerceAtLeast(0L) ?: positionMs
        val dur = p?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
        val safeDur = if (dur > 0L) dur else -1L
        runCatching {
            ms.setSessionActivity(openPlayerPendingIntent(ctx))
            val mKey = "$title|$artist|$album|$safeDur|${currentIndex}|${queue.size}|${System.identityHashCode(art)}"
            if (mKey != lastSessionMetaKey) {
                lastSessionMetaKey = mKey
                ms.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, safeDur)
                        .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, (currentIndex + 1).toLong())
                        .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, queue.size.toLong())
                        .apply {
                            art?.let { bmp ->
                                putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bmp)
                                putBitmap(MediaMetadata.METADATA_KEY_ART, bmp)
                                putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, bmp)
                            }
                        }
                        .build()
                )
            }
            val pbState = when {
                buffering && playing -> PlaybackState.STATE_BUFFERING
                playing -> PlaybackState.STATE_PLAYING
                else -> PlaybackState.STATE_PAUSED
            }
            ms.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(
                        pbState,
                        pos,
                        if (playing) speed else 0f,
                        android.os.SystemClock.elapsedRealtime()
                    )
                    .build()
            )
        }
    }

    // ── Metadata & Artwork Extraction (off main thread) ──────────────────────

    private fun fallbackArtistOf(item: AudioTrackItem): String {
        if (item.artist.isNotBlank()) return item.artist
        if (item.sourceUrl.startsWith("http", true)) {
            val h = hostOf(item.sourceUrl).removePrefix("www.").removePrefix("m.")
            if (h.isNotBlank()) return if (YtDlpEngine.isYoutubeUrl(item.sourceUrl)) "YouTube Audio" else h
        }
        if (item.file != null || item.uri.startsWith("file:", true) || item.uri.startsWith("content:", true)) {
            return "Local Audio"
        }
        return hostOf(item.uri).removePrefix("www.").removePrefix("m.").ifBlank { "Audio Stream" }
    }

    internal fun buildFormatPill(ext: String, bitrateBps: Int, sizeBytes: Long): String {
        val parts = ArrayList<String>(3)
        if (ext.isNotBlank()) parts.add(ext)
        if (bitrateBps >= 8_000) parts.add("${bitrateBps / 1000} kbps")
        if (sizeBytes > 0L) parts.add(formatBytes(sizeBytes))
        return parts.joinToString(" · ")
    }

    private fun refreshTrackMeta(item: AudioTrackItem) {
        val fallbackMeta = AudioTrackMeta(
            title = item.title,
            artist = fallbackArtistOf(item),
            album = "",
            formatTag = buildFormatPill(item.formatTag, 0, item.sizeBytes),
            artBmp = null,
            ambientColor = Color(0xFF1F273B)
        )
        activeMeta = fallbackMeta
        val ctx = appCtx ?: return
        runCatching {
            metaExec.execute {
                val meta = extractMeta(ctx, item)
                main.post {
                    if (queue.getOrNull(currentIndex)?.uri == item.uri) {
                        activeMeta = meta
                        syncService()
                    }
                }
            }
        }
    }

    private fun extractMeta(ctx: Context, item: AudioTrackItem): AudioTrackMeta {
        var title = item.title
        var artist = item.artist
        var album = ""
        var bitrate = 0
        var bmp: Bitmap? = null
        val r = MediaMetadataRetriever()
        try {
            if (item.file != null && item.file.isFile) {
                r.setDataSource(item.file.absolutePath)
            } else if (item.uri.startsWith("content:", true)) {
                r.setDataSource(ctx, Uri.parse(item.uri))
            }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotBlank() }?.let { artist = it }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotBlank() }?.let { album = it }
            bitrate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val pic = r.embeddedPicture
            if (pic != null && pic.isNotEmpty()) {
                bmp = decodeBoundedBitmap(pic, 512)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { r.release() }
        }
        if (bmp == null) {
            bmp = loadFallbackThumb(ctx, item)
        }
        val amb = extractAudioAmbientColor(bmp, Color(accentColorInt))
        val cleanArtist = artist.ifBlank { album.ifBlank { fallbackArtistOf(item) } }
        return AudioTrackMeta(
            title = title,
            artist = cleanArtist,
            album = album,
            formatTag = buildFormatPill(item.formatTag, bitrate, item.sizeBytes),
            artBmp = bmp,
            ambientColor = amb
        )
    }

    private fun loadFallbackThumb(ctx: Context, item: AudioTrackItem): Bitmap? {
        val srcUrl = item.sourceUrl.takeIf { it.startsWith("http", true) }
            ?: item.uri.takeIf { it.startsWith("http", true) }
            ?: return null
        val ytId = YtThumb.idOf(srcUrl)
        if (ytId != null) {
            val cached = File(File(ctx.cacheDir, "thumbs"), "yt_$ytId.jpg")
            if (cached.isFile && cached.length() > 0L) {
                runCatching { BitmapFactory.decodeFile(cached.absolutePath) }.getOrNull()?.let { return it }
            }
            val downloaded = runCatching { YtThumb.download(ytId) }.getOrNull()
            if (downloaded != null) {
                runCatching {
                    val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
                    File(dir, "yt_$ytId.jpg").outputStream().use { out ->
                        downloaded.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    }
                }
                return downloaded
            }
        }
        return runCatching { NotifArt.loadThumbSync(ctx, srcUrl) }.getOrNull()
    }
}

/**
 * Dedicated `mediaPlayback` Foreground Service for Media Player Audio:
 *  - Keeps music playing cleanly in the background even after Back / Home / Screen Off.
 *  - Powers Android MediaStyle Controls, Lockscreen Artwork, and Dynamic Island / HyperOS Super Island.
 *  - Handles headset/Bluetooth unplug (`ACTION_AUDIO_BECOMING_NOISY`) and WakeLock lifecycle cleanly.
 */
class AudioPlaybackService : Service() {
    companion object {
        @Volatile var live: AudioPlaybackService? = null
        private const val WAKE_TAG = "Aurex:AudioPlayback"
        private const val WIFI_TAG = "Aurex:AudioWifi"
        private const val WAKE_TIMEOUT_MS = 4 * 3_600_000L
        private const val PAUSE_SETTLE_MS = 6_000L
    }

    private val ui = Handler(Looper.getMainLooper())
    private var fgActive = false
    @Volatile private var startGen: Long = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var noisyRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && AudioEngine.isPlaying) {
                AudioEngine.pause()
            }
        }
    }

    private val pauseSettleRun = Runnable {
        if (!AudioEngine.isPlaying) {
            releaseLocks()
            if (fgActive) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_DETACH)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(false)
                    }
                }
                fgActive = false
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        AudioEngine.init(applicationContext)
        ensureChannel()
        registerNoisyGuard()
    }

    private fun buildMinimalFgsNotification(): Notification {
        ensureChannel()
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, AudioEngine.CH_AUDIO)
        else @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        return b.setSmallIcon(R.drawable.ic_stat_aurex)
            .setContentTitle("Aurex Player")
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val expectFgs = intent?.getBooleanExtra(AudioEngine.EXTRA_EXPECT_FGS, false) == true
        when (intent?.action) {
            AudioEngine.ACT_PREV -> {
                if (expectFgs && !fgActive) promoteForeground(buildNotification() ?: buildMinimalFgsNotification())
                AudioEngine.skipPrevious()
                refreshNow()
                return START_NOT_STICKY
            }
            AudioEngine.ACT_TOGGLE -> {
                if (expectFgs && !fgActive) promoteForeground(buildNotification() ?: buildMinimalFgsNotification())
                AudioEngine.togglePlayPause()
                refreshNow()
                return START_NOT_STICKY
            }
            AudioEngine.ACT_NEXT -> {
                if (expectFgs && !fgActive) promoteForeground(buildNotification() ?: buildMinimalFgsNotification())
                AudioEngine.skipNext()
                refreshNow()
                return START_NOT_STICKY
            }
            AudioEngine.ACT_CLOSE -> {
                if (expectFgs && !fgActive) promoteForeground(buildMinimalFgsNotification())
                AudioEngine.stopAndClear(applicationContext)
                stopAndDismiss()
                return START_NOT_STICKY
            }
        }
        if (!AudioEngine.hasTrack) {
            if (expectFgs && !fgActive) promoteForeground(buildMinimalFgsNotification())
            stopAndDismiss()
            return START_NOT_STICKY
        }
        startGen++
        // Satisfy Android 12-16 startForegroundService() 5-second contract synchronously even while buffering!
        if (expectFgs || !fgActive) {
            AudioEngine.syncMediaSessionMetadata(this)
            promoteForeground(buildNotification() ?: buildMinimalFgsNotification())
        }
        refreshNow()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!AudioEngine.isPlaying) {
            AudioEngine.stopAndClear(applicationContext)
            stopAndDismiss()
        }
    }

    override fun onDestroy() {
        if (live === this) live = null
        ui.removeCallbacksAndMessages(null)
        unregisterNoisyGuard()
        releaseLocks()
        super.onDestroy()
    }

    fun stopAndDismiss() {
        val gen = startGen
        val run = {
            if (startGen == gen) {
                ui.removeCallbacks(pauseSettleRun)
                releaseLocks()
                if (fgActive) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        } else {
                            @Suppress("DEPRECATION")
                            stopForeground(true)
                        }
                    }
                    fgActive = false
                }
                runCatching { getSystemService(NotificationManager::class.java)?.cancel(AudioEngine.NOTIF_ID) }
                stopSelf()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else ui.post(run)
    }

    fun refreshNow() {
        ui.post {
            if (!AudioEngine.hasTrack) {
                stopAndDismiss()
                return@post
            }
            AudioEngine.syncMediaSessionMetadata(this)
            val notif = buildNotification() ?: return@post
            val playing = AudioEngine.isPlaying
            if (playing) {
                ui.removeCallbacks(pauseSettleRun)
                acquireLocks()
                promoteForeground(notif)
            } else {
                ui.removeCallbacks(pauseSettleRun)
                ui.postDelayed(pauseSettleRun, PAUSE_SETTLE_MS)
                postNotif(notif)
            }
        }
    }

    private fun promoteForeground(notif: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(AudioEngine.NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(AudioEngine.NOTIF_ID, notif)
            }
            fgActive = true
        }.onFailure {
            postNotif(notif)
        }
    }

    private fun postNotif(notif: Notification) {
        val canPost = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (canPost) {
            runCatching { getSystemService(NotificationManager::class.java)?.notify(AudioEngine.NOTIF_ID, notif) }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(AudioEngine.CH_AUDIO) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(AudioEngine.CH_AUDIO, "Aurex Player", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
        }
    }

    private fun svcPi(action: String, reqCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            reqCode,
            Intent(this, AudioPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification? {
        val item = AudioEngine.currentTrack ?: return null
        val meta = AudioEngine.activeMeta
        val title = meta?.title?.ifBlank { item.title } ?: item.title
        val artist = meta?.artist.orEmpty().ifBlank { "Aurex Player" }
        val playing = AudioEngine.isPlaying
        val art = AudioEngine.activeArtwork(this)
        val tintColor = meta?.ambientColor?.let {
            android.graphics.Color.argb(
                255,
                (it.red * 255f).toInt().coerceIn(0, 255),
                (it.green * 255f).toInt().coerceIn(0, 255),
                (it.blue * 255f).toInt().coerceIn(0, 255)
            )
        } ?: AudioEngine.accentColorInt
        val openPi = AudioEngine.openPlayerPendingIntent(this)

        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, AudioEngine.CH_AUDIO)
        else @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)

        b.setSmallIcon(R.drawable.ic_stat_aurex)
            .setColor(tintColor)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(if (AudioEngine.queue.size > 1) "${AudioEngine.currentIndex + 1}/${AudioEngine.queue.size}" else null)
            .setContentIntent(openPi)
            .setDeleteIntent(svcPi(AudioEngine.ACT_CLOSE, 4904))
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)

        if (art != null) b.setLargeIcon(art)

        b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_media_prev),
                AppLang.translate("Previous"),
                svcPi(AudioEngine.ACT_PREV, 4901)
            ).build()
        )
        b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                AppLang.translate(if (playing) "Pause" else "Play"),
                svcPi(AudioEngine.ACT_TOGGLE, 4902)
            ).build()
        )
        b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_pip_next),
                AppLang.translate("Next"),
                svcPi(AudioEngine.ACT_NEXT, 4903)
            ).build()
        )
        b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_notif_close),
                AppLang.translate("Close"),
                svcPi(AudioEngine.ACT_CLOSE, 4905)
            ).build()
        )

        // Pure native MediaStyle + active MediaSession: unlocks full native OS Music Dynamic Island
        // (HyperOS Super Island waveform + controls, ColorOS Fluid Cloud, OxygenOS Live Alerts,
        // Samsung One UI Now Bar, OriginOS Atomic Island, and Stock Android 13-16 Media Player)!
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        AudioEngine.mediaSession?.sessionToken?.let { style.setMediaSession(it) }
        b.setStyle(style)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            b.setColorized(true)
        }

        return b.build()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null && wakeLock?.isHeld != true) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
                    setReferenceCounted(false)
                    acquire(WAKE_TIMEOUT_MS)
                }
            }
        }
        if (AudioEngine.isCurrentRemote) {
            runCatching {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                if (wm != null && wifiLock?.isHeld != true) {
                    @Suppress("DEPRECATION")
                    val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    wifiLock = wm.createWifiLock(mode, WIFI_TAG).apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun registerNoisyGuard() {
        if (noisyRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyRegistered = true
        }
    }

    private fun unregisterNoisyGuard() {
        if (!noisyRegistered) return
        noisyRegistered = false
        runCatching { unregisterReceiver(noisyReceiver) }
    }
}
