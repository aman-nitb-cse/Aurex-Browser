package com.aurex.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

internal data class PlayerConfig(
    val rememberSpeed: Boolean,
    val rememberBrightness: Boolean,
    val rememberVolume: Boolean,
    val resumePlayback: Boolean,
    val doubleTapSeekSec: Int,
    val holdSpeed: Float,
    val swipeGestures: Boolean,
    val autoLandscape: Boolean,
    val autoPlayNext: Boolean,
    val savedSpeed: Float,
    val savedBrightness: Float,
    val savedVolume: Float
)

/**
 * Unified persistent settings for Aurex Video Player (`PlayerActivity` + `InlinePlayer`)
 * and Settings → Player settings. Backed by SharedPreferences("liquid") with a reactive
 * Compose [version] counter so live toggles apply immediately without restarting playback.
 */
internal object PlayerPrefs {
    private const val PREFS = "liquid"
    private const val K_REM_SPEED = "playerRemSpeed"
    private const val K_REM_BRIGHTNESS = "playerRemBrightness"
    private const val K_REM_VOLUME = "playerRemVolume"
    private const val K_RESUME = "playerResumePos"
    private const val K_SEEK_SEC = "playerSeekSec"
    private const val K_HOLD_SPEED = "playerHoldSpeed"
    private const val K_SWIPE_GESTURES = "playerSwipeGestures"
    private const val K_AUTO_LANDSCAPE = "autoLandscape"
    private const val K_AUTO_NEXT = "playerAutoNext"
    private const val K_SAVED_SPEED = "playerSavedSpeed"
    private const val K_SAVED_BRIGHTNESS = "playerSavedBrightness"
    private const val K_SAVED_VOLUME = "playerSavedVolume"

    val SEEK_OPTIONS = listOf(5, 10, 15, 30)
    val HOLD_SPEED_OPTIONS = listOf(1.5f, 2f, 2.5f, 3f)

    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun rememberSpeed(ctx: Context): Boolean = sp(ctx).getBoolean(K_REM_SPEED, true)
    fun rememberBrightness(ctx: Context): Boolean = sp(ctx).getBoolean(K_REM_BRIGHTNESS, true)
    fun rememberVolume(ctx: Context): Boolean = sp(ctx).getBoolean(K_REM_VOLUME, true)
    fun resumePlayback(ctx: Context): Boolean = sp(ctx).getBoolean(K_RESUME, true)
    fun doubleTapSeekSec(ctx: Context): Int = sp(ctx).getInt(K_SEEK_SEC, 10).let { if (it in SEEK_OPTIONS) it else 10 }
    fun holdSpeed(ctx: Context): Float = sp(ctx).getFloat(K_HOLD_SPEED, 2f).coerceIn(1.25f, 4f)
    fun swipeGestures(ctx: Context): Boolean = sp(ctx).getBoolean(K_SWIPE_GESTURES, true)
    fun autoLandscape(ctx: Context): Boolean = sp(ctx).getBoolean(K_AUTO_LANDSCAPE, true)
    fun autoPlayNext(ctx: Context): Boolean = sp(ctx).getBoolean(K_AUTO_NEXT, true)

    fun savedSpeed(ctx: Context): Float = sp(ctx).getFloat(K_SAVED_SPEED, 1f).coerceIn(0.25f, 4f)
    fun savedBrightness(ctx: Context): Float = sp(ctx).getFloat(K_SAVED_BRIGHTNESS, -1f)
    fun savedVolume(ctx: Context): Float = sp(ctx).getFloat(K_SAVED_VOLUME, -1f)

    fun config(ctx: Context): PlayerConfig {
        val p = sp(ctx)
        val seekRaw = p.getInt(K_SEEK_SEC, 10)
        return PlayerConfig(
            rememberSpeed = p.getBoolean(K_REM_SPEED, true),
            rememberBrightness = p.getBoolean(K_REM_BRIGHTNESS, true),
            rememberVolume = p.getBoolean(K_REM_VOLUME, true),
            resumePlayback = p.getBoolean(K_RESUME, true),
            doubleTapSeekSec = if (seekRaw in SEEK_OPTIONS) seekRaw else 10,
            holdSpeed = p.getFloat(K_HOLD_SPEED, 2f).coerceIn(1.25f, 4f),
            swipeGestures = p.getBoolean(K_SWIPE_GESTURES, true),
            autoLandscape = p.getBoolean(K_AUTO_LANDSCAPE, true),
            autoPlayNext = p.getBoolean(K_AUTO_NEXT, true),
            savedSpeed = p.getFloat(K_SAVED_SPEED, 1f).coerceIn(0.25f, 4f),
            savedBrightness = p.getFloat(K_SAVED_BRIGHTNESS, -1f),
            savedVolume = p.getFloat(K_SAVED_VOLUME, -1f)
        )
    }

