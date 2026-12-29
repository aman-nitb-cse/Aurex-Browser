package com.aurex.browser

import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.Locale

internal data class ResolvedUaConfig(
    val targetUa: String,
    val preferredOverrideUa: String?,
    val isDesktop: Boolean,
    val isChrome: Boolean,
    val allowOnHandsOff: Boolean,
    val key: String
)

internal object AurexWebViewUaHelper {
    val cachedChromeFullVer: String by lazy {
        val pkgVer = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        } else null
        pkgVer?.takeIf { it.contains('.') } ?: "136.0.0.0"
    }

    val cachedChromeMajor: String by lazy {
        cachedChromeFullVer.substringBefore('.').takeIf { it.toIntOrNull() in 80..400 } ?: "136"
    }

    val mobileUa: String
        get() = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cachedChromeMajor.0.0.0 Mobile Safari/537.36"

    val desktopUa: String
        get() = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$cachedChromeMajor.0.0.0 Safari/537.36"

    const val SAFARI_IOS_UA: String =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1"

    const val FIREFOX_UA: String =
        "Mozilla/5.0 (Android 15; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"

    private val SAFE_TAG_RE = Regex("[^A-Za-z0-9-]")

    fun buildBrandList(): List<UserAgentMetadata.BrandVersion> = listOf(
        UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(cachedChromeMajor).setFullVersion(cachedChromeFullVer).build(),
        UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(cachedChromeMajor).setFullVersion(cachedChromeFullVer).build(),
        UserAgentMetadata.BrandVersion.Builder().setBrand("Not(A:Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build()
    )

    fun resolveUaConfig(
        targetUrl: String,
        uaPreset: String,
        customUaString: String,
        desktopMode: Boolean
    ): ResolvedUaConfig {
        val forceCwsDesktop = AurexWebStoreBridge.isChromeWebStoreUrl(targetUrl)
        val preset = uaPreset.lowercase(Locale.US)
        val hasExplicitPreset = preset != "auto" && preset.isNotBlank()
        return when {
            forceCwsDesktop -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = false,
                key = "cws_desktop|$desktopUa"
            )
            preset == "chrome_desktop" -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = true,
                key = "chrome_desktop|$desktopUa"
            )
            preset == "chrome_mobile" -> ResolvedUaConfig(
                targetUa = mobileUa,
                preferredOverrideUa = mobileUa,
                isDesktop = false,
                isChrome = true,
                allowOnHandsOff = true,
                key = "chrome_mobile|$mobileUa"
            )
            preset == "safari_ios" -> ResolvedUaConfig(
                targetUa = SAFARI_IOS_UA,
                preferredOverrideUa = SAFARI_IOS_UA,
                isDesktop = false,
                isChrome = false,
                allowOnHandsOff = true,
                key = "safari_ios|$SAFARI_IOS_UA"
            )
            preset == "firefox" -> ResolvedUaConfig(
                targetUa = FIREFOX_UA,
                preferredOverrideUa = FIREFOX_UA,
                isDesktop = false,
                isChrome = false,
                allowOnHandsOff = true,
                key = "firefox|$FIREFOX_UA"
            )
            preset == "custom" && customUaString.isNotBlank() -> {
                val cUa = customUaString
                val isDesk = !cUa.contains("Mobile", ignoreCase = true) && !cUa.contains("Android", ignoreCase = true) && !cUa.contains("iPhone", ignoreCase = true)
                val isChr = cUa.contains("Chrome/", ignoreCase = true) && !cUa.contains("Firefox/", ignoreCase = true)
                ResolvedUaConfig(
                    targetUa = cUa,
                    preferredOverrideUa = cUa,
                    isDesktop = isDesk,
                    isChrome = isChr,
                    allowOnHandsOff = true,
                    key = "custom|$cUa"
                )
            }
            desktopMode -> ResolvedUaConfig(
                targetUa = desktopUa,
                preferredOverrideUa = desktopUa,
                isDesktop = true,
                isChrome = true,
                allowOnHandsOff = hasExplicitPreset,
                key = "auto_desktop|$desktopUa"
            )
            else -> ResolvedUaConfig(
                targetUa = mobileUa,
                preferredOverrideUa = null,
                isDesktop = false,
                isChrome = true,
                allowOnHandsOff = false,
                key = "auto_mobile|$mobileUa"
            )
        }
    }

    fun applyUaMetadata(settings: WebSettings, cfg: ResolvedUaConfig) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val b = UserAgentMetadata.Builder()
                    .setMobile(!cfg.isDesktop)
                if (cfg.isChrome) {
                    b.setBrandVersionList(buildBrandList())
                        .setFullVersion(cachedChromeFullVer)
                    if (cfg.isDesktop) {
                        b.setPlatform("Windows")
                            .setPlatformVersion("15.0.0")
                            .setArchitecture("x86")
                            .setModel("")
                            .setBitness(64)
                            .setWow64(false)
                    } else {
                        b.setPlatform("Android")
                            .setPlatformVersion("${Build.VERSION.RELEASE}.0.0")
                    }
                } else {
                    val isIos = cfg.targetUa.contains("iPhone", ignoreCase = true) || cfg.targetUa.contains("iPad", ignoreCase = true)
                    val plat = when {
                        isIos -> "iOS"
                        cfg.isDesktop -> "Windows"
                        else -> "Android"
                    }
                    b.setBrandVersionList(emptyList())
                        .setPlatform(plat)
                }
                WebSettingsCompat.setUserAgentMetadata(settings, b.build())
            }
        }
    }

    fun formatAcceptLanguageHeader(rawTag: String): String? {
        val tag = rawTag.trim()
        if (tag.isEmpty() || tag.equals("auto", true)) return null
        val base = tag.substringBefore('-')
        val sb = StringBuilder(tag)
        if (base != tag) sb.append(',').append(base).append(";q=0.9")
        if (!base.equals("en", true)) sb.append(",en;q=0.5")
        return sb.toString()
    }

    fun websiteLanguageJs(rawTag: String): String {
        val tag = rawTag.trim()
        if (tag.isEmpty() || tag.equals("auto", true)) return ""
        val safeTag = tag.replace(SAFE_TAG_RE, "")
        if (safeTag.isEmpty()) return ""
        val base = safeTag.substringBefore('-')
        val langsJs = if (base != safeTag) "['$safeTag','$base']" else "['$safeTag']"
        return "(function(){try{var L=$langsJs;" +
            "Object.defineProperty(Navigator.prototype,'language',{get:function(){return L[0];},configurable:true});" +
            "Object.defineProperty(Navigator.prototype,'languages',{get:function(){return L.slice();},configurable:true});" +
            "}catch(e){}})();"
    }

    fun buildUaCompatBootJs(): String {
        val maj = cachedChromeMajor
        val full = cachedChromeFullVer
        val androidVer = "${Build.VERSION.RELEASE}.0.0"
        return """(function(){
try{
 if(navigator.webdriver===true){
  Object.defineProperty(Navigator.prototype,'webdriver',{get:function(){return false;},configurable:true});
 }
}catch(e){}
try{
 var ua=String(navigator.userAgent||'');
 var isChr=/Chrome\/(\d+)/i.test(ua)&&!/Firefox\//i.test(ua);
 if(!isChr)return;
 var m=ua.match(/Chrome\/(\d+)/i);
 var maj=(m&&m[1])||'$maj';
 var full=(maj==='$maj')?'$full':(maj+'.0.0.0');
 var isMob=/Mobile|Android/i.test(ua);
 var plat=isMob?'Android':'Windows';
 var platVer=isMob?'$androidVer':'15.0.0';
 var brands=[{brand:'Chromium',version:maj},{brand:'Google Chrome',version:maj},{brand:'Not(A:Brand',version:'24'}];
 var fullList=[{brand:'Chromium',version:full},{brand:'Google Chrome',version:full},{brand:'Not(A:Brand',version:'24.0.0.0'}];
 var cur=navigator.userAgentData;
 var needsFix=!cur||!Array.isArray(cur.brands)||cur.brands.length<2||cur.brands.some(function(b){return !b||/webview/i.test(String(b.brand||''));})||cur.mobile!==isMob||String(cur.platform||'')!==plat;
 if(needsFix){
  var uad={
   brands:brands,
   mobile:isMob,
   platform:plat,
   getHighEntropyValues:function(hints){
var out={brands:brands,mobile:isMob,platform:plat};
if(Array.isArray(hints)){
 for(var i=0;i<hints.length;i++){
  var k=hints[i];
  if(k==='architecture')out.architecture=isMob?'':'x86';
  else if(k==='bitness')out.bitness=isMob?'':'64';
  else if(k==='fullVersionList')out.fullVersionList=fullList;
  else if(k==='model')out.model='';
  else if(k==='platformVersion')out.platformVersion=platVer;
  else if(k==='uaFullVersion')out.uaFullVersion=full;
  else if(k==='wow64')out.wow64=false;
 }
}
return Promise.resolve(out);
   },
   toJSON:function(){return {brands:brands,mobile:isMob,platform:plat};}
  };
  Object.defineProperty(Navigator.prototype,'userAgentData',{get:function(){return uad;},configurable:true});
 }
}catch(e){}
})();"""
    }
}
