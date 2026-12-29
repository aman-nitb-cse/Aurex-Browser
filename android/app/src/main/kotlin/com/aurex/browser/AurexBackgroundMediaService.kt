package com.aurex.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import kotlin.math.abs

class AurexBackgroundMediaService : Service() {
    companion object {
        private const val CH_MEDIA = "aurex_bg_media_v2"
        private const val NOTIF_ID = 4201
        const val ACTION_UPDATE = "com.aurex.browser.BG_MEDIA_UPDATE"
        const val ACTION_TOGGLE = "com.aurex.browser.BG_MEDIA_TOGGLE"
        const val ACTION_PLAY = "com.aurex.browser.BG_MEDIA_PLAY"
        const val ACTION_PAUSE = "com.aurex.browser.BG_MEDIA_PAUSE"
        const val ACTION_NEXT = "com.aurex.browser.BG_MEDIA_NEXT"
        const val ACTION_PREV = "com.aurex.browser.BG_MEDIA_PREV"
        const val ACTION_STOP = "com.aurex.browser.BG_MEDIA_STOP"
        @Volatile var onMediaAction: ((String) -> Unit)? = null
        @Volatile var onMediaSeek: ((Long) -> Unit)? = null
        @Volatile private var serviceRunning: Boolean = false
        @Volatile private var startingService: Boolean = false
        fun isRunning(): Boolean = serviceRunning || startingService
        @Volatile private var pendingStop: Boolean = false
        @Volatile private var channelReady: Boolean = false
        @Volatile private var mediaSession: MediaSession? = null
        @Volatile private var lastNotifSig: String = ""
        @Volatile private var lastTitle: String = ""
        @Volatile private var lastSubtitle: String = ""
        @Volatile private var lastPlaying: Boolean = true
        @Volatile private var lastThumbUrl: String = ""
        @Volatile private var lastArtBitmap: Bitmap? = null
        @Volatile private var lastPositionMs: Long = 0L
        @Volatile private var lastDurationMs: Long = 0L
        @Volatile private var lastRate: Float = 1.0f
        @Volatile private var lastStateSyncedAtMs: Long = 0L
        @Volatile private var optimisticWantPlaying: Boolean? = null
        @Volatile private var optimisticUntilMs: Long = 0L
        @Volatile private var wakeLock: PowerManager.WakeLock? = null

        // Keep CPU awake during screen-off / Doze playback via PARTIAL_WAKE_LOCK.
        // Never request competing AudioFocus here — Chromium WebView and ExoPlayer
        // manage their own AudioFocus natively, and requesting AUDIOFOCUS_GAIN from
        // this service revokes WebView's focus and causes instant auto-pause loops.
        private fun syncPowerAndAudioFocus(app: Context, playing: Boolean) {
            if (playing) {
                runCatching {
                    val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (pm != null) {
                        val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AurexBrowser:BgMedia").apply {
                            setReferenceCounted(false)
                            wakeLock = this
                        }
                        // Refresh 4-hour safety timeout so Doze / OEM battery saver never stalls audio
                        wl.acquire(4L * 60L * 60L * 1000L)
                    }
                }
            } else {
                runCatching {
                    wakeLock?.let { if (it.isHeld) it.release() }
                }
            }
        }

        private fun releasePowerAndAudioFocus(@Suppress("UNUSED_PARAMETER") app: Context) {
            runCatching {
                wakeLock?.let { if (it.isHeld) it.release() }
            }
            wakeLock = null
        }