    fun setRememberSpeed(ctx: Context, on: Boolean, currentSpeed: Float? = null) {
        val ed = sp(ctx).edit().putBoolean(K_REM_SPEED, on)
        if (on && currentSpeed != null) ed.putFloat(K_SAVED_SPEED, currentSpeed.coerceIn(0.25f, 4f))
        else if (!on) ed.remove(K_SAVED_SPEED)
        ed.apply()
        version++
    }

    fun setRememberBrightness(ctx: Context, on: Boolean, currentBrightness: Float? = null) {
        val ed = sp(ctx).edit().putBoolean(K_REM_BRIGHTNESS, on)
        if (on && currentBrightness != null && currentBrightness >= 0.02f) {
            ed.putFloat(K_SAVED_BRIGHTNESS, currentBrightness.coerceIn(0.02f, 1f))
        } else if (!on) {
            ed.remove(K_SAVED_BRIGHTNESS)
        }
        ed.apply()
        version++
    }

    fun setRememberVolume(ctx: Context, on: Boolean, currentVolume: Float? = null) {
        val ed = sp(ctx).edit().putBoolean(K_REM_VOLUME, on)
        if (on && currentVolume != null && currentVolume >= 0f) {
            ed.putFloat(K_SAVED_VOLUME, currentVolume.coerceIn(0f, 1f))
        } else if (!on) {
            ed.remove(K_SAVED_VOLUME)
        }
        ed.apply()
        version++
    }

    fun setResumePlayback(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_RESUME, on).apply()
        version++
    }

    fun setDoubleTapSeekSec(ctx: Context, sec: Int) {
        val safe = if (sec in SEEK_OPTIONS) sec else 10
        sp(ctx).edit().putInt(K_SEEK_SEC, safe).apply()
        version++
    }

    fun setHoldSpeed(ctx: Context, speed: Float) {
        sp(ctx).edit().putFloat(K_HOLD_SPEED, speed.coerceIn(1.25f, 4f)).apply()
        version++
    }

    fun setSwipeGestures(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_SWIPE_GESTURES, on).apply()
        version++
    }

    fun setAutoLandscape(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_AUTO_LANDSCAPE, on).apply()
        BrowserState.syncAutoLandscape(on)
        version++
    }

    fun setAutoPlayNext(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_AUTO_NEXT, on).apply()
        version++
    }

    fun saveSpeedIfEnabled(ctx: Context, speed: Float) {
        val p = sp(ctx)
        if (!p.getBoolean(K_REM_SPEED, true)) return
        p.edit().putFloat(K_SAVED_SPEED, speed.coerceIn(0.25f, 4f)).apply()
        version++
    }

    fun saveBrightnessIfEnabled(ctx: Context, brightness: Float) {
        val p = sp(ctx)
        if (!p.getBoolean(K_REM_BRIGHTNESS, true)) return
        p.edit().putFloat(K_SAVED_BRIGHTNESS, brightness.coerceIn(0.02f, 1f)).apply()
        version++
    }

    fun saveVolumeIfEnabled(ctx: Context, volume: Float) {
        val p = sp(ctx)
        if (!p.getBoolean(K_REM_VOLUME, true)) return
        p.edit().putFloat(K_SAVED_VOLUME, volume.coerceIn(0f, 1f)).apply()
        version++
    }

    fun holdSpeedLabel(v: Float): String {
        val r = (v * 100f).toInt()
        return when {
            r % 100 == 0 -> "${r / 100}x"
            r % 10 == 0 -> String.format(Locale.US, "%.1fx", v)
            else -> String.format(Locale.US, "%.2fx", v)
        }
    }

    fun reset(ctx: Context) {
        sp(ctx).edit()
            .putBoolean(K_REM_SPEED, true)
            .putBoolean(K_REM_BRIGHTNESS, true)
            .putBoolean(K_REM_VOLUME, true)
            .putBoolean(K_RESUME, true)
            .putInt(K_SEEK_SEC, 10)
            .putFloat(K_HOLD_SPEED, 2f)
            .putBoolean(K_SWIPE_GESTURES, true)
            .putBoolean(K_AUTO_LANDSCAPE, true)
            .putBoolean(K_AUTO_NEXT, true)
            .remove(K_SAVED_SPEED)
            .remove(K_SAVED_BRIGHTNESS)
            .remove(K_SAVED_VOLUME)
            .apply()
        BrowserState.syncAutoLandscape(true)
        version++
    }
}
