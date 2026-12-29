package com.aurex.browser

import android.graphics.Rect
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
internal object ActiveInlinePlayerRegistry {
    @Volatile var active: AurexInlinePlatformPlayer? = null
    @Volatile var onStateChanged: (() -> Unit)? = null

    fun register(p: AurexInlinePlatformPlayer) {
        active = p
        onStateChanged?.invoke()
    }

    fun unregister(p: AurexInlinePlatformPlayer) {
        if (active === p) {
            active = null
            onStateChanged?.invoke()
        }
    }

    fun notifyStateChanged() {
        onStateChanged?.invoke()
    }

    fun hasActivePlayer(): Boolean = active != null
    fun isPipAllowed(): Boolean = active?.isPipAllowed() == true
    fun title(): String = active?.currentTitle().orEmpty()
    fun isPlaying(): Boolean = active?.isCurrentlyPlaying() == true
    fun isMuted(): Boolean = active?.isCurrentlyMuted() == true
    fun videoWidth(): Int = active?.currentVideoWidth() ?: 0
    fun videoHeight(): Int = active?.currentVideoHeight() ?: 0
    fun play(): Boolean = active?.playExternal() == true
    fun pause(): Boolean = active?.pauseExternal() == true
    fun togglePlayPause(): Boolean = active?.togglePlayPauseExternal() == true
    fun toggleMute(): Boolean = active?.toggleMuteExternal() == true
    fun seekTo(posMs: Long): Boolean = active?.seekToExternal(posMs) == true
    fun videoRectInWindow(): Rect? = active?.currentVideoRectInWindow()
    fun requestRelayoutForPip() { active?.requestRelayoutForPip() }
}
