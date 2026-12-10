package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.concurrent.Executors

internal data class ReclaimedLocalVideo(
    val player: ExoPlayer,
    val url: String,
    val pageUrl: String?,
    val title: String,
    val isLocal: Boolean,
    val isPrivate: Boolean,
    val posKey: String,
    val contentSize: Long,
    val queueUris: List<String>,
    val queueTitles: List<String>,
    val queueSizes: LongArray,
    val queueIndex: Int
)

/**
 * Holds a live [ExoPlayer] handed off from [PlayerActivity] so Aurex Player videos
 * render inside Aurex Browser / Aurex Player's in-app floating PiP and Audio-Only Pill seamlessly
 * with exact position preservation and zero-flicker silent handoff from External System PiP.
 */
internal object LocalVideoPip {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aurex-vpip-thumb").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    var player: ExoPlayer? = null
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
    var pageUrl by mutableStateOf<String?>(null)
        private set
    var isLocal by mutableStateOf(true)
        private set
    var isPrivate by mutableStateOf(false)
        private set
    var aspectRatio by mutableFloatStateOf(16f / 9f)
        private set
    var thumbBmp by mutableStateOf<Bitmap?>(null)
        private set
    var queueUris: List<String> = emptyList()
        private set
    var queueTitles: List<String> = emptyList()
        private set
    var queueSizes: LongArray = LongArray(0)
        private set
    var queueIndex by mutableIntStateOf(0)
        private set
    @Volatile var posKey: String = ""
        private set
    @Volatile var contentSize: Long = 0L
        private set

    /** Last known physical screen-space bounds of the floating PiP (External OR Internal). */
    @Volatile var savedScreenRect: Rect? = null
        private set
    @Volatile var savedWidthDp: Float = 0f
        private set
    @Volatile var savedDockedRight: Boolean = true
        private set
    @Volatile var savedStashedSide: Int = 0
        private set
    /** Increments whenever preserved bounds are updated so MainActivity refreshes `sourceRectHint`. */
    var rectVersion by mutableIntStateOf(0)
        private set
    /** Increments on every [attach] so [LocalVideoPipOverlay] always reads fresh preserved bounds & silentAdopt. */
    var attachToken by mutableIntStateOf(0)
        private set
    /** True while transitioning from Internal PiP -> fullscreen [PlayerActivity]; blocks MainActivity auto-PiP! */
    @Volatile var expandingToFull: Boolean = false
        private set
    /** True while MainActivity's System PiP is expanding directly into [PlayerActivity] (hides browser page cleanly!). */
    var expandingFromSystemPip by mutableStateOf(false)
        private set
    private val clearExpandingRun = Runnable {
        expandingToFull = false
        expandingFromSystemPip = false
    }
    private var appCtx: Context? = null

    private val pipLocalCtl = object : MediaNotif.LocalCtl {
        override fun snapshot(): MediaNotif.Snap? {
            val p = player ?: return null
            val d = p.duration
            val playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED
            return MediaNotif.Snap(
                posMs = p.currentPosition.coerceAtLeast(0L),
                durMs = if (d != androidx.media3.common.C.TIME_UNSET && d > 0L) d else 0L,
                playing = playing,
                live = false,
                hasNext = p.hasNextMediaItem() || queueUris.size > 1
            )
        }
        override fun toggle() = togglePlay()
        override fun prev() {
            val p = player ?: return
            if (p.currentPosition > 3_000L || !p.hasPreviousMediaItem()) p.seekTo(0L)
            else p.seekToPreviousMediaItem()
            MediaNotif.poke()
        }
        override fun next(): Boolean {
            val p = player ?: return false
            if (!p.hasNextMediaItem() && queueUris.size <= 1) return false
            playNext()
            MediaNotif.poke()
            return true
        }
        override fun seekTo(ms: Long) {
            player?.seekTo(ms.coerceAtLeast(0L))
            MediaNotif.poke()
        }
    }

