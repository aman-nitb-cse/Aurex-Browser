package com.aurex.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Behavior for each SponsorBlock segment category. */
internal enum class SbAction(val code: String, val label: String) {
    SKIP("skip", "Auto-skip"),
    MANUAL("manual", "Manual skip"),
    SHOW("show", "Seekbar only"),
    OFF("off", "Off");

    fun next(): SbAction = when (this) {
        SKIP -> MANUAL
        MANUAL -> SHOW
        SHOW -> OFF
        OFF -> SKIP
    }

    companion object {
        fun fromCode(raw: String?): SbAction = when (raw?.lowercase(Locale.US)?.trim()) {
            "skip", "auto", "autoskip", "2" -> SKIP
            "manual", "1" -> MANUAL
            "show", "seekbar", "3" -> SHOW
            "off", "disable", "ignore", "0" -> OFF
            else -> SKIP
        }
    }
}

/** All 8 official SponsorBlock categories with their canonical colors & defaults. */
internal enum class SbCategory(
    val id: String,
    val title: String,
    val desc: String,
    val colorArgb: Long,
    val defaultAction: SbAction
) {
    SPONSOR("sponsor", "Sponsor", "Paid promotions & sponsorships", 0xFF00D400, SbAction.SKIP),
    SELF_PROMO("selfpromo", "Self-promotion", "Merch, Patreon & unpaid plugs", 0xFFFFD60A, SbAction.SKIP),
    INTERACTION("interaction", "Interaction reminder", "Like, subscribe & bell reminders", 0xFFCC00FF, SbAction.SKIP),
    INTRO("intro", "Intermission / Intro", "Intro animations & pauses", 0xFF00D8E8, SbAction.SKIP),
    OUTRO("outro", "Endcards / Credits", "Endcards, credits & sign-offs", 0xFF2B6CFF, SbAction.SKIP),
    PREVIEW("preview", "Preview / Recap", "Quick recaps or hook previews", 0xFF32ADE6, SbAction.MANUAL),
    FILLER("filler", "Filler tangent", "Off-topic jokes & tangents", 0xFF9B51E0, SbAction.OFF),
    MUSIC_OFFTOPIC("music_offtopic", "Non-music section", "Non-music parts in music videos", 0xFFFF9F0A, SbAction.SKIP);

    fun hexColor(): String = String.format(Locale.US, "#%06X", colorArgb and 0xFFFFFF)

    companion object {
        fun byId(id: String?): SbCategory? = values().firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/** Complete persisted SponsorBlock configuration & usage stats. */
internal data class SbConfig(
    val enabled: Boolean = true,
    val actions: Map<String, SbAction> = defaultActions(),
    val showToast: Boolean = true,
    val showSeekbar: Boolean = true,
    val skipOnce: Boolean = true,
    val skipShorts: Boolean = true,
    val minDurationSec: Float = 1f,
    val apiServer: String = SponsorBlock.DEFAULT_SERVER,
    val whitelist: List<String> = emptyList(),
    val skippedCount: Int = 0,
    val timeSavedSec: Double = 0.0
) {
    fun actionOf(cat: SbCategory): SbAction = actions[cat.id] ?: cat.defaultAction
    fun activeCategoryIds(): List<String> = SbCategory.values().filter { actionOf(it) != SbAction.OFF }.map { it.id }
    fun activeCount(): Int = SbCategory.values().count { actionOf(it) != SbAction.OFF }

    companion object {
        fun defaultActions(): LinkedHashMap<String, SbAction> = LinkedHashMap<String, SbAction>().apply {
            SbCategory.values().forEach { put(it.id, it.defaultAction) }
        }
    }
}

/**
 * Full-featured, privacy-preserving SponsorBlock engine for Aurex Browser (YouTube WebView & PlayerActivity).
 *
 *  - Uses SHA-256 4-hex-char prefix endpoint (`/api/skipSegments/{prefix}`) so full video IDs stay private.
 *  - Supports all 8 official categories with per-category actions (Auto-skip, Manual skip, Seekbar only, Off).
 *  - Supports Channel Whitelist, Minimum Duration, Skip Once, Shorts toggle, Custom API Server, Stats,
 *    Seekbar Markers, Undo Skip pill, and full JSON Import/Export (Aurex & ReVanced/official formats).
 *  - Always delivers [fetch] results on the main thread for 100% Compose & WebView thread safety.
 */
internal object SponsorBlock {
    const val DEFAULT_SERVER = "https://sponsor.ajay.app"
    val MIN_DURATION_OPTIONS = listOf(0f, 1f, 3f, 5f, 10f)

    private const val PREF_JSON = "sbConfigJson"
    private const val PREF_LEGACY_ON = "sponsorBlock"
    private const val HEX = "0123456789abcdef"

    data class Segment(
        val startSec: Double,
        val endSec: Double,
        val category: String,
        val action: SbAction = SbAction.SKIP
    ) {
        val startMs: Long get() = (startSec * 1000.0).toLong()
        val endMs: Long get() = (endSec * 1000.0).toLong()
        val durationSec: Double get() = (endSec - startSec).coerceAtLeast(0.0)
        val colorArgb: Long get() = SbCategory.byId(category)?.colorArgb ?: 0xFF00D400
        fun hexColor(): String = SbCategory.byId(category)?.hexColor() ?: "#00D400"
        fun label(): String = SbCategory.byId(category)?.title ?: "Segment"
    }

    /** Clears active SponsorBlock state, pills, and seekbar markers inside an open YouTube WebView immediately. */
    const val CLEAR_JS =
        "(function(){try{" +
            "window.__axSbId='';window.__axSbSegs=[];window.__axSbDone={};" +
            "if(window.__axSbTimer){clearInterval(window.__axSbTimer);window.__axSbTimer=0;}" +
            "var p=document.getElementById('__axSbPill');if(p&&p.parentNode)p.parentNode.removeChild(p);" +
            "var ms=document.querySelectorAll('.__axSbMark');for(var i=0;i<ms.length;i++){ms[i].parentNode&&ms[i].parentNode.removeChild(ms[i]);}" +
            "}catch(e){}})();"

    /** Reactive Compose version counter — bumps on every config or stats update. */
    var version by mutableIntStateOf(0)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, List<Segment>>(64)
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap<String, MutableList<(List<Segment>) -> Unit>>()
    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "aurex-sb").apply { isDaemon = true } }
    private var cachedConfig: SbConfig? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    @Synchronized
    fun config(ctx: Context): SbConfig {
        cachedConfig?.let { return it }
        val sp = prefs(ctx)
        val raw = sp.getString(PREF_JSON, null)
        val loaded = if (!raw.isNullOrBlank()) {
            parseConfigJson(raw, keepStats = true) ?: SbConfig(enabled = sp.getBoolean(PREF_LEGACY_ON, true))
        } else {
            SbConfig(enabled = sp.getBoolean(PREF_LEGACY_ON, true))
        }
        cachedConfig = loaded
        return loaded
    }

    fun isEnabled(ctx: Context): Boolean = config(ctx).enabled

    @Synchronized
    fun updateConfig(ctx: Context, clearSegCache: Boolean = false, transform: (SbConfig) -> SbConfig): SbConfig {
        val next = transform(config(ctx))
        saveConfigLocked(ctx, next)
        if (clearSegCache) clearCache()
        bumpVersion()
        return next
    }

    @Synchronized
    fun setEnabled(ctx: Context, on: Boolean): SbConfig =
        updateConfig(ctx) { it.copy(enabled = on) }

    @Synchronized
    fun recordSkip(ctx: Context, durSec: Double) {
        val safeDur = durSec.coerceIn(0.0, 3600.0)
        val cur = config(ctx)
        val next = cur.copy(
            skippedCount = cur.skippedCount + 1,
            timeSavedSec = cur.timeSavedSec + safeDur
        )
        saveConfigLocked(ctx, next)
        bumpVersion()
    }

    @Synchronized
    fun resetStats(ctx: Context) {
        updateConfig(ctx) { it.copy(skippedCount = 0, timeSavedSec = 0.0) }
    }

    @Synchronized
    fun resetConfig(ctx: Context, keepStats: Boolean = false): SbConfig {
        val cur = config(ctx)
        val fresh = if (keepStats) {
            SbConfig(skippedCount = cur.skippedCount, timeSavedSec = cur.timeSavedSec)
        } else {
            SbConfig()
        }
        saveConfigLocked(ctx, fresh)
        clearCache()
        bumpVersion()
        return fresh
    }

    fun clearCache() {
        synchronized(cache) { cache.evictAll() }
        failedAt.clear()
    }

    private fun bumpVersion() {
        if (Looper.myLooper() == Looper.getMainLooper()) version++
        else main.post { version++ }
    }

    private fun saveConfigLocked(ctx: Context, cfg: SbConfig) {
        cachedConfig = cfg
        val json = toJsonObject(cfg).toString()
        prefs(ctx).edit()
            .putString(PREF_JSON, json)
            .putBoolean(PREF_LEGACY_ON, cfg.enabled)
            .apply()
    }

    fun normalizeServerUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        if (t.isBlank()) return DEFAULT_SERVER
        val withScheme = if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
        val parsed = runCatching { URL(withScheme) }.getOrNull() ?: return DEFAULT_SERVER
        val scheme = parsed.protocol.lowercase(Locale.US)
        return if ((scheme == "https" || scheme == "http") && !parsed.host.isNullOrBlank()) withScheme else DEFAULT_SERVER
    }

    fun normalizeChannel(raw: String): String =
        raw.trim().removePrefix("https://").removePrefix("http://")
            .removePrefix("www.").removePrefix("m.")
            .removePrefix("youtube.com/").removePrefix("youtu.be/")
            .trim('/').trim()

    fun formatTimeSaved(totalSec: Double): String {
        val s = totalSec.toLong().coerceAtLeast(0L)
        if (s < 60L) return "${s}s"
        val mins = s / 60L
        val remS = s % 60L
        if (mins < 60L) return if (remS > 0L) "${mins}m ${remS}s" else "${mins}m"
        val hrs = mins / 60L
        val remM = mins % 60L
        return if (remM > 0L) "${hrs}h ${remM}m" else "${hrs}h"
    }

    // ── JSON Import / Export ─────────────────────────────────────────────────

    private fun toJsonObject(cfg: SbConfig): JSONObject {
        val cats = JSONObject()
        SbCategory.values().forEach { cat ->
            cats.put(cat.id, cfg.actionOf(cat).code)
        }
        val wl = JSONArray()
        cfg.whitelist.forEach { wl.put(it) }
        val stats = JSONObject()
            .put("skippedCount", cfg.skippedCount)
            .put("timeSavedSec", Math.round(cfg.timeSavedSec * 10.0) / 10.0)
        return JSONObject()
            .put("format", "aurex-sponsorblock")
            .put("version", 1)
            .put("enabled", cfg.enabled)
            .put("showToast", cfg.showToast)
            .put("showSeekbar", cfg.showSeekbar)
            .put("skipOnce", cfg.skipOnce)
            .put("skipShorts", cfg.skipShorts)
            .put("minDurationSec", cfg.minDurationSec.toDouble())
            .put("apiServer", cfg.apiServer)
            .put("categories", cats)
            .put("whitelist", wl)
            .put("stats", stats)
    }

    fun exportJson(ctx: Context): String = toJsonObject(config(ctx)).toString(2)

    @Synchronized
    fun importJson(ctx: Context, raw: String): Boolean {
        val cur = config(ctx)
        val parsed = parseConfigJson(raw, keepStats = false, fallback = cur) ?: return false
        saveConfigLocked(ctx, parsed)
        clearCache()
        bumpVersion()
        return true
    }

    private fun parseConfigJson(raw: String, keepStats: Boolean, fallback: SbConfig? = null): SbConfig? {
        val trimmed = raw.removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        // Must look like either Aurex SponsorBlock JSON or official/ReVanced SponsorBlock JSON
        val looksValid = obj.has("categories") || obj.has("categorySelections") ||
            obj.optString("format").equals("aurex-sponsorblock", true) ||
            obj.has("enabled") || obj.has("apiServer") || obj.has("whitelist")
        if (!looksValid) return null

        val base = fallback ?: SbConfig()
        val acts = LinkedHashMap<String, SbAction>(base.actions)

        // 1. Aurex native `categories` object: { "sponsor": "skip", ... }
        obj.optJSONObject("categories")?.let { cats ->
            SbCategory.values().forEach { cat ->
                if (cats.has(cat.id)) {
                    acts[cat.id] = SbAction.fromCode(cats.opt(cat.id)?.toString())
                }
            }
        }
        // 2. Official SponsorBlock extension / ReVanced `categorySelections` array: [{ "name": "sponsor", "option": 2 }]
        obj.optJSONArray("categorySelections")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val cat = SbCategory.byId(item.optString("name")) ?: continue
                val opt = item.optInt("option", 2)
                acts[cat.id] = when (opt) {
                    0 -> SbAction.OFF
                    1 -> SbAction.MANUAL
                    2 -> SbAction.SKIP
                    else -> SbAction.SHOW
                }
            }
        }

        val wlOut = ArrayList<String>()
        val wlSeen = HashSet<String>()
        val wlArr = obj.optJSONArray("whitelist") ?: obj.optJSONArray("whitelistedChannels")
        if (wlArr != null) {
            for (i in 0 until wlArr.length()) {
                val ch = normalizeChannel(wlArr.optString(i))
                if (ch.isNotEmpty() && wlSeen.add(ch.lowercase(Locale.US)) && wlOut.size < 100) {
                    wlOut.add(ch)
                }
            }
        } else if (fallback != null) {
            wlOut.addAll(fallback.whitelist)
        }

        val minDur = obj.optDouble("minDurationSec", obj.optDouble("minDuration", base.minDurationSec.toDouble()))
            .toFloat().coerceIn(0f, 30f)
        val server = normalizeServerUrl(
            obj.optString("apiServer", obj.optString("serverAddress", base.apiServer))
        )
        val statsObj = obj.optJSONObject("stats")
        val skipped = if (keepStats && statsObj != null) statsObj.optInt("skippedCount", base.skippedCount).coerceAtLeast(0)
            else base.skippedCount
        val saved = if (keepStats && statsObj != null) statsObj.optDouble("timeSavedSec", base.timeSavedSec).coerceAtLeast(0.0)
            else base.timeSavedSec

        return SbConfig(
            enabled = obj.optBoolean("enabled", base.enabled),
            actions = acts,
            showToast = obj.optBoolean("showToast", !obj.optBoolean("dontShowNotice", !base.showToast)),
            showSeekbar = obj.optBoolean("showSeekbar", base.showSeekbar),
            skipOnce = obj.optBoolean("skipOnce", base.skipOnce),
            skipShorts = obj.optBoolean("skipShorts", base.skipShorts),
            minDurationSec = minDur,
            apiServer = server,
            whitelist = wlOut,
            skippedCount = skipped,
            timeSavedSec = saved
        )
    }

    // ── Network Fetch (SHA-256 4-Hex Prefix) ─────────────────────────────────

    private fun deliver(cb: (List<Segment>) -> Unit, segs: List<Segment>) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { cb(segs) }
        } else {
            main.post { runCatching { cb(segs) } }
        }
    }

    fun fetch(ctx: Context, videoId: String, onResult: (List<Segment>) -> Unit) {
        val cfg = config(ctx)
        val activeCats = cfg.activeCategoryIds()
        if (!cfg.enabled || videoId.length != 11 || activeCats.isEmpty()) {
            deliver(onResult, emptyList())
            return
        }
        val cacheKey = "$videoId|${cfg.apiServer}|${activeCats.joinToString(",")}|${cfg.minDurationSec}"
        synchronized(cache) { cache.get(cacheKey) }?.let { cached ->
            deliver(onResult, applyActions(cached, cfg))
            return
        }
        val prevFail = failedAt[cacheKey]
        if (prevFail != null && System.currentTimeMillis() - prevFail < 60_000L) {
            deliver(onResult, emptyList())
            return
        }
        val waiters = inFlight.computeIfAbsent(cacheKey) { java.util.Collections.synchronizedList(ArrayList()) }
        val isFirst: Boolean
        synchronized(waiters) {
            isFirst = waiters.isEmpty()
            waiters.add(onResult)
        }
        if (!isFirst) return

        val server = cfg.apiServer
        val minDur = cfg.minDurationSec.toDouble()
        io.execute {
            val rawSegs = runCatching { downloadSegments(server, videoId, activeCats, minDur) }.getOrNull()
            if (rawSegs != null) {
                synchronized(cache) { cache.put(cacheKey, rawSegs) }
                failedAt.remove(cacheKey)
            } else {
                failedAt[cacheKey] = System.currentTimeMillis()
            }
            val latestCfg = config(ctx)
            val resolved = if (rawSegs != null) applyActions(rawSegs, latestCfg) else emptyList()
            val callbacks = inFlight.remove(cacheKey)
            if (callbacks != null) {
                val snapshot = synchronized(callbacks) { callbacks.toList() }
                main.post {
                    snapshot.forEach { cb -> runCatching { cb(resolved) } }
                }
            }
        }
    }

    private fun applyActions(raw: List<Segment>, cfg: SbConfig): List<Segment> {
        val minDur = cfg.minDurationSec.toDouble()
        return raw.mapNotNull { seg ->
            val cat = SbCategory.byId(seg.category)
            val act = if (cat != null) cfg.actionOf(cat) else SbAction.SKIP
            if (act == SbAction.OFF || seg.durationSec < minDur) null
            else seg.copy(action = act)
        }
    }

    private fun sha256Prefix4(videoId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray(Charsets.UTF_8))
        val b0 = digest[0].toInt() and 0xFF
        val b1 = digest[1].toInt() and 0xFF
        return charArrayOf(HEX[b0 ushr 4], HEX[b0 and 0xF], HEX[b1 ushr 4], HEX[b1 and 0xF]).concatToString()
    }

    private fun downloadSegments(
        server: String,
        videoId: String,
        categories: List<String>,
        minDurationSec: Double
    ): List<Segment> {
        val prefix = sha256Prefix4(videoId)
        val catJson = JSONArray(categories).toString()
        val encodedCats = URLEncoder.encode(catJson, "UTF-8")
        val endpoint = "${server.trimEnd('/')}/api/skipSegments/$prefix?categories=$encodedCats"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 4_500
            readTimeout = 5_000
            setRequestProperty("User-Agent", "AurexBrowser/3.0.0")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code == 404) return emptyList()
            if (code != 200) throw IllegalStateException("HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(body)
            val out = ArrayList<Segment>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("videoID") != videoId) continue
                val segArr = obj.optJSONArray("segments") ?: continue
                for (j in 0 until segArr.length()) {
                    val s = segArr.optJSONObject(j) ?: continue
                    val cat = s.optString("category")
                    val span = s.optJSONArray("segment") ?: continue
                    if (span.length() < 2) continue
                    val a = span.optDouble(0, -1.0)
                    val b = span.optDouble(1, -1.0)
                    if (a >= 0.0 && b > a + maxOf(0.4, minDurationSec)) {
                        out.add(Segment(a, b, cat))
                    }
                }
            }
            out.sortBy { it.startSec }
            out
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * Generates an idempotent YouTube WebView JS engine supporting:
     *  - Auto-skip + 4.5s floating Undo Skip pill
     *  - Manual skip floating button pill
     *  - Colored SponsorBlock markers directly on YouTube's mobile/desktop seekbar
     *  - Channel whitelist check, Skip-Once guard, and Shorts toggle
     */
    fun webInjectScript(videoId: String, segments: List<Segment>, cfg: SbConfig): String {
        val arr = JSONArray()
        for (s in segments) {
            arr.put(JSONObject().apply {
                put("s", s.startSec)
                put("e", s.endSec)
                put("l", s.label())
                put("a", s.action.code)
                put("c", s.hexColor())
            })
        }
        val wl = JSONArray()
        cfg.whitelist.forEach { wl.put(it.lowercase(Locale.US).removePrefix("@")) }
        val quotedId = JSONObject.quote(videoId)
        val optJson = JSONObject()
            .put("toast", cfg.showToast)
            .put("bar", cfg.showSeekbar)
            .put("once", cfg.skipOnce)
            .put("shorts", cfg.skipShorts)
            .put("wl", wl)
        return """(function(){try{
var vid=$quotedId,segs=$arr,opts=$optJson;
window.__axSbId=vid;window.__axSbSegs=segs;window.__axSbOpts=opts;window.__axSbDone={};
window.__axSbUndo=null;window.__axSbManIdx=-1;window.__axSbBarSig='';window.__axSbBarEl=null;
var oldP=document.getElementById('__axSbPill');if(oldP&&oldP.parentNode)oldP.parentNode.removeChild(oldP);
var oldM=document.querySelectorAll('.__axSbMark');for(var j=0;j<oldM.length;j++){oldM[j].parentNode&&oldM[j].parentNode.removeChild(oldM[j]);}
if(window.__axSbHooked){if(!window.__axSbTimer&&window.__axSbTick)window.__axSbTimer=setInterval(window.__axSbTick,350);return;}window.__axSbHooked=1;
function getVid(){
 try{var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/)([A-Za-z0-9_-]{11})/);return m?m[1]:'';}catch(e){return '';}
}
function isWhitelisted(){
 try{
  var o=window.__axSbOpts;if(!o||!o.wl||!o.wl.length)return false;
  var cands=[];
  var sels=['ytm-slim-owner-renderer a[href*="/@"]','ytd-channel-name a','a[href*="/@"]','ytm-slim-owner-renderer .slim-owner-channel-name','.ytm-slim-owner-channel-name'];
  for(var i=0;i<sels.length;i++){
   var el=document.querySelector(sels[i]);if(!el)continue;
   var txt=(el.textContent||'').trim().toLowerCase().replace(/^@/,'');
   if(txt)cands.push(txt);
   var href=(el.getAttribute('href')||'').toLowerCase();
   var hm=href.match(/\/@([^/?#]+)/);
   if(hm&&hm[1])cands.push(hm[1]);
  }
  for(var a=0;a<o.wl.length;a++){
   var w=o.wl[a];
   for(var b=0;b<cands.length;b++){
    if(cands[b]===w||cands[b].indexOf(w)>=0)return true;
   }
  }
 }catch(e){}
 return false;
}
function seekTo(v,t){
 var mp=document.getElementById('movie_player');
 try{if(mp&&mp.seekTo)mp.seekTo(t,true);else v.currentTime=t;}catch(e){try{v.currentTime=t;}catch(e2){}}
}
function hidePill(){
 var p=document.getElementById('__axSbPill');
 if(p&&p.parentNode)p.parentNode.removeChild(p);
}
function showPill(text,colorHex,onClick){
 hidePill();
 if(window.__lqPipOn)return;
 var d=document.createElement('button');
 d.id='__axSbPill';
 d.type='button';
 d.textContent=text;
 d.style.cssText='position:fixed;right:14px;bottom:84px;z-index:2147483645;display:flex;align-items:center;gap:6px;padding:8px 13px;border-radius:999px;border:1px solid rgba(255,255,255,0.28);background:rgba(16,18,26,0.84);color:#fff;font:600 12px/1 -apple-system,Roboto,sans-serif;box-shadow:0 8px 24px rgba(0,0,0,0.38);backdrop-filter:blur(12px);-webkit-backdrop-filter:blur(12px);border-left:3.5px solid '+(colorHex||'#00D400')+';';
 d.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();onClick();},true);
 (document.body||document.documentElement).appendChild(d);
}
function findVisibleBars(){
 var sels=[
  '.ytProgressBarLineProgressBarLine',
  'ytm-progress-bar .progress-bar-line',
  '.progress-bar-line',
  '.ytm-progress-bar-line',
  '.ytProgressBarLineHost',
  '.ytp-chapters-container',
  '.ytp-progress-list',
  '.ytp-progress-bar',
  'yt-progress-bar .ytProgressBarLineProgressBarLine',
  '[role="slider"] .progress-bar-line'
 ];
 var out=[],seen=[];
 for(var i=0;i<sels.length;i++){
  var ns=document.querySelectorAll(sels[i]);
  for(var j=0;j<ns.length;j++){
   var el=ns[j];
   if(!el||seen.indexOf(el)>=0)continue;
   var r=el.getBoundingClientRect();
   if(r.width<40||r.height<1||r.height>36)continue;
   var cs=getComputedStyle(el);
   if(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)===0)continue;
   seen.push(el);
   out.push({el:el,h:r.height,w:r.width});
  }
 }
 if(!out.length){
  var sliders=document.querySelectorAll('[role="slider"][aria-valuemax], ytm-progress-bar, yt-progress-bar');
  for(var k=0;k<sliders.length;k++){
   var sl=sliders[k],sr=sl.getBoundingClientRect();
   if(sr.width<40||sr.height<1)continue;
   var best=sl,bestH=sr.height;
   var kids=sl.querySelectorAll('div');
   for(var c=0;c<kids.length;c++){
    var kr=kids[c].getBoundingClientRect();
    if(kr.width>=sr.width*0.75&&kr.height>=2&&kr.height<=10&&kr.height<=bestH){
     best=kids[c];bestH=kr.height;
    }
   }
   if(bestH<=36)out.push({el:best,h:bestH,w:sr.width});
  }
 }
 if(!out.length)return null;
 // Prefer the thin actual progress track line (2px-10px tall) with the largest width
 out.sort(function(a,b){
  var aThin=(a.h<=12)?0:1,bThin=(b.h<=12)?0:1;
  if(aThin!==bThin)return aThin-bThin;
  return b.w-a.w;
 });
 return out[0].el;
}
function paintSeekbar(v){
 try{
  var o=window.__axSbOpts,s=window.__axSbSegs;
  if(!o||!o.bar||!s||!s.length)return;
  var mp=document.getElementById('movie_player');
  var dur=(v&&isFinite(v.duration)&&v.duration>0)?v.duration:(mp&&mp.getDuration?mp.getDuration():0);
  if(!isFinite(dur)||dur<=0)return;
  var bar=findVisibleBars();
  if(!bar)return;
  var sig=window.__axSbId+':'+Math.round(dur)+':'+s.length;
  if(window.__axSbBarEl===bar&&bar.isConnected&&window.__axSbBarSig===sig&&bar.querySelector('.__axSbMark'))return;
  window.__axSbBarEl=bar;
  window.__axSbBarSig=sig;
  var allOld=document.querySelectorAll('.__axSbMark');
  for(var i=0;i<allOld.length;i++){allOld[i].parentNode&&allOld[i].parentNode.removeChild(allOld[i]);}
  if(getComputedStyle(bar).position==='static')bar.style.position='relative';
  for(var k=0;k<s.length;k++){
   var seg=s[k];
   var lPct=Math.max(0,Math.min(100,(seg.s/dur)*100));
   var wPct=Math.max(0.8,Math.min(100-lPct,((seg.e-seg.s)/dur)*100));
   var m=document.createElement('div');
   m.className='__axSbMark';
   m.style.cssText='position:absolute!important;top:0!important;bottom:0!important;height:100%!important;left:'+lPct.toFixed(2)+'%!important;width:'+wPct.toFixed(2)+'%!important;min-width:3px!important;background:'+(seg.c||'#00D400')+'!important;opacity:0.96!important;pointer-events:none!important;z-index:9999!important;border-radius:2px!important;box-shadow:0 0 2px rgba(0,0,0,0.45)!important;';
   bar.appendChild(m);
  }
 }catch(e){}
}
function tick(){
 try{
  var s=window.__axSbSegs,o=window.__axSbOpts;
  if(!s||!s.length||!o)return;
  var curId=getVid();
  if(!curId||!window.__axSbId||curId!==window.__axSbId){hidePill();return;}
  if(!o.shorts&&location.pathname.indexOf('/shorts/')===0){hidePill();return;}
  if(isWhitelisted()){hidePill();return;}
  var v=document.querySelector('video.html5-main-video,video');
  if(!v||!isFinite(v.currentTime))return;
  paintSeekbar(v);
  if(v.paused||v.ended)return;
  var now=Date.now();
  if(window.__axSbUndo&&now>window.__axSbUndo.until){window.__axSbUndo=null;if(window.__axSbManIdx<0)hidePill();}
  var t=v.currentTime,inMan=-1;
  for(var i=0;i<s.length;i++){
   var seg=s[i],k=window.__axSbId+':'+i;
   if(seg.a==='show')continue;
   if(t>=seg.s&&t<seg.e-0.35){
    if(seg.a==='skip'){
     if(o.once&&window.__axSbDone[k])continue;
     window.__axSbDone[k]=1;
     var backTo=seg.s;
     seekTo(v,seg.e);
     try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(seg.l||'Sponsor',Math.max(0,seg.e-t),!!o.toast,backTo);}catch(e){}
     window.__axSbUndo={t:backTo,k:k,until:now+4500};
     window.__axSbManIdx=-1;
     showPill('Undo '+(seg.l||'Skip'),seg.c,function(){
      window.__axSbDone[k]=1;
      window.__axSbUndo=null;
      hidePill();
      seekTo(v,backTo);
     });
     return;
    }else if(seg.a==='manual'){
     inMan=i;
     if(window.__axSbManIdx!==i){
      window.__axSbManIdx=i;
      window.__axSbUndo=null;
      (function(segRef,idxRef){
       showPill('Skip '+(segRef.l||'Segment')+' \u203A',segRef.c,function(){
        window.__axSbDone[window.__axSbId+':'+idxRef]=1;
        window.__axSbManIdx=-1;
        hidePill();
        seekTo(v,segRef.e);
        try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(segRef.l||'Sponsor',Math.max(0,segRef.e-v.currentTime),!!o.toast,segRef.s);}catch(e){}
       });
      })(seg,i);
     }
     break;
    }
   }
  }
  if(inMan<0&&window.__axSbManIdx>=0){window.__axSbManIdx=-1;if(!window.__axSbUndo)hidePill();}
 }catch(e){}
}
window.__axSbTick=tick;var repaint=function(){var v=document.querySelector('video.html5-main-video,video');if(v)paintSeekbar(v);};document.addEventListener('pointerdown',function(){setTimeout(repaint,40);setTimeout(repaint,180);},true);document.addEventListener('click',function(){setTimeout(repaint,50);setTimeout(repaint,220);},true);repaint();if(window.__axSbTimer)clearInterval(window.__axSbTimer);window.__axSbTimer=setInterval(tick,350);
}catch(e){}})();"""
    }
}
