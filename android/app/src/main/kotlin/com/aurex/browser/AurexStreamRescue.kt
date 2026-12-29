package com.aurex.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal object AurexStreamRescue {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val EMPTY_BYTES = ByteArray(0)
    private var activeCleanup: (() -> Unit)? = null

    private fun deriveOrigin(raw: String): String {
        val u = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return ""
        val scheme = u.scheme?.lowercase(Locale.US) ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        val host = u.host?.takeIf { it.isNotBlank() } ?: return ""
        val port = u.port
        val defPort = if (scheme == "https") 443 else 80
        return if (port > 0 && port != defPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    private fun isStaticAsset(path: String): Boolean {
        val dot = path.lastIndexOf('.')
        if (dot < 0 || dot >= path.length - 1) return false
        return when (path.substring(dot + 1).lowercase(Locale.US)) {
            "css", "png", "jpg", "jpeg", "webp", "gif", "svg", "ico", "woff", "woff2", "ttf", "otf" -> true
            else -> false
        }
    }

    private fun classifyUrl(url: String, accept: String?): String? {
        val low = url.lowercase(Locale.US)
        val path = low.substringBefore('#').substringBefore('?')
        if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".cmfv") || path.endsWith(".cmfa") || path.endsWith(".vtt") || path.endsWith(".srt")) return null
        if (path.endsWith("/init.mp4") || low.contains("/segment") || low.contains("/chunk-")) return null
        if (low.contains("doubleclick") || low.contains("googlesyndication") || low.contains("/vast") || low.contains("vpaid") || low.contains("/ads/") || low.contains("adserver") || low.contains("preroll")) return null
        val acc = accept.orEmpty().lowercase(Locale.US)
        return when {
            path.endsWith(".m3u8") || path.endsWith("/master.txt") || path.endsWith("/playlist.txt") || low.contains(".m3u8?") || low.contains("format=m3u8") || low.contains("mpegurl") || acc.contains("mpegurl") -> "HLS"
            path.endsWith(".mpd") || low.contains(".mpd?") || low.contains("format=mpd") || low.contains("dash+xml") || acc.contains("dash+xml") -> "DASH"
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") || low.contains("mime=video/mp4") || low.contains("mime=video%2fmp4") -> "MP4"
            path.endsWith(".webm") || low.contains("mime=video/webm") || low.contains("mime=video%2fwebm") -> "WEBM"
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac") || path.endsWith(".ogg") || path.endsWith(".opus") || low.contains("mime=audio/") || low.contains("mime=audio%2f") -> "AUDIO"
            acc.startsWith("video/") -> if (acc.contains("webm")) "WEBM" else "MP4"
            acc.startsWith("audio/") -> "AUDIO"
            else -> null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun rescue(
        activity: Activity,
        targetUrl: String,
        timeoutMs: Long,
        isYouTube: Boolean,
        onComplete: (Map<String, Any>) -> Unit
    ) {
        val cleanUrl = targetUrl.trim()
        val host = runCatching { Uri.parse(cleanUrl).host }.getOrNull()
        if (!cleanUrl.startsWith("http", true) || AurexAdBlocker.isHandsOffHost(host)) {
            onComplete(mapOf("ok" to false, "streams" to emptyList<Map<String, Any>>()))
            return
        }

        mainHandler.post {
            activeCleanup?.invoke()
            activeCleanup = null

            val finished = AtomicBoolean(false)
            val collected = ArrayList<Map<String, Any>>()
            val seen = HashSet<String>()
            var foundYtVid = false
            var foundYtAud = false
            var foundPrimaryStream = false
            var foundAdaptiveManifest = false
            var pageTitle = ""
            var resolvedUa = ""
            var webView: WebView? = null
            var earlyFinishRunnable: Runnable? = null

            fun finishNow() {
                if (!finished.compareAndSet(false, true)) return
                earlyFinishRunnable?.let { mainHandler.removeCallbacks(it) }
                earlyFinishRunnable = null
                activeCleanup = null
                val snapshot = synchronized(collected) { ArrayList(collected) }
                val wv = webView
                webView = null
                if (wv != null) {
                    runCatching { wv.stopLoading() }
                    runCatching { wv.loadUrl("about:blank") }
                    runCatching { wv.removeJavascriptInterface("AurexRescue") }
                    runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
                    runCatching { wv.destroy() }
                }
                onComplete(mapOf(
                    "ok" to snapshot.isNotEmpty(),
                    "title" to pageTitle,
                    "ua" to resolvedUa,
                    "streams" to snapshot
                ))
            }

            fun scheduleEarlyFinish(delayMs: Long, replaceShorter: Boolean = false) {
                if (finished.get()) return
                if (earlyFinishRunnable != null && !replaceShorter) return
                earlyFinishRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable { finishNow() }
                earlyFinishRunnable = r
                mainHandler.postDelayed(r, delayMs)
            }

            fun recordStream(
                url: String,
                kind: String,
                sizeBytes: Long,
                referer: String,
                origin: String,
                ua: String,
                inlinePlaylist: String = ""
            ) {
                if (finished.get() || !url.startsWith("http", true) || url.length > 4096) return
                val urlHost = runCatching { Uri.parse(url).host }.getOrNull()
                if (AurexAdBlocker.isHandsOffHost(urlHost)) return
                val effRef = referer.trim().ifBlank { cleanUrl }
                val effOrg = origin.trim().takeIf { it.startsWith("http", true) } ?: deriveOrigin(effRef)
                val effUa = ua.trim().ifBlank { resolvedUa }
                val cookie = if (!AurexAdBlocker.isHandsOffHost(host) && !AurexAdBlocker.isHandsOffHost(urlHost)) {
                    runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
                } else ""
                val key = "$kind|$url"
                synchronized(collected) {
                    if (!seen.add(key) && inlinePlaylist.isEmpty()) return
                    if (collected.size >= 24) return
                    collected.add(mapOf(
                        "url" to url,
                        "kind" to kind,
                        "sizeBytes" to sizeBytes,
                        "referer" to effRef,
                        "origin" to effOrg,
                        "ua" to effUa,
                        "cookie" to cookie,
                        "inlinePlaylist" to inlinePlaylist.take(260000)
                    ))
                }
                if (kind == "YT_VID") foundYtVid = true
                if (kind == "YT_AUD") foundYtAud = true
                if (kind == "HLS" || kind == "DASH" || kind == "MP4" || kind == "WEBM") foundPrimaryStream = true
                if (kind == "HLS" || kind == "DASH") foundAdaptiveManifest = true
                if (isYouTube && ((foundYtVid && foundYtAud) || foundAdaptiveManifest)) {
                    scheduleEarlyFinish(300L, replaceShorter = true)
                } else if (isYouTube && (foundYtVid || foundPrimaryStream)) {
                    scheduleEarlyFinish(650L)
                } else if (!isYouTube && foundAdaptiveManifest) {
                    scheduleEarlyFinish(300L, replaceShorter = true)
                } else if (!isYouTube && foundPrimaryStream) {
                    scheduleEarlyFinish(480L)
                }
            }

            fun captureYtPlayback(uri: Uri, ref: String, org: String, ua: String) {
                if (uri.getQueryParameter("ump") == "1" || uri.getQueryParameter("srfvp") == "1") return
                val mime = uri.getQueryParameter("mime").orEmpty().lowercase(Locale.US)
                val kind = when {
                    mime.startsWith("video/") -> "YT_VID"
                    mime.startsWith("audio/") -> "YT_AUD"
                    else -> return
                }
                val clen = uri.getQueryParameter("clen")?.toLongOrNull() ?: -1L
                if (clen in 0L..16383L) return
                val raw = uri.toString()
                val qIdx = raw.indexOf('?')
                if (qIdx < 0) return
                val base = raw.substring(0, qIdx)
                val kept = raw.substring(qIdx + 1).split('&').filter { part ->
                    val k = part.substringBefore('=').lowercase(Locale.US)
                    k.isNotEmpty() && k != "range" && k != "rn" && k != "rbuf" && k != "alr"
                }
                if (kept.isEmpty()) return
                recordStream("$base?${kept.joinToString("&")}", kind, clen, ref, org, ua)
            }

            try {
                if (activity.isFinishing || activity.isDestroyed) {
                    finishNow()
                    return@post
                }
                val wv = WebView(activity)
                webView = wv
                wv.alpha = 0f
                wv.isClickable = false
                wv.isFocusable = false
                wv.isFocusableInTouchMode = false
                wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                    val liveMajor = if (android.os.Build.VERSION.SDK_INT >= 26) {
                        runCatching { WebView.getCurrentWebViewPackage()?.versionName }
                            .getOrNull()
                            ?.substringBefore('.')
                            ?.takeIf { it.toIntOrNull() in 80..400 }
                    } else null
                    val maj = liveMajor ?: "136"
                    userAgentString = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$maj.0.0.0 Mobile Safari/537.36"
                }
                resolvedUa = wv.settings.userAgentString.orEmpty()

                wv.addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onStream(url: String?, kind: String?, frameUrl: String?, frameOrigin: String?) {
                        if (url.isNullOrBlank()) return
                        recordStream(
                            url.trim(),
                            kind?.ifBlank { "MP4" } ?: "MP4",
                            -1L,
                            frameUrl.orEmpty(),
                            frameOrigin.orEmpty(),
                            resolvedUa
                        )
                    }

                    @JavascriptInterface
                    fun onManifest(url: String?, kind: String?, text: String?, frameUrl: String?, frameOrigin: String?) {
                        if (url.isNullOrBlank() || text.isNullOrBlank()) return
                        recordStream(
                            url.trim(),
                            kind?.ifBlank { "HLS" } ?: "HLS",
                            -1L,
                            frameUrl.orEmpty(),
                            frameOrigin.orEmpty(),
                            resolvedUa,
                            text
                        )
                    }

                    @JavascriptInterface
                    fun onTitle(t: String?) {
                        val clean = t?.trim().orEmpty()
                        if (clean.isNotEmpty() && pageTitle.isEmpty()) pageTitle = clean
                    }
                }, "AurexRescue")

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        val req = request ?: return null
                        val uri = req.url ?: return null
                        val scheme = uri.scheme ?: return null
                        if (!scheme.equals("https", true) && !scheme.equals("http", true)) return null
                        val reqHost = uri.host.orEmpty()
                        val reqUrl = uri.toString()
                        val hdrs = req.requestHeaders
                        val accept = hdrs?.get("Accept") ?: hdrs?.get("accept")

                        if (!req.isForMainFrame && AurexAdBlocker.shouldBlock(reqUrl, reqHost, host.orEmpty(), accept, hdrs)) {
                            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
                        }

                        if (!req.isForMainFrame) {
                            val path = uri.path.orEmpty()
                            val lowPath = path.lowercase(Locale.US)
                            val ref = hdrs?.get("Referer") ?: hdrs?.get("referer").orEmpty()
                            val org = hdrs?.get("Origin") ?: hdrs?.get("origin").orEmpty()
                            val ua = hdrs?.get("User-Agent") ?: hdrs?.get("user-agent").orEmpty()
                            if (lowPath == "/videoplayback" && reqHost.endsWith("googlevideo.com", true)) {
                                captureYtPlayback(uri, ref, org, ua)
                                return null
                            }
                            if (path.isNotEmpty() && isStaticAsset(path) && !reqUrl.contains(".m3u8", true) && !reqUrl.contains("mpegurl", true)) {
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY_BYTES))
                            }
                            classifyUrl(reqUrl, accept)?.let { kind ->
                                recordStream(reqUrl, kind, -1L, ref, org, ua)
                            }
                        }
                        return null
                    }

                    override fun onPageCommitVisible(view: WebView?, url: String?) {
                        if (finished.get()) return
                        view?.evaluateJavascript(RESCUE_PROBE_JS, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (finished.get()) return
                        val t = view?.title?.trim().orEmpty()
                        if (t.isNotEmpty() && pageTitle.isEmpty()) pageTitle = t
                        view?.evaluateJavascript(RESCUE_PROBE_JS, null)
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        val crashed = if (android.os.Build.VERSION.SDK_INT >= 26) detail?.didCrash() == true else false
                        AurexCrashVault.recordRendererGone("StreamRescue", crashed, host.orEmpty())
                        finishNow()
                        return true
                    }
                }

                val root = activity.window?.decorView as? ViewGroup
                if (root != null) {
                    root.addView(wv, FrameLayout.LayoutParams(1, 1))
                }
                val timeoutRunnable = Runnable { finishNow() }
                activeCleanup = {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    finishNow()
                }
                mainHandler.postDelayed(timeoutRunnable, timeoutMs.coerceIn(3000L, 12000L))
                wv.loadUrl(cleanUrl)
            } catch (_: Throwable) {
                finishNow()
            }
        }
    }

    private const val RESCUE_PROBE_JS = """(function(){
try{
 var B=window.AurexRescue;if(!B)return;
 if(document.title)B.onTitle(document.title);
 var fr=String(location.href||''),fo=String(location.origin||'');
 function report(u,k){
  try{
   if(!u||typeof u!=='string')return;
   u=new URL(u,document.baseURI).href;
   if(u.indexOf('http')!==0)return;
   B.onStream(u,k||'MP4',fr,fo);
  }catch(e){}
 }
 function muteAndPlay(){
  try{
   var vs=document.querySelectorAll('video,audio');
   for(var i=0;i<vs.length;i++){
    var v=vs[i];
    v.muted=true;v.volume=0;
    var s=v.currentSrc||v.getAttribute('src')||'';
    if(s&&s.indexOf('blob:')!==0)report(s,/\.m3u8/i.test(s)?'HLS':(/\.mpd/i.test(s)?'DASH':'MP4'));
    try{var p=v.play();if(p&&p.catch)p.catch(function(){});}catch(e){}
   }
   var btns=document.querySelectorAll('.ytp-large-play-button,.ytp-play-button,button[aria-label*="Play" i],.vjs-big-play-button,.jw-icon-display,.plyr__control--overlaid');
   for(var j=0;j<btns.length&&j<2;j++){try{btns[j].click();}catch(e){}}
  }catch(e){}
 }
 function probeGlobals(){
  try{
   var mp=document.getElementById('movie_player');
   var pr=(mp&&typeof mp.getPlayerResponse==='function')?mp.getPlayerResponse():window.ytInitialPlayerResponse;
   if(pr&&pr.streamingData){
    if(pr.streamingData.hlsManifestUrl)report(pr.streamingData.hlsManifestUrl,'HLS');
    if(pr.streamingData.dashManifestUrl)report(pr.streamingData.dashManifestUrl,'DASH');
    (pr.streamingData.adaptiveFormats||[]).forEach(function(f){
     if(!f||!f.url)return;
     var mt=String(f.mimeType||'').toLowerCase();
     if(mt.indexOf('video/')===0)report(f.url,'YT_VID');
     else if(mt.indexOf('audio/')===0)report(f.url,'YT_AUD');
    });
    (pr.streamingData.formats||[]).forEach(function(f){if(f&&f.url)report(f.url,'YT_VID');});
   }
   if(window.html5player){
    var hp=window.html5player;
    var hls=(typeof hp.getHLS==='function'?hp.getHLS():hp.url_hls)||'';
    var hi=(typeof hp.getVideoUrlHigh==='function'?hp.getVideoUrlHigh():hp.url_high)||'';
    if(hls)report(hls,'HLS');
    if(hi)report(hi,'MP4');
   }
   if(typeof window.jwplayer==='function'){
    var jp=window.jwplayer(),it=jp&&jp.getPlaylistItem?jp.getPlaylistItem():null;
    if(it){
     if(it.file)report(it.file,/\.m3u8/i.test(it.file)?'HLS':'MP4');
     if(Array.isArray(it.sources))it.sources.forEach(function(s){if(s&&s.file)report(s.file,/\.m3u8/i.test(s.file)?'HLS':'MP4');});
    }
   }
  }catch(e){}
 }
 muteAndPlay();
 probeGlobals();
 setTimeout(probeGlobals,350);
 setTimeout(muteAndPlay,650);
 setTimeout(probeGlobals,1100);
}catch(e){}
})();"""
}