        private fun ensureChannel(app: Context) {
            if (channelReady) return
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CH_MEDIA) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_MEDIA, "Media playback", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
            channelReady = true
        }

        private fun estimatedCurrentPositionMs(): Long {
            val base = lastPositionMs.coerceAtLeast(0L)
            if (!lastPlaying || lastStateSyncedAtMs <= 0L) return base
            val elapsed = (SystemClock.elapsedRealtime() - lastStateSyncedAtMs).coerceAtLeast(0L)
            val est = base + (elapsed * lastRate.coerceIn(0.25f, 3.0f)).toLong()
            return if (lastDurationMs > 0L) est.coerceIn(0L, lastDurationMs) else est
        }

        private fun optimisticPlayStateUpdate(app: Context, playing: Boolean, overridePosMs: Long? = null) {
            val pos = overridePosMs ?: estimatedCurrentPositionMs()
            lastPositionMs = if (lastDurationMs > 0L) pos.coerceIn(0L, lastDurationMs) else pos.coerceAtLeast(0L)
            lastPlaying = playing
            val nowMs = SystemClock.elapsedRealtime()
            lastStateSyncedAtMs = nowMs
            optimisticWantPlaying = playing
            optimisticUntilMs = nowMs + 1_400L
            lastNotifSig = "$lastTitle|$lastSubtitle|$lastPlaying|$lastThumbUrl|${lastDurationMs / 1000L}"
            syncPowerAndAudioFocus(app, playing)
            if (serviceRunning) {
                ensureChannel(app)
                val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                runCatching {
                    nm.notify(NOTIF_ID, buildNotif(app, lastTitle, lastSubtitle, playing, lastThumbUrl))
                }
            } else {
                syncSession(app, lastTitle, lastSubtitle, playing, NotifCardHelper.peekThumb(lastThumbUrl))
            }
        }

        private fun ensureSession(app: Context): MediaSession {
            mediaSession?.let { return it }
            val appCtx = app.applicationContext
            return MediaSession(appCtx, "AurexBgMedia").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "play")
                        } else {
                            optimisticPlayStateUpdate(appCtx, true)
                            onMediaAction?.invoke("play")
                        }
                    }
                    override fun onPause() {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "pause")
                        } else {
                            optimisticPlayStateUpdate(appCtx, false)
                            onMediaAction?.invoke("pause")
                        }
                    }
                    override fun onSkipToNext() {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "next")
                        } else {
                            optimisticWantPlaying = null
                            optimisticUntilMs = 0L
                            onMediaAction?.invoke("next")
                        }
                    }
                    override fun onSkipToPrevious() {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "prev")
                        } else {
                            optimisticWantPlaying = null
                            optimisticUntilMs = 0L
                            onMediaAction?.invoke("prev")
                        }
                    }
                    override fun onSeekTo(pos: Long) {
                        val clamped = if (lastDurationMs > 0L) pos.coerceIn(0L, lastDurationMs) else pos.coerceAtLeast(0L)
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "seek", clamped)
                        } else {
                            lastPositionMs = clamped
                            lastStateSyncedAtMs = SystemClock.elapsedRealtime()
                            syncSession(appCtx, lastTitle, lastSubtitle, lastPlaying, lastArtBitmap?.takeIf { !it.isRecycled } ?: NotifCardHelper.peekThumb(lastThumbUrl))
                            onMediaSeek?.invoke(clamped)
                        }
                    }
                    override fun onStop() {
                        if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                            AurexCentralMediaHub.dispatchCommand(appCtx, "stop")
                        } else {
                            onMediaAction?.invoke("stop")
                            stop(appCtx)
                        }
                    }
                })
                isActive = true
                mediaSession = this
            }
        }

        private fun syncSession(app: Context, title: String, subtitle: String, playing: Boolean, thumb: Bitmap?): MediaSession {
            val s = ensureSession(app)
            runCatching {
                val metaBuilder = MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title.ifBlank { "Aurex Media" })
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle.ifBlank { "Aurex Browser" })
                if (lastDurationMs > 0L) {
                    metaBuilder.putLong(MediaMetadata.METADATA_KEY_DURATION, lastDurationMs)
                }
                if (thumb != null && !thumb.isRecycled) {
                    metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, thumb)
                }
                s.setMetadata(metaBuilder.build())
                val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
                var actions = PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_STOP
                if (lastDurationMs > 0L) {
                    actions = actions or PlaybackState.ACTION_SEEK_TO
                }
                val pos = if (lastDurationMs > 0L) {
                    lastPositionMs.coerceIn(0L, lastDurationMs)
                } else {
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN
                }
                val speed = if (playing) lastRate.coerceIn(0.25f, 3.0f) else 0f
                val nowElapsed = SystemClock.elapsedRealtime()
                lastStateSyncedAtMs = nowElapsed
                s.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(actions)
                        .setState(state, pos, speed, nowElapsed)
                        .build()
                )
            }
            return s
        }

        private fun releaseSession() {
            runCatching {
                mediaSession?.isActive = false
                mediaSession?.release()
            }
            mediaSession = null
        }

        private fun actionPi(app: Context, actionName: String, reqCode: Int): PendingIntent {
            val intent = Intent(app, AurexBackgroundMediaService::class.java).apply { action = actionName }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(app, reqCode, intent, flags)
            } else {
                PendingIntent.getService(app, reqCode, intent, flags)
            }
        }

        private fun buildNotif(
            app: Context,
            title: String,
            subtitle: String,
            playing: Boolean,
            thumbUrl: String = "",
            thumbBmp: Bitmap? = null
        ): Notification {
            val openPi = PendingIntent.getActivity(app, 4200, Intent(app, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val thumb = thumbBmp?.takeIf { !it.isRecycled } ?: lastArtBitmap?.takeIf { !it.isRecycled } ?: NotifCardHelper.peekThumb(thumbUrl)
            val safeTitle = title.ifBlank { "Aurex Media" }
            val safeSub = subtitle.ifBlank { "Playing in background" }
            val session = syncSession(app, safeTitle, safeSub, playing, thumb)
            val b = Notification.Builder(app, CH_MEDIA)
            b.setSmallIcon(R.drawable.ic_stat_aurex)
                .setContentTitle(safeTitle)
                .setContentText(safeSub)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openPi)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(app, R.drawable.ic_pip_prev),
                        "Previous",
                        actionPi(app, ACTION_PREV, 4204)
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(app, if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play),
                        if (playing) "Pause" else "Play",
                        actionPi(app, ACTION_TOGGLE, 4202)
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(app, R.drawable.ic_pip_next),
                        "Next",
                        actionPi(app, ACTION_NEXT, 4205)
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(app, R.drawable.ic_notif_close),
                        "Close",
                        actionPi(app, ACTION_STOP, 4203)
                    ).build()
                )
                .setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(session.sessionToken)
                        .setShowActionsInCompactView(0, 1, 2)
                )
            if (thumb != null) b.setLargeIcon(thumb)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            // Pure native MediaStyle + active MediaSession unlocks the OS Music Dynamic Island cleanly without duplicate capsules.
            return b.build()
        }

        fun update(
            ctx: Context,
            title: String,
            subtitle: String,
            playing: Boolean,
            thumbUrl: String = "",
            positionMs: Long = -1L,
            durationMs: Long = -1L,
            rate: Float = 1.0f,
            artBitmap: Bitmap? = null,
            fromHub: Boolean = false
        ) {
            val app = ctx.applicationContext
            val estBefore = estimatedCurrentPositionMs()
            val prevRate = lastRate
            val prevDurSec = lastDurationMs / 1000L

            val nowMs = SystemClock.elapsedRealtime()
            val effectivePlaying = if (fromHub) {
                optimisticWantPlaying = null
                optimisticUntilMs = 0L
                playing
            } else {
                val optWant = optimisticWantPlaying
                if (optWant != null && nowMs < optimisticUntilMs) {
                    if (playing == optWant) {
                        optimisticWantPlaying = null
                        optimisticUntilMs = 0L
                        playing
                    } else {
                        optWant
                    }
                } else {
                    if (optWant != null) {
                        optimisticWantPlaying = null
                        optimisticUntilMs = 0L
                    }
                    playing
                }
            }

            pendingStop = false
            lastTitle = title
            lastSubtitle = subtitle
            lastPlaying = effectivePlaying
            lastThumbUrl = thumbUrl
            lastArtBitmap = artBitmap?.takeIf { !it.isRecycled }
            if (durationMs >= 0L) lastDurationMs = durationMs
            if (positionMs >= 0L) {
                lastPositionMs = if (lastDurationMs > 0L) positionMs.coerceIn(0L, lastDurationMs) else positionMs
            }
            lastRate = rate.coerceIn(0.25f, 3.0f)

            val durSec = lastDurationMs / 1000L
            val bmpId = lastArtBitmap?.let { System.identityHashCode(it) } ?: 0
            val sig = "$title|$subtitle|$effectivePlaying|$thumbUrl|$bmpId|$durSec"
            val posDriftMs = if (positionMs >= 0L) abs(lastPositionMs - estBefore) else 0L
            val rateChanged = abs(lastRate - prevRate) > 0.05f
            val durChanged = durSec != prevDurSec

            syncPowerAndAudioFocus(app, effectivePlaying)
            if (serviceRunning) {
                if (sig == lastNotifSig) {
                    // Metadata/play-state unchanged: sync MediaSession PlaybackState only when seek/drift or rate changed
                    if (posDriftMs >= 2200L || rateChanged || durChanged) {
                        syncSession(app, title, subtitle, effectivePlaying, lastArtBitmap ?: NotifCardHelper.peekThumb(thumbUrl))
                    }
                    return
                }
                lastNotifSig = sig
                ensureChannel(app)
                val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                runCatching { nm.notify(NOTIF_ID, buildNotif(app, title, subtitle, effectivePlaying, thumbUrl, lastArtBitmap)) }
                if (thumbUrl.isNotBlank() && NotifCardHelper.peekThumb(thumbUrl) == null) {
                    NotifCardHelper.loadThumbAsync(app, thumbUrl) { bmp ->
                        if (serviceRunning && lastNotifSig == sig) {
                            runCatching { nm.notify(NOTIF_ID, buildNotif(app, title, subtitle, effectivePlaying, thumbUrl, bmp)) }
                        }
                    }
                }
                return
            }
            if (startingService) {
                // Service start is already in flight; onStartCommand will pick up the latest
                // metadata above without queuing duplicate startForegroundService calls.
                lastNotifSig = sig
                return
            }
            startingService = true
            lastNotifSig = sig
            val i = Intent(app, AurexBackgroundMediaService::class.java).apply {
                action = ACTION_UPDATE
                putExtra("title", title)
                putExtra("subtitle", subtitle)
                putExtra("playing", effectivePlaying)
                putExtra("thumbUrl", thumbUrl)
            }
            runCatching { app.startForegroundService(i) }.onFailure {
                startingService = false
                lastNotifSig = ""
            }
        }

        @Volatile private var activeInstance: AurexBackgroundMediaService? = null

        fun stop(ctx: Context) {
            val app = ctx.applicationContext
            lastNotifSig = ""
            lastArtBitmap = null
            lastPositionMs = 0L
            lastDurationMs = 0L
            lastStateSyncedAtMs = 0L
            optimisticWantPlaying = null
            optimisticUntilMs = 0L
            releasePowerAndAudioFocus(app)
            releaseSession()
            if (startingService) {
                // CRITICAL (Android 12–16 FGS contract): NEVER call stopService() while a
                // startForegroundService() launch is still queued before onStartCommand() runs,
                // or Android throws ForegroundServiceDidNotStartInTimeException. Instead mark
                // pendingStop so onStartCommand() calls startForeground() first and then stops cleanly.
                pendingStop = true
                return
            }
            pendingStop = false
            if (serviceRunning) {
                serviceRunning = false
                val inst = activeInstance
                if (inst != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (!serviceRunning && !startingService) {
                            runCatching { inst.stopForeground(STOP_FOREGROUND_REMOVE) }
                            runCatching { inst.stopSelf() }
                        }
                    }
                } else {
                    runCatching { app.stopService(Intent(app, AurexBackgroundMediaService::class.java)) }
                }
            }
            runCatching { (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID) }
        }
    }

    private fun promoteToForeground(
        title: String,
        subtitle: String,
        playing: Boolean,
        thumbUrl: String,
        markStarted: Boolean
    ): Boolean {
        ensureChannel(applicationContext)
        val notif = buildNotif(applicationContext, title, subtitle, playing, thumbUrl)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        }.getOrElse {
            // Fallback to untyped startForeground if OEM rejects typed call during transition
            runCatching {
                startForeground(NOTIF_ID, notif)
                true
            }.getOrDefault(false)
        }
        if (ok) {
            serviceRunning = true
            if (markStarted) startingService = false
        } else {
            serviceRunning = false
            if (markStarted) startingService = false
        }
        return ok
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        // Immediately satisfy Android's startForegroundService() contract in onCreate(),
        // while keeping startingService=true until onStartCommand() completes so stop()
        // cannot race between onCreate() and onStartCommand().
        promoteToForeground(lastTitle, lastSubtitle, lastPlaying, lastThumbUrl, markStarted = false)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(applicationContext)
        val title = intent?.getStringExtra("title") ?: lastTitle
        val subtitle = intent?.getStringExtra("subtitle") ?: lastSubtitle
        val playing = intent?.getBooleanExtra("playing", lastPlaying) ?: lastPlaying
        val thumbUrl = intent?.getStringExtra("thumbUrl") ?: lastThumbUrl

        val effTitle = lastTitle.ifEmpty { title }
        val effSub = lastSubtitle.ifEmpty { subtitle }
        val effPlaying = lastPlaying
        val effThumb = lastThumbUrl.ifEmpty { thumbUrl }

        // CRITICAL (Android 12–16 / API 31–36): ALWAYS call startForeground() unconditionally
        // on EVERY onStartCommand() delivery — even if the service instance was already created
        // and promoted earlier (e.g., rapid stop() -> startForegroundService() before onDestroy()).
        // Each startForegroundService() call allocates a fresh FGS start token in AMS that MUST
        // be satisfied here or Android throws ForegroundServiceDidNotStartInTimeException.
        if (!promoteToForeground(effTitle, effSub, effPlaying, effThumb, markStarted = true)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (pendingStop || intent?.action == ACTION_STOP) {
            val isUserStop = intent?.action == ACTION_STOP
            serviceRunning = false
            startingService = false
            pendingStop = false
            lastNotifSig = ""
            lastArtBitmap = null
            optimisticWantPlaying = null
            optimisticUntilMs = 0L
            releasePowerAndAudioFocus(applicationContext)
            releaseSession()
            if (isUserStop) {
                if (AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "stop")
                } else {
                    onMediaAction?.invoke("stop")
                }
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val hubActive = AurexCentralMediaHub.activeSourceType() != MediaSourceType.NONE
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (hubActive) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "toggle")
                } else {
                    val nextPlaying = !lastPlaying
                    val nowMs = SystemClock.elapsedRealtime()
                    lastPositionMs = estimatedCurrentPositionMs()
                    lastPlaying = nextPlaying
                    lastStateSyncedAtMs = nowMs
                    optimisticWantPlaying = nextPlaying
                    optimisticUntilMs = nowMs + 1_400L
                    lastNotifSig = "$effTitle|$effSub|$nextPlaying|$effThumb|${lastDurationMs / 1000L}"
                    syncPowerAndAudioFocus(applicationContext, nextPlaying)
                    promoteToForeground(effTitle, effSub, nextPlaying, effThumb, markStarted = true)
                    onMediaAction?.invoke(if (nextPlaying) "play" else "pause")
                }
                return START_NOT_STICKY
            }
            ACTION_PLAY -> {
                if (hubActive) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "play")
                } else {
                    val nowMs = SystemClock.elapsedRealtime()
                    lastPositionMs = estimatedCurrentPositionMs()
                    lastPlaying = true
                    lastStateSyncedAtMs = nowMs
                    optimisticWantPlaying = true
                    optimisticUntilMs = nowMs + 1_400L
                    lastNotifSig = "$effTitle|$effSub|true|$effThumb|${lastDurationMs / 1000L}"
                    syncPowerAndAudioFocus(applicationContext, true)
                    promoteToForeground(effTitle, effSub, true, effThumb, markStarted = true)
                    onMediaAction?.invoke("play")
                }
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                if (hubActive) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "pause")
                } else {
                    val nowMs = SystemClock.elapsedRealtime()
                    lastPositionMs = estimatedCurrentPositionMs()
                    lastPlaying = false
                    lastStateSyncedAtMs = nowMs
                    optimisticWantPlaying = false
                    optimisticUntilMs = nowMs + 1_400L
                    lastNotifSig = "$effTitle|$effSub|false|$effThumb|${lastDurationMs / 1000L}"
                    syncPowerAndAudioFocus(applicationContext, false)
                    promoteToForeground(effTitle, effSub, false, effThumb, markStarted = true)
                    onMediaAction?.invoke("pause")
                }
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                if (hubActive) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "next")
                } else {
                    optimisticWantPlaying = null
                    optimisticUntilMs = 0L
                    onMediaAction?.invoke("next")
                }
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                if (hubActive) {
                    AurexCentralMediaHub.dispatchCommand(applicationContext, "prev")
                } else {
                    optimisticWantPlaying = null
                    optimisticUntilMs = 0L
                    onMediaAction?.invoke("prev")
                }
                return START_NOT_STICKY
            }
        }

        syncPowerAndAudioFocus(applicationContext, effPlaying)

        if (effThumb.isNotBlank() && NotifCardHelper.peekThumb(effThumb) == null) {
            val app = applicationContext
            NotifCardHelper.loadThumbAsync(app, effThumb) { bmp ->
                if (serviceRunning && !pendingStop) {
                    val mgr = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching { mgr?.notify(NOTIF_ID, buildNotif(app, effTitle, effSub, effPlaying, effThumb, bmp)) }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        serviceRunning = false
        startingService = false
        pendingStop = false
        lastNotifSig = ""
        lastPositionMs = 0L
        lastDurationMs = 0L
        lastStateSyncedAtMs = 0L
        releasePowerAndAudioFocus(applicationContext)
        releaseSession()
        super.onDestroy()
    }
}
