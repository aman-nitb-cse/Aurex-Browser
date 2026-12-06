package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.provider.Settings
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.text.DateFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// ── DNS-over-HTTPS (DoH) + Android Private DNS (DoT/DoH) ─────────────────────

data class DohProvider(
    val id: Int,
    val name: String,
    val endpoint: String,
    val bootstrapIps: List<String>
)

val DOH_PROVIDERS = listOf(
    DohProvider(0, "System / Private DNS", "", emptyList()),
    DohProvider(1, "Cloudflare (1.1.1.1)", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    DohProvider(2, "Quad9 (Malware blocking)", "https://dns.quad9.net:5053/dns-query", listOf("9.9.9.9", "149.112.112.112")),
    DohProvider(3, "AdGuard DNS", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15")),
    DohProvider(4, "Custom DoH", "", emptyList())
)

/**
 * Lightweight RFC 8484 / DNS-JSON DNS-over-HTTPS resolver for Aurex's OkHttp engine.
 * Uses bootstrap IPs for the DoH server itself to avoid recursive lookups, caches TTL answers in memory,
 * and falls back cleanly to system DNS if offline or unreachable.
 */
object AurexDns : Dns {
    @Volatile var mode: Int = 0
        private set
    @Volatile var customUrl: String = ""
        private set

    private data class CacheEntry(val addrs: List<InetAddress>, val expiresAtMs: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    @Volatile private var dohBackoffUntilMs: Long = 0L

    // Dedicated lightweight bootstrap client that resolves ONLY the DoH server hostname via bootstrap IPs.
    private val dohHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val prov = DOH_PROVIDERS.getOrNull(mode)
                    val host = prov?.endpoint?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
                    if (host != null && hostname.equals(host, ignoreCase = true) && prov.bootstrapIps.isNotEmpty()) {
                        val parsed = prov.bootstrapIps.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
                        if (parsed.isNotEmpty()) return parsed
                    }
                    return Dns.SYSTEM.lookup(hostname)
                }
            })
            .build()
    }

    private val prewarmExec by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
            Thread(r, "aurex-dns-warm").apply { isDaemon = true }
        }
    }
    private val recentPrewarm = ConcurrentHashMap<String, Long>()

    /** Asynchronously warms OS & DoH DNS cache for [host] in parallel with WebView navigation start. */
    fun prewarm(host: String) {
        val h = host.trim().lowercase()
        if (h.isEmpty() || !h.contains('.') || h == "localhost" || isIpLiteral(h)) return
        val now = System.currentTimeMillis()
        val prev = recentPrewarm[h]
        if (prev != null && now - prev < 180_000L) return
        if (recentPrewarm.size > 200) recentPrewarm.clear()
        recentPrewarm[h] = now
        runCatching {
            prewarmExec.execute {
                runCatching {
                    // Warm OS netd DNS cache (used directly by Chromium WebView) + DoH cache if enabled
                    InetAddress.getAllByName(h)
                    if (activeEndpoint().isNotEmpty()) lookup(h)
                }
            }
        }
    }

    fun configure(newMode: Int, newCustomUrl: String) {
        val m = newMode.coerceIn(0, DOH_PROVIDERS.lastIndex)
        val c = newCustomUrl.trim()
        if (m != mode || c != customUrl) {
            mode = m
            customUrl = c
            cache.clear()
        }
    }

    fun activeEndpoint(): String {
        val m = mode
        if (m <= 0) return ""
        if (m == 4) return customUrl.takeIf { it.startsWith("https://", true) }.orEmpty()
        return DOH_PROVIDERS.getOrNull(m)?.endpoint.orEmpty()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val ep = activeEndpoint()
        if (ep.isEmpty() || hostname.equals("localhost", true) || isIpLiteral(hostname)) {
            return Dns.SYSTEM.lookup(hostname)
        }
        val key = hostname.lowercase()
        val now = System.currentTimeMillis()
        val cached = cache[key]
        if (cached != null && now < cached.expiresAtMs && cached.addrs.isNotEmpty()) return cached.addrs
        // If DoH recently timed out on a slow/restricted link, skip straight to system DNS for 45s instead of stalling every request!
        if (now < dohBackoffUntilMs) {
            return runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse {
                if (cached != null && cached.addrs.isNotEmpty()) cached.addrs else throw it
            }
        }
        val resolved = runCatching { queryDohJson(ep, key) }.getOrNull()
        if (!resolved.isNullOrEmpty()) {
            if (cache.size > 400) cache.clear()
            cache[key] = CacheEntry(resolved, now + 600_000L)
            return resolved
        }
        dohBackoffUntilMs = now + 45_000L
        return runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse {
            if (cached != null && cached.addrs.isNotEmpty()) cached.addrs else throw it
        }
    }

    private fun queryDohJson(endpoint: String, host: String): List<InetAddress> {
        val sep = if ('?' in endpoint) "&" else "?"
        val url = "${endpoint}${sep}name=${URLEncoder.encode(host, "UTF-8")}&type=A"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .build()
        return dohHttp.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use emptyList()
            val body = r.body?.string().orEmpty()
            if (body.isBlank()) return@use emptyList()
            val answers = JSONObject(body).optJSONArray("Answer") ?: return@use emptyList()
            val out = ArrayList<InetAddress>()
            for (i in 0 until answers.length()) {
                val a = answers.optJSONObject(i) ?: continue
                val type = a.optInt("type", 0)
                if (type == 1 || type == 28) {
                    val data = a.optString("data").trim()
                    if (data.isNotEmpty()) {
                        runCatching { InetAddress.getByName(data) }.getOrNull()?.let { out.add(it) }
                    }
                }
            }
            out
        }
    }

    private fun isIpLiteral(h: String): Boolean {
        if (':' in h) return true
        return h.all { it.isDigit() || it == '.' }
    }

    /** Reads Android 9+ system Private DNS (DoT/DoH) state which protects WebView traffic natively. */
    fun systemPrivateDnsStatus(ctx: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "Android 9+ required"
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching "Unknown"
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return@runCatching "Off"
            if (lp.isPrivateDnsActive) {
                val srv = lp.privateDnsServerName
                if (!srv.isNullOrBlank()) "Active · $srv" else "Active (Automatic)"
            } else {
                "Off"
            }
        }.getOrDefault("Unknown")
    }

    fun openPrivateDnsSettings(ctx: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            val ok = runCatching {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}

// ── Document-Start Privacy Scripts (Anti-Fingerprinting + GPC) ───────────────

object PrivacyScripts {
    /**
     * Global Privacy Control (GPC): advertises `navigator.globalPrivacyControl = true` at document-start.
     * Paired with the `Sec-GPC: 1` HTTP header on top-level navigations.
     */
    const val GPC_JS = """(function(){
try{
 if(window.__aurexGpc)return;window.__aurexGpc=1;
 if(typeof Navigator!=='undefined'&&Navigator.prototype){
  Object.defineProperty(Navigator.prototype,'globalPrivacyControl',{get:function(){return true;},configurable:true});
 }
}catch(e){}
})();"""

    /**
     * Lightweight Anti-Fingerprinting Shield:
     *  - Session-seeded micro-noise on Canvas 2D readbacks & AudioBuffer readbacks (breaks cross-site hashes)
     *  - Normalizes WebGL unmasked GPU vendor/renderer strings
     *  - Clamps hardwareConcurrency & deviceMemory to common mainstream values
     *  - Neutralizes Battery Status API fingerprinting
     * Never runs on hands-off (Meta/Instagram) or per-site exempted hosts.
     */
    const val FINGERPRINT_SHIELD_JS = """(function(){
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
       var px=origGID?null:null;
       ctx.fillStyle='rgba(0,0,0,0.004)';
       ctx.fillRect(seed%Math.max(1,this.width),seed%Math.max(1,this.height),1,1);
      }
     }
    }catch(e){}
    return origToUrl.apply(this,arguments);
   };
  }
 }catch(e){}
 /* 3. WebGL GPU renderer/vendor normalization */
 try{
  function patchGl(proto){
   if(!proto||!proto.getParameter)return;
   var orig=proto.getParameter;
   proto.getParameter=function(p){
    if(p===37445)return 'Google Inc.';
    if(p===37446)return 'ANGLE (Generic GPU)';
    return orig.apply(this,arguments);
   };
  }
  if(typeof WebGLRenderingContext!=='undefined')patchGl(WebGLRenderingContext.prototype);
  if(typeof WebGL2RenderingContext!=='undefined')patchGl(WebGL2RenderingContext.prototype);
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
}

// ── Per-Site Privacy & Permissions Store ─────────────────────────────────────

/** Permission states: 0 = Ask, 1 = Allow, 2 = Block */
object SitePerm {
    const val ASK = 0
    const val ALLOW = 1
    const val BLOCK = 2

    fun label(v: Int): String = when (v) {
        ALLOW -> "Allow"
        BLOCK -> "Block"
        else -> "Ask"
    }
}

enum class PermKind(val label: String) {
    CAMERA("Camera"),
    MICROPHONE("Microphone"),
    LOCATION("Location"),
    NOTIFICATIONS("Notifications")
}

data class SitePrivacyRule(
    val host: String,
    val adblockOff: Boolean = false,
    val fingerprintOff: Boolean = false,
    val camera: Int = SitePerm.ASK,
    val mic: Int = SitePerm.ASK,
    val location: Int = SitePerm.ASK,
    val notifications: Int = SitePerm.ASK,
    val lastUsedAt: Long = System.currentTimeMillis()
) {
    val hasExplicitPerm: Boolean
        get() = camera != SitePerm.ASK || mic != SitePerm.ASK || location != SitePerm.ASK || notifications != SitePerm.ASK

    val isDefault: Boolean
        get() = !adblockOff && !fingerprintOff && !hasExplicitPerm
}

class SitePrivacyStore(private val prefs: android.content.SharedPreferences) {
    private val map = ConcurrentHashMap<String, SitePrivacyRule>()
    /** Bumped on any mutation so Compose UI recomposes cleanly. */
    var version by mutableIntStateOf(0)
        private set

    init {
        load()
    }

    private fun norm(host: String): String =
        host.trim().lowercase().removePrefix("www.").trim('.')

    fun get(host: String): SitePrivacyRule {
        val h = norm(host)
        if (h.isEmpty()) return SitePrivacyRule("")
        return map[h] ?: SitePrivacyRule(h)
    }

    fun allRules(): List<SitePrivacyRule> =
        map.values.sortedByDescending { it.lastUsedAt }

    fun permissionOf(host: String, kind: PermKind): Int {
        val r = get(host)
        return when (kind) {
            PermKind.CAMERA -> r.camera
            PermKind.MICROPHONE -> r.mic
            PermKind.LOCATION -> r.location
            PermKind.NOTIFICATIONS -> r.notifications
        }
    }

    fun setPermission(host: String, kind: PermKind, value: Int) {
        val h = norm(host)
        if (h.isEmpty()) return
        val cur = map[h] ?: SitePrivacyRule(h)
        val next = when (kind) {
            PermKind.CAMERA -> cur.copy(camera = value, lastUsedAt = System.currentTimeMillis())
            PermKind.MICROPHONE -> cur.copy(mic = value, lastUsedAt = System.currentTimeMillis())
            PermKind.LOCATION -> cur.copy(location = value, lastUsedAt = System.currentTimeMillis())
            PermKind.NOTIFICATIONS -> cur.copy(notifications = value, lastUsedAt = System.currentTimeMillis())
        }
        put(h, next)
    }

    fun setAdblockOff(host: String, off: Boolean) {
        val h = norm(host)
        if (h.isEmpty()) return
        val cur = map[h] ?: SitePrivacyRule(h)
        put(h, cur.copy(adblockOff = off, lastUsedAt = System.currentTimeMillis()))
    }

    fun setFingerprintOff(host: String, off: Boolean) {
        val h = norm(host)
        if (h.isEmpty()) return
        val cur = map[h] ?: SitePrivacyRule(h)
        put(h, cur.copy(fingerprintOff = off, lastUsedAt = System.currentTimeMillis()))
    }

    fun touchSite(host: String) {
        val h = norm(host)
        val cur = map[h] ?: return
        val now = System.currentTimeMillis()
        if (now - cur.lastUsedAt > 3_600_000L) {
            map[h] = cur.copy(lastUsedAt = now)
            save()
        }
    }

    fun resetSitePermissions(host: String) {
        val h = norm(host)
        val cur = map[h] ?: return
        put(
            h,
            cur.copy(
                camera = SitePerm.ASK,
                mic = SitePerm.ASK,
                location = SitePerm.ASK,
                notifications = SitePerm.ASK
            )
        )
    }

    fun clearAllPermissions() {
        var changed = false
        map.keys.toList().forEach { h ->
            val cur = map[h] ?: return@forEach
            if (cur.hasExplicitPerm) {
                val next = cur.copy(
                    camera = SitePerm.ASK,
                    mic = SitePerm.ASK,
                    location = SitePerm.ASK,
                    notifications = SitePerm.ASK
                )
                if (next.isDefault) map.remove(h) else map[h] = next
                changed = true
            }
        }
        if (changed) {
            version++
            save()
        }
    }

    /** Automatically resets camera/mic/location/notification permissions for sites unused > [days]. */
    fun pruneUnusedPermissions(days: Int): Int {
        if (days <= 0) return 0
        val cutoff = System.currentTimeMillis() - days.toLong() * 86_400_000L
        var resetCount = 0
        map.keys.toList().forEach { h ->
            val cur = map[h] ?: return@forEach
            if (cur.hasExplicitPerm && cur.lastUsedAt in 1L until cutoff) {
                val next = cur.copy(
                    camera = SitePerm.ASK,
                    mic = SitePerm.ASK,
                    location = SitePerm.ASK,
                    notifications = SitePerm.ASK
                )
                if (next.isDefault) map.remove(h) else map[h] = next
                resetCount++
            }
        }
        if (resetCount > 0) {
            version++
            save()
        }
        return resetCount
    }

    private fun put(h: String, rule: SitePrivacyRule) {
        if (rule.isDefault) map.remove(h) else map[h] = rule
        version++
        save()
    }

    private fun load() {
        runCatching {
            val raw = prefs.getString("site_privacy_v1", null) ?: return
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val h = norm(o.optString("h"))
                if (h.isEmpty()) continue
                val r = SitePrivacyRule(
                    host = h,
                    adblockOff = o.optBoolean("abOff", false),
                    fingerprintOff = o.optBoolean("fpOff", false),
                    camera = o.optInt("cam", 0).coerceIn(0, 2),
                    mic = o.optInt("mic", 0).coerceIn(0, 2),
                    location = o.optInt("loc", 0).coerceIn(0, 2),
                    notifications = o.optInt("not", 0).coerceIn(0, 2),
                    lastUsedAt = o.optLong("at", System.currentTimeMillis())
                )
                if (!r.isDefault) map[h] = r
            }
        }
    }

    private fun save() {
        val arr = JSONArray()
        map.values.forEach { r ->
            arr.put(
                JSONObject()
                    .put("h", r.host)
                    .put("abOff", r.adblockOff)
                    .put("fpOff", r.fingerprintOff)
                    .put("cam", r.camera)
                    .put("mic", r.mic)
                    .put("loc", r.location)
                    .put("not", r.notifications)
                    .put("at", r.lastUsedAt)
            )
        }
        prefs.edit().putString("site_privacy_v1", arr.toString()).apply()
    }
}

// ── Privacy Dashboard Telemetry (100% Local, Zero External Sharing) ──────────

enum class BlockCategory(val label: String) {
    AD("Ad"),
    TRACKER("Tracker"),
    POPUP("Popup"),
    BADWARE("Threat")
}

data class BlockedEvent(
    val host: String,
    val pageHost: String,
    val category: BlockCategory,
    val timeMs: Long
)

class PrivacyStats(private val prefs: android.content.SharedPreferences) {
    var adsBlocked by mutableIntStateOf(prefs.getInt("ps_ads", 0))
        private set
    var trackersBlocked by mutableIntStateOf(prefs.getInt("ps_trackers", 0))
        private set
    var badwareBlocked by mutableIntStateOf(prefs.getInt("ps_badware", 0))
        private set
    var lastSavedAt by mutableLongStateOf(0L)
        private set

    private val domainCounts = ConcurrentHashMap<String, Int>()
    val recent = mutableStateListOf<BlockedEvent>()

    fun recordOnUi(host: String, pageHost: String, cat: BlockCategory) {
        when (cat) {
            BlockCategory.AD -> adsBlocked++
            BlockCategory.TRACKER -> trackersBlocked++
            BlockCategory.BADWARE -> badwareBlocked++
            BlockCategory.POPUP -> Unit
        }
        val cleanHost = host.lowercase().removePrefix("www.").trim('.')
        if (cleanHost.isNotEmpty()) {
            val prev = domainCounts[cleanHost] ?: 0
            if (domainCounts.size < 160 || prev > 0) {
                domainCounts[cleanHost] = prev + 1
            }
            recent.add(0, BlockedEvent(cleanHost, pageHost.lowercase().removePrefix("www."), cat, System.currentTimeMillis()))
            while (recent.size > 60) recent.removeAt(recent.lastIndex)
        }
        val now = System.currentTimeMillis()
        if (now - lastSavedAt > 4_000L) {
            lastSavedAt = now
            persist()
        }
    }

    fun topBlockedDomains(limit: Int = 10): List<Pair<String, Int>> =
        domainCounts.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }

    fun persist() {
        prefs.edit()
            .putInt("ps_ads", adsBlocked)
            .putInt("ps_trackers", trackersBlocked)
            .putInt("ps_badware", badwareBlocked)
            .apply()
    }

    fun reset() {
        adsBlocked = 0
        trackersBlocked = 0
        badwareBlocked = 0
        domainCounts.clear()
        recent.clear()
        persist()
    }
}

// ── Certificate & Security Warning Models ────────────────────────────────────

data class SiteCertInfo(
    val host: String,
    val isHttps: Boolean,
    val isLocal: Boolean,
    val issuedTo: String,
    val issuedBy: String,
    val validFrom: String,
    val validUntil: String,
    val hasCertificate: Boolean
)

fun extractSiteCertInfo(web: WebView?, url: String): SiteCertInfo {
    val host = hostOf(url)
    val low = url.lowercase()
    val isLocal = low.startsWith("about:") || low.startsWith("file:") || low.startsWith("content:") ||
        host == "localhost" || host == "127.0.0.1"
    val isHttps = low.startsWith("https://")
    val cert: SslCertificate? = runCatching { web?.certificate }.getOrNull()
    if (cert == null) {
        return SiteCertInfo(
            host = host,
            isHttps = isHttps,
            isLocal = isLocal,
            issuedTo = host,
            issuedBy = if (isHttps) "Verified TLS" else "Unencrypted HTTP",
            validFrom = "",
            validUntil = "",
            hasCertificate = false
        )
    }
    val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val toName = cert.issuedTo?.cName?.takeIf { it.isNotBlank() }
        ?: cert.issuedTo?.oName?.takeIf { it.isNotBlank() }
        ?: host
    val byName = cert.issuedBy?.oName?.takeIf { it.isNotBlank() }
        ?: cert.issuedBy?.cName?.takeIf { it.isNotBlank() }
        ?: "Certificate Authority"
    @Suppress("DEPRECATION")
    val fromStr = runCatching { cert.validNotBeforeDate?.let { fmt.format(it) } }.getOrNull().orEmpty()
    @Suppress("DEPRECATION")
    val untilStr = runCatching { cert.validNotAfterDate?.let { fmt.format(it) } }.getOrNull().orEmpty()
    return SiteCertInfo(
        host = host,
        isHttps = isHttps,
        isLocal = isLocal,
        issuedTo = toName,
        issuedBy = byName,
        validFrom = fromStr,
        validUntil = untilStr,
        hasCertificate = true
    )
}

fun sslErrorReason(error: SslError): String = when (error.primaryError) {
    SslError.SSL_EXPIRED -> "The website's security certificate has expired."
    SslError.SSL_IDMISMATCH -> "The certificate does not match this website's domain name."
    SslError.SSL_UNTRUSTED -> "The certificate authority is not trusted by Android."
    SslError.SSL_NOTYETVALID -> "The website's certificate is not valid yet (check device clock)."
    SslError.SSL_DATE_INVALID -> "The certificate date is invalid."
    else -> "The website's TLS certificate failed security verification."
}

enum class WarningKind { HTTPS_ONLY, SSL_ERROR, SAFE_BROWSING, BADWARE }

data class SecurityWarningState(
    val tabId: Int,
    val url: String,
    val host: String,
    val kind: WarningKind,
    val title: String,
    val detail: String,
    val canBypass: Boolean = true,
    val onProceed: () -> Unit,
    val onBack: () -> Unit
)

data class SitePermissionPrompt(
    val host: String,
    val kinds: List<PermKind>,
    val onDecision: (allow: Boolean, remember: Boolean) -> Unit
)
