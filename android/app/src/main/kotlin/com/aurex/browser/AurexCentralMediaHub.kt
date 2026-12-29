package com.aurex.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class MediaSourceType {
    NONE,
    WEB,
    WEB_APP,
    AUDIO,
    EXO_VIDEO,
    TTS
}

interface MediaBackend {
    val sourceType: MediaSourceType
    fun play()
    fun pause()
    fun toggle()
    fun next()
    fun prev()
    fun seekTo(posMs: Long)
    fun stop()
    /** Optional: pause other instances/tabs of the same backend when [activeTabViewId] takes over playback. */
    fun pauseOtherInstances(activeTabViewId: Int) {}
}

data class CentralMediaSnapshot(
    val sourceType: MediaSourceType = MediaSourceType.NONE,
    val sourceId: String = "",
    val tabViewId: Int = -1,
    val title: String = "",
    val artist: String = "",
    val artworkUrl: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = -1L,
    val durationMs: Long = -1L,
    val rate: Float = 1.0f,
    val canNext: Boolean = true,
    val canPrev: Boolean = true,
    val isVideo: Boolean = false,
    val isPrivate: Boolean = false,
    val rev: Long = 0L
) {
    val isActive: Boolean get() = sourceType != MediaSourceType.NONE

    fun toMap(): Map<String, Any?> = mapOf(
        "sourceType" to sourceType.name,
        "sourceId" to sourceId,
        "tabViewId" to tabViewId,
        "title" to title,
        "artist" to artist,
        "artworkUrl" to artworkUrl,
        "isPlaying" to isPlaying,
        "positionMs" to positionMs,
        "durationMs" to durationMs,
        "rate" to rate.toDouble(),
        "canNext" to canNext,
        "canPrev" to canPrev,
        "isVideo" to isVideo,
        "isPrivate" to isPrivate,
        "rev" to rev
    )
}

/**
 * Single Central Media Hub for Aurex Browser.
 *
 * Owns the authoritative [CentralMediaSnapshot], mutual exclusion across all
 * media backends (WebView tabs, WebApps/PWAs, ExoPlayer Audio Engine, Inline
 * ExoPlayer Video), monotonic command sequencing, a single 1400ms optimistic
 * play/pause hold window (eliminating state-bounce between Notification,
 * Lockscreen, Dynamic Island, Bluetooth/Headset, Mini-Pill, and WebView JS),
 * and pushes to the single [AurexBackgroundMediaService] MediaSession + FGS.
 */
object AurexCentralMediaHub {
    private const val OPTIMISTIC_HOLD_MS = 1_400L

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val revCounter = AtomicLong(0L)
    private val backends = ConcurrentHashMap<MediaSourceType, MediaBackend>()

    @Volatile private var snapshot: CentralMediaSnapshot = CentralMediaSnapshot()
    @Volatile private var activeArtBitmap: Bitmap? = null
    @Volatile private var optimisticPlaying: Boolean? = null
    @Volatile private var optimisticUntilMs: Long = 0L
    @Volatile private var optimisticSource: MediaSourceType = MediaSourceType.NONE
    @Volatile private var notifEnabledForCurrent: Boolean = true

    /** Called on the main thread whenever the authoritative snapshot changes. */
    @Volatile var onSnapshotChanged: ((CentralMediaSnapshot) -> Unit)? = null

    /** Optional hook for notifying Flutter of raw external actions (e.g. notification stop/next). */
    @Volatile var onActionDispatched: ((sourceType: MediaSourceType, action: String) -> Unit)? = null

    fun currentSnapshot(): CentralMediaSnapshot = snapshot

    fun activeSourceType(): MediaSourceType = snapshot.sourceType

    fun registerBackend(backend: MediaBackend) {
        backends[backend.sourceType] = backend
    }

    fun unregisterBackend(sourceType: MediaSourceType, expected: MediaBackend? = null) {
        if (expected != null) {
            backends.remove(sourceType, expected)
        } else {
            backends.remove(sourceType)
        }
    }

    fun clearOptimisticHold() {
        synchronized(lock) {
            optimisticPlaying = null
            optimisticUntilMs = 0L
            optimisticSource = MediaSourceType.NONE
        }
    }

