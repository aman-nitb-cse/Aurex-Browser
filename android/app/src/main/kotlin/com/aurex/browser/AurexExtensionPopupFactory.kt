package com.aurex.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Native PlatformView Factory for rendering Extension Popups (`default_popup`)
 * inside Aurex's Liquid Glass Popup Sheet.
 *
 * Serves unpacked extension assets from `https://aurex-ext.local/<extId>/...`
 * so ES modules, relative CSS/JS/icons, and `chrome.runtime.getURL()` work cleanly
 * without `file://` CORS restrictions, and auto-reports content height via ResizeObserver.
 */
class AurexExtensionPopupFactory(
    private val messenger: BinaryMessenger
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var warmWebView: WebView? = null
        @Volatile private var warmDarkMode: Boolean = true
        @Volatile private var warmPending = false

        fun scheduleWarmSpare(appCtx: Context, darkMode: Boolean = warmDarkMode) {
            val ctx = appCtx.applicationContext
            warmDarkMode = darkMode
            mainHandler.post {
                if (warmWebView != null || warmPending) return@post
                warmPending = true
                Looper.myQueue().addIdleHandler {
                    warmPending = false
                    if (warmWebView == null) {
                        runCatching {
                            val themed = AurexWebViewThemeContext(ctx, initialDark = warmDarkMode)
                            val wv = WebView(MutableContextWrapper(themed))
                            wv.setBackgroundColor(Color.TRANSPARENT)
                            if (android.os.Build.VERSION.SDK_INT >= 26) {
                                // Keep spare renderer bound (not waived) so Android does not
                                // silently kill it before the popup opens.
                                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false)
                            }
                            wv.webViewClient = object : WebViewClient() {
                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    if (warmWebView === view) {
                                        warmWebView = null
                                    }
                                    runCatching { view?.destroy() }
                                    return true
                                }
                            }
                            warmWebView = wv
                        }
                    }
                    false
                }
            }
        }

        fun takeWebView(context: Context, darkMode: Boolean): WebView {
            val cached = warmWebView
            if (cached != null && warmDarkMode == darkMode) {
                warmWebView = null
                val wrapper = cached.context as? MutableContextWrapper
                wrapper?.baseContext = AurexWebViewThemeContext(context, initialDark = darkMode)
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    runCatching { cached.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
                }
                scheduleWarmSpare(context.applicationContext, darkMode)
                return cached
            }
            if (cached != null) {
                warmWebView = null
                runCatching { cached.destroy() }
            }
            scheduleWarmSpare(context.applicationContext, darkMode)
            return WebView(MutableContextWrapper(AurexWebViewThemeContext(context, initialDark = darkMode)))
        }

        fun disposePool() {
            mainHandler.post {
                val wv = warmWebView
                warmWebView = null
                runCatching { wv?.destroy() }
            }
        }
    }

    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        val params = (args as? Map<*, *>) ?: emptyMap<Any?, Any?>()
        return AurexExtensionPopupView(context, messenger, viewId, params)
    }
}

