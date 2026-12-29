package com.aurex.browser

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Universal cross-OEM / cross-Android (API 29–36) system-bar controller.
 *
 * Guarantees single-swipe gesture navigation (Home / Recents / Back) across
 * every Android version and OEM skin (AOSP/Pixel, Xiaomi HyperOS/MIUI, Samsung
 * One UI, OnePlus OxygenOS, OPPO ColorOS, Realme UI, Vivo FuntouchOS/OriginOS,
 * Motorola, Nothing OS) by clearing both modern WindowInsetsController
 * transient-swipe behavior and legacy decorView.systemUiVisibility /
 * WindowManager fullscreen flags.
 */
object AurexSystemBars {

    @Suppress("DEPRECATION")
    private const val LEGACY_IMMERSIVE_MASK =
        View.SYSTEM_UI_FLAG_IMMERSIVE or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LOW_PROFILE

    fun applyNormal(window: Window) {
        runCatching {
            @Suppress("DEPRECATION")
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
            val decor = window.decorView
            @Suppress("DEPRECATION")
            val curVis = decor.systemUiVisibility
            val cleanedVis = curVis and LEGACY_IMMERSIVE_MASK.inv()
            if (cleanedVis != curVis) {
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = cleanedVis
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (decor.systemGestureExclusionRects.isNotEmpty()) {
                    decor.systemGestureExclusionRects = emptyList()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { ic ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        ic.systemBarsBehavior = WindowInsetsController.BEHAVIOR_DEFAULT
                    } else {
                        @Suppress("DEPRECATION")
                        ic.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_BARS_BY_SWIPE
                    }
                    ic.show(WindowInsets.Type.systemBars())
                }
            }
            val ctrl = WindowCompat.getInsetsController(window, decor)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            ctrl.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun applyImmersive(window: Window) {
        runCatching {
            val decor = window.decorView
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { ic ->
                    ic.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    ic.hide(WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = decor.systemUiVisibility or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
            val ctrl = WindowCompat.getInsetsController(window, decor)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