    fun markExpandingFromSystemPip(on: Boolean) {
        expandingFromSystemPip = on
        if (on) {
            expandingToFull = true
            mainHandler.removeCallbacks(clearExpandingRun)
            mainHandler.postDelayed(clearExpandingRun, 1_500L)
        } else {
            mainHandler.removeCallbacks(clearExpandingRun)
        }
    }

    private fun syncMediaNotification(ctx: Context?) {
        val app = ctx?.applicationContext ?: appCtx ?: return
        if (!active || player == null) return
        val playing = isPlaying
        if (!playing && !MediaCoordinator.isOwner(MediaOwner.LOCAL_VIDEO_PIP)) return
        val artTargetUrl = if (isPrivate) "" else if (isLocal) url else (pageUrl?.takeIf { it.isNotBlank() } ?: url)
        val hostLabel = if (isPrivate) "" else if (isLocal) "Aurex Player" else hostOf(artTargetUrl).ifBlank { "Aurex Player" }
        val i = Intent(app, BrowserMediaService::class.java)
            .putExtra(BrowserMediaService.EXTRA_PLAYING, true)
            .putExtra(BrowserMediaService.EXTRA_PAUSED, !playing)
            .putExtra(BrowserMediaService.EXTRA_LOCAL, true)
            .putExtra(BrowserMediaService.EXTRA_TITLE, if (isPrivate) "Private video" else title.ifBlank { "Aurex Player" })
            .putExtra(BrowserMediaService.EXTRA_HOST, hostLabel)
            .putExtra(BrowserMediaService.EXTRA_URL, artTargetUrl)
            .putExtra(BrowserMediaService.EXTRA_ART_URL, "")
            .putExtra(BrowserMediaService.EXTRA_ACCENT, 0xFF0A84FF.toInt())
        runCatching {
            MediaNotif.attachLocal(app, pipLocalCtl)
            if (playing) {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    i.putExtra(BrowserMediaService.EXTRA_EXPECT_FGS, true)
                    app.startForegroundService(i)
                } else {
                    app.startService(i)
                }
            } else {
                app.startService(i)
            }
        }
        MediaNotif.poke()
    }

    /** True when the next mount of [LocalVideoPipOverlay] should appear silently in-place (zero pop/blink). */
    @Volatile private var silentAdoptPending: Boolean = false
    @Volatile private var pendingExternalClose: (() -> Unit)? = null
    private val fallbackDismissRun = Runnable { dismissAdoptedExternalNow() }

    private var listener: Player.Listener? = null

    /** Saves the live ExoPlayer's current position to the exact same key used by PlayerActivity & Continue Watching. */
    private fun saveCurrentPosition(ctx: Context? = appCtx, clearEnded: Boolean = false) {
        if (isPrivate) return
        val app = ctx?.applicationContext ?: appCtx ?: return
        val p = player ?: return
        val key = posKey.ifBlank { return }
        val d = runCatching { p.duration }.getOrDefault(androidx.media3.common.C.TIME_UNSET)
        val pos = if (clearEnded && d != androidx.media3.common.C.TIME_UNSET && d > 0L) d
        else runCatching { p.currentPosition }.getOrDefault(0L)
        if (d != androidx.media3.common.C.TIME_UNSET && d > 0L) {
            MediaHubStore.saveResumePos(app, key, pos, d)
        }
    }

    private val posCheckpointRun = object : Runnable {
        override fun run() {
            if (!active || player == null) return
            if (isPlaying) saveCurrentPosition()
            mainHandler.postDelayed(this, 3_000L)
        }
    }

    fun attach(
        ctx: Context,
        exo: ExoPlayer,
        videoUrl: String,
        videoTitle: String,
        local: Boolean,
        aspect: Float,
        privateSession: Boolean = false,
        qUris: List<String>,
        qTitles: List<String>,
        qSizes: LongArray,
        qIdx: Int,
        sourcePageUrl: String? = null,
        resumePosKey: String = "",
        sourceSizeBytes: Long = 0L,
        startAudioOnly: Boolean = false,
        preservedScreenRect: Rect? = null,
        silent: Boolean = false,
        onInternalSurfaceReady: (() -> Unit)? = null
    ) {
        if (player != null && player !== exo) {
            close()
        }
        appCtx = ctx.applicationContext
        MediaCoordinator.claim(MediaOwner.LOCAL_VIDEO_PIP, ctx.applicationContext, keepLocalVideoPip = true, isSameVideoHandoff = true)

        if (preservedScreenRect != null && preservedScreenRect.width() > 40 && preservedScreenRect.height() > 40) {
            savedScreenRect = Rect(preservedScreenRect)
            savedStashedSide = 0
            rectVersion++
        }
        silentAdoptPending = silent
        mainHandler.removeCallbacks(fallbackDismissRun)
        pendingExternalClose = onInternalSurfaceReady
        if (onInternalSurfaceReady != null) {
            // Failsafe: if the internal overlay isn't visible (e.g., panel/fullscreen covering), still clean up external PiP.
            mainHandler.postDelayed(fallbackDismissRun, 220L)
        }

        player = exo
        url = videoUrl
        pageUrl = sourcePageUrl
        title = videoTitle.ifBlank { "Aurex Player" }
        isLocal = local
        isPrivate = privateSession
        aspectRatio = aspect.coerceIn(0.45f, 2.35f)
        queueUris = qUris
        queueTitles = qTitles
        queueSizes = qSizes
        queueIndex = qIdx
        contentSize = sourceSizeBytes
        posKey = if (privateSession) "" else resumePosKey.ifBlank {
            if (local) MediaHubStore.localPosKey(videoUrl, sourceSizeBytes) else ""
        }
        audioOnly = startAudioOnly
        isPlaying = exo.isPlaying || exo.playWhenReady
        isBuffering = exo.playbackState == Player.STATE_BUFFERING
        hasNext = exo.hasNextMediaItem() || qUris.size > 1
        expandingToFull = false
        mainHandler.removeCallbacks(clearExpandingRun)
        attachToken++
        active = true

        val l = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) saveCurrentPosition(ctx.applicationContext)
                syncMediaNotification(ctx.applicationContext)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_ENDED) {
                    isPlaying = false
                    saveCurrentPosition(ctx.applicationContext, clearEnded = true)
                    syncMediaNotification(ctx.applicationContext)
                }
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    // Finished previous item automatically -> clear its resume key before advancing!
                    saveCurrentPosition(ctx.applicationContext, clearEnded = true)
                }
                val idx = exo.currentMediaItemIndex
                if (idx in queueUris.indices) {
                    queueIndex = idx
                    url = queueUris[idx]
                    contentSize = queueSizes.getOrNull(idx) ?: 0L
                    posKey = MediaHubStore.localPosKey(url, contentSize)
                    queueTitles.getOrNull(idx)?.takeIf { it.isNotBlank() }?.let { title = it }
                    loadThumbAsync(ctx.applicationContext, url)
                }
                hasNext = exo.hasNextMediaItem() || queueUris.size > 1
                syncMediaNotification(ctx.applicationContext)
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    var w = videoSize.width * videoSize.pixelWidthHeightRatio
                    var h = videoSize.height.toFloat()
                    if (videoSize.unappliedRotationDegrees % 180 != 0) { val tmp = w; w = h; h = tmp }
                    if (h > 0f) aspectRatio = (w / h).coerceIn(0.45f, 2.35f)
                }
            }
        }
        listener?.let { runCatching { exo.removeListener(it) } }
        listener = l
        exo.addListener(l)
        loadThumbAsync(ctx.applicationContext, if (local) videoUrl else (sourcePageUrl?.takeIf { it.isNotBlank() } ?: videoUrl))
        syncMediaNotification(ctx.applicationContext)
        mainHandler.removeCallbacks(posCheckpointRun)
        mainHandler.postDelayed(posCheckpointRun, 3_000L)
    }

    /** Called once when [LocalVideoPipOverlay] mounts to check whether to skip pop/controls animation. */
    fun consumeSilentAdopt(): Boolean {
        val v = silentAdoptPending
        silentAdoptPending = false
        return v
    }

    /** Marks the next mount as silent in-place reuse (e.g. returning from System PiP or switching Aurex windows). */
    fun markSilentReuse() {
        silentAdoptPending = true
    }

    /** Called when [LocalVideoPipOverlay]'s GPU TextureView is bound to ExoPlayer: closes External PiP on the next VSync! */
    fun notifyInternalSurfaceReady() {
        if (pendingExternalClose == null) return
        runCatching {
            Choreographer.getInstance().postFrameCallback {
                dismissAdoptedExternalNow()
            }
        }.onFailure {
            dismissAdoptedExternalNow()
        }
    }

    private fun dismissAdoptedExternalNow() {
        mainHandler.removeCallbacks(fallbackDismissRun)
        val cb = pendingExternalClose ?: return
        pendingExternalClose = null
        runCatching { cb() }
    }

    /** Records exact physical screen bounds while dragging/settling Internal PiP or floating in External PiP. */
    fun recordScreenBounds(rect: Rect, widthDp: Float = 0f, dockedRight: Boolean? = null, stashedSide: Int? = null) {
        if (rect.width() <= 40 || rect.height() <= 40) return
        val prev = savedScreenRect
        val changed = prev == null || prev.left != rect.left || prev.top != rect.top ||
            prev.right != rect.right || prev.bottom != rect.bottom
        savedScreenRect = Rect(rect)
        if (widthDp > 0f) savedWidthDp = widthDp
        if (dockedRight != null) savedDockedRight = dockedRight
        if (stashedSide != null) savedStashedSide = stashedSide
        if (changed) rectVersion++
    }

    private fun loadThumbAsync(app: Context, targetUrl: String) {
        thumbBmp = null
        runCatching {
            thumbExec.execute {
                val bmp = runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        val u = Uri.parse(targetUrl)
                        if (u.scheme.equals("file", true)) {
                            u.path?.let { if (File(it).isFile) mmr.setDataSource(it) }
                        } else if (u.scheme.equals("content", true)) {
                            mmr.setDataSource(app, u)
                        } else if (targetUrl.startsWith("http", true)) {
                            return@runCatching NotifArt.loadThumbSync(app, targetUrl)
                        } else {
                            return@runCatching null
                        }
                        mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: mmr.frameAtTime
                    } finally {
                        runCatching { mmr.release() }
                    }
                }.getOrNull()
                val curArt = if (isLocal) url else (pageUrl?.takeIf { it.isNotBlank() } ?: url)
                if (bmp != null && curArt == targetUrl) {
                    mainHandler.post {
                        val nowArt = if (isLocal) url else (pageUrl?.takeIf { it.isNotBlank() } ?: url)
                        if (active && nowArt == targetUrl) thumbBmp = bmp
                    }
                }
            }
        }
    }

    fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            MediaCoordinator.claim(MediaOwner.LOCAL_VIDEO_PIP, appCtx, keepLocalVideoPip = true, isSameVideoHandoff = MediaCoordinator.isOwner(MediaOwner.LOCAL_VIDEO_PIP))
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
            p.play()
        }
    }

    fun playNext() {
        val p = player ?: return
        saveCurrentPosition()
        MediaCoordinator.claim(MediaOwner.LOCAL_VIDEO_PIP, appCtx, keepLocalVideoPip = true, isSameVideoHandoff = MediaCoordinator.isOwner(MediaOwner.LOCAL_VIDEO_PIP))
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
            p.play()
        } else if (queueUris.size > 1) {
            p.seekTo(0, 0L)
            p.play()
        }
    }

    fun enterAudioOnly() {
        player?.clearVideoSurface()
        audioOnly = true
    }

    fun restoreVideoPip() {
        silentAdoptPending = false
        audioOnly = false
    }

    /** Reclaims the live [ExoPlayer] when expanding back into full [PlayerActivity]. */
    fun reclaim(): ReclaimedLocalVideo? {
        saveCurrentPosition()
        expandingToFull = false
        expandingFromSystemPip = false
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.removeCallbacks(posCheckpointRun)
        dismissAdoptedExternalNow()
        MediaNotif.detachLocal(pipLocalCtl)
        MainActivity.dismissOrphanPipIfNeeded()
        MediaHubActivity.dismissOrphanPipIfNeeded()
        val p = player ?: return null
        listener?.let { runCatching { p.removeListener(it) } }
        listener = null
        p.clearVideoSurface()
        val snap = ReclaimedLocalVideo(
            player = p,
            url = url,
            pageUrl = pageUrl,
            title = title,
            isLocal = isLocal,
            isPrivate = isPrivate,
            posKey = posKey,
            contentSize = contentSize,
            queueUris = queueUris,
            queueTitles = queueTitles,
            queueSizes = queueSizes,
            queueIndex = queueIndex
        )
        player = null
        active = false
        audioOnly = false
        isPlaying = false
        isBuffering = false
        silentAdoptPending = false
        return snap
    }

    fun close(dismissCard: Boolean = true) {
        saveCurrentPosition()
        val wasOwner = MediaCoordinator.isOwner(MediaOwner.LOCAL_VIDEO_PIP)
        expandingToFull = false
        expandingFromSystemPip = false
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.removeCallbacks(posCheckpointRun)
        dismissAdoptedExternalNow()
        MediaNotif.detachLocal(pipLocalCtl)
        MediaCoordinator.releaseIfOwner(MediaOwner.LOCAL_VIDEO_PIP)
        if (dismissCard && wasOwner) {
            BrowserMediaService.live?.dismissNow()
        }
        val p = player
        if (p != null) {
            listener?.let { runCatching { p.removeListener(it) } }
            runCatching { p.clearVideoSurface() }
            runCatching { p.pause() }
            runCatching { p.release() }
        }
        listener = null
        player = null
        active = false
        audioOnly = false
        isPlaying = false
        isBuffering = false
        hasNext = false
        thumbBmp = null
        queueUris = emptyList()
        queueTitles = emptyList()
        queueSizes = LongArray(0)
        queueIndex = 0
        posKey = ""
        contentSize = 0L
        savedStashedSide = 0
        silentAdoptPending = false
        MainActivity.dismissOrphanPipIfNeeded()
        MediaHubActivity.dismissOrphanPipIfNeeded()
    }

    fun openFullPlayer(ctx: Context, seamlessCut: Boolean = false) {
        if (!active || player == null) return
        // Synchronously disable MainActivity's Android 12+ auto-PiP BEFORE launching PlayerActivity
        // so MainActivity can NEVER enter System PiP during the handoff!
        expandingToFull = true
        mainHandler.removeCallbacks(clearExpandingRun)
        mainHandler.postDelayed(clearExpandingRun, 1_500L)
        MainActivity.disableAutoPipNow()
        val wantLand = PlayerPrefs.autoLandscape(ctx) && aspectRatio >= 1.0f
        val i = Intent(ctx, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_RECLAIM_PIP, true)
            .putExtra(PlayerActivity.EXTRA_SEAMLESS_EXPAND, seamlessCut)
            .putExtra("url", url)
            .putExtra("title", title)
            .putExtra("local", isLocal)
            .putExtra("incognito", isPrivate)
            .putExtra("landscape", wantLand)
            .apply { pageUrl?.takeIf { it.isNotBlank() }?.let { putExtra("pageUrl", it) } }
        if (ctx is android.app.Activity) {
            // Launch IN-TASK (no FLAG_ACTIVITY_NEW_TASK): eliminates HyperOS's cross-app slide animation!
            i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        } else {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val opts = if (seamlessCut) {
            android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()
        } else {
            MediaHubStore.playerOpenAnimBundle(ctx, wantLand)
        }
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }
}