    /**
     * Authoritative state ingestion from any media backend.
     *
     * Edge cases handled:
     * 1. Mutual exclusion: when a new source reports `isPlaying = true`, any previously
     *    active different source is cleanly paused before ownership transfers.
     * 2. Inactive source isolation: a paused/idle report from a non-active source never
     *    overwrites or stops the currently active source.
     * 3. Optimistic hold clamping: stale reports during the 1400ms command hold cannot
     *    flip `isPlaying` back, EXCEPT when the track title changes (track switch).
     * 4. Private tab guard: `isPrivate = true` sanitizes OS notification/MediaSession
     *    metadata while preserving full metadata in-app.
     */
    fun updateFromSource(
        ctx: Context,
        sourceType: MediaSourceType,
        sourceId: String = "",
        tabViewId: Int = -1,
        title: String,
        artist: String = "",
        artworkUrl: String = "",
        artBitmap: Bitmap? = null,
        isPlaying: Boolean,
        positionMs: Long = -1L,
        durationMs: Long = -1L,
        rate: Float = 1.0f,
        canNext: Boolean = true,
        canPrev: Boolean = true,
        isVideo: Boolean = false,
        isPrivate: Boolean = false,
        showNotification: Boolean = true,
        keepAliveWhenPaused: Boolean = true
    ) {
        if (sourceType == MediaSourceType.NONE) return
        val app = ctx.applicationContext
        var backendToPause: MediaBackend? = null
        var sameSourcePauseBackend: MediaBackend? = null
        var sameSourceActiveTabId = -1
        var nextSnap: CentralMediaSnapshot? = null
        var shouldUpdateNotif = false
        var shouldStopNotif = false
        var bmpForNotif: Bitmap? = null

        synchronized(lock) {
            val cur = snapshot
            val curSource = cur.sourceType

            if (curSource != MediaSourceType.NONE && curSource != sourceType) {
                if (!isPlaying) {
                    // Never allow an inactive source's paused/idle update to clobber active playback.
                    return
                }
                // Mutual exclusion: new source started playing -> pause previous source and take over.
                backendToPause = backends[curSource]
                optimisticPlaying = null
                optimisticUntilMs = 0L
                optimisticSource = MediaSourceType.NONE
            } else if (curSource == sourceType && tabViewId >= 0 && cur.tabViewId >= 0 && cur.tabViewId != tabViewId) {
                if (!isPlaying) {
                    // Never allow a different (background/inactive) tab's paused update to clobber the active playing tab.
                    if (cur.isPlaying) return
                } else {
                    // Same-source cross-tab mutual exclusion: new tab started playing -> pause all other tabs.
                    sameSourcePauseBackend = backends[sourceType]
                    sameSourceActiveTabId = tabViewId
                    optimisticPlaying = null
                    optimisticUntilMs = 0L
                    optimisticSource = MediaSourceType.NONE
                }
            }

            if (curSource == MediaSourceType.NONE && !isPlaying && !keepAliveWhenPaused) {
                return
            }

            val nowMs = SystemClock.elapsedRealtime()
            val optWant = optimisticPlaying
            val trackChanged = curSource == sourceType &&
                title.isNotBlank() &&
                cur.title.isNotBlank() &&
                title != cur.title

            val effectivePlaying = if (optWant != null && optimisticSource == sourceType && nowMs < optimisticUntilMs) {
                if (trackChanged || isPlaying == optWant) {
                    optimisticPlaying = null
                    optimisticUntilMs = 0L
                    optimisticSource = MediaSourceType.NONE
                    isPlaying
                } else {
                    optWant
                }
            } else {
                if (optWant != null && nowMs >= optimisticUntilMs) {
                    optimisticPlaying = null
                    optimisticUntilMs = 0L
                    optimisticSource = MediaSourceType.NONE
                }
                isPlaying
            }

            // Preserve last good title/artist/art/tabViewId during brief SPA transitions on the same source
            val sameSource = curSource == sourceType && (sourceId.isEmpty() || sourceId == cur.sourceId)
            val resolvedTabViewId = if (tabViewId >= 0) tabViewId else if (sameSource) cur.tabViewId else -1
            val resolvedTitle = title.ifBlank { if (sameSource) cur.title else "" }
            val resolvedArtist = artist.ifBlank { if (sameSource) cur.artist else "" }
            val resolvedArtUrl = if (sourceType == MediaSourceType.AUDIO) "" else artworkUrl.ifBlank { if (sameSource && !trackChanged) cur.artworkUrl else "" }
            val resolvedPos = if (positionMs >= 0L) positionMs else if (sameSource && !trackChanged) cur.positionMs else -1L
            val resolvedDur = if (durationMs >= 0L) durationMs else if (sameSource && !trackChanged) cur.durationMs else -1L
            val resolvedRate = rate.coerceIn(0.25f, 3.0f)

            val nextBmp = if (sourceType == MediaSourceType.AUDIO) artBitmap?.takeIf { !it.isRecycled } else null
            val bmpChanged = nextBmp !== activeArtBitmap
            val posDrift = if (resolvedPos >= 0L && cur.positionMs >= 0L) kotlin.math.abs(resolvedPos - cur.positionMs) else if (resolvedPos == cur.positionMs) 0L else 2_000L
            val unchanged = cur.sourceType == sourceType &&
                cur.sourceId == sourceId &&
                cur.tabViewId == resolvedTabViewId &&
                cur.title == resolvedTitle &&
                cur.artist == resolvedArtist &&
                cur.artworkUrl == resolvedArtUrl &&
                cur.isPlaying == effectivePlaying &&
                (cur.durationMs / 1000L) == (resolvedDur / 1000L) &&
                kotlin.math.abs(cur.rate - resolvedRate) <= 0.05f &&
                cur.canNext == canNext &&
                cur.canPrev == canPrev &&
                cur.isVideo == isVideo &&
                cur.isPrivate == isPrivate &&
                notifEnabledForCurrent == showNotification &&
                !bmpChanged &&
                posDrift < 2_000L
            if (unchanged && backendToPause == null && sameSourcePauseBackend == null) {
                return
            }

            activeArtBitmap = nextBmp
            bmpForNotif = activeArtBitmap
            notifEnabledForCurrent = showNotification

            val updated = CentralMediaSnapshot(
                sourceType = sourceType,
                sourceId = sourceId,
                tabViewId = resolvedTabViewId,
                title = resolvedTitle,
                artist = resolvedArtist,
                artworkUrl = resolvedArtUrl,
                isPlaying = effectivePlaying,
                positionMs = resolvedPos,
                durationMs = resolvedDur,
                rate = resolvedRate,
                canNext = canNext,
                canPrev = canPrev,
                isVideo = isVideo,
                isPrivate = isPrivate,
                rev = revCounter.incrementAndGet()
            )
            snapshot = updated
            nextSnap = updated

            if (showNotification && (effectivePlaying || (keepAliveWhenPaused && resolvedTitle.isNotBlank() && (AurexBackgroundMediaService.isRunning() || curSource == sourceType)))) {
                shouldUpdateNotif = true
            } else if (!showNotification) {
                shouldStopNotif = true
            }
        }

        // Pause superseded backend outside the lock to prevent re-entrant deadlocks
        backendToPause?.let { prev ->
            mainHandler.post { runCatching { prev.pause() } }
        }
        sameSourcePauseBackend?.let { sameBackend ->
            val keepId = sameSourceActiveTabId
            mainHandler.post { runCatching { sameBackend.pauseOtherInstances(keepId) } }
        }

        val snap = nextSnap ?: return
        if (shouldUpdateNotif) {
            pushToService(app, snap, bmpForNotif)
        } else if (shouldStopNotif) {
            AurexBackgroundMediaService.stop(app)
        }
        emitSnapshot(snap)
    }

