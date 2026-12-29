package com.aurex.browser

import android.app.ActivityManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle

/**
 * Dedicated standalone window/task for Aurex Player so it appears separately
 * in Android Recents with its own Aurex Player logo & title, never merging
 * with Aurex Browser or Installed Web Apps.
 */
class AurexPlayerActivity : MainActivity() {
    companion object {
        const val EXTRA_PLAY_URL = "aurex_player_play_url"
        const val EXTRA_PLAY_TITLE = "aurex_player_play_title"
        const val EXTRA_PLAY_POS_MS = "aurex_player_play_pos_ms"
        const val EXTRA_PLAY_DUR_MS = "aurex_player_play_dur_ms"
        const val EXTRA_PLAY_POSTER = "aurex_player_play_poster"
        const val EXTRA_RETURN_TO_WEBAPP = "aurex_player_return_to_webapp"
        const val EXTRA_PLAY_STREAM_URL = "aurex_player_stream_url"
        const val EXTRA_PLAY_REFERER = "aurex_player_referer"
        const val EXTRA_PLAY_UA = "aurex_player_ua"
        const val EXTRA_PLAY_COOKIE = "aurex_player_cookie"
        const val EXTRA_PLAY_IS_HLS = "aurex_player_is_hls"
        const val EXTRA_PLAY_IS_DASH = "aurex_player_is_dash"
        const val EXTRA_PLAY_SUBTITLES = "aurex_player_subtitles"
    }

    override fun isStandalonePlayerActivity(): Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyPlayerTaskDescription()
    }

    private fun applyPlayerTaskDescription() {
        runCatching {
            val icon = runCatching {
                BitmapFactory.decodeResource(resources, R.mipmap.ic_media_launcher)
            }.getOrNull()
            val bg = Color.parseColor("#0B0E17")
            if (icon != null) {
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription("Aurex Player", icon, bg))
            } else if (Build.VERSION.SDK_INT >= 33) {
                setTaskDescription(
                    ActivityManager.TaskDescription.Builder()
                        .setLabel("Aurex Player")
                        .setIcon(R.mipmap.ic_media_launcher)
                        .setPrimaryColor(bg)
                        .build()
                )
            } else {
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription("Aurex Player"))
            }
        }
    }
}
