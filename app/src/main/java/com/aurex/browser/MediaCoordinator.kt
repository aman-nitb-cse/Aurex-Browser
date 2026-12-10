package com.aurex.browser

import android.content.Context

internal enum class MediaOwner {
    NONE,
    BROWSER,
    PLAYER_VIDEO,
    LOCAL_VIDEO_PIP,
    AUDIO_ENGINE
}

/**
 * Unified Single-Active-Media Coordinator shared across Aurex Browser & Aurex Player:
 *  - Guarantees strictly ONE active playback source, ONE PiP window, and ONE active
 *    MediaSession / Dynamic Island at any instant across Browser tabs, Browser System PiP,
 *    Browser Mini-PiP, fullscreen PlayerActivity, Player System PiP, in-app LocalVideoPip,
 *    and background AudioEngine.
 *  - Starting ANY new video or song immediately pauses the previous media, closes its
 *    System/In-App PiP window, and clears its notification so two media owners never overlap.
 */
internal object MediaCoordinator {
    @Volatile var activeOwner: MediaOwner = MediaOwner.NONE
        private set
    @Volatile var activeBrowserTabId: Int = -1
        private set
    @Volatile var activeToken: Long = 0L
        private set

    @Volatile private var inClaim: Boolean = false

    fun isOwner(owner: MediaOwner, browserTabId: Int = -1): Boolean {
        if (activeOwner != owner) return false
        return if (owner == MediaOwner.BROWSER) {
            browserTabId < 0 || activeBrowserTabId == browserTabId
        } else true
    }

    /**
     * Atomically transfers media ownership to [owner] and closes/silences every other source.
     *
     * @param isSameVideoHandoff true ONLY when the SAME live ExoPlayer is moving between
     *        PlayerActivity <-> LocalVideoPip (keeps the live card seamless without flicker).
     * @param suppressCard true for Private Vault videos (never show Dynamic Island / notification).
     */
    fun claim(
        owner: MediaOwner,
        ctx: Context? = null,
        browserTabId: Int = -1,
        keepLocalVideoPip: Boolean = false,
        isSameVideoHandoff: Boolean = false,
        suppressCard: Boolean = false
    ): Long {
        if (inClaim) return activeToken
        inClaim = true
        try {
            val prevOwner = activeOwner
            activeOwner = owner
            activeBrowserTabId = if (owner == MediaOwner.BROWSER) browserTabId else -1
            val token = ++activeToken

            val dismissOldCard = !isSameVideoHandoff && (
                owner == MediaOwner.AUDIO_ENGINE ||
                suppressCard ||
                prevOwner != owner
            )

            // 1. Stop Browser playback + close Browser System PiP / Mini-PiP / InlinePlayer / OnlineVideoPip
            if (owner != MediaOwner.BROWSER) {
                if (!isSameVideoHandoff) {
                    MainActivity.dismissSystemPipForMediaTakeover()
                    if (OnlineVideoPip.active) OnlineVideoPip.close(pauseVideo = true, dismissCard = dismissOldCard)
                }
                BrowserState.pauseAllBrowserMedia(dismissCard = dismissOldCard)
            }

            // 2. Pause/dismiss PlayerActivity (and close its System PiP) when another source takes over
            if (owner != MediaOwner.PLAYER_VIDEO && owner != MediaOwner.LOCAL_VIDEO_PIP) {
                PlayerActivity.pauseOrDismissForFocusLoss()
            }

            // 3. Close in-app LocalVideoPip & any MediaHub System PiP when another source takes over (unless reclaiming it)
            if (owner != MediaOwner.LOCAL_VIDEO_PIP && !keepLocalVideoPip) {
                MediaHubActivity.dismissSystemPipForMediaTakeover()
                if (LocalVideoPip.active) LocalVideoPip.close(dismissCard = dismissOldCard)
            }

            // 4. Stop AudioEngine & dismiss AudioPlaybackService notification (4901) when video/browser takes over
            if (owner != MediaOwner.AUDIO_ENGINE && AudioEngine.hasTrack) {
                AudioEngine.stopAndClear(ctx)
            }

            // 5. Notification / Dynamic Island handoff:
            //    - AudioEngine or Vault video or cross-source switch: clear old BrowserMediaService (7913)
            //      synchronously BEFORE the new owner posts its own fresh card (0ms stale island!).
            if (owner == MediaOwner.AUDIO_ENGINE || suppressCard) {
                MediaNotif.forceDetachLocal()
                BrowserMediaService.live?.dismissNow()
            } else if (owner == MediaOwner.BROWSER && prevOwner != MediaOwner.BROWSER) {
                MediaNotif.forceDetachLocal()
            } else if (!isSameVideoHandoff && prevOwner == MediaOwner.BROWSER && owner == MediaOwner.PLAYER_VIDEO) {
                MediaNotif.stop()
                BrowserMediaService.live?.dismissNow()
            }

            return token
        } finally {
            inClaim = false
        }
    }

    fun releaseIfOwner(owner: MediaOwner, browserTabId: Int = -1) {
        if (activeOwner != owner) return
        if (owner == MediaOwner.BROWSER && browserTabId >= 0 && activeBrowserTabId != browserTabId) return
        activeOwner = MediaOwner.NONE
        activeBrowserTabId = -1
    }

    /**
     * Stops EVERY active media source (Browser + System PiP, PlayerActivity + System PiP,
     * LocalVideoPip, AudioEngine) when the user explicitly taps Close / Stop on Dynamic Island.
     */
    fun stopAll(ctx: Context? = null) {
        if (inClaim) return
        inClaim = true
        try {
            activeOwner = MediaOwner.NONE
            activeBrowserTabId = -1
            activeToken++
            MainActivity.dismissSystemPipForMediaTakeover()
            MediaHubActivity.dismissSystemPipForMediaTakeover()
            BrowserState.pauseAllBrowserMedia(dismissCard = false)
            PlayerActivity.pauseOrDismissForFocusLoss()
            if (LocalVideoPip.active) LocalVideoPip.close(dismissCard = false)
            if (OnlineVideoPip.active) OnlineVideoPip.close(pauseVideo = true, dismissCard = false)
            if (AudioEngine.hasTrack) AudioEngine.stopAndClear(ctx)
            MediaNotif.forceDetachLocal()
            MediaNotif.stop()
        } finally {
            inClaim = false
        }
    }
}