    /**
     * Stops the hub only if [sourceType] is currently the active owner (or if
     * [sourceType] is null for a global stop). Prevents closing a background tab
     * from killing an active local Audio Engine session.
     */
    fun stopSource(ctx: Context, sourceType: MediaSourceType? = null) {
        val app = ctx.applicationContext
        var cleared: CentralMediaSnapshot? = null
        synchronized(lock) {
            val cur = snapshot
            if (sourceType != null && cur.sourceType != sourceType) {
                return
            }
            if (cur.sourceType == MediaSourceType.NONE && !AurexBackgroundMediaService.isRunning()) {
                return
            }
            optimisticPlaying = null
            optimisticUntilMs = 0L
            optimisticSource = MediaSourceType.NONE
            activeArtBitmap = null
            val empty = CentralMediaSnapshot(rev = revCounter.incrementAndGet())
            snapshot = empty
            cleared = empty
        }
        AurexBackgroundMediaService.stop(app)
        cleared?.let { emitSnapshot(it) }
    }

    /**
     * Single entry point for ALL transport commands — from Notification buttons,
     * Lock Screen, Bluetooth/Headset MediaSession, Dynamic Island, Flutter
     * Mini-Pill, and Audio Player UI.
     */
    fun dispatchCommand(ctx: Context, action: String, posMs: Long = -1L) {
        val app = ctx.applicationContext
        var targetSource = MediaSourceType.NONE
        var backend: MediaBackend? = null
        var updatedSnap: CentralMediaSnapshot? = null
        var bmpForNotif: Bitmap? = null
        var resolvedAction = action
        var clampedPos = posMs
        var shouldPushService = false
        var shouldStopService = false

        synchronized(lock) {
            val cur = snapshot
            targetSource = cur.sourceType
            if (targetSource == MediaSourceType.NONE) {
                // Fallback to any registered backend if a headset button fires while idle
                targetSource = when {
                    backends.containsKey(MediaSourceType.AUDIO) && AurexAudioEngine.isActive() -> MediaSourceType.AUDIO
                    backends.containsKey(MediaSourceType.EXO_VIDEO) && ActiveInlinePlayerRegistry.hasActivePlayer() -> MediaSourceType.EXO_VIDEO
                    backends.containsKey(MediaSourceType.WEB_APP) -> MediaSourceType.WEB_APP
                    backends.containsKey(MediaSourceType.WEB) -> MediaSourceType.WEB
                    else -> MediaSourceType.NONE
                }
            }
            backend = backends[targetSource]

            val nowMs = SystemClock.elapsedRealtime()
            when (action) {
                "play", "pause", "toggle" -> {
                    val wantPlaying = when (action) {
                        "play" -> true
                        "pause" -> false
                        else -> !cur.isPlaying
                    }
                    // Convert ambiguous "toggle" into explicit "play" or "pause" so WebView/SPAs never invert!
                    resolvedAction = if (wantPlaying) "play" else "pause"
                    if (cur.isActive) {
                        optimisticPlaying = wantPlaying
                        optimisticUntilMs = nowMs + OPTIMISTIC_HOLD_MS
                        optimisticSource = cur.sourceType
                        val next = cur.copy(
                            isPlaying = wantPlaying,
                            rev = revCounter.incrementAndGet()
                        )
                        snapshot = next
                        updatedSnap = next
                        bmpForNotif = activeArtBitmap
                        shouldPushService = notifEnabledForCurrent
                    }
                }
                "next", "prev" -> {
                    optimisticPlaying = null
                    optimisticUntilMs = 0L
                    optimisticSource = MediaSourceType.NONE
                }
                "seek" -> {
                    if (cur.isActive && posMs >= 0L) {
                        clampedPos = if (cur.durationMs > 0L) posMs.coerceIn(0L, cur.durationMs) else posMs
                        val next = cur.copy(
                            positionMs = clampedPos,
                            rev = revCounter.incrementAndGet()
                        )
                        snapshot = next
                        updatedSnap = next
                        bmpForNotif = activeArtBitmap
                        shouldPushService = notifEnabledForCurrent
                    }
                }
                "stop" -> {
                    optimisticPlaying = null
                    optimisticUntilMs = 0L
                    optimisticSource = MediaSourceType.NONE
                    activeArtBitmap = null
                    val empty = CentralMediaSnapshot(rev = revCounter.incrementAndGet())
                    snapshot = empty
                    updatedSnap = empty
                    shouldStopService = true
                }
            }
        }

        updatedSnap?.let { snap ->
            if (shouldStopService) {
                AurexBackgroundMediaService.stop(app)
            } else if (shouldPushService) {
                pushToService(app, snap, bmpForNotif)
            }
            emitSnapshot(snap)
        }

        val execBackend = backend
        val src = targetSource
        val act = resolvedAction
        mainHandler.post {
            if (execBackend != null) {
                runCatching {
                    when (act) {
                        "play" -> execBackend.play()
                        "pause" -> execBackend.pause()
                        "toggle" -> execBackend.toggle()
                        "next" -> execBackend.next()
                        "prev" -> execBackend.prev()
                        "seek" -> if (clampedPos >= 0L) execBackend.seekTo(clampedPos)
                        "stop" -> execBackend.stop()
                    }
                }
            }
            onActionDispatched?.invoke(src, act)
        }
    }

