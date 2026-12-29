package com.aurex.browser

import android.content.Context
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object AurexAdBlocker {
    private val inited = AtomicBoolean(false)
    @Volatile var blocker: AdBlocker? = null
        private set
    val popupGuard = PopupGuard()

    @Volatile private var extraCustomHosts: HashSet<String> = HashSet()
    @Volatile private var extraCustomKeywords: Array<String> = emptyArray()
    @Volatile private var extraCustomCosmetic: List<String> = emptyList()
    @Volatile private var extensionDnrHosts: HashSet<String> = HashSet()
    private val extraRulesSyncedToRust = AtomicBoolean(false)
    private val extraHostCache = ConcurrentHashMap<String, Boolean>(256)
    private val dnrHostCache = ConcurrentHashMap<String, Boolean>(256)
    private val decisionCache = android.util.LruCache<String, Boolean>(1024)

    val ANTI_ADBLOCK_JS: String get() = AdBlocker.ANTI_ADBLOCK_JS
    val YT_PRUNE_JS: String get() = AdBlocker.YT_PRUNE_JS
    val YT_CLEAN_JS: String get() = AdBlocker.YT_JS
    val POPUP_GUARD_JS: String get() = AdBlocker.POPUP_GUARD_JS
    val AD_REQUEST_GUARD_JS: String get() = AdBlocker.NET_GUARD_JS
    val GPC_JS: String = """(function(){
try{
 if(window.__aurexGpc)return;window.__aurexGpc=1;
 if(typeof Navigator!=='undefined'&&Navigator.prototype){
  Object.defineProperty(Navigator.prototype,'globalPrivacyControl',{get:function(){return true;},configurable:true});
 }
}catch(e){}
})();"""
    val FINGERPRINT_SHIELD_JS: String = """(function(){
try{
 if(window.__aurexFp)return;window.__aurexFp=1;
 var B=window.AurexAdGuard;
 if(B&&typeof B.fpExempt==='function'&&B.fpExempt()===true)return;
 var hostStr=location.hostname||'a';
 var hSeed=0x5A;
 for(var hi=0;hi<hostStr.length;hi++){hSeed=((hSeed*31)+hostStr.charCodeAt(hi))&255;}
 var seed=(hSeed^0x3D)||37;
 /* 1. Hardware & memory normalization */
 try{
  if(typeof Navigator!=='undefined'&&Navigator.prototype){
   Object.defineProperty(Navigator.prototype,'hardwareConcurrency',{get:function(){return 4;},configurable:true});
   Object.defineProperty(Navigator.prototype,'deviceMemory',{get:function(){return 4;},configurable:true});
   if(typeof Navigator.prototype.getBattery==='function'){
    Navigator.prototype.getBattery=function(){
     return Promise.resolve({charging:true,chargingTime:0,dischargingTime:Infinity,level:1,addEventListener:function(){},removeEventListener:function(){}});
    };
   }
  }
 }catch(e){}
 /* 2. Canvas 2D subtle 1-LSB perturbation on readback only */
 try{
  if(typeof CanvasRenderingContext2D!=='undefined'){
   var origGID=CanvasRenderingContext2D.prototype.getImageData;
   CanvasRenderingContext2D.prototype.getImageData=function(x,y,w,h){
    var img=origGID.apply(this,arguments);
    try{
     var d=img&&img.data;
     if(d&&d.length>=16&&w<=512&&h<=512){
      var step=Math.max(4,Math.floor(d.length/64)*4);
      for(var i=0;i<d.length;i+=step){d[i]=(d[i]^(seed&1))&255;}
     }
    }catch(e){}
    return img;
   };
  }
  if(typeof HTMLCanvasElement!=='undefined'){
   var origToUrl=HTMLCanvasElement.prototype.toDataURL;
   HTMLCanvasElement.prototype.toDataURL=function(){
    try{
     if(this.width>0&&this.height>0&&this.width<=400&&this.height<=200){
      var ctx=this.getContext&&this.getContext('2d');
      if(ctx){
       ctx.fillStyle='rgba(0,0,0,0.004)';
       ctx.fillRect(seed%Math.max(1,this.width),seed%Math.max(1,this.height),1,1);
      }
     }
    }catch(e){}
    return origToUrl.apply(this,arguments);
   };
  }
 }catch(e){}
 /* 3. WebGL1/WebGL2 readPixels 1-LSB perturbation while preserving GPU vendor/renderer */
 try{
  var wrapGl=function(proto){
   if(!proto||!proto.readPixels||proto.__aurexGl)return;
   proto.__aurexGl=1;
   var origRP=proto.readPixels;
   proto.readPixels=function(x,y,w,h,fmt,type,pixels){
    origRP.apply(this,arguments);
    try{
     if(pixels&&pixels.length>=16&&w<=512&&h<=512){
      var step=Math.max(4,Math.floor(pixels.length/64)*4);
      for(var i=0;i<pixels.length;i+=step){pixels[i]=(pixels[i]^(seed&1))&255;}
     }
    }catch(e){}
   };
  };
  if(typeof WebGLRenderingContext!=='undefined')wrapGl(WebGLRenderingContext.prototype);
  if(typeof WebGL2RenderingContext!=='undefined')wrapGl(WebGL2RenderingContext.prototype);
 }catch(e){}
 /* 4. AudioContext readback micro-noise */
 try{
  if(typeof AudioBuffer!=='undefined'&&AudioBuffer.prototype.getChannelData){
   var origCD=AudioBuffer.prototype.getChannelData;
   AudioBuffer.prototype.getChannelData=function(){
    var arr=origCD.apply(this,arguments);
    try{
     if(arr&&arr.length>0&&!arr.__aurexNoised){
      arr.__aurexNoised=true;
      var n=Math.min(arr.length,128);
      for(var i=0;i<n;i+=16){arr[i]+=((seed&7)-3)*1e-7;}
     }
    }catch(e){}
    return arr;
   };
  }
 }catch(e){}
}catch(e){}
})();"""
    val WEBRTC_SHIELD_JS: String = """(function(){
try{
 if(window.__aurexRtc)return;window.__aurexRtc=1;
 var B=window.AurexAdGuard;
 if(B&&typeof B.fpExempt==='function'&&B.fpExempt()===true)return;
 var NativePC=window.RTCPeerConnection||window.webkitRTCPeerConnection;
 if(typeof NativePC!=='function')return;
 var isLocalCand=function(s){
  if(!s)return false;
  return /\btyp\s+host\b/i.test(s)||/\b(?:10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.|127\.|169\.254\.|fe80:|fc00:|fd[0-9a-f]{2}:)/i.test(s);
 };
 var stripSdp=function(sdp){
  if(typeof sdp!=='string')return sdp;
  return sdp.split('\r\n').filter(function(l){return !(l.indexOf('a=candidate:')===0&&isLocalCand(l));}).join('\r\n');
 };
 var origAdd=NativePC.prototype.addEventListener;
 NativePC.prototype.addEventListener=function(type,fn,opts){
  if(type==='icecandidate'&&typeof fn==='function'){
   var wrapped=function(ev){
    try{if(ev&&ev.candidate&&isLocalCand(ev.candidate.candidate||''))return;}catch(e){}
    return fn.apply(this,arguments);
   };
   return origAdd.call(this,type,wrapped,opts);
  }
  return origAdd.apply(this,arguments);
 };
 var desc=Object.getOwnPropertyDescriptor(NativePC.prototype,'onicecandidate');
 if(desc&&desc.set){
  Object.defineProperty(NativePC.prototype,'onicecandidate',{
   configurable:true,
   get:desc.get,
   set:function(fn){
    if(typeof fn!=='function')return desc.set.call(this,fn);
    return desc.set.call(this,function(ev){
     try{if(ev&&ev.candidate&&isLocalCand(ev.candidate.candidate||''))return;}catch(e){}
     return fn.apply(this,arguments);
    });
   }
  });
 }
 var ldDesc=Object.getOwnPropertyDescriptor(NativePC.prototype,'localDescription');
 if(ldDesc&&ldDesc.get){
  Object.defineProperty(NativePC.prototype,'localDescription',{
   configurable:true,
   get:function(){
    var d=ldDesc.get.call(this);
    if(!d||!d.sdp)return d;
    return {type:d.type,sdp:stripSdp(d.sdp)};
   }
  });
 }
}catch(e){}
})();"""
    val ADULT_SCAN_JS: String get() = AdultFilter.SCAN_JS

    const val HANDS_OFF_FRAME_JS = """(function(){
 var re=/(^|\.)(instagram\.com|instagr\.am|cdninstagram\.com|fbcdn\.net|facebook\.com|fb\.com|fb\.me|fb\.watch|fbsbx\.com|meta\.com|threads\.net|threads\.com|messenger\.com|whatsapp\.com|wa\.me|tiktok\.com|tiktokv\.com|tiktokcdn\.com|tiktokcdn-us\.com|byteoversea\.com|ibytedtos\.com|muscdn\.com|snapchat\.com|snap\.com|sc-cdn\.net|linkedin\.com|licdn\.com|discord\.com|discordapp\.com|discordapp\.net|telegram\.org)$/i;
 function host(o){try{return String(o).replace(/^[a-z-]+:\/\//i,'').split(/[\/:?#]/)[0];}catch(e){return '';}}
 try{if(re.test(location.hostname||''))return true;}catch(e){}
 try{var a=location.ancestorOrigins;if(a){for(var i=0;i<a.length;i++){if(re.test(host(a[i])))return true;}}}catch(e){}
 try{if(window.top!==window&&re.test(window.top.location.hostname||''))return true;}catch(e){}
 try{if(!location.hostname&&re.test(host(document.referrer)))return true;}catch(e){}
 return false;
})()"""

    fun warmUp(ctx: Context) {
        if (!inited.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        val ab = AdBlocker(app)
        blocker = ab
        AdultFilter.init(app)
        ab.refresh(force = false)
    }

    fun refreshLists(force: Boolean = true, onDone: (() -> Unit)? = null) {
        decisionCache.evictAll()
        val ab = blocker
        if (ab == null) {
            onDone?.invoke()
            return
        }
        ab.refresh(force = force, onDone = onDone)
    }

    fun getFilterListsStatus(): Map<String, Any> = blocker?.statusMap() ?: mapOf(
        "ruleCount" to 0,
        "hostCount" to 0,
        "lastUpdateMs" to 0L,
        "updating" to false,
        "updateDays" to 2,
        "engineType" to "native",
        "builtinLists" to AdBlocker.BUILTIN_LISTS.map { l ->
            mapOf(
                "id" to l.id,
                "name" to l.name,
                "category" to l.category,
                "source" to l.source,
                "enabled" to true,
                "cachedBytes" to 0L,
                "updatedAtMs" to 0L
            )
        }
    )

    fun toggleBuiltinList(id: String, enabled: Boolean) {
        decisionCache.evictAll()
        blocker?.toggleBuiltinList(id, enabled)
    }

    fun setUpdateIntervalDays(days: Int) {
        blocker?.setUpdateIntervalDays(days)
    }
    fun trimCache() { blocker?.trimCache(); extraHostCache.clear(); dnrHostCache.clear(); decisionCache.evictAll() }

    fun markExtraRulesSyncedToRust(synced: Boolean) {
        extraRulesSyncedToRust.set(synced)
        if (synced) {
            extraHostCache.clear()
            dnrHostCache.clear()
            decisionCache.evictAll()
        }
    }

    /** Serializes custom filter rules & extension DNR domains into standard ABP syntax for single-pass Rust matching. */
    fun extraRulesAsAbpText(): String {
        val customDomains = extraCustomHosts
        val dnrDomains = extensionDnrHosts
        val keywords = extraCustomKeywords
        val cosmetics = extraCustomCosmetic
        if (customDomains.isEmpty() && dnrDomains.isEmpty() && keywords.isEmpty() && cosmetics.isEmpty()) return ""
        val sb = StringBuilder((customDomains.size + dnrDomains.size) * 24 + keywords.size * 24 + cosmetics.size * 32)
        for (d in customDomains) sb.append("||").append(d).append("^\n")
        for (d in dnrDomains) sb.append("||").append(d).append("^\n")
        for (k in keywords) {
            if (k.isNotEmpty() && !k.contains('\n') && !k.contains('\r')) sb.append(k).append('\n')
        }
        for (c in cosmetics) {
            if (c.isNotEmpty() && !c.contains('\n') && !c.contains('\r')) sb.append("##").append(c).append('\n')
        }
        return sb.toString()
    }

    fun setExtensionDnrHosts(domains: Collection<String>) {
        val dSet = HashSet<String>(domains.size)
        for (d in domains) {
            val clean = d.trim().lowercase(Locale.US).removePrefix("www.").trim('.')
            if (clean.contains('.')) dSet.add(clean)
        }
        extensionDnrHosts = dSet
        extraRulesSyncedToRust.set(false)
        dnrHostCache.clear()
        decisionCache.evictAll()
        blocker?.trimCache()
        blocker?.scheduleRebuildForExtraRules()
    }

    fun setCustomRules(domains: List<String>, keywords: List<String>, cosmetic: List<String> = emptyList()) {
        val dSet = HashSet<String>(domains.size)
        for (d in domains) { val clean = d.trim().lowercase(Locale.US).removePrefix("www.").trim('.'); if (clean.contains('.')) dSet.add(clean) }
        val kList = ArrayList<String>(keywords.size)
        for (k in keywords) { val clean = k.trim().lowercase(Locale.US); if (clean.length in 4..64) kList.add(clean) }
        val cList = ArrayList<String>(cosmetic.size)
        for (s in cosmetic) { val clean = s.trim(); if (clean.isNotEmpty() && clean.length <= 160 && !clean.contains('{') && !clean.contains('}')) cList.add(clean) }
        extraCustomHosts = dSet; extraCustomKeywords = kList.toTypedArray(); extraCustomCosmetic = cList.take(160)
        extraRulesSyncedToRust.set(false)
        extraHostCache.clear(); decisionCache.evictAll(); blocker?.trimCache()
        blocker?.scheduleRebuildForExtraRules()
    }

    fun genericScript(): String = blocker?.genericScript().orEmpty()
    fun hostCosmeticJs(host: String?): String? {
        val h = host?.trim()?.lowercase(Locale.US).orEmpty()
        if (h.isEmpty() || isHandsOffHost(h)) return null
        return blocker?.hostCosmeticJs(h)
    }
    fun cosmeticCssForHost(host: String?): String {
        val h = host?.trim()?.lowercase(Locale.US).orEmpty()
        if (h.isEmpty() || isHandsOffHost(h)) return ""
        val extra = extraCustomCosmetic
        if (extra.isEmpty()) return ""
        return extra.joinToString(",") + "{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;}"
    }

    fun isHandsOffHost(host: String?): Boolean = com.aurex.browser.isHandsOffHost(host)
    fun isNoCookieReplayHost(host: String?): Boolean = com.aurex.browser.isNoCookieReplayHost(host)
    fun isFpExemptHost(host: String?): Boolean = isSocialOrAuthFpExemptHost(host)
    fun isSafeAppScheme(scheme: String?): Boolean = !scheme.isNullOrBlank() && popupGuard.isTrustedExternalScheme(scheme)
    fun isAdultHost(host: String?): Boolean = !host.isNullOrBlank() && AdultFilter.isAdultHost(host)
    fun isAdultUrl(url: String?): Boolean = !url.isNullOrBlank() && AdultFilter.matches(url)
    fun safeSearchUrl(url: String): String? = AdultFilter.safeSearchUrl(url)
    fun stripTrackingParams(url: String): String? {
        if (isHandsOffHost(url)) return null
        if (AurexRustCore.isAvailable) {
            val rustClean = AurexRustCore.sanitizeUrl(url)
            if (rustClean.isNotEmpty() && rustClean != url) return rustClean
        }
        return AdBlocker.stripTrackingParams(url)
    }

    private fun domainInSet(host: String, set: HashSet<String>, cache: ConcurrentHashMap<String, Boolean>): Boolean {
        if (host.isEmpty() || set.isEmpty()) return false
        cache[host]?.let { return it }
        var hit = host in set
        if (!hit) {
            var idx = host.indexOf('.')
            while (idx > 0 && idx < host.length - 1) { if (host.substring(idx + 1) in set) { hit = true; break }; idx = host.indexOf('.', idx + 1) }
        }
        if (cache.size > 512) cache.clear()
        cache[host] = hit
        return hit
    }

    fun shouldBlock(url: String, reqHost: String?, pageHost: String?, accept: String? = null, headers: Map<String, String>? = null): Boolean {
        val rh = reqHost.orEmpty(); val ph = pageHost.orEmpty()
        if (rh.isEmpty() || isHandsOffHost(ph) || isMetaCdnHost(rh)) return false
        val ab = blocker
        // Single-pass fast path: when AdBlocker + Rust adblock-rust are loaded and synced with
        // custom/DNR rules, AdBlocker.reqCache + Rust handle every rule in one pass without
        // allocating a duplicate decisionCache key or running Kotlin HashSet/keyword loops.
        if (ab != null && AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded && extraRulesSyncedToRust.get()) {
            return ab.shouldBlockRequest(url, rh, ph, ab.inferType(url, accept, headers))
        }
        val cacheKey = "$ph|$rh|${url.hashCode()}"
        decisionCache.get(cacheKey)?.let { return it }
        var blocked = false
        if (ab != null) {
            if (ab.shouldBlockRequest(url, rh, ph, ab.inferType(url, accept, headers))) blocked = true
        } else if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) {
            val rType = when {
                accept?.contains("text/css", true) == true -> "stylesheet"
                accept?.contains("javascript", true) == true -> "script"
                accept?.contains("image/", true) == true -> "image"
                else -> "other"
            }
            if (AurexRustCore.shouldBlock(url, if (ph.isNotEmpty()) "https://$ph/" else url, rType)) blocked = true
        }
        if (!blocked && (extraCustomHosts.isNotEmpty() || extensionDnrHosts.isNotEmpty())) {
            val norm = rh.trim().lowercase(Locale.US).removePrefix("www.").trim('.')
            if (domainInSet(norm, extraCustomHosts, extraHostCache) || domainInSet(norm, extensionDnrHosts, dnrHostCache)) blocked = true
        }
        if (!blocked && extraCustomKeywords.isNotEmpty()) {
            val kws = extraCustomKeywords
            for (i in kws.indices) { val k = kws[i]; if (k.isNotEmpty() && url.contains(k, ignoreCase = true)) { blocked = true; break } }
        }
        decisionCache.put(cacheKey, blocked)
        return blocked
    }

    fun shouldBlockByType(url: String, pageHost: String, type: Int): Boolean {
        if (url.isBlank() || isHandsOffHost(pageHost)) return false
        val rh = hostOf(url)
        if (rh.isEmpty() || isMetaCdnHost(rh)) return false
        return blocker?.shouldBlockRequest(url, rh, pageHost, type) == true
    }

    fun shouldBlockByKind(url: String, pageHost: String, jsKind: String): Boolean {
        if (url.isBlank() || isHandsOffHost(pageHost)) return false
        val rh = hostOf(url)
        if (rh.isEmpty() || isMetaCdnHost(rh)) return false
        val ab = blocker ?: return false
        val type = when (jsKind) {
            "script" -> FilterEngine.T_SCRIPT
            "iframe" -> FilterEngine.T_SUBDOC
            "image" -> FilterEngine.T_IMAGE
            "xhr", "fetch", "beacon" -> FilterEngine.T_XHR
            else -> FilterEngine.T_OTHER
        }
        return ab.shouldBlockRequest(url, rh, pageHost, type)
    }

    fun classifyBlock(url: String, reqHost: String?): String {
        val rh = reqHost.orEmpty()
        val cat = blocker?.classifyBlock(url, rh) ?: BlockCategory.AD
        return when (cat) {
            BlockCategory.TRACKER -> "tracker"
            BlockCategory.POPUP -> "popup"
            BlockCategory.BADWARE -> "badware"
            BlockCategory.AD -> if (popupGuard.knownPopNetwork(url)) "popup" else "ad"
        }
    }

    fun shouldBlockPopupOrRedirect(targetUrl: String, currentPageUrl: String, hasGesture: Boolean, isRedirect: Boolean, isPopupWindow: Boolean, tabId: Int = 0): Boolean {
        val pageHost = popupGuard.hostOf(currentPageUrl)
        if (isHandsOffHost(pageHost) || isHandsOffHost(targetUrl)) return false
        val targetHost = popupGuard.hostOf(targetUrl)
        if (targetHost.isNotEmpty() && blocker?.isBadwareHost(targetHost) == true) return true
        val listHit = blocker?.shouldBlock(targetUrl) == true
        val isAdultJump = targetHost.isNotEmpty() && !isAdultHost(pageHost) && (isAdultHost(targetHost) || isAdultUrl(targetUrl))
        val kind = if (isPopupWindow) PopupGuard.Kind.WINDOW else PopupGuard.Kind.NAVIGATION
        return popupGuard.assess(kind = kind, tab = tabId, url = targetUrl, pageHost = pageHost, gesture = hasGesture, redirect = isRedirect, listHit = listHit, strict = true, adult = isAdultJump).block
    }
}
