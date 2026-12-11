package com.aurex.browser

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper

/** App-scoped services shared by the browser UI, PlayerActivity and DownloadService. */
class AurexApp : Application() {
    lateinit var downloads: DownloadManager
        private set

    /** The phone's language can change while the app lives: "Auto" (app and website language) follows it. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLang.onSystemLocaleChanged()
    }

    override fun onCreate() {
        StartupTimer.markAppStart()
        super.onCreate()
        PerfTier.init(this)
        NotifIsland.init(this)
        AppLog.init(this)
        AppLang.init(this)   // app language + website language (Lang.kt)
        AppLang.onReady = {
            // notifications are not Compose: redraw them once the language / its translations are ready
            runCatching { DownloadService.update(this, DownloadManager.current?.items?.toList().orEmpty()) }
            runCatching { BrowserMediaService.live?.refresh() }
        }
        Haptics.init(this)
        VideoDl.load(this)
        downloads = DownloadManager(this)
        // Warm the shared AdBlocker off the UI thread immediately so EasyList/hosts are ready before first navigation!
        AdBlocker.shared(this)
        // Offload cold-start disk house-keeping (stale cookie cleanup + .nomedia sync) + boot DNS prewarm off UI thread.
        Thread({
            val spBoot = getSharedPreferences("liquid", MODE_PRIVATE)
            if (NetworkAdvisor.isOnline(this)) {
                val engIdx = spBoot.getInt("engine", 0)
                val engHost = when (engIdx) {
                    1 -> "duckduckgo.com"
                    2 -> "www.bing.com"
                    3 -> "search.brave.com"
                    4 -> "search.yahoo.com"
                    else -> "www.google.com"
                }
                AurexDns.prewarm(engHost)
                AurexDns.prewarm("m.youtube.com")
                AurexDns.prewarm("i.ytimg.com")
                AurexDns.prewarm("image.tmdb.org")
                AurexDns.prewarm("blogger.googleusercontent.com")
                AurexDns.prewarm("m.media-amazon.com")
            }
            runCatching { cacheDir.listFiles { f -> f.name.startsWith("ytdlp_cookies_") }?.forEach { it.delete() } }
            runCatching { CacheManager.autoTrimIfNeeded(this) }
            runCatching { MediaVisibility.sync(this) }
            runCatching { VideoVault.clearShareCache(this) }
            runCatching { Favicons.cleanLegacyCaches(this) }
            val netAware = getSharedPreferences("liquid", MODE_PRIVATE).getBoolean("networkAware", true)
            val allowNetBootPrefetch = !PerfTier.low && NetworkAdvisor.shouldPrefetch(this, netAware)
            runCatching {
                val ow = MediaHubStore.onlineWatchHistory(this)
                if (ow.isNotEmpty()) {
                    val cap = if (PerfTier.low) 3 else 6
                    MediaThumbCache.prefetchOnlineThumbs(this, ow.take(cap).map { it.pageUrl }, diskOnly = !allowNetBootPrefetch)
                }
            }
            if (!PerfTier.low) {
                runCatching { MediaHubStore.startLiveSync(this) }
            }
        }, "aurex-boot-io").apply { isDaemon = true; start() }
        // Tier-aware cold-start warmup:
        //  - LOW-end phones: skip eager warmup completely (yt-dlp unpacks on-demand when a video is downloaded).
        //  - BALANCED: defer 4s so startup & first page render stay silky smooth.
        //  - HIGH: defer 800ms to avoid competing with Frame 1 UI draw.
        if (PerfTier.low) {
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { MediaHubStore.startLiveSync(this) }
            }, 1_600L)
        }
        if (VideoDl.enabled && !PerfTier.low) {
            val delayMs = if (PerfTier.balanced) 4_500L else 1_200L
            Handler(Looper.getMainLooper()).postDelayed({
                val netAware = getSharedPreferences("liquid", MODE_PRIVATE).getBoolean("networkAware", true)
                if (VideoDl.enabled && !PerfTier.low && NetworkAdvisor.shouldPrefetch(this, netAware)) {
                    YtDlpEngine.warmUpAsync(this)
                }
            }, delayMs)
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || aggressive) {
            GlassBackdrop.trimAll()
            if (aggressive) { StartWallpaper.trim(); StaticDaybreakCache.trim() }
            Favicons.trim(aggressive)
            MediaHubStore.trimCaches(aggressive)
            VideoVault.trim(aggressive)
            YtDlpEngine.trimCache(aggressive)
            SearchSuggestions.trim(aggressive)
            AurexHttp.trim(); OkHttpStreamDataSource.trim()
            DownloadManager.trimSockets()
            BrowserState.onMemoryPressure(aggressive)
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        GlassBackdrop.trimAll()
        StartWallpaper.trim()
        StaticDaybreakCache.trim()
        Favicons.trim(aggressive = true)
        MediaHubStore.trimCaches(aggressive = true)
        VideoVault.trim(aggressive = true)
        YtDlpEngine.trimCache(aggressive = true)
        SearchSuggestions.trim(aggressive = true)
        AurexHttp.trim(); OkHttpStreamDataSource.trim()
        DownloadManager.trimSockets()
        BrowserState.onMemoryPressure(aggressive = true)
    }
}