    private fun pushToService(app: Context, snap: CentralMediaSnapshot, bmp: Bitmap?) {
        if (!snap.isActive) {
            AurexBackgroundMediaService.stop(app)
            return
        }
        // Privacy guard: never leak Private/Incognito tab titles or thumbnails to OS lockscreen / Dynamic Island
        val safeTitle = if (snap.isPrivate) "Private Media" else snap.title.ifBlank { "Aurex Media" }
        val safeArtist = if (snap.isPrivate) "Aurex Browser" else snap.artist.ifBlank { "Aurex Browser" }
        val safeThumbUrl = if (snap.isPrivate) "" else snap.artworkUrl
        val safeBmp = if (snap.isPrivate) null else bmp?.takeIf { !it.isRecycled }
        AurexBackgroundMediaService.update(
            ctx = app,
            title = safeTitle,
            subtitle = safeArtist,
            playing = snap.isPlaying,
            thumbUrl = safeThumbUrl,
            positionMs = snap.positionMs,
            durationMs = snap.durationMs,
            rate = snap.rate,
            artBitmap = safeBmp,
            fromHub = true
        )
    }

    private fun emitSnapshot(snap: CentralMediaSnapshot) {
        val cb = onSnapshotChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { cb(snap) }
        } else {
            mainHandler.post { runCatching { cb(snap) } }
        }
    }
}