@SuppressLint("SetJavaScriptEnabled")
private class AurexExtensionPopupView(
    private val context: Context,
    messenger: BinaryMessenger,
    viewId: Int,
    params: Map<*, *>
) : PlatformView {

    companion object {
        private const val TAG = "AurexExtPopup"
        private val TRANSPARENT_PNG_1X1 = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
            0x42, 0x60, 0x82.toByte()
        )
        private const val MEASURE_HEIGHT_JS = """
(function(){
 try{
  var B=window.AurexPopupBridge;if(!B)return;
  var lastH=0,lastScale=1,lastBg='',tmr=0;
  function hideBrokenImg(img){
   try{
    if(!img||img.tagName!=='IMG')return;
    var s=img.getAttribute('src');
    if(!s||s==='undefined'||s==='null'||(img.complete&&img.naturalWidth===0)){
     img.style.setProperty('display','none','important');
    }
   }catch(e){}
  }
  function scanBrokenImgs(){
   try{
    var imgs=document.querySelectorAll('img');
    for(var i=0;i<imgs.length;i++){
     var im=imgs[i];
     if(!im.__axImgWatch){
      im.__axImgWatch=1;
      im.addEventListener('error',function(){hideBrokenImg(this);sched();},false);
     }
     if(im.complete&&im.naturalWidth===0)hideBrokenImg(im);
    }
   }catch(e){}
  }
  function parseRgb(c){
   if(!c||c==='transparent'||c==='rgba(0, 0, 0, 0)')return null;
   var m=c.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([\d.]+))?\s*\)/i);
   if(!m)return null;
   var a=m[4]!==undefined?parseFloat(m[4]):1;
   if(a<0.12)return null;
   return [parseInt(m[1],10),parseInt(m[2],10),parseInt(m[3],10),a];
  }
  function rgbLum(r){return (0.2126*r[0]+0.7152*r[1]+0.0722*r[2])/255;}
  function rgbSat(r){var mx=Math.max(r[0],r[1],r[2]),mn=Math.min(r[0],r[1],r[2]);return mx===0?0:(mx-mn)/mx;}
  function isToggleThumb(el,cs){
   try{
    var rect=el.getBoundingClientRect();
    if(rect.width>0&&rect.width<=30&&rect.height>0&&rect.height<=30){
     var br=parseFloat(cs.borderTopLeftRadius)||0;
     if(br>=rect.height*0.35||br>=10)return true;
    }
   }catch(e){}
   return false;
  }
  function hasBrightColoredAncestor(el){
   var p=el.parentElement,steps=0;
   while(p&&p!==document.body&&steps<3){
    var bg=parseRgb(getComputedStyle(p).backgroundColor);
    if(bg&&rgbSat(bg)>=0.28&&rgbLum(bg)>0.38)return true;
    p=p.parentElement;steps++;
   }
   return false;
  }
  function semanticDarkenDom(){
   if(!document.body)return;
   var all=document.body.querySelectorAll('*');
   for(var i=0;i<all.length;i++){
    var el=all[i];
    var tag=el.tagName;
    if(tag==='IMG'||tag==='VIDEO'||tag==='CANVAS'||tag==='SCRIPT'||tag==='STYLE')continue;
    if(tag==='SVG'||tag==='svg'||tag==='PATH'||tag==='path'||tag==='CIRCLE'||tag==='circle'||tag==='RECT'||tag==='rect'||tag==='LINE'||tag==='line'||tag==='POLYLINE'||tag==='polyline'||tag==='POLYGON'||tag==='polygon'){
     var svgHost=(tag==='SVG'||tag==='svg')?el:(el.closest?el.closest('svg'):null);
     if(svgHost){
      var sr=svgHost.getBoundingClientRect();
      if(sr.width>0&&sr.width<=32&&sr.height>0&&sr.height<=32&&!hasBrightColoredAncestor(svgHost)){
       var scs=getComputedStyle(el);
       var sf=parseRgb(scs.fill);
       if(sf&&rgbLum(sf)<0.28&&rgbSat(sf)<0.20)el.style.setProperty('fill','#D1D7E2','important');
       var ss=parseRgb(scs.stroke);
       if(ss&&rgbLum(ss)<0.28&&rgbSat(ss)<0.20)el.style.setProperty('stroke','#D1D7E2','important');
      }
     }
     continue;
    }
    var cs=getComputedStyle(el);
    var bg=parseRgb(cs.backgroundColor);
    if(bg){
     var lum=rgbLum(bg),sat=rgbSat(bg);
     if(lum>0.68&&sat<0.24){
      if(!isToggleThumb(el,cs)){
       var isInput=(tag==='INPUT'||tag==='TEXTAREA'||tag==='SELECT');
       var target=isInput?'#252933':(lum>0.95?'#1C2028':(lum>0.84?'#222630':'#282D38'));
       if(el.parentElement===document.body&&lum>0.95)target='#13161C';
       el.style.setProperty('background-color',target,'important');
       if(cs.backgroundImage&&cs.backgroundImage!=='none'&&cs.backgroundImage.indexOf('gradient')>=0){
        el.style.setProperty('background-image','none','important');
       }
      }
     }
    }
    var fg=parseRgb(cs.color);
    if(fg){
     var flum=rgbLum(fg),fsat=rgbSat(fg);
     if(flum<0.58&&fsat<0.26&&!hasBrightColoredAncestor(el)){
      var ftarget=flum<0.26?'#F2F4F8':'#A3ACB9';
      el.style.setProperty('color',ftarget,'important');
     }
    }
    var bc=parseRgb(cs.borderTopColor);
    if(bc&&rgbLum(bc)>0.62&&rgbSat(bc)<0.22){
     el.style.setProperty('border-color','rgba(255,255,255,0.10)','important');
    }
    if(cs.boxShadow&&cs.boxShadow!=='none'){
     el.style.setProperty('box-shadow','0 2px 10px rgba(0,0,0,0.34)','important');
    }
   }
  }
  function applySmartDarkIfNeeded(){
   try{
    if(!window.__axPopupDark)return false;
    var s=document.getElementById('__ax_popup_dark');
    if(!s){
     var bcs=document.body?getComputedStyle(document.body).backgroundColor:'';
     var hcs=document.documentElement?getComputedStyle(document.documentElement).backgroundColor:'';
     var rgb=parseRgb(bcs)||parseRgb(hcs);
     if(!rgb&&document.body&&document.body.firstElementChild){
      rgb=parseRgb(getComputedStyle(document.body.firstElementChild).backgroundColor);
     }
     if(rgb&&rgbLum(rgb)<0.38)return false;
     s=document.createElement('style');
     s.id='__ax_popup_dark';
     s.textContent='html,body{color-scheme:dark!important;background:#13161C!important;color:#F2F4F8!important;}input,textarea,select{background-color:#252933!important;color:#F2F4F8!important;border-color:rgba(255,255,255,0.14)!important;}input::placeholder,textarea::placeholder{color:#8E96A4!important;}::-webkit-scrollbar{width:5px;height:5px;}::-webkit-scrollbar-thumb{background:rgba(255,255,255,0.22);border-radius:99px;}::-webkit-scrollbar-track{background:transparent;}';
     (document.head||document.documentElement).appendChild(s);
    }
    semanticDarkenDom();
    return true;
   }catch(e){return false;}
  }
  window.__axApplyPopupDark=applySmartDarkIfNeeded;
  function syncCanvasBg(){
   try{
    if(!B.reportCanvasBg)return;
    var forcedDark=applySmartDarkIfNeeded();
    var hex;
    if(forcedDark){
     hex='#13161C';
    }else{
     var bcs=document.body?getComputedStyle(document.body).backgroundColor:'';
     var hcs=document.documentElement?getComputedStyle(document.documentElement).backgroundColor:'';
     var rgb=parseRgb(bcs)||parseRgb(hcs)||(window.__axPopupDark?[19,22,28]:[255,255,255]);
     hex='#'+((1<<24)+(rgb[0]<<16)+(rgb[1]<<8)+rgb[2]).toString(16).slice(1);
    }
    if(hex!==lastBg){lastBg=hex;B.reportCanvasBg(hex);}
   }catch(e){}
  }
  var lastVw=0,reportedInitial=false;
  function fitWidth(force){
   var doc=document.documentElement,body=document.body;
   if(!doc||!body)return lastScale||1;
   var vw=window.innerWidth||doc.clientWidth||360;
   if(!force&&lastVw>0&&Math.abs(vw-lastVw)<8)return lastScale||1;
   lastVw=vw;
   doc.style.zoom='1';
   doc.style.minWidth='';
   var natW=Math.max(body.scrollWidth||0,doc.scrollWidth||0);
   try{
    var bStyle=getComputedStyle(body);
    var cssW=parseFloat(bStyle.width)||0;
    var cssMinW=parseFloat(bStyle.minWidth)||0;
    if(cssW>natW&&cssW<900)natW=cssW;
    if(cssMinW>natW&&cssMinW<900)natW=cssMinW;
    var kids=body.children;
    for(var i=0;i<kids.length&&i<12;i++){
     var r=kids[i].getBoundingClientRect();
     if(r&&r.right>natW&&r.right<900)natW=Math.ceil(r.right);
    }
   }catch(e){}
   var scale=1;
   if(vw>120&&natW>vw+6){
    scale=Math.max(0.65,Math.min(1,vw/natW));
   }
   doc.style.zoom=scale<0.995?scale.toFixed(4):'';
   lastScale=scale;
   return scale;
  }
  function measureInitialHeight(){
   if(reportedInitial)return;
   var doc=document.documentElement,body=document.body;
   if(!doc||!body)return;
   var scale=fitWidth(false);
   var maxBottom=0;
   try{
    var kids2=body.children;
    for(var j=0;j<kids2.length&&j<24;j++){
     var kr=kids2[j].getBoundingClientRect();
     if(kr&&kr.height>0&&kr.bottom>maxBottom)maxBottom=kr.bottom;
    }
   }catch(e){}
   var rawH=Math.max(body.scrollHeight||0,body.offsetHeight||0);
   if(maxBottom>80&&maxBottom<rawH-24)rawH=Math.ceil(maxBottom+12);
   var scaledH=Math.max(180,Math.min(720,Math.ceil(rawH*scale)));
   if(B.reportHeight&&scaledH>=180){
    reportedInitial=true;
    lastH=scaledH;
    B.reportHeight(scaledH);
   }
  }
  function syncThemeAndImgs(){
   tmr=0;
   scanBrokenImgs();
   syncCanvasBg();
  }
  function sched(){
   if(tmr)clearTimeout(tmr);
   tmr=setTimeout(syncThemeAndImgs,200);
  }
  document.addEventListener('error',function(ev){
   if(ev&&ev.target&&ev.target.tagName==='IMG'){hideBrokenImg(ev.target);}
  },true);
  window.addEventListener('resize',function(){fitWidth(false);});
  syncThemeAndImgs();
  fitWidth(true);
  setTimeout(function(){syncThemeAndImgs();measureInitialHeight();},260);
  if(typeof MutationObserver!=='undefined'&&document.body){
   new MutationObserver(sched).observe(document.body,{childList:true,subtree:true});
  }
 }catch(e){}
})();
"""
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val channel = MethodChannel(messenger, AurexBridgeContracts.extensionPopupChannel(viewId))
    private val extId = (params["extId"] as? String).orEmpty()
    private val popupRelPath = (params["popupPath"] as? String).orEmpty().removePrefix("/")
    private val activeTabUrl = (params["tabUrl"] as? String).orEmpty()
    private val activeTabTitle = (params["tabTitle"] as? String).orEmpty()
    private val activeTabId = (params["tabId"] as? Number)?.toInt() ?: 1
    private val extDir: File
    private var popupDarkMode = (params["darkCanvas"] as? Boolean) == true
    private val webView = AurexExtensionPopupFactory.takeWebView(context, darkMode = popupDarkMode)
    private val openPortIds = HashSet<String>()
    private val initialBgHex = (params["cachedBgHex"] as? String)?.trim().orEmpty()
    private var visualCommitSeq = 0L
    private var disposed = false
    @Volatile private var dartReady = false
    @Volatile private var pageLoaded = false
    @Volatile private var lastReportedHeight: Int? = null
    @Volatile private var lastCanvasBg: String? = null
    @Volatile private var lastLoadError: String? = null
    private var commitFallbackRunnable: Runnable? = null

    private val runtimeClient = object : AurexExtensionPortHub.RuntimeMessageClient {
        override fun deliverRuntimeBroadcast(msgJson: String) {
            mainHandler.post {
                if (disposed) return@post
                val qMsg = JSONObject.quote(msgJson)
                webView.evaluateJavascript(
                    "try{if(window.__axDeliverRuntimeMsg)window.__axDeliverRuntimeMsg(JSON.parse($qMsg));}catch(e){}",
                    null
                )
            }
        }
    }

    private fun markPopupLoaded() {
        if (disposed) return
        commitFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        commitFallbackRunnable = null
        pageLoaded = true
        lastLoadError = null
        if (dartReady) {
            sendEvent("onLoaded", mapOf("ok" to true))
        }
    }

    private fun markPopupError(message: String) {
        if (disposed) return
        commitFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        commitFallbackRunnable = null
        lastLoadError = message
        if (dartReady) {
            sendEvent("onLoadError", mapOf("error" to message))
        }
    }

    init {
        AurexExtensionEngine.init(context.applicationContext)
        extDir = AurexExtensionEngine.extensionDir(extId)
        if (extId.isNotEmpty()) {
            AurexExtensionPortHub.registerRuntimeClient(extId, runtimeClient)
        }
        // Match cached extension canvas or theme-matched dark/light default so there is zero white flash in dark mode.
        val startBg = if (initialBgHex.length == 7 && initialBgHex.startsWith("#")) {
            runCatching { Color.parseColor(initialBgHex) }.getOrNull()
        } else null
        val fallbackBg = if (popupDarkMode) Color.parseColor("#16181D") else Color.WHITE
        webView.setBackgroundColor(startBg ?: fallbackBg)
        // Do NOT force LAYER_TYPE_HARDWARE — let Android's hardware-accelerated PlatformView
        // surface manage the WebView layer natively (matching AurexWebView).
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isVerticalScrollBarEnabled = true
        runCatching {
            webView.onResume()
            webView.resumeTimers()
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
            loadWithOverviewMode = false
            builtInZoomControls = false
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false) }
            }
        }

        webView.addJavascriptInterface(PopupJsBridge(), "AurexPopupBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                if (cm != null) {
                    val msg = "[$extId] ${cm.message()} (${cm.sourceId()}:${cm.lineNumber()})"
                    val isDebug = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                    val lvlStr = when (cm.messageLevel()) {
                        ConsoleMessage.MessageLevel.ERROR -> { Log.e(TAG, msg); "E" }
                        ConsoleMessage.MessageLevel.WARNING -> { if (isDebug) Log.w(TAG, msg); "W" }
                        else -> { if (isDebug) Log.d(TAG, msg); "I" }
                    }
                    AurexExtensionEngine.appendExtLog(extId, lvlStr, "popup", "${cm.message()} (${cm.sourceId()?.substringAfterLast('/')}:${cm.lineNumber()})")
                }
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val u = request?.url ?: return null
                val isChromeFavicon = u.scheme?.equals("chrome", ignoreCase = true) == true && u.host?.equals("favicon", ignoreCase = true) == true
                val isExtLocal = u.host?.equals("aurex-ext.local", ignoreCase = true) == true
                val isChromeExt = u.scheme?.equals("chrome-extension", ignoreCase = true) == true && u.host?.equals(extId, ignoreCase = true) == true
                if (isChromeFavicon || ((isExtLocal || isChromeExt) && u.path.orEmpty().contains("/_favicon", ignoreCase = true))) {
                    return WebResourceResponse("image/png", null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), TRANSPARENT_PNG_1X1.inputStream())
                }
                if (!isExtLocal && !isChromeExt) return null
                val path = u.path.orEmpty().removePrefix("/").replace(Regex("/+"), "/")
                val prefix = "$extId/"
                val rel = (if (isExtLocal && path.startsWith(prefix)) path.removePrefix(prefix) else path)
                    .removePrefix("./")
                    .substringBefore('?').substringBefore('#')
                if (rel.endsWith(".html", true) || rel.endsWith(".htm", true)) {
                    val target = File(extDir, rel)
                    val canonicalRoot = runCatching { extDir.canonicalPath + File.separator }.getOrNull() ?: return null
                    val canonicalTarget = runCatching { target.canonicalPath }.getOrNull() ?: return null
                    if (!canonicalTarget.startsWith(canonicalRoot) || !target.exists() || !target.isFile) {
                        return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", mapOf("Access-Control-Allow-Origin" to "*"), null)
                    }
                    val rawHtml = runCatching { target.readText(Charsets.UTF_8) }.getOrNull() ?: return null
                    val injected = injectShimIntoHtml(rawHtml)
                    return WebResourceResponse(
                        "text/html",
                        "utf-8",
                        200,
                        "OK",
                        mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache"),
                        injected.byteInputStream(Charsets.UTF_8)
                    )
                }
                return AurexExtensionEngine.serveExtensionAsset(extId, rel)
                    ?: WebResourceResponse("text/plain", "utf-8", 404, "Not Found", mapOf("Access-Control-Allow-Origin" to "*"), null)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString().orEmpty()
                if (u.startsWith("https://aurex-ext.local/")) return false
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    sendEvent("onOpenTab", mapOf("url" to u))
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                // Shim is already injected synchronously into <head> via shouldInterceptRequest
                if (disposed) return
                pageLoaded = false
                lastLoadError = null
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (disposed) return
                // Wait for onPageFinished before running layout/theme pass so SPAs
                // don't flash half-rendered DOM; keep a safety reveal fallback.
                commitFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                val fallback = Runnable {
                    if (!disposed && !pageLoaded && lastLoadError == null) {
                        markPopupLoaded()
                    }
                }
                commitFallbackRunnable = fallback
                mainHandler.postDelayed(fallback, 750L)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (disposed) return
                webView.evaluateJavascript(MEASURE_HEIGHT_JS) {
                    if (disposed) return@evaluateJavascript
                    val seq = ++visualCommitSeq
                    var delivered = false
                    val deliverReady = Runnable {
                        if (!delivered && !disposed && seq == visualCommitSeq) {
                            delivered = true
                            markPopupLoaded()
                        }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        webView.postVisualStateCallback(seq, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                mainHandler.post(deliverReady)
                            }
                        })
                        mainHandler.postDelayed(deliverReady, 90L)
                    } else {
                        mainHandler.postDelayed(deliverReady, 40L)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (disposed || request?.isForMainFrame != true) return
                val desc = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    error?.description?.toString().orEmpty()
                } else ""
                markPopupError(desc.ifBlank { "Failed to load extension popup" })
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (disposed || request?.isForMainFrame != true) return
                val code = errorResponse?.statusCode ?: 0
                if (code >= 400) {
                    markPopupError("Popup page returned HTTP $code")
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                Log.e(TAG, "[$extId] Popup WebView renderer gone (crashed=${detail?.didCrash()})")
                markPopupError("Extension renderer stopped. Tap reload to retry.")
                return true
            }
        }

        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "dartReady" -> {
                    dartReady = true
                    val state = HashMap<String, Any?>()
                    state["loaded"] = pageLoaded
                    lastReportedHeight?.let { state["height"] = it }
                    lastCanvasBg?.let { state["canvasBg"] = it }
                    lastLoadError?.let { state["error"] = it }
                    result.success(state)
                }
                "reload" -> {
                    pageLoaded = false
                    lastLoadError = null
                    if (extId.isNotEmpty() && popupRelPath.isNotEmpty()) {
                        webView.loadUrl("https://aurex-ext.local/$extId/$popupRelPath")
                    } else {
                        webView.reload()
                    }
                    result.success(true)
                }
                "setPopupDark" -> {
                    val dark = call.argument<Boolean>("dark") == true
                    popupDarkMode = dark
                    webView.setBackgroundColor(if (dark) Color.parseColor("#121418") else Color.WHITE)
                    applyPopupThemeJs(dark)
                    result.success(true)
                }
                "deliverTabMessageReply" -> {
                    val reqId = call.argument<String>("reqId").orEmpty()
                    val noReceiver = call.argument<Boolean>("noReceiver") == true
                    val payload = call.argument<String>("payload") ?: "null"
                    val qReq = JSONObject.quote(reqId)
                    if (noReceiver) {
                        val qErr = JSONObject.quote("Could not establish connection. Receiving end does not exist.")
                        webView.evaluateJavascript(
                            "try{window.__axResolveTabMsg&&window.__axResolveTabMsg($qReq,undefined,$qErr);}catch(e){}",
                            null
                        )
                    } else {
                        val qPay = JSONObject.quote(payload)
                        webView.evaluateJavascript(
                            "try{window.__axResolveTabMsg&&window.__axResolveTabMsg($qReq,JSON.parse($qPay),null);}catch(e){}",
                            null
                        )
                    }
                    result.success(true)
                }
                else -> result.notImplemented()
            }
        }

        if (extId.isNotEmpty() && popupRelPath.isNotEmpty()) {
            webView.loadUrl("https://aurex-ext.local/$extId/$popupRelPath")
        } else {
            markPopupError("Extension popup page is missing")
        }
    }

    private fun loadLocaleMessagesJson(): String =
        AurexExtensionEngine.getCachedLocaleMessagesJson(extId, compact = true)

    private fun buildPopupShimJs(): String {
        val meta = AurexExtensionEngine.getExtension(context, extId)
        val qId = JSONObject.quote(extId)
        val qName = JSONObject.quote(meta?.name ?: "Extension")
        val qVer = JSONObject.quote(meta?.version ?: "1.0")
        val qOpt = JSONObject.quote(meta?.optionsPage.orEmpty())
        val qUrl = JSONObject.quote(activeTabUrl)
        val qTitle = JSONObject.quote(activeTabTitle)
        val favUrl = if (activeTabUrl.startsWith("http://") || activeTabUrl.startsWith("https://")) {
            "https://www.google.com/s2/favicons?sz=64&domain_url=${android.net.Uri.encode(activeTabUrl)}"
        } else ""
        val qFav = JSONObject.quote(favUrl)
        val i18nJson = loadLocaleMessagesJson()
        val qManifest = JSONObject.quote(AurexExtensionEngine.getCachedManifestJson(extId))
        return """
(function(){
 if(window.__axPopupShim)return;window.__axPopupShim=1;
 var B=window.AurexPopupBridge;
 var extId=$qId;
 var i18nMap=$i18nJson;
 var manifestObj={name:$qName,version:$qVer,manifest_version:${meta?.manifestVersion ?: 3},options_page:$qOpt||undefined};
 try{var __m=JSON.parse($qManifest);if(__m&&typeof __m==='object')manifestObj=__m;}catch(e){}
 var tabObj={id:$activeTabId,windowId:1,index:0,active:true,highlighted:true,currentWindow:true,incognito:false,audible:false,mutedInfo:{muted:false},favIconUrl:$qFav,url:$qUrl,title:$qTitle,status:'complete'};
 var pending={};var seq=1;
 window.addEventListener('error',function(ev){try{console.error('[Popup error]',ev&&ev.message,ev&&ev.filename,ev&&ev.lineno);}catch(e){}});
 window.addEventListener('unhandledrejection',function(ev){try{console.error('[Popup rejection]',ev&&ev.reason&&(ev.reason.stack||ev.reason.message||String(ev.reason)));}catch(e){}});
 window.__axResolveTabMsg=function(id,val,errMsg){var r=pending[id];if(r){delete pending[id];r(val,errMsg);}};
 function makeEvent(){
  var ls=[];
  return {
   addListener:function(fn){if(typeof fn==='function'&&ls.indexOf(fn)===-1)ls.push(fn);},
   removeListener:function(fn){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);},
   hasListener:function(fn){return ls.indexOf(fn)>=0;},
   hasListeners:function(){return ls.length>0;},
   _emit:function(){var a=arguments;ls.slice().forEach(function(fn){try{fn.apply(null,a);}catch(e){}});}
  };
 }
 function makeStore(area){
  area=area||'local';
  return {
   QUOTA_BYTES:10485760,
   QUOTA_BYTES_PER_ITEM:8192,
   MAX_ITEMS:512,
   get:function(keys,cb){
    return new Promise(function(resolve){
     try{
      var kJson=keys==null?'null':JSON.stringify(keys);
      var raw=B.storageGetArea?B.storageGetArea(area,kJson):B.storageGet(kJson);
      var obj=JSON.parse(raw||'{}');
      if(typeof cb==='function')try{cb(obj);}catch(e){}
      resolve(obj);
     }catch(e){if(typeof cb==='function')try{cb({});}catch(e2){}resolve({});}
    });
   },
   set:function(items,cb){
    return new Promise(function(resolve){
     try{
      var s=JSON.stringify(items||{});
      if(B.storageSetArea)B.storageSetArea(area,s);else B.storageSet(s);
     }catch(e){}
     if(typeof cb==='function')try{cb();}catch(e){}
     resolve();
    });
   },
   remove:function(keys,cb){
    return new Promise(function(resolve){
     try{
      var s=JSON.stringify(keys);
      if(B.storageRemoveArea)B.storageRemoveArea(area,s);else B.storageRemove(s);
     }catch(e){}
     if(typeof cb==='function')try{cb();}catch(e){}
     resolve();
    });
   },
   clear:function(cb){
    return new Promise(function(resolve){
     try{
      if(B.storageClearArea)B.storageClearArea(area);else B.storageClear();
     }catch(e){}
     if(typeof cb==='function')try{cb();}catch(e){}
     resolve();
    });
   },
   getBytesInUse:function(keys,cb){
    var fn=typeof keys==='function'?keys:cb;
    if(typeof fn==='function')try{fn(0);}catch(e){}
    return Promise.resolve(0);
   }
  };
 }
 var runtimeOnMsg=makeEvent();
 window.__axDeliverRuntimeMsg=function(msg){
  try{runtimeOnMsg._emit(msg,{id:extId},function(){});}catch(e){}
 };
 var standardFonts=[
  {fontId:'sans-serif',displayName:'Sans Serif'},
  {fontId:'serif',displayName:'Serif'},
  {fontId:'monospace',displayName:'Monospace'},
  {fontId:'Roboto',displayName:'Roboto'},
  {fontId:'Arial',displayName:'Arial'},
  {fontId:'Georgia',displayName:'Georgia'},
  {fontId:'Helvetica',displayName:'Helvetica'},
  {fontId:'Verdana',displayName:'Verdana'},
  {fontId:'Times New Roman',displayName:'Times New Roman'},
  {fontId:'Courier New',displayName:'Courier New'}
 ];
 var api={
  runtime:{
   id:extId,
   lastError:null,
   getURL:function(p){return 'https://aurex-ext.local/'+extId+'/'+String(p||'').replace(/^\/+/,'');},
   getManifest:function(){return manifestObj;},
   getPlatformInfo:function(cb){
    var info={os:'android',arch:'arm64',nacl_arch:'arm'};
    if(typeof cb==='function')try{cb(info);}catch(e){}
    return Promise.resolve(info);
   },
   getContexts:function(filter,cb){
    var list=[];
    if(typeof cb==='function')try{cb(list);}catch(e){}
    return Promise.resolve(list);
   },
   connect:function(info){
    var pname=(info&&info.name)||'popup';
    var pid='p_'+(seq++)+'_'+Date.now();
    var onMsg=makeEvent();
    var onDisc=makeEvent();
    var port={
     name:pname,
     onMessage:onMsg,
     onDisconnect:onDisc,
     postMessage:function(msg){
      try{if(B&&B.portPostMessage)B.portPostMessage(pid,JSON.stringify(msg==null?null:msg));}catch(e){}
     },
     disconnect:function(){
      try{if(B&&B.portDisconnect)B.portDisconnect(pid);}catch(e){}
      onDisc._emit(port);
     }
    };
    window.__axPorts=window.__axPorts||{};
    window.__axPorts[pid]=port;
    try{if(B&&B.portOpen)B.portOpen(pid,pname);}catch(e){}
    return port;
   },
   sendMessage:function(a,b,c){
    var msg=a,cb=(typeof b==='function')?b:(typeof c==='function'?c:null);
    if(typeof a==='string'&&b!==undefined&&typeof b!=='function'){msg=b;}
    return new Promise(function(resolve){
     var rid='r_'+(seq++);
     pending[rid]=function(val,errMsg){
      api.runtime.lastError=errMsg?{message:errMsg}:null;
      if(typeof cb==='function')try{cb(val);}catch(e){}
      api.runtime.lastError=null;
      resolve(val);
     };
     try{
      var s=JSON.stringify(msg==null?null:msg);
      if(B&&B.sendRuntimeMessage)B.sendRuntimeMessage(rid,s);
      else B.sendTabMessage(rid,s);
     }catch(e){resolve(undefined);}
     setTimeout(function(){if(pending[rid]){var fn=pending[rid];delete pending[rid];fn(undefined,'Message timed out');}},2500);
    });
   },
   onMessage:runtimeOnMsg,
   onConnect:makeEvent(),
   setUninstallURL:function(url,cb){if(typeof cb==='function')cb();return Promise.resolve();},
   requestUpdateCheck:function(cb){if(typeof cb==='function')cb('no_update',{});return Promise.resolve({status:'no_update'});},
   restart:function(){},
   onUpdateAvailable:makeEvent(),
   onSuspend:makeEvent(),
   onSuspendCanceled:makeEvent(),
   onRestartRequired:makeEvent(),
   onMessageExternal:makeEvent(),
   onConnectExternal:makeEvent(),
   openOptionsPage:function(cb){try{if(B&&B.openOptions)B.openOptions();}catch(e){}if(typeof cb==='function')try{cb();}catch(e){}return Promise.resolve();}
  },
  extension:{
   getURL:function(p){return api.runtime.getURL(p);},
   isAllowedIncognitoAccess:function(cb){if(typeof cb==='function')try{cb(true);}catch(e){}return Promise.resolve(true);},
   isAllowedFileSchemeAccess:function(cb){if(typeof cb==='function')try{cb(false);}catch(e){}return Promise.resolve(false);}
  },
  i18n:{
   getUILanguage:function(){return navigator.language||'en-US';},
   getAcceptLanguages:function(cb){var l=['en-US','en'];if(typeof cb==='function')try{cb(l);}catch(e){}return Promise.resolve(l);},
   getMessage:function(name,subs){
    var v=i18nMap&&i18nMap[name];
    if(!v)return name||'';
    if(subs!=null){
     var arr=Array.isArray(subs)?subs:[subs];
     for(var i=0;i<arr.length;i++){v=v.replace(new RegExp('\\$'+(i+1),'g'),String(arr[i]));}
    }
    return v;
   }
  },
  storage:{
   local:makeStore('local'),
   sync:makeStore('sync'),
   session:(function(){
    var mem={};
    return {
     get:function(keys,cb){
      if(typeof keys==='function'){cb=keys;keys=null;}
      var out={};
      if(keys==null){Object.keys(mem).forEach(function(k){out[k]=mem[k];});}
      else if(typeof keys==='string'){if(keys in mem)out[keys]=mem[keys];}
      else if(Array.isArray(keys)){keys.forEach(function(k){if(k in mem)out[k]=mem[k];});}
      else if(typeof keys==='object'){Object.keys(keys).forEach(function(k){out[k]=(k in mem)?mem[k]:keys[k];});}
      if(typeof cb==='function')try{cb(out);}catch(e){}
      return Promise.resolve(out);
     },
     set:function(items,cb){
      if(items&&typeof items==='object')Object.keys(items).forEach(function(k){mem[k]=items[k];});
      if(typeof cb==='function')try{cb();}catch(e){}
      return Promise.resolve();
     },
     remove:function(keys,cb){
      (Array.isArray(keys)?keys:[keys]).forEach(function(k){delete mem[k];});
      if(typeof cb==='function')try{cb();}catch(e){}
      return Promise.resolve();
     },
     clear:function(cb){mem={};if(typeof cb==='function')try{cb();}catch(e){}return Promise.resolve();},
     getBytesInUse:function(keys,cb){var fn=typeof keys==='function'?keys:cb;if(typeof fn==='function')try{fn(0);}catch(e){}return Promise.resolve(0);}
    };
   })(),
   managed:makeStore('local'),
   onChanged:makeEvent()
  },
  tabs:{
   TAB_ID_NONE:-1,
   query:function(q,cb){
    return new Promise(function(resolve){
     var list=[tabObj];
     if(typeof cb==='function')try{cb(list);}catch(e){}
     resolve(list);
    });
   },
   get:function(id,cb){if(typeof cb==='function')try{cb(tabObj);}catch(e){}return Promise.resolve(tabObj);},
   update:function(id,props,cb){
    if(props&&props.url)B.openTab(String(props.url));
    if(typeof cb==='function')try{cb(tabObj);}catch(e){}
    return Promise.resolve(tabObj);
   },
   create:function(opts,cb){
    var u=(opts&&opts.url)?String(opts.url):'';
    if(u)B.openTab(u);
    var t={id:tabObj.id+1,url:u,active:true};
    if(typeof cb==='function')try{cb(t);}catch(e){}
    return Promise.resolve(t);
   },
   reload:function(tabId,cb){
    B.reloadActiveTab();
    if(typeof cb==='function')try{cb();}catch(e){}
    return Promise.resolve();
   },
   sendMessage:function(tabId,msg,optsOrCb,maybeCb){
    var cb=typeof optsOrCb==='function'?optsOrCb:(typeof maybeCb==='function'?maybeCb:null);
    return new Promise(function(resolve){
     var rid='m_'+(seq++);
     pending[rid]=function(val,errMsg){
      api.runtime.lastError=errMsg?{message:errMsg}:null;
      if(typeof cb==='function')try{cb(val);}catch(e){}
      api.runtime.lastError=null;
      resolve(val);
     };
     try{B.sendTabMessage(rid,JSON.stringify(msg==null?null:msg));}catch(e){resolve(undefined);}
     setTimeout(function(){if(pending[rid]){var fn=pending[rid];delete pending[rid];fn(undefined,'Could not establish connection. Receiving end does not exist.');}},2500);
    });
   },
   onUpdated:makeEvent(),
   onActivated:makeEvent(),
   onRemoved:makeEvent()
  },
  windows:{
   WINDOW_ID_NONE:-1,
   WINDOW_ID_CURRENT:-2,
   getCurrent:function(opts,cb){
    var fn=typeof opts==='function'?opts:cb;
    var w={id:1,focused:true,type:'normal',state:'normal',tabs:[tabObj]};
    if(typeof fn==='function')try{fn(w);}catch(e){}
    return Promise.resolve(w);
   },
   getLastFocused:function(opts,cb){return api.windows.getCurrent(opts,cb);},
   getAll:function(opts,cb){
    var fn=typeof opts==='function'?opts:cb;
    var list=[{id:1,focused:true,type:'normal',state:'normal',tabs:[tabObj]}];
    if(typeof fn==='function')try{fn(list);}catch(e){}
    return Promise.resolve(list);
   }
  },
  fontSettings:{
   getFontList:function(cb){if(typeof cb==='function')try{cb(standardFonts);}catch(e){}return Promise.resolve(standardFonts);}
  },
  management:{
   getSelf:function(cb){var info={id:extId,name:$qName,version:$qVer,enabled:true,installType:'normal',type:'extension'};if(typeof cb==='function')try{cb(info);}catch(e){}return Promise.resolve(info);}
  },
  permissions:{
   contains:function(p,cb){if(typeof cb==='function')try{cb(true);}catch(e){}return Promise.resolve(true);},
   request:function(p,cb){if(typeof cb==='function')try{cb(true);}catch(e){}return Promise.resolve(true);},
   remove:function(p,cb){if(typeof cb==='function')try{cb(true);}catch(e){}return Promise.resolve(true);},
   getAll:function(cb){var r={permissions:['storage','tabs','activeTab','fontSettings'],origins:['<all_urls>']};if(typeof cb==='function')try{cb(r);}catch(e){}return Promise.resolve(r);},
   onAdded:makeEvent(),
   onRemoved:makeEvent()
  },
  commands:{
   getAll:function(cb){if(typeof cb==='function')try{cb([]);}catch(e){}return Promise.resolve([]);},
   onCommand:makeEvent()
  },
  action:{
   setBadgeText:function(d){try{B.setBadge(String((d&&d.text)||''));}catch(e){}},
   setBadgeBackgroundColor:function(d){try{
    var c=d&&d.color,hex='';
    if(typeof c==='string')hex=c;
    else if(Array.isArray(c)&&c.length>=3){
     var h=function(n){return ('0'+(Math.max(0,Math.min(255,n|0))).toString(16)).slice(-2);};
     hex='#'+h(c[0])+h(c[1])+h(c[2]);
    }
    if(B.setBadgeColor)B.setBadgeColor(hex);
   }catch(e){}},
   setIcon:function(){},
   setTitle:function(){}
  }
 };
 api.browserAction=api.action;
 window.chrome=api;
 window.browser=api;
 window.close=function(){try{B.closePopup();}catch(e){}};
})();
"""
    }

    private fun applyPopupThemeJs(dark: Boolean) {
        val js = if (dark) {
            "(function(){try{window.__axPopupDark=true;if(window.__axApplyPopupDark)window.__axApplyPopupDark();}catch(e){}})()"
        } else {
            "(function(){try{window.__axPopupDark=false;var s=document.getElementById('__ax_popup_dark');if(s)s.remove();}catch(e){}})()"
        }
        webView.evaluateJavascript(js, null)
    }

    private fun injectShimIntoHtml(html: String): String {
        val hasViewport = html.contains("name=\"viewport\"", ignoreCase = true) || html.contains("name='viewport'", ignoreCase = true)
        val metaTag = if (hasViewport) "" else "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1\">"
        val baseColors = if (popupDarkMode) "color-scheme:dark;" else "background-color:#ffffff;color:#111827;"
        val styleTag = "<style id=\"__ax_popup_base\">:where(html,body){margin:0;width:100%;max-width:100%;$baseColors box-sizing:border-box;}html{overflow-x:hidden;overflow-y:auto;-webkit-overflow-scrolling:touch;}</style>"
        val darkFlag = "<script>window.__axPopupDark=" + (if (popupDarkMode) "true" else "false") + ";</script>"
        val shimTag = "$metaTag$styleTag$darkFlag<script>${buildPopupShimJs()}</script>"
        val headIdx = html.indexOf("<head", ignoreCase = true)
        if (headIdx >= 0) {
            val closeBracket = html.indexOf('>', headIdx)
            if (closeBracket >= 0) {
                return html.substring(0, closeBracket + 1) + shimTag + html.substring(closeBracket + 1)
            }
        }
        return shimTag + html
    }

    private fun injectPopupShim() {
        webView.evaluateJavascript(buildPopupShimJs(), null)
    }

    private inner class PopupJsBridge {
        @JavascriptInterface
        fun storageGet(keysJson: String?): String =
            AurexExtensionEngine.storageGetJson(context, extId, keysJson)

        @JavascriptInterface
        fun storageSet(itemsJson: String?): Boolean =
            AurexExtensionEngine.storageSetJson(context, extId, itemsJson.orEmpty())

        @JavascriptInterface
        fun storageRemove(keysJson: String?): Boolean =
            AurexExtensionEngine.storageRemoveJson(context, extId, keysJson.orEmpty())

        @JavascriptInterface
        fun storageClear(): Boolean = AurexExtensionEngine.storageClear(context, extId)

        @JavascriptInterface
        fun storageGetArea(area: String?, keysJson: String?): String =
            AurexExtensionEngine.storageGetJson(context, extId, keysJson, area ?: "local")

        @JavascriptInterface
        fun storageSetArea(area: String?, itemsJson: String?): Boolean =
            AurexExtensionEngine.storageSetJson(context, extId, itemsJson.orEmpty(), area ?: "local")

        @JavascriptInterface
        fun storageRemoveArea(area: String?, keysJson: String?): Boolean =
            AurexExtensionEngine.storageRemoveJson(context, extId, keysJson.orEmpty(), area ?: "local")

        @JavascriptInterface
        fun storageClearArea(area: String?): Boolean =
            AurexExtensionEngine.storageClear(context, extId, area ?: "local")

        @JavascriptInterface
        fun openTab(url: String?) {
            val u = url.orEmpty().trim()
            if (u.isNotEmpty()) sendEvent("onOpenTab", mapOf("url" to u))
        }

        @JavascriptInterface
        fun reloadActiveTab() {
            sendEvent("onReloadActiveTab", emptyMap())
        }

        @JavascriptInterface
        fun sendRuntimeMessage(reqId: String?, msgJson: String?) {
            val rid = reqId.orEmpty()
            val payload = msgJson.orEmpty()
            val senderJson = JSONObject().apply {
                put("id", extId)
                put("url", "https://aurex-ext.local/$extId/$popupRelPath")
            }.toString()
            AurexExtensionBackgroundHost.dispatchRuntimeMessage(extId, payload, senderJson) { bgReply ->
                if (bgReply != "null" && bgReply.isNotBlank()) {
                    mainHandler.post {
                        val qReq = JSONObject.quote(rid)
                        val qPay = JSONObject.quote(bgReply)
                        webView.evaluateJavascript(
                            "try{window.__axResolveTabMsg&&window.__axResolveTabMsg($qReq,JSON.parse($qPay),null);}catch(e){}",
                            null
                        )
                    }
                } else {
                    sendEvent("onTabMessage", mapOf("reqId" to rid, "extId" to extId, "msgJson" to payload))
                }
            }
        }

        @JavascriptInterface
        fun sendTabMessage(reqId: String?, msgJson: String?) {
            val rid = reqId.orEmpty()
            val payload = msgJson.orEmpty()
            sendEvent("onTabMessage", mapOf("reqId" to rid, "extId" to extId, "msgJson" to payload))
        }

        @JavascriptInterface
        fun setBadge(text: String?) {
            sendEvent("onBadgeText", mapOf("extId" to extId, "text" to text.orEmpty()))
        }

        @JavascriptInterface
        fun setBadgeColor(color: String?) {
            sendEvent("onBadgeColor", mapOf("extId" to extId, "color" to color.orEmpty()))
        }

        @JavascriptInterface
        fun closePopup() {
            sendEvent("onClosePopup", emptyMap())
        }

        @JavascriptInterface
        fun portOpen(portId: String?, portName: String?) {
            val pid = portId.orEmpty().trim()
            if (pid.isEmpty()) return
            synchronized(openPortIds) { openPortIds.add(pid) }
            val popupUrl = "https://aurex-ext.local/$extId/$popupRelPath"
            AurexExtensionPortHub.openPort(
                extId = extId,
                portId = pid,
                portName = portName.orEmpty().ifBlank { "popup" },
                source = "popup",
                senderUrl = popupUrl,
                senderTitle = activeTabTitle,
                senderTabId = activeTabId,
                client = object : AurexExtensionPortHub.ClientEndpoint {
                    override fun deliverPortMessage(portId: String, msgJson: String) {
                        mainHandler.post {
                            val qPid = JSONObject.quote(portId)
                            val qMsg = JSONObject.quote(msgJson)
                            webView.evaluateJavascript(
                                "try{var p=window.__axPorts&&window.__axPorts[$qPid];if(p&&p.onMessage)p.onMessage._emit(JSON.parse($qMsg),p);}catch(e){}",
                                null
                            )
                        }
                    }

                    override fun deliverPortDisconnect(portId: String) {
                        mainHandler.post {
                            val qPid = JSONObject.quote(portId)
                            webView.evaluateJavascript(
                                "try{var p=window.__axPorts&&window.__axPorts[$qPid];if(p){delete window.__axPorts[$qPid];if(p.onDisconnect)p.onDisconnect._emit(p);}}catch(e){}",
                                null
                            )
                        }
                    }
                }
            )
        }

        @JavascriptInterface
        fun portPostMessage(portId: String?, msgJson: String?) {
            val pid = portId.orEmpty().trim()
            if (pid.isEmpty()) return
            AurexExtensionPortHub.postFromClient(pid, msgJson.orEmpty())
        }

        @JavascriptInterface
        fun portDisconnect(portId: String?) {
            val pid = portId.orEmpty().trim()
            if (pid.isEmpty()) return
            synchronized(openPortIds) { openPortIds.remove(pid) }
            AurexExtensionPortHub.disconnectFromClient(pid)
        }

        @JavascriptInterface
        fun openOptions() {
            val meta = AurexExtensionEngine.getExtension(context, extId)
            val opt = meta?.optionsPage.orEmpty()
            if (opt.isNotEmpty()) {
                sendEvent("onOpenOptions", mapOf("extId" to extId, "optionsPage" to opt))
            }
        }

        @JavascriptInterface
        fun reportHeight(heightCssPx: Int) {
            if (heightCssPx > 40) {
                lastReportedHeight = heightCssPx
                if (dartReady) {
                    sendEvent("onContentHeight", mapOf("height" to heightCssPx))
                }
            }
        }

        @JavascriptInterface
        fun reportCanvasBg(hexColor: String?) {
            val clean = hexColor.orEmpty().trim()
            if (clean.length == 7 && clean.startsWith("#")) {
                lastCanvasBg = clean
                mainHandler.post {
                    if (!disposed) {
                        runCatching { webView.setBackgroundColor(Color.parseColor(clean)) }
                    }
                }
                if (dartReady) {
                    sendEvent("onCanvasBg", mapOf("color" to clean))
                }
            }
        }
    }

    private fun sendEvent(method: String, args: Map<String, Any?>) {
        mainHandler.post {
            if (disposed) return@post
            runCatching { channel.invokeMethod(method, args) }
        }
    }

    private fun guessMime(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "application/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "wasm" -> "application/wasm"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    override fun getView(): View = webView

    override fun dispose() {
        disposed = true
        dartReady = false
        commitFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        commitFallbackRunnable = null
        if (extId.isNotEmpty()) {
            AurexExtensionPortHub.unregisterRuntimeClient(extId, runtimeClient)
        }
        val snapshot = synchronized(openPortIds) {
            val copy = openPortIds.toList()
            openPortIds.clear()
            copy
        }
        for (pid in snapshot) {
            AurexExtensionPortHub.disconnectFromClient(pid)
        }
        channel.setMethodCallHandler(null)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.destroy()
    }
}
