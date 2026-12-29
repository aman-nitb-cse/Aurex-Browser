package com.aurex.browser

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class AurexApp : Application() {

    private fun runPendingExitCleanupIfNeeded() {
        runCatching {
            val flSp = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
            val clearCook = flSp.getBoolean("flutter.clearOnExitCookies", false)
            val clearCache = flSp.getBoolean("flutter.clearOnExitCache", false)
            val pending = flSp.getBoolean("flutter.clearOnExitPending", false)
            if (!pending) return
            flSp.edit().putBoolean("flutter.clearOnExitPending", false).commit()
            if (clearCache) CacheManager.cleanOnExit(this)
            if (clearCook) {
                runCatching { WebStorage.getInstance().deleteAllData() }
                runCatching { WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword() }
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.removeAllCookies { runCatching { cm.flush() } }
                    cm.flush()
                }
            }
        }
    }

    override fun onCreate() {
        StartupTimer.markAppStart()
        super.onCreate()
        PerfTier.init(this)
        runPendingExitCleanupIfNeeded()
        AurexCrashVault.init(this)
        Haptics.init(this)
        android.util.Log.i("AurexRustCore", "Rust core ready: ${AurexRustCore.version()} (native=${AurexRustCore.isAvailable})")
        AurexAdBlocker.warmUp(this)

        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.START_SAFE_BROWSING)) {
                WebViewCompat.startSafeBrowsing(this, null)
            }
        }

        Thread({
            if (NetworkAdvisor.isOnline(this)) {
                AurexDns.prewarm("www.google.com")
                AurexDns.prewarm("m.youtube.com")
                AurexDns.prewarm("www.youtube.com")
                AurexDns.prewarm("i.ytimg.com")
                AurexDns.prewarm("github.com")
                AurexDns.prewarm("en.m.wikipedia.org")
            }
            runCatching { CacheManager.autoTrimIfNeeded(this) }
        }, "aurex-boot-io").apply { isDaemon = true; start() }

        Looper.myQueue().addIdleHandler {
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()
                CookieManager.getInstance()
                WebSettings.getDefaultUserAgent(this)
            }
            false
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || aggressive) {
            AurexAdBlocker.trimCache()
            AurexMediaHub.invalidateScanCache()
            AurexHttp.trim()
            OkHttpStreamDataSource.trim()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        AurexAdBlocker.trimCache()
        AurexMediaHub.invalidateScanCache()
        AurexHttp.trim()
        OkHttpStreamDataSource.trim()
    }
}
