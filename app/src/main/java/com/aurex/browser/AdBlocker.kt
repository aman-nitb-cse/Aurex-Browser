package com.aurex.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multi-source ad blocker:
 *  - FilterEngine: EasyList (incl. its adult-site ad sections), EasyPrivacy, uBlock filters + badware,
 *    AdGuard Base + Mobile Ads - real Adblock-Plus syntax rules and cosmetic filters, cached, refreshed every 2 days
 *  - bundled hosts + StevenBlack list + YoYo ad-servers list (cached, weekly refresh)
 *  - URL pattern rules for trackers/analytics
 *  - cosmetic CSS (hides empty ad slots)
 *  - YouTube network + DOM rules that skip and hide pre/mid-roll ads
 */
data class BuiltinFilterList(
    val id: String,
    val name: String,
    val category: String,
    val source: String,
    val url: String
)

data class CustomFilterList(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

class AdBlocker(private val ctx: Context) {
    private val hosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val cache = File(ctx.filesDir, "ab_hosts.txt")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = AurexHttp.shared.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    val engine = FilterEngine()

    var hostCount by mutableIntStateOf(0)
        private set

    /** Network + cosmetic rules currently active in the filter engine. */
    var ruleCount by mutableIntStateOf(0)
        private set

    /** When the downloaded filter lists were last refreshed (0 = never). */
    var lastUpdate by mutableLongStateOf(0L)
        private set

    var updating by mutableStateOf(false)
        private set

    /** Runs on the main thread each time the rule set was rebuilt (tabs re-arm their start scripts). */
    @Volatile var onEngineReady: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val prefs = ctx.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    /** Built-in filter list ids toggled off by the user. */
    var disabledLists by mutableStateOf(prefs.getStringSet("ab_disabled_lists", emptySet()).orEmpty().toSet())
        private set

    /** User-added custom EasyList / uBO / Hosts filter URLs. */
    val customLists = mutableStateListOf<CustomFilterList>()

    /** Automatic filter list update interval in days (1, 2, or 7). */
    var updateDays by mutableIntStateOf(prefs.getInt("ab_update_days", 2).coerceIn(1, 7))
        private set

    /** Dedicated badware/phishing host set parsed from uBO Badware list for proactive main-frame warnings. */
    private val badwareHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun listFile(id: String) = File(ctx.filesDir, "fl_${id}.txt")

    fun isBuiltinEnabled(id: String): Boolean = id !in disabledLists

    fun setUpdateIntervalDays(days: Int) {
        val d = days.coerceIn(1, 7)
        updateDays = d
        prefs.edit().putInt("ab_update_days", d).apply()
    }

    fun toggleBuiltinList(id: String, enabled: Boolean) {
        val next = if (enabled) disabledLists - id else disabledLists + id
        if (next == disabledLists) return
        disabledLists = next
        prefs.edit().putStringSet("ab_disabled_lists", next).apply()
        scope.launch {
            rebuildEngine()
            if (enabled && !listFile(id).exists()) refresh(true)
        }
    }

    fun addCustomList(name: String, url: String): Boolean {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("https://", true) && !cleanUrl.startsWith("http://", true)) return false
        if (customLists.any { it.url.equals(cleanUrl, ignoreCase = true) }) return false
        val cleanName = name.trim().ifBlank { hostOf(cleanUrl).ifBlank { "Custom list" } }.take(32)
        val id = "custom_${System.currentTimeMillis()}"
        customLists.add(CustomFilterList(id, cleanName, cleanUrl, true))
        saveCustomLists()
        refresh(true)
        return true
    }

    fun toggleCustomList(id: String, enabled: Boolean) {
        val idx = customLists.indexOfFirst { it.id == id }
        if (idx < 0) return
        customLists[idx] = customLists[idx].copy(enabled = enabled)
        saveCustomLists()
        scope.launch { rebuildEngine() }
    }

    fun removeCustomList(id: String) {
        customLists.removeAll { it.id == id }
        saveCustomLists()
        runCatching { listFile(id).delete() }
        scope.launch { rebuildEngine() }
    }

    fun listFileBytes(id: String): Long = runCatching { listFile(id).takeIf { it.exists() }?.length() ?: 0L }.getOrDefault(0L)

    private fun loadCustomLists() {
        runCatching {
            val raw = prefs.getString("ab_custom_lists_v1", null) ?: return
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val url = o.optString("url")
                if (id.isNotBlank() && url.startsWith("http", true)) {
                    customLists.add(CustomFilterList(id, o.optString("name").ifBlank { hostOf(url) }, url, o.optBoolean("en", true)))
                }
            }
        }
    }

    private fun saveCustomLists() {
        val arr = JSONArray()
        customLists.forEach { c ->
            arr.put(JSONObject().put("id", c.id).put("name", c.name).put("url", c.url).put("en", c.enabled))
        }
        prefs.edit().putString("ab_custom_lists_v1", arr.toString()).apply()
    }

    init {
        loadCustomLists()
        BUILTIN.split('|').forEach { addHost(it) }
        hostCount = hosts.size
        // Parse bundled + cached filter lists off the UI thread so Frame 1 launches instantaneously.
        scope.launch {
            runCatching {
                ctx.assets.open("hosts.txt").bufferedReader().useLines { lines ->
                    lines.forEach { parseHostsLine(it) }
                }
            }
            if (cache.exists()) {
                runCatching {
                    cache.bufferedReader().useLines { lines -> lines.forEach { parseHostsLine(it) } }
                }
                hostCount = hosts.size
            }
            rebuildEngine()
            // Give the user's first webpage 100% of link bandwidth before checking for background filter updates.
            kotlinx.coroutines.delay(4_500L)
            refresh(false)
        }
    }

    fun refresh(force: Boolean = false) {
        scope.launch {
            if (!force) {
                // On slow/congested/offline/Data-Saver links, skip 15-20 MB background list refreshes;
                // bundled & cached lists already protect the user with zero latency!
                if (!NetworkAdvisor.isOnline(ctx) || NetworkAdvisor.isSlowOrDataSaver(ctx)) return@launch
            }
            if (!busy.compareAndSet(false, true)) return@launch
            try {
                main.post { updating = true }
                val now = System.currentTimeMillis()
                val intervalMs = updateDays.coerceIn(1, 7).toLong() * 86_400_000L
                if (force || !cache.exists() || now - cache.lastModified() >= maxOf(intervalMs, 3L * 86_400_000L)) {
                    val out = StringBuilder()
                    LISTS.forEach { url ->
                        runCatching {
                            val rb = Request.Builder().url(url)
                                .header("User-Agent", "Mozilla/5.0 AurexBrowser/4.2.0")
                            if (cache.exists() && cache.length() > 2000) {
                                rb.header("If-Modified-Since", httpDate(cache.lastModified()))
                            }
                            val req = rb.build()
                            http.newCall(req).execute().use { r ->
                                if (r.isSuccessful) r.body?.string()?.let { out.append(it).append('\n') }
                            }
                        }
                    }
                    if (out.isNotEmpty()) {
                        cache.writeText(out.toString())
                        out.lineSequence().forEach { parseHostsLine(it) }
                        val hc = hosts.size
                        main.post { hostCount = hc }
                    }
                }
                var changed = false
                for (l in BUILTIN_LISTS) {
                    if (!isBuiltinEnabled(l.id)) continue
                    val f = listFile(l.id)
                    if (!force && f.exists() && now - f.lastModified() < intervalMs) continue
                    if (download(l.url, f)) changed = true
                }
                for (c in customLists.toList()) {
                    if (!c.enabled) continue
                    val f = listFile(c.id)
                    if (!force && f.exists() && now - f.lastModified() < intervalMs) continue
                    if (download(c.url, f)) changed = true
                }
                if (changed) rebuildEngine()
            } finally {
                main.post { updating = false }
                busy.set(false)
            }
        }
    }

    /** Downloads one list to disk (streamed, 304-aware). Returns true when new content was stored. */
    private fun download(url: String, f: File): Boolean {
        return try {
            val rb = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 AurexBrowser/4.2.0")
            if (f.exists() && f.length() > 2000) rb.header("If-Modified-Since", httpDate(f.lastModified()))
            http.newCall(rb.build()).execute().use { r ->
                if (r.code == 304) {
                    f.setLastModified(System.currentTimeMillis())
                    return@use false
                }
                if (!r.isSuccessful) return@use false
                val body = r.body ?: return@use false
                val tmp = File(f.parentFile, f.name + ".tmp")
                var total = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            total += n
                            if (total > MAX_LIST_BYTES) break
                        }
                    }
                }
                val ok = total in 2000..MAX_LIST_BYTES && looksLikeList(tmp)
                if (ok) {
                    f.delete()
                    tmp.renameTo(f)
                } else tmp.delete()
                ok
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun looksLikeList(f: File): Boolean = runCatching {
        f.bufferedReader().use { r ->
            val head = CharArray(400)
            val n = r.read(head)
            if (n <= 0) false else !String(head, 0, n).trimStart().startsWith("<")
        }
    }.getOrDefault(false)

    private fun httpDate(t: Long): String {
        val f = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("GMT")
        return f.format(java.util.Date(t))
    }

    private fun rebuildEngine() {
        val inputs = ArrayList<() -> java.io.InputStream?>()
        inputs.add { ctx.assets.open("filters_builtin.txt") }
        var newest = 0L
        badwareHosts.clear()
        for (l in BUILTIN_LISTS) {
            if (!isBuiltinEnabled(l.id)) continue
            val f = listFile(l.id)
            if (f.exists()) {
                inputs.add { f.inputStream() }
                if (f.lastModified() > newest) newest = f.lastModified()
                if (l.id == "ubo_badware") indexBadwareFile(f)
            }
        }
        for (c in customLists.toList()) {
            if (!c.enabled) continue
            val f = listFile(c.id)
            if (f.exists()) {
                inputs.add { f.inputStream() }
                if (f.lastModified() > newest) newest = f.lastModified()
            }
        }
        engine.rebuild(inputs)
        trimCache()
        val rc = engine.ruleCount
        val cb = onEngineReady
        main.post {
            ruleCount = rc
            lastUpdate = newest
            cb?.invoke()
        }
    }

    private fun indexBadwareFile(f: File) {
        runCatching {
            f.bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val s = raw.trim()
                    if (s.startsWith("||") && !s.contains('$') && !s.contains('/') && !s.contains('*')) {
                        val dom = s.removePrefix("||").removeSuffix("^").lowercase().removePrefix("www.").trim('.')
                        if (dom.length in 4..100 && '.' in dom && !dom.startsWith("!")) {
                            badwareHosts.add(dom)
                        }
                    }
                }
            }
        }
    }

    /** True when [host] is listed on the uBlock Badware / phishing malware list. */
    fun isBadwareHost(host: String): Boolean {
        if (!isBuiltinEnabled("ubo_badware") || badwareHosts.isEmpty()) return false
        var h = host.lowercase().removePrefix("www.").trim('.')
        if (h.isEmpty() || isEssential(h)) return false
        while (h.contains('.')) {
            if (h in badwareHosts) return true
            h = h.substringAfter('.')
        }
        return false
    }

    /** Categorizes a blocked request for the Privacy Dashboard (Ad vs Tracker vs Badware). */
    fun classifyBlock(url: String, reqHost: String): BlockCategory {
        if (isBadwareHost(reqHost)) return BlockCategory.BADWARE
        val lowHost = reqHost.lowercase()
        val lowUrl = url.lowercase()
        if (TRACKER_HINT_RE.containsMatchIn(lowHost) || TRACKER_HINT_RE.containsMatchIn(lowUrl)) {
            return BlockCategory.TRACKER
        }
        return BlockCategory.AD
    }

    private fun parseHostsLine(raw: String) {
        var line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return
        if (line.startsWith("0.0.0.0") || line.startsWith("127.0.0.1")) {
            line = line.substringAfter(' ').trim()
        }
        if (line.startsWith("||")) {
            line = line.removePrefix("||").substringBefore('^').substringBefore('/')
        }
        if (line.isEmpty() || !line.contains('.') || line.contains(' ') || line.contains('/')) return
        if (line.any { !(it.isLetterOrDigit() || it == '.' || it == '-') }) return
        addHost(line)
    }

    private fun addHost(domain: String) {
        val h = domain.trim().lowercase().removePrefix("www.").trim('.')
        if (h.isNotEmpty() && h.contains('.')) hosts.add(h)
    }

    /** Checks host plus every parent domain: ads.youtube.com -> youtube.com. */
    fun blocks(host: String): Boolean {
        var h = host.lowercase().removePrefix("www.")
        while (h.contains('.')) {
            if (h in hosts) return true
            h = h.substringAfter('.')
        }
        return false
    }

    private val urlCache = android.util.LruCache<String, Boolean>(if (PerfTier.low) 800 else 2500)
    private val reqCache = android.util.LruCache<String, Boolean>(if (PerfTier.low) 1200 else 4096)
    private val cosmeticCache = android.util.LruCache<String, String>(if (PerfTier.low) 64 else 256)

    fun trimCache() {
        urlCache.evictAll()
        reqCache.evictAll()
        cosmeticCache.evictAll()
    }

    fun blocksUrl(url: String): Boolean {
        urlCache.get(url)?.let { return it }
        val r = URL_RULES.any { it.containsMatchIn(url) }
        urlCache.put(url, r)
        return r
    }

    /** Main-frame redirect / popup check: the target of such a jump is by definition a third party. */
    fun shouldBlock(url: String): Boolean {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val host = uri?.host.orEmpty()
        if (host.isNotEmpty()) {
            val h = host.lowercase().removePrefix("www.")
            if (isEssential(h) || isGithubEssential(h, h)) return false
            val path = uri?.path.orEmpty().lowercase()
            // Never block organic search-engine result hops (Google /url?, Bing /ck/a, DuckDuckGo /l/?)
            val isSearchHop = ((h.startsWith("google.") && h.length <= 14) && (path == "/url" || path == "/search" || path == "/m/search")) ||
                (h == "bing.com" && (path.startsWith("/ck/") || path == "/search")) ||
                (h == "duckduckgo.com" && (path.startsWith("/l/") || path == "/")) ||
                (h == "search.brave.com")
            if (isSearchHop) return false
        }
        val r = if (host.isNotEmpty()) engine.check(url, host, "", 0, assumeThird = true, isMainFrame = true) else 0
        if (r == 1) return true
        if (r == 2) return false
        return (host.isNotEmpty() && blocks(host)) || blocksUrl(url)
    }

    /**
     * Sub-resource check. The filter lists decide first (an @@ exception beats the older heuristics,
     * so a site the lists whitelist is not broken by them); then the host list / URL patterns.
     */
    fun shouldBlockRequest(
        url: String,
        reqHost: String,
        pageHost: String,
        type: Int,
        essentialsChecked: Boolean = false
    ): Boolean {
        val hLow = reqHost.lowercase()
        val pLow = pageHost.lowercase()
        val cacheKey = if (url.length <= 260) "$pLow|$type|$url" else ""
        if (cacheKey.isNotEmpty()) {
            reqCache.get(cacheKey)?.let { return it }
        }
        val res = if (!essentialsChecked && (
                isEssential(hLow) ||
                isGithubEssential(hLow, pLow) ||
                isSpotifyEssential(url, hLow, pLow) ||
                isYoutubeEssential(url, hLow, pLow)
            )
        ) {
            false
        } else if (essentialsChecked && (isEssential(hLow) || isSpotifyEssential(url, hLow, pLow))) {
            false
        } else if (type == FilterEngine.T_MEDIA) {
            blocks(hLow) || blocksMediaAdUrl(url)
        } else if (type == FilterEngine.T_IMAGE && isImageCdnFastPass(hLow)) {
            false
        } else {
            val r = engine.check(url, hLow, pLow, type, assumeThird = false, isMainFrame = false)
            when {
                r == 1 -> true
                r == 2 -> false
                blocks(hLow) -> true
                isStaticAppCdn(hLow) && !url.contains("/ads/", ignoreCase = true) -> false
                else -> blocksUrl(url)
            }
        }
        if (cacheKey.isNotEmpty()) reqCache.put(cacheKey, res)
        return res
    }

    /** Core GitHub web app & asset CDN hosts must never be blocked (prevents React UI hydration crash loops). */
    internal fun isGithubEssential(reqHost: String, pageHost: String): Boolean {
        val h = reqHost.lowercase()
        if (h == "collector.github.com" || h.endsWith(".collector.github.com")) return false
        if (h == "github.githubassets.com" || h == "githubassets.com" || h.endsWith(".githubassets.com") ||
            h == "githubusercontent.com" || h.endsWith(".githubusercontent.com") ||
            h == "api.github.com" || h == "alive.github.com" || h == "githubstatus.com"
        ) {
            return true
        }
        val p = pageHost.lowercase()
        val onGh = p == "github.com" || p.endsWith(".github.com")
        return onGh && (h == "github.com" || h.endsWith(".github.com"))
    }

    private fun hostInSet(hostLower: String, set: Set<String>): Boolean {
        var h = hostLower
        while (h.isNotEmpty()) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
        return false
    }

    /** Known developer & app static asset CDNs: O(1) HashSet lookup (0 String allocations per request!). */
    private fun isStaticAppCdn(host: String): Boolean = hostInSet(host.lowercase(), STATIC_APP_CDNS_SET)

    /** Exact verified content image CDNs (never matches tracker subdomains like stats.wp.com or events.redditmedia.com!). */
    private fun isImageCdnFastPass(host: String): Boolean =
        host in EXACT_IMAGE_CDN_HOSTS || hostInSet(host, IMAGE_CDN_FAST_SET)

    /** Fast check for VAST/VPAID/audio-ad stream URLs on non-listed hosts. */
    private fun blocksMediaAdUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("/pagead/") || low.contains("doubleclick.net") ||
            low.contains("googlesyndication") || low.contains("/vast/") ||
            low.contains("/vpaid") || low.contains("spotxchange") ||
            low.contains("spotx.tv") || low.contains("tritondigital") ||
            low.contains("adswizz") || low.contains("fwmrm.net")
    }

    /** Captcha, login and payment hosts: O(1) HashSet lookup (0 String allocations per request!). */
    private fun isEssential(host: String): Boolean = hostInSet(host.lowercase(), ESSENTIAL_SET)

    /** Spotify Web Player DRM (Widevine), auth, API & audio CDN requests must never be blocked. */
    private fun isSpotifyEssential(url: String, reqHost: String, pageHost: String): Boolean {
        val h = reqHost.lowercase()
        val p = pageHost.lowercase()
        val onSpotify = p == "spotify.com" || p.endsWith(".spotify.com")
        if (h == "scdn.co" || h.endsWith(".scdn.co") ||
            h == "spotifycdn.com" || h.endsWith(".spotifycdn.com") ||
            h == "spotifycdn.net" || h.endsWith(".spotifycdn.net") ||
            h == "accounts.spotify.com" || h == "apresolve.spotify.com" ||
            h == "open.spotify.com" || h == "api.spotify.com" ||
            h.contains("spclient.spotify.com") || h.endsWith(".wg.spotify.com") ||
            h.contains("audio-ak-spotify") || h.contains("audio4-ak-spotify")
        ) {
            return true
        }
        if (onSpotify && (h == "spotify.com" || h.endsWith(".spotify.com") || h.endsWith(".akamaized.net") || h.endsWith(".fastly.net"))) {
            val low = url.lowercase()
            if (!low.contains("/ad-logic/") && !low.contains("/ads/")) return true
        }
        return false
    }

    /**
     * Core YouTube / Shorts playback, API, attestation & connectivity endpoints must never be blocked
     * by generic privacy/heuristic rules (blocking them triggers false "Check your internet connection" toasts),
     * while all YouTube ad endpoints (`/pagead/`, `/api/stats/ads`, `/get_midroll_info`, `/ptracking`, etc.)
     * remain strictly blocked.
     */
    internal fun isYoutubeEssential(url: String, reqHost: String, pageHost: String): Boolean {
        val h = reqHost.lowercase()
        val p = pageHost.lowercase()
        val onYt = p == "youtube.com" || p.endsWith(".youtube.com") || p == "youtu.be" || p.endsWith(".youtube-nocookie.com")
        if (h == "ytimg.com" || h.endsWith(".ytimg.com") ||
            h == "ggpht.com" || h.endsWith(".ggpht.com") ||
            h == "gstatic.com" || h.endsWith(".gstatic.com") ||
            h == "googlevideo.com" || h.endsWith(".googlevideo.com")
        ) return true
        if (onYt && (h == "jnn-pa.googleapis.com" || h == "youtubei.googleapis.com" || h == "clients1.google.com" || h == "suggestqueries-clients6.youtube.com")) {
            return true
        }
        val lowPath = url.substringAfter("://", "").substringAfter('/', "").substringBefore('?').substringBefore('#').lowercase()
        if (onYt && (h == "google.com" || h.endsWith(".google.com")) && lowPath == "generate_204") return true
        if (h == "youtube.com" || h.endsWith(".youtube.com") || h.endsWith(".youtube-nocookie.com")) {
            if (h == "ads.youtube.com") return false
            if (lowPath.startsWith("pagead/") || lowPath.startsWith("get_midroll") ||
                lowPath.startsWith("api/stats/ads") || lowPath.startsWith("api/stats/atr") ||
                lowPath.startsWith("pcs/activeview") || lowPath.startsWith("ptracking")
            ) return false
            return lowPath.startsWith("s/") ||
                lowPath == "generate_204" ||
                lowPath == "sw.js" ||
                lowPath.startsWith("api/timedtext") ||
                (lowPath.startsWith("youtubei/v1/") && !lowPath.startsWith("youtubei/v1/log_event") && !lowPath.startsWith("youtubei/v1/player/ad_break"))
        }
        return false
    }

    /** Exact O(1) resource type from Sec-Fetch-Dest -> file extension -> Accept header (0 = unknown subresource). */
    fun inferType(url: String, accept: String?, headers: Map<String, String>? = null): Int {
        val dest = headers?.get("Sec-Fetch-Dest") ?: headers?.get("sec-fetch-dest")
        if (!dest.isNullOrEmpty()) {
            when (dest.lowercase()) {
                "script", "worker", "sharedworker", "serviceworker" -> return FilterEngine.T_SCRIPT
                "image" -> return FilterEngine.T_IMAGE
                "style" -> return FilterEngine.T_CSS
                "iframe", "frame", "document", "fencedframe" -> return FilterEngine.T_SUBDOC
                "font" -> return FilterEngine.T_FONT
                "video", "audio", "track" -> return FilterEngine.T_MEDIA
                "empty" -> return FilterEngine.T_XHR
            }
        }
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        when (path.substringAfterLast('.', "")) {
            "js", "mjs" -> return FilterEngine.T_SCRIPT
            "css" -> return FilterEngine.T_CSS
            "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp" -> return FilterEngine.T_IMAGE
            "mp4", "webm", "m3u8", "mp3", "m4s", "m4a", "mpd", "ogg", "aac" -> return FilterEngine.T_MEDIA
            "woff", "woff2", "ttf", "otf", "eot" -> return FilterEngine.T_FONT
        }
        if (accept != null) {
            if (accept.contains("text/html")) return FilterEngine.T_SUBDOC
            if (accept.startsWith("image/")) return FilterEngine.T_IMAGE
            if (accept.contains("text/css")) return FilterEngine.T_CSS
            if (accept.contains("application/json")) return FilterEngine.T_XHR
        }
        return 0
    }

    /** Document-start script with the generic cosmetic filters of the downloaded lists. */
    fun genericScript(): String = engine.genericScript()

    /** Script that hides this site's own ad containers (domain-specific cosmetic filters, LRU-cached), or null. */
    fun hostCosmeticJs(host: String): String? {
        val h = host.lowercase()
        if (h.isEmpty()) return null
        cosmeticCache.get(h)?.let { return it.ifEmpty { null } }
        val css = engine.hostCss(h)
        val js = if (css.isEmpty()) "" else {
            "(function(){try{var s=document.getElementById('lq-cos');if(s)s.remove();" +
                "s=document.createElement('style');s.id='lq-cos';s.textContent=" + JSONObject.quote(css) +
                ";(document.head||document.documentElement).appendChild(s);}catch(e){}})();"
        }
        cosmeticCache.put(h, js)
        return js.ifEmpty { null }
    }

    companion object {
        @Volatile private var sharedInstance: AdBlocker? = null

        /** Returns the single process-wide [AdBlocker] backed by applicationContext (zero duplicate EasyList RAM). */
        fun shared(ctx: Context): AdBlocker =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: AdBlocker(ctx.applicationContext).also { sharedInstance = it }
            }

        private val TRACKER_HINT_RE = Regex(
            """(analytics|telemetry|metric|pixel|beacon|track|tagmanager|googletagmanager|hotjar|mixpanel|amplitude|segment|fullstory|clarity\.ms|scorecardresearch|quantserve|newrelic|sentry|datadog|bugsnag|matomo|plausible|statcounter|chartbeat|branch\.io|appsflyer|adjust\.com|kochava|braze|clevertap|moengage|onesignal|omtrdc|demdex|krxd|bluekai|rlcdn|tapad|liveramp|crwdcntrl|connect\.facebook\.net|tr\.snapchat|analytics\.tiktok)""",
            RegexOption.IGNORE_CASE
        )
        /** Tracking query parameters stripped from top-level links (never touches auth/payment/Meta URLs). */
        private val TRACKING_PARAMS = setOf(
            "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "yclid", "twclid",
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_cid",
            "mc_cid", "mc_eid", "igshid", "ref_src", "_hsenc", "_hsmi", "oly_enc_id", "oly_anon_id",
            "vero_id", "wickedid", "rb_clickid", "s_cid", "mkt_tok"
        )

        /** Returns a cleaner URL without cross-site tracking params, or null when unchanged. */
        fun stripTrackingParams(url: String): String? {
            val qAt = url.indexOf('?')
            if (qAt < 0) return null
            val low = url.lowercase()
            if (!low.startsWith("http://") && !low.startsWith("https://")) return null
            if (isHandsOffHost(url)) return null
            val hashAt = url.indexOf('#', qAt)
            val query = if (hashAt >= 0) url.substring(qAt + 1, hashAt) else url.substring(qAt + 1)
            if (query.isEmpty()) return null
            val parts = query.split('&')
            var changed = false
            val kept = ArrayList<String>(parts.size)
            for (p in parts) {
                if (p.isEmpty()) continue
                val key = p.substringBefore('=').lowercase()
                if (key in TRACKING_PARAMS) {
                    changed = true
                } else {
                    kept.add(p)
                }
            }
            if (!changed) return null
            val head = url.substring(0, qAt)
            val frag = if (hashAt >= 0) url.substring(hashAt) else ""
            return if (kept.isEmpty()) head + frag else head + "?" + kept.joinToString("&") + frag
        }

        private val ESSENTIAL_SET = hashSetOf(
            // Captcha, bot-attestation & WAF challenges (IMDb AWS WAF, Cloudflare, DataDome, PerimeterX, etc.)
            "awswaf.com", "token.awswaf.com", "edge.sdk.awswaf.com", "captcha.awswaf.com",
            "recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "turnstile.cloudflare.com",
            "arkoselabs.com", "funcaptcha.com", "geetest.com", "datadome.co", "captcha-delivery.com",
            "perimeterx.net", "px-cdn.net", "px-cloud.net",
            // Auth, SSO & payments
            "gstatic.com", "accounts.google.com", "login.microsoftonline.com", "appleid.apple.com",
            "appleid.cdn-apple.com", "idmsa.apple.com", "auth0.com", "okta.com", "duosecurity.com",
            "razorpay.com", "paytm.com", "phonepe.com", "stripe.com", "stripe.network", "paypal.com",
            "payu.in", "cashfree.com", "billdesk.com", "juspay.in", "ccavenue.com"
        )
        private val STATIC_APP_CDNS_SET = hashSetOf(
            "githubassets.com", "githubusercontent.com", "jsdelivr.net", "unpkg.com",
            "cdnjs.cloudflare.com", "ajax.googleapis.com", "fonts.googleapis.com", "fonts.gstatic.com",
            "redditstatic.com", "abs.twimg.com", "gitlab-static.net", "sstatic.net",
            "media-amazon.com", "media-imdb.com", "ssl-images-amazon.com", "images-amazon.com",
            "jwpcdn.com", "jwpsrv.com", "vjs.zencdn.net", "plyr.io"
        )
        // Exact safe content-image hosts (never blanket-whitelists tracker subdomains like stats.wp.com or events.redditmedia.com!)
        private val EXACT_IMAGE_CDN_HOSTS = hashSetOf(
            "i0.wp.com", "i1.wp.com", "i2.wp.com", "i3.wp.com", "s0.wp.com",
            "i.ytimg.com", "yt3.ggpht.com", "yt4.ggpht.com",
            "image.tmdb.org", "blogger.googleusercontent.com", "lh3.googleusercontent.com",
            "lh4.googleusercontent.com", "lh5.googleusercontent.com", "lh6.googleusercontent.com",
            "i.ibb.co", "i.imgur.com", "i.postimg.cc", "m.media-amazon.com", "ia.media-imdb.com",
            "i.redd.it", "preview.redd.it", "external-preview.redd.it",
            "pbs.twimg.com", "abs.twimg.com", "upload.wikimedia.org",
            "avatars.githubusercontent.com", "raw.githubusercontent.com", "user-images.githubusercontent.com",
            "images.unsplash.com", "images.pexels.com"
        )
        // Strictly pure image/poster host domains (NO multi-tenant cloud CDNs like cloudfront/fastly/akamai, NO wp.com, NO redditmedia.com!)
        private val IMAGE_CDN_FAST_SET = hashSetOf(
            "tmdb.org", "themoviedb.org", "blogspot.com", "ggpht.com", "ytimg.com",
            "ibb.co", "imgbb.com", "imgur.com", "postimg.cc", "postimages.org", "catbox.moe", "imgbox.com",
            "freeimage.host", "picz.in", "pixhost.to", "imagebam.com",
            "wikimedia.org", "media-amazon.com", "media-imdb.com", "images-amazon.com", "ssl-images-amazon.com",
            "flixcart.com", "pinimg.com", "unsplash.com", "pexels.com", "gravatar.com",
            "githubusercontent.com", "githubassets.com"
        )
        private const val MAX_LIST_BYTES = 40L * 1024 * 1024

        /** Transparent, toggleable built-in Adblock-Plus / uBlock / AdGuard filter lists. */
        val BUILTIN_LISTS = listOf(
            BuiltinFilterList("easylist", "EasyList", "Ads", "easylist.to", "https://easylist.to/easylist/easylist.txt"),
            BuiltinFilterList("easyprivacy", "EasyPrivacy", "Trackers", "easylist.to", "https://easylist.to/easylist/easyprivacy.txt"),
            BuiltinFilterList("ubo_filters", "uBlock Filters", "Ads", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/filters.txt"),
            BuiltinFilterList("ubo_privacy", "uBlock Privacy", "Trackers", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/privacy.txt"),
            BuiltinFilterList("ubo_badware", "uBlock Badware Risks", "Security", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/badware.txt"),
            BuiltinFilterList("ubo_unbreak", "uBlock Unbreak", "Fixes", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/unbreak.txt"),
            BuiltinFilterList("ubo_quickfixes", "uBlock Quick Fixes", "Fixes", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt"),
            BuiltinFilterList("adg_base", "AdGuard Base", "Ads", "AdguardTeam", "https://filters.adtidy.org/extension/ublock/filters/2.txt"),
            BuiltinFilterList("adg_tracking", "AdGuard Tracking", "Trackers", "AdguardTeam", "https://filters.adtidy.org/extension/ublock/filters/3.txt"),
            BuiltinFilterList("adg_mobile", "AdGuard Mobile Ads", "Mobile Ads", "AdguardTeam", "https://filters.adtidy.org/extension/ublock/filters/11.txt")
        )

        private val LISTS = listOf(
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
            "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext"
        )

        private val URL_RULES = listOf(
            Regex("""/pagead/|/adsbygoogle|/adserver|/adservice|/get_midroll|/api/stats/ads""", RegexOption.IGNORE_CASE),
            Regex("""/(ad|ads|adv|advert|advertisement|sponsor|sponsored)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""/(tracker|tracking|pixel|beacon|telemetry|analytics)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""/(popunder|interstitial|prebid|bidder|rtb|clicktrack|clickid)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""\.(gif|png|jpg)(\?|#)?.*(utm_|ad_|adid|click|impression|track)""", RegexOption.IGNORE_CASE),
            Regex("""(doubleclick|googlesyndication|googleadservices|googleads|admob|adnxs|taboola|outbrain|popads|propellerads|exoclick|adsterra|amazon-adsystem|adsrvr|rubiconproject|pubmatic|openx|criteo|moatads|teads|adform|yieldmo|smartadserver|spotxchange|spotxcdn|tritondigital|adswizz|springserve|innovid|connatix|aniview|primis)\.(net|com|org|io|tv|tech)""", RegexOption.IGNORE_CASE),
            Regex("""(spotx\.tv|redditstatic\.com/ads/|alb\.reddit\.com|events\.reddit|pixel\.reddit|stats\.wp\.com|pixel\.wp\.com|app-measurement\.com|fbevents\.js|scevent\.min\.js)""", RegexOption.IGNORE_CASE),
            Regex("""(youtube\.com|youtube-nocookie\.com)/(pagead|get_midroll_info|api/stats/ads|pcs/activeview|api/stats/atr|ptracking|youtubei/v1/player/ad_break)""", RegexOption.IGNORE_CASE),
            Regex("""youtube\.com/api/stats/ads|youtube\.com/pagead/""", RegexOption.IGNORE_CASE),
            Regex("""(googleads\.g\.doubleclick\.net|securepubads\.g\.doubleclick\.net|static\.doubleclick\.net|adservice\.google\.|ads\.youtube\.com|imasdk\.googleapis\.com|s0\.2mdn\.net|static\.2mdn\.net)""", RegexOption.IGNORE_CASE),
            Regex("""(/vast(/|\.xml|\?)|/vpaid|/adrule|/adrequest|/adcall|/adsystem|/adunit|/adserver/|/openads/)""", RegexOption.IGNORE_CASE),
            Regex("""facebook\.com/tr|connect\.facebook\.net/.*/sdk|analytics\.twitter\.com|scorecardresearch\.com|quantserve\.com|chartbeat\.com""", RegexOption.IGNORE_CASE),
            Regex("""(googletagmanager|google-analytics|hotjar|mixpanel|segment\.io|amplitude|fullstory|smartlook|mouseflow|luckyorange|clarity\.ms|bugsnag|sentry\.io)""", RegexOption.IGNORE_CASE),
            Regex("""(adclick|adredirect|redirector|/clk\?|aff_id=|affid=|utm_campaign=ad)""", RegexOption.IGNORE_CASE),
            Regex("""(syndication|feedads|adzone|adframe|adbox|banner_ad|sponsorbox|sponsor-box)""", RegexOption.IGNORE_CASE)
        )

        private const val BUILTIN =
            "doubleclick.net|googlesyndication.com|googleadservices.com|adservice.google.com|adnxs.com|" +
            "taboola.com|outbrain.com|popads.net|propellerads.com|exoclick.com|adsterra.com|" +
            "amazon-adsystem.com|facebook.com/tr|scorecardresearch.com|quantserve.com|chartbeat.com|" +
            "criteo.com|criteo.net|pubmatic.com|rubiconproject.com|openx.net|appnexus.com|" +
            "moatads.com|adsrvr.org|smartadserver.com|yieldmo.com|teads.tv|adform.net|" +
            "bing.com/bat.js|clarity.ms|hotjar.com|mixpanel.com|segment.io|amplitude.com|" +
            "yandex.ru/ads|mail.ru/ads|ads.youtube.com|pagead2.googlesyndication.com|" +
            "google-analytics.com|googletagmanager.com|googletagservices.com|" +
            "imasdk.googleapis.com|s0.2mdn.net|static.2mdn.net|ad.doubleclick.net|" +
            "adcolony.com|applovin.com|unityads.unity3d.com|vungle.com|chartboost.com|" +
            "inmobi.com|mopub.com|startapp.com|tapjoy.com|supersonicads.com|ironsrc.com|" +
            "popcash.net|popmyads.com|adcash.com|clickadu.com|hilltopads.net|" +
            "mgid.com|revcontent.com|zemanta.com|adroll.com|perfectaudience.com|" +
            "sharethrough.com|triplelift.com|indexexchange.com|casalemedia.com|" +
            "contextweb.com|gumgum.com|sovrn.com|33across.com|districtm.io|" +
            "advertising.com|bluekai.com|demdex.net|krxd.net|exelator.com|" +
            "everesttech.net|agkn.com|rlcdn.com|tapad.com|drawbridge.com|" +
            "mathtag.com|turn.com|simpli.fi|zeotap.com|" +
            "bidswitch.net|adskeeper.com|media.net|adroll.com|outbrain.com|" +
            "natpal.com|clickcertain.com|trafficjunky.net|juicyads.com|" +
            "adnium.com|trafficstars.com|tsyndicate.com|adspyglass.com|" +
            "1rx.io|360yield.com|3lift.com|4info.com|a-mo.net|a3cloud.net|" +
            "ad-delivery.net|ad-score.com|ad-stir.com|adap.tv|adblade.com|" +
            "adcolony.com|addthis.com|adhigh.net|adition.com|adjuggler.com|" +
            "adlooxtracking.com|admantx.com|admarketplace.net|admedo.com|" +
            "admeta.com|admob.com|adnami.io|adobe-dcfs.com|adotmob.com|" +
            "adperium.com|adpushup.com|adquantum.com|adrta.com|adsafeprotected.com|" +
            "adsnative.com|adspeed.net|adswizz.com|adtech.de|adtechus.com|" +
            "adtelligent.com|advertising.com|advertserve.com|adview.cn|" +
            "adx1.com|adxpose.com|adzerk.net|affec.tv|affili.net|" +
            "aggregateknowledge.com|agkn.com|aimatch.com|airpush.com|" +
            "alexametrics.com|alooma.com|am15.net|amazon-adsystem.com|" +
            "ambient-platform.com|amobee.com|aniview.com|apester.com|" +
            "appier.net|appnexus.com|apptornado.com|aralego.com|" +
            "areyouahuman.com|atdmt.com|atwola.com|audienceinsights.net|" +
            "audiencemanager.de|audiencerate.com|avazutracking.net|" +
            "awesomeapi.com|awin1.com|ayads.co|b2c.com|bannerflow.com|" +
            "bat.bing.com|bebi.com|beeswax.com|betweendigital.com|" +
            "bidr.io|bidswitch.net|bidtheatre.com|bidvertiser.com|" +
            "bluekai.com|bnmla.com|bombora.com|bongacams.com|" +
            "boo-box.com|bttrack.com|buysellads.com|buzzoola.com|" +
            "c1exchange.com|calltrk.com|carbonads.net|casalemedia.com|" +
            "cedexis.com|chango.com|channeladvisor.com|chartbeat.com|" +
            "chitika.net|clarity.ms|clickagy.com|clickbooth.com|" +
            "clickcertain.com|clickfuse.com|clickinc.com|clicksor.com|" +
            "clicktale.net|clicky.com|cluep.com|cobaltgroup.com|" +
            "cogocast.net|colossusssp.com|connatix.com|connexity.net|" +
            "contextweb.com|conversantmedia.com|convertro.com|cquotient.com|" +
            "crazyegg.com|creafi-online-media.com|criteo.com|criteo.net|" +
            "crwdcntrl.net|ctnsnet.com|cxense.com|dable.io|" +
            "de17a.com|deepintent.com|demdex.net|deployads.com|" +
            "dgmatix.com|distictive.com|districtm.io|dmtry.com|" +
            "domdex.com|dotomi.com|doubleclick.net|dsp.io|" +
            "dsply.com|e-planning.net|e-volution.ai|ebz.io|" +
            "edadvertising.net|effectivemeasure.net|emxdgt.com|" +
            "engagebdr.com|erne.co|exponential.com|" +
            "eyeota.net|facebook.com/tr|fastclick.net|fatchilli.media|" +
            "fbcdn.net/tr|flashtalking.com|fout.jp|freewheel.tv|" +
            "fwmrm.net|genieessp.com|getintent.com|gigya.com|" +
            "gmossp-sp.jp|googleadservices.com|googlesyndication.com|" +
            "gumgum.com|haloscan.com|heapanalytics.com|hilltopads.net|" +
            "histats.com|hotjar.com|hs-analytics.net|hs-scripts.com|" +
            "ibillboard.com|im-apps.net|imrworldwide.com|inmobi.com|" +
            "innity.com|innovid.com|insightexpressai.com|" +
            "instinctiveads.com|intellitxt.com|intergient.com|" +
            "intermarkets.net|interworksmedia.com|ipredictive.com|" +
            "ispot.tv|jads.co|jivox.com|juicyads.com|" +
            "justpremium.com|kargo.com|keywee.co|klaviyo.com|" +
            "krxd.net|ladsp.com|ligatus.com|linkprice.com|" +
            "listrakbi.com|liveramp.com|loopme.me|lqcdn.com|" +
            "luckyorange.com|luminate.com|madadsmedia.com|" +
            "marfeel.com|marketo.net|mathtag.com|mdotm.com|" +
            "media.net|media6degrees.com|mediaplex.com|mediamath.com|" +
            "mediavine.com|mgid.com|microad.jp|" +
            "mixpanel.com|mookie1.com|moatads.com|mobclix.com|" +
            "mobpro.com|monetate.net|mopub.com|mydas.mobi|" +
            "nativeads.com|navdmp.com|nend.net|" +
            "netmng.com|neustar.biz|newrelic.com|nextmillennium.io|" +
            "nuffnang.com.my|nzme-ads.co.nz|oath.com|omappapi.com|" +
            "omnitagjs.com|onaudience.com|onclickads.net|onead.com.tw|" +
            "onetag-sys.com|openx.net|openxenterprise.com|optmnstr.com|" +
            "optmstr.com|outbrain.com|outbrainimg.com|owneriq.net|" +
            "pagefair.com|parsely.com|perfectaudience.com|permutive.com|" +
            "petametrics.com|pippio.com|pixel.ad|platform161.com|" +
            "plista.com|popads.net|popcash.net|" +
            "popmyads.com|poptm.com|presage.io|pro-market.net|" +
            "projectwonderful.com|propellerads.com|pubmatic.com|" +
            "pubmine.com|pulsepoint.com|quadas-us.com|quantserve.com|" +
            "quantum-advertising.com|recreativ.ru|" +
            "reklamport.com|revcontent.com|revenuehits.com|" +
            "revsci.net|rfihub.com|rlcdn.com|rnmd.net|" +
            "rocketfuel.com|roq.ad|rtbhouse.com|rubiconproject.com|" +
            "sape.ru|sc-static.net|scorecardresearch.com|searchforce.net|" +
            "segment.io|serving-sys.com|sharethrough.com|siftscience.com|" +
            "simpli.fi|sizmek.com|skimresources.com|smaato.net|" +
            "smartadserver.com|smartclip.net|smartyads.com|snapads.com|" +
            "socdm.com|sonobi.com|sovrn.com|sponsorads.de|" +
            "spotxchange.com|springserve.com|stackadapt.com|" +
            "stickyadstv.com|storygize.net|supersonicads.com|" +
            "survata.com|syncad.net|taboola.com|tapad.com|" +
            "tapjoy.com|teads.tv|tealiumiq.com|telaria.com|" +
            "themoneytizer.com|tns-counter.ru|tradedoubler.com|" +
            "tradehouse.media|trafficjunky.net|trafficstars.com|" +
            "tribalfusion.com|triplelift.com|trkkn.com|tsyndicate.com|" +
            "turn.com|twiago.com|uberads.com|undertone.com|" +
            "unrulymedia.com|usemax.de|ve.com|veruta.com|" +
            "vidoomy.com|vidora.com|viewbix.com|vimond.com|" +
            "vindicosuite.com|visualrevenue.com|vungle.com|" +
            "weborama.fr|webtrends.com|widespace.com|" +
            "wt-eu02.net|wunderloop.net|xaxis.com|yieldlab.net|" +
            "yieldmo.com|yieldoptimizer.com|yldbt.com|" +
            "yumenetworks.com|zemanta.com|zeotap.com|zergnet.com|" +
            "zqtk.net|zxcdn.com|exosrv.com|exdynsrv.com|realsrv.com|magsrv.com|adtng.com|" +
            "trafficjunky.com|trafficfactory.biz|ero-advertising.com|plugrush.com|adxpansion.com|popunder.net|monetag.com|effectivegatecpm.com|profitablecpmrate.com|highperformanceformat.com|getadmiral.com|blockthrough.com|btloader.com|ezoic.net|ezodn.com|adthrive.com|raptive.com|playwire.com|snigelweb.com|freestar.io|publift.com|nitropay.com|acscdn.com|dtscout.com|pubfuture.com|clickadilla.com|galaksion.com|evadav.com|richads.com|mondiad.com|pushhouse.io|notifpush.com|izooto.com|webpushr.com|adskeeper.co.uk|pemsrv.com|dolohen.com|o333o.com|whourq.com|onclckmn.com|onclckds.com|alwingulla.com|glizauvo.net|thaudray.com|" +
            "tritondigital.com|spotx.tv|spotxcdn.com|admob.google.com|mobileads.google.com|ads.google.com|fundingchoicesmessages.google.com|app-measurement.com|crashlytics.com|alb.reddit.com|events.reddit.com|events.redditmedia.com|pixel.redditmedia.com|stats.wp.com|pixel.wp.com|freshmarketer.com|mouseflow.com|luckyorange.net|hotjar.io|bugsnag.com|sentry.io|sentry-cdn.com|getsentry.com|primis.tech|jwpltx.com|podtrac.com|chartable.com|chtbl.com|podsights.com|mintegral.com|pangle-global.com|fyber.com|inner-active.mobi|liftoff.io|moloco.com|nativo.com|lijit.com|adstudio.spotify.com|pixel.facebook.com|an.facebook.com|tr.snapchat.com|px.ads.linkedin.com|snap.licdn.com|ct.pinterest.com|trk.pinterest.com|ads.pinterest.com|log.pinterest.com|analytics.pinterest.com|static.ads-twitter.com|ads-api.twitter.com|analytics.twitter.com|analytics.tiktok.com|ads-api.tiktok.com|business-api.tiktok.com|ads.tiktok.com"

        // Cosmetic hiding + MutationObserver. Kept narrow so normal content stays visible.
        const val HIDE_JS = """(function(){
if(window.__liquidAdStyle)return;window.__liquidAdStyle=1;
var s=document.createElement('style');s.id='liquid-adblock';
s.textContent='img[data-ax-blk="1"],ins.adsbygoogle,[data-ad-slot],[data-ad-client],[id^="google_ads"],[id^="div-gpt-ad"],iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="/ads/"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="popads"],iframe[src*="juicyads"],iframe[src*="trafficjunky"],iframe[src*="mgid"],iframe[src*="taboola"],iframe[src*="outbrain"],iframe[src*="propellerads"],.adsbygoogle,[class*="advert"],[class*="sponsored"],[id*="sponsored"],[class*="taboola"],[class*="outbrain"],[id*="taboola"],[id*="outbrain"],amp-ad,amp-sticky-ad,ytd-promoted-sparkles-web-renderer,ytd-display-ad-renderer,ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer{display:none!important;height:0!important;max-height:0!important;overflow:hidden!important}';
(document.head||document.documentElement).appendChild(s);
var kill=function(root){
  if(!root||!root.querySelectorAll)return;
  root.querySelectorAll('[class*="advert"],[id*="advert"],[class*="sponsored"],[id*="sponsored"],[class*="taboola"],[class*="outbrain"]').forEach(function(e){
    var t=(e.textContent||'').trim();
    if(!e.querySelector('video,article,main,form')&&t.length<180)e.style.display='none';
  });
};
kill(document);
var q=[],sch=0,idle=window.requestIdleCallback||function(f){return setTimeout(f,120);};
function flush(){
  sch=0;var n,c=0;
  while(c++<40&&(n=q.shift())){
    if(!n.isConnected)continue;
    var cl=(typeof n.className==='string'?n.className:'')+' '+(n.id||'');
    if(/adsbygoogle|sponsored|taboola|outbrain|advert/i.test(cl)&&!n.querySelector('video,article,main,form')){
      n.style.display='none';
    }
  }
  if(q.length)sch=idle(flush);
}
try{new MutationObserver(function(ms){
  for(var i=0;i<ms.length;i++){var a=ms[i].addedNodes;for(var j=0;j<a.length;j++){if(a[j].nodeType===1&&q.length<400)q.push(a[j]);}}
  if(!sch&&q.length)sch=idle(flush);
}).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}
})()"""

        // Extra popup/click-hijack guard. Native onCreateWindow already blocks
        // gestureless windows; this also stops scripted ad popunders.
        const val POPUP_JS = """(function(){
if(window.__liquidPopup)return;window.__liquidPopup=1;
var AD=/(doubleclick|googlesyndication|googleadservices|adservice\.google|ads\.youtube|popads|popcash|propellerads|exoclick|adsterra|onclickads|clickadu|hilltopads|adcash|popmyads|trafficjunky|juicyads|tsyndicate|adsterra)\./i;
try{
  var open=window.open;
  window.open=function(u,n,f){
    try{
      var s=String(u||'');
      var ua=navigator.userActivation;
      var active=ua?ua.isActive:false;
      // No gesture means no new window. Advertising URLs are never allowed.
      if(!active)return null;
      if(AD.test(s))return null;
      return open.apply(window,arguments);
    }catch(e){return null;}
  };
}catch(e){}
document.addEventListener('click',function(e){
  try{
    var a=e.target&&e.target.closest?e.target.closest('a[href]'):null;
    if(!a||!a.href)return;
    if(AD.test(a.href)||/\/click\?|\/clk\?|aff_id=|affid=/i.test(a.href)){
      e.preventDefault();e.stopPropagation();
    }
  }catch(e){}
},true);
document.addEventListener('click',function(e){
  try{
    var t=e.target;
    if(!t||t===document.body||t===document.documentElement||!t.tagName)return;
    var tag=t.tagName;
    if(tag!=='A'&&tag!=='IFRAME'&&tag!=='DIV'&&tag!=='SPAN')return;
    var cs=getComputedStyle(t);
    if(cs.position!=='fixed'&&cs.position!=='absolute')return;
    if((parseInt(cs.zIndex,10)||0)<2000000000)return;
    var r=t.getBoundingClientRect();
    if(r.width<innerWidth*0.8||r.height<innerHeight*0.8)return;
    var clear=parseFloat(cs.opacity)<0.08||cs.backgroundColor==='rgba(0, 0, 0, 0)'||cs.backgroundColor==='transparent';
    if(clear&&!(t.innerText||'').trim()&&!t.querySelector('video,img,input,button')){
      e.preventDefault();e.stopPropagation();t.remove();
    }
  }catch(x){}
},true);
document.addEventListener('auxclick',function(e){
  try{
    var a=e.target&&e.target.closest?e.target.closest('a[href]'):null;
    if(a&&a.href&&AD.test(a.href)){e.preventDefault();e.stopPropagation();}
  }catch(e){}
},true);
})()"""

        /**
         * Document-start script (every frame): the smart popup / redirect guard. The page side only GATHERS FACTS
         * (was there a real tap, on what, is the target an invisible full-screen layer, did this tap already open a
         * window) and asks the native side (PopupGuard via AurexAdGuard.popup) for the verdict BEFORE anything opens.
         * Also: removes invisible click-hijack layers on the first tap, hands scripts a harmless stand-in instead of
         * null (null makes ad scripts fall back to redirecting the page), blocks script-made link clicks and
         * form.submit() into new windows, and stops history-stacking back-button traps.
         * Sets window.__liquidPopup so the older POPUP_JS (a late safety net) stays out of the way.
         */
        const val POPUP_GUARD_JS = """(function(){try{
if(window.__aurexPG)return;
var B=window.AurexAdGuard;
if(!B||typeof B.popup!=='function')return;
window.__aurexPG=true;window.__liquidPopup=true;
try{if(B.exempt()===true)return;}catch(e){}
function T(){return Date.now();}
var tap={t:0,last:0,gid:0,used:0,target:null,link:null};
function linkOf(n){try{return n&&n.closest?n.closest('a[href]'):null;}catch(e){return null;}}
function trim(u){var s=String(u||'').split('#')[0].toLowerCase();while(s.length&&s.charAt(s.length-1)==='/')s=s.slice(0,-1);return s;}
function sameHref(a,b){return trim(a)===trim(b);}
function sameOrigin(h){try{return new URL(String(h),location.href).origin===location.origin;}catch(e){return true;}}
function note(k){try{B.note(k);}catch(e){}}

/* Invisible full-screen layer put over the page to catch the first tap (click-hijack / pop-under trigger). */
function isOverlay(el){
 try{
  var n=el;
  for(var i=0;n&&n.nodeType===1&&i<4;i++,n=n.parentElement){
   if(n===document.body||n===document.documentElement)break;
   var cs=getComputedStyle(n);
   if(cs.position!=='fixed'&&cs.position!=='absolute')continue;
   var zi=parseInt(cs.zIndex,10)||0;
   var r=n.getBoundingClientRect();
   var overVid=n.tagName==='A'&&r.width>180&&r.height>120&&!!document.querySelector('video');
   if(zi<999&&!overVid)continue;
   if(!overVid&&(r.width<innerWidth*0.65||r.height<innerHeight*0.65))continue;
   var bg=cs.backgroundColor,clear=parseFloat(cs.opacity)<0.08||bg==='rgba(0, 0, 0, 0)'||bg==='transparent';
   if(!clear)continue;
   if(document.fullscreenElement)continue;
   if(n.closest&&n.closest('.video-js,.jwplayer,.plyr,.fluid_video_wrapper,.artplayer-app,.dplayer,.vjs-tech,.fp-player,[class*="player"]'))continue;
   if(n.parentElement&&n.parentElement.querySelector&&n.parentElement.querySelector('video')&&n.tagName!=='A')continue;
   if(n.querySelector&&n.querySelector('video,audio,canvas,input,textarea,select,button,img,svg'))continue;
   if(n.tagName!=='IFRAME'&&(n.innerText||'').replace(/\s+/g,'')!=='')continue;
   return n;
  }
 }catch(e){}
 return null;
}

/* What the user really touched, recorded before any page script sees the event. */
function mark(e){
 try{
  if(!e.isTrusted)return;
  var t=T();
  if(t-tap.last>1000)tap.gid++;
  tap.last=t;tap.t=t;tap.target=e.target;tap.link=linkOf(e.target);
  var ty=e.type;
  if(ty==='pointerdown'||ty==='mousedown'||ty==='click'){
   var o=isOverlay(e.target);
   if(o){
    e.stopImmediatePropagation();
    if(e.cancelable)e.preventDefault();
    try{o.remove();}catch(x){}
    note(2);
    return;
   }
  }
  var ctl=e.target&&e.target.closest?e.target.closest('a[href],button,input[type=submit],input[type=button],[role=button],[onclick],.btn'):null;
  if((ty==='pointerdown'||ty==='mousedown'||ty==='click')&&ctl&&!isOverlay(ctl)){
   try{if(B.tappedInteractive)B.tappedInteractive();}catch(z){}
   if(tap.link&&tap.link.href)try{B.clicked(tap.link.href);}catch(z){}
  }
  if(ty==='click'){
   var a=tap.link,h=a?(a.href||''):'';
   if(a&&/^https?:/i.test(h)&&!sameOrigin(h)){
    if(B.popup(h,4|1|16)===true){
     e.preventDefault();e.stopImmediatePropagation();note(1);return;
    }
   }
   if(a)B.clicked(h);
  }
 }catch(x){}
}
var ev=['pointerdown','mousedown','click','auxclick','keydown'];
for(var i=0;i<ev.length;i++)window.addEventListener(ev[i],mark,{capture:true,passive:false});
window.addEventListener('touchstart',mark,{capture:true,passive:true});
window.addEventListener('touchend',mark,{capture:true,passive:true});

/* Facts for the native side: was it a recent tap, on what, did it already open a window. */
function flagsFor(abs){
 var f=0,ua=navigator.userActivation,recent=(T()-tap.t)<4000;
 if(recent&&(ua?ua.isActive:true))f|=4;
 if(tap.used&&tap.used===tap.gid)f|=8;
 var tg=tap.target;
 if(recent&&tg&&tg.nodeType===1){
  var a=tap.link;
  if(a&&sameHref(a.href,abs)&&!isOverlay(a))f|=17;
  else if(tg.closest&&tg.closest('a[href],button,input,select,summary,label,[role=button],[role=link],[role=menuitem],[role=tab],[onclick]'))f|=1;
  if(isOverlay(tg))f|=2;
 }
 return f;
}
function decide(u){
 try{
  var s=String(u==null?'':u),abs=s;
  if(s!==''){try{abs=new URL(s,location.href).href;}catch(e){}}
  if(B.popup(abs,flagsFor(abs))===true){note(1);return false;}
  tap.used=tap.gid;
  return true;
 }catch(e){return true;}
}
/* A closed-looking null makes ad scripts fall back to redirecting the page, so they get a harmless stand-in. */
function decoy(){
 var f=function(){};
 return {closed:false,opener:null,focus:f,blur:f,close:f,postMessage:f,print:f,stop:f,
  location:{href:'',assign:f,replace:f,reload:f},
  document:{write:f,writeln:f,open:f,close:f,body:{},head:{},documentElement:{},
   createElement:function(){return {style:{},setAttribute:f,appendChild:f};},getElementById:function(){return null;}}};
}
var ro=window.open;
if(typeof ro==='function'){
 window.open=function(u,n){
  var allow=true;
  try{
   var tn=String(n==null?'':n).toLowerCase();
   if(tn!=='_self'&&tn!=='_top'&&tn!=='_parent')allow=decide(u);
  }catch(e){}
  if(!allow)return decoy();
  return ro.apply(window,arguments);
 };
 try{window.open.toString=function(){return 'function open() { [native code] }';};}catch(e){}
}

/* Script-made link clicks (a.click(), dispatchEvent) and form.submit() into a new window. */
function linkOk(a){
 try{
  var h=a.href||'';
  if(!/^https?:/i.test(h)||a.hasAttribute('download'))return true;
  var tg=String(a.target||'').toLowerCase();
  if(tg!=='_blank'&&tg!=='_new'&&sameOrigin(h))return true;
  if(tap.link===a&&(T()-tap.t)<4000)return true;
  return decide(h);
 }catch(e){return true;}
}
try{
 var ac=HTMLAnchorElement.prototype.click;
 HTMLAnchorElement.prototype.click=function(){
  if(!linkOk(this))return;
  return ac.apply(this,arguments);
 };
}catch(e){}
try{
 var de=EventTarget.prototype.dispatchEvent;
 EventTarget.prototype.dispatchEvent=function(x){
  try{if(x&&x.type==='click'&&x.isTrusted===false&&this instanceof HTMLAnchorElement&&!linkOk(this))return false;}catch(e){}
  return de.apply(this,arguments);
 };
}catch(e){}
try{
 var fs=HTMLFormElement.prototype.submit;
 HTMLFormElement.prototype.submit=function(){
  try{
   var tg=String(this.target||'').toLowerCase();
   if((tg==='_blank'||tg==='_new')&&!decide(this.action||location.href))return;
  }catch(e){}
  return fs.apply(this,arguments);
 };
}catch(e){}

/* Per-site Notification permission + spam prompt guard. */
try{
 if(window.Notification&&typeof Notification.requestPermission==='function'){
  var origNP=Notification.requestPermission.bind(Notification);
  Notification.requestPermission=function(cb){
   try{
    var st=(B&&typeof B.notifPerm==='function')?B.notifPerm():0;
    if(st===2){
     if(typeof cb==='function')try{cb('denied');}catch(e){}
     return Promise.resolve('denied');
    }
    if(st===1){
     if(typeof cb==='function')try{cb('granted');}catch(e){}
     return Promise.resolve('granted');
    }
    var recent=(T()-tap.t)<2500;
    if(!recent||B.popup(location.href,0)===true){
     if(typeof cb==='function')try{cb('denied');}catch(e){}
     return Promise.resolve('denied');
    }
    if(B&&typeof B.askNotif==='function'){B.askNotif();}
   }catch(e){}
   return origNP(cb);
  };
 }
}catch(e){}

/* Remove scripted cross-origin <meta http-equiv="refresh"> ad redirects injected without a tap. */
try{
 new MutationObserver(function(ms){
  if((T()-tap.t)<2500)return;
  for(var i=0;i<ms.length;i++){
   var a=ms[i].addedNodes;
   for(var j=0;j<a.length;j++){
    var n=a[j];
    if(n&&n.nodeType===1&&n.tagName==='META'&&/^refresh$/i.test(n.getAttribute('http-equiv')||'')){
     var c=n.getAttribute('content')||'';
     var m=/url\s*=\s*['"]?([^'";\s]+)/i.exec(c);
     if(m&&m[1]&&!sameOrigin(m[1])){try{n.remove();note(1);}catch(e){}}
    }
   }
  }
 }).observe(document.documentElement,{childList:true,subtree:true});
}catch(e){}

/* History trap: a page that stacks history entries by itself so Back never leaves. */
try{
 var ps=history.pushState,hb=[];
 history.pushState=function(){
  try{
   var t=T();
   hb=hb.filter(function(x){return t-x<3000;});
   if(t-tap.t>2000){
    hb.push(t);
    if(hb.length>5)return history.replaceState.apply(history,arguments);
   }
  }catch(e){}
  return ps.apply(history,arguments);
 };
}catch(e){}
}catch(e){}})();"""

        /**
         * Document-start script (every frame). The Android WebView cannot answer a blocked request with a
         * network error - only with an (empty) 200 - and a page that sends the request from JavaScript
         * (fetch / XHR / sendBeacon, i.e. every tracker and every "adblock test") then sees SUCCESS and
         * concludes "not blocked". Here the same decision as the network layer (AurexAdGuard.blocked ->
         * AdBlocker.shouldBlockRequest) is applied BEFORE the request is sent, and the page gets what
         * uBlock gives it: fetch() rejects with a TypeError, XHR / <script> / <img> fail with a real
         * error event (they are pointed at a revoked blob: URL, which never touches the network).
         * Same-origin requests are skipped (the network layer still filters those).
         */
        const val NET_GUARD_JS = """(function(){try{
if(window.__aurexNetGuard)return;
var B=window.AurexAdGuard;
if(!B||typeof B.blocked!=='function')return;
if(typeof B.netExempt==='function'&&B.netExempt()===true)return;
window.__aurexNetGuard=true;
var seen={},hostOk={},cnt=0,dead='';
var MEDIA_FAST_RE=/\.(?:ts|m4s|cmfv|cmfa|m3u8|mpd|mp4|m4v|webm|aac|mp3|ogg|vtt|srt)(?:[?#]|${'$'})/i;
var SAFE_CDN_RE=/(^|\.)(awswaf\.com|media-amazon\.com|media-imdb\.com|tmdb\.org|ibb\.co|imgbb\.com|postimg\.cc|catbox\.moe|gstatic\.com|ytimg\.com|ggpht\.com|googlevideo\.com|fonts\.googleapis\.com|githubassets\.com|githubusercontent\.com|jsdelivr\.net|cdnjs\.cloudflare\.com|unpkg\.com|wikimedia\.org|twimg\.com|redd\.it|scdn\.co|spotifycdn\.com|sstatic\.net|gravatar\.com|imgur\.com|jwpcdn\.com|vjs\.zencdn\.net|plyr\.io)${'$'}/i;
var EXACT_SAFE_IMG_RE=/^(?:i[0-3]\.wp\.com|s0\.wp\.com|blogger\.googleusercontent\.com|lh[3-6]\.googleusercontent\.com)${'$'}/i;
var FIRST_PARTY_AD_RE=/(?:\/pagead|\/adsbygoogle|\/ads\.js|\/adframe|\/advertisement|\/adserver|\/adservice|\/popunder|\/prebid|\/analytics\.js|\/gtag\/js|\/gtm\.js|\/pixel\.gif|\/ads\/pixel)/i;
try{var bu=URL.createObjectURL(new Blob(['']));URL.revokeObjectURL(bu);dead=bu;}catch(e){}
function absUrl(u){try{return new URL(String(u),location.href).href;}catch(e){return '';}}
function hostOfUrl(a){
 var i=a.indexOf('://');if(i<0)return '';
 var s=i+3,e=a.indexOf('/',s),q=a.indexOf('?',s),p=a.indexOf(':',s);
 if(e<0)e=a.length;if(q>=0&&q<e)e=q;if(p>=0&&p<e)e=p;
 return a.substring(s,e).toLowerCase();
}
function blk(u,kind){
 try{
  var a=absUrl(u);
  if(a.charCodeAt(0)!==104)return false;
  var o=location.origin;
  if(o&&o!=='null'&&a.indexOf(o+'/')===0&&!FIRST_PARTY_AD_RE.test(a))return false;
  var h=hostOfUrl(a);
  if(!h)return false;
  if(SAFE_CDN_RE.test(h))return false;
  if(kind===2){
   if(EXACT_SAFE_IMG_RE.test(h))return false;
   if(hostOk[h]===true&&!FIRST_PARTY_AD_RE.test(a))return false;
  }
  var isMed=(kind===8)&&MEDIA_FAST_RE.test(a)&&!/doubleclick|googlesyndication|spotx|tritondigital|adswizz|fwmrm/i.test(h);
  if(isMed)return false;
  var k=kind+'|'+a,c=seen[k];
  if(c!==undefined)return c;
  var r=B.blocked(a,kind)===true;
  if(cnt++>3000){seen={};cnt=0;}
  seen[k]=r;
  if(!r&&kind===2&&!FIRST_PARTY_AD_RE.test(a))hostOk[h]=true;
  return r;
 }catch(e){return false;}
}
var F=window.fetch;
if(typeof F==='function'){
 var nf=function(i,init){
  var hit=false;
  try{hit=blk((i&&typeof i==='object'&&typeof i.url==='string')?i.url:i,8);}catch(e){}
  if(hit)return Promise.reject(new TypeError('Failed to fetch'));
  return F.apply(this,arguments);
 };
 try{nf.toString=function(){return 'function fetch() { [native code] }';};}catch(e){}
 window.fetch=nf;
}
var XP=window.XMLHttpRequest&&XMLHttpRequest.prototype;
if(XP&&dead){
 var oo=XP.open;
 XP.open=function(m,u){
  var a=arguments,hit=false;
  try{hit=blk(u,8);}catch(e){}
  if(hit){a=Array.prototype.slice.call(arguments);a[1]=dead;}
  return oo.apply(this,a);
 };
}
var NB=navigator.sendBeacon;
if(typeof NB==='function'){
 navigator.sendBeacon=function(u){
  var hit=false;
  try{hit=blk(u,8);}catch(e){}
  if(hit)return false;
  return NB.apply(navigator,arguments);
 };
}
function guardSrc(proto,kind){
 try{
  var d=Object.getOwnPropertyDescriptor(proto,'src');
  if(!d||!d.set||!dead)return;
  Object.defineProperty(proto,'src',{configurable:true,enumerable:d.enumerable,get:d.get,set:function(v){
   var hit=false;
   try{hit=blk(v,kind);}catch(e){}
   if(hit&&kind===2){try{this.setAttribute('data-ax-blk','1');}catch(e2){}}
   d.set.call(this,hit?dead:v);
  }});
 }catch(e){}
}
guardSrc(HTMLScriptElement.prototype,1);
guardSrc(HTMLImageElement.prototype,2);
guardSrc(HTMLIFrameElement.prototype,16);
var SA=Element.prototype.setAttribute;
Element.prototype.setAttribute=function(n,v){
 try{
  if(dead&&(n==='src'||n==='SRC')){
   var t=this.tagName;
   if(t==='SCRIPT'&&blk(v,1))return SA.call(this,n,dead);
   if(t==='IMG'&&blk(v,2)){try{SA.call(this,'data-ax-blk','1');}catch(e2){}return SA.call(this,n,dead);}
   if(t==='IFRAME'&&blk(v,16))return SA.call(this,n,dead);
  }
 }catch(e){}
 return SA.apply(this,arguments);
};
}catch(e){}})();
"""

        /**
         * Lightweight document-start anti-adblock defuser (uBlock-style):
         *  - Exposes benign `canRunAds = true` & stubs legacy `blockAdBlock` / `fuckAdBlock` probes
         *  - Dismisses scroll-locking "Disable your ad blocker to continue" modal walls cleanly
         *    without touching login, cookie, or normal site dialogs.
         */
        const val ANTI_ADBLOCK_JS = """(function(){try{
if(window.__aurexAntiAb)return;window.__aurexAntiAb=1;
try{
 Object.defineProperty(window,'canRunAds',{value:true,writable:false,configurable:true});
 Object.defineProperty(window,'isAdBlockActive',{value:false,writable:false,configurable:true});
 Object.defineProperty(window,'adblock',{value:false,writable:false,configurable:true});
}catch(e){}
var noop=function(){return stub;};
var stub={onDetected:noop,on:function(d,fn){if(!d&&typeof fn==='function')try{fn();}catch(e){}return stub;},onNotDetected:function(fn){if(typeof fn==='function')try{fn();}catch(e){}return stub;},check:function(){return false;},setOption:noop};
['blockAdBlock','fuckAdBlock','sniffAdBlock','BlockAdBlock','FuckAdBlock'].forEach(function(k){
 try{Object.defineProperty(window,k,{get:function(){return stub;},set:function(){},configurable:true});}catch(e){}
});
var RE=/(disable your ad ?blocker|turn off your ad ?blocker|ad ?blocker detected|adblock detected|please disable adblock|whitelist us to continue)/i;
function sweepWall(){
 try{
  var els=document.querySelectorAll('div,section,aside,dialog');
  var lim=Math.min(els.length,240),hit=false;
  for(var i=0;i<lim;i++){
   var el=els[i];
   if(!el||el===document.body||el===document.documentElement)continue;
   var cs=getComputedStyle(el);
   if(cs.position!=='fixed'&&cs.position!=='sticky')continue;
   var zi=parseInt(cs.zIndex,10)||0;
   if(zi<50)continue;
   var r=el.getBoundingClientRect();
   if(r.width<innerWidth*0.55||r.height<innerHeight*0.35)continue;
   var tx=(el.innerText||'').slice(0,450);
   if(RE.test(tx)&&!el.querySelector('video,form[action*="login"],input[type="password"]')){
    el.remove();hit=true;
   }
  }
  if(hit){
   document.documentElement.style.setProperty('overflow','auto','important');
   if(document.body)document.body.style.setProperty('overflow','auto','important');
  }
 }catch(e){}
}
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',function(){setTimeout(sweepWall,900);setTimeout(sweepWall,2400);},{once:true});}
else{setTimeout(sweepWall,700);}
}catch(e){}})();"""

        /**
         * Document-start script for YouTube (web, mobile and embeds): removes the ad data from the player /
         * next responses before the player reads it (the same idea as uBlock's json-prune rules), so the
         * pre-roll / mid-roll never starts instead of being skipped after it started. The in-page skipper
         * (YT_JS) stays as the safety net for ads the server stitches into the stream.
         */
        const val YT_PRUNE_JS = """(function(){
try{
var h=location.hostname;
if(!/(^|\.)youtube(-nocookie)?\.com${'$'}/.test(h)&&h!=='youtu.be')return;
if(window.__lqYtPrune)return;window.__lqYtPrune=1;
var K=['adPlacements','adSlots','playerAds','adBreakHeartbeatParams','adBreakParams','playerLegacyDesktopWatchAdsRenderer','inlinePlaybackEndpoint','movingThumbnailDetails','adInfoRenderer','adSlotLoggingData','reelAdMetadata'];
function clean(o){
  try{
    if(!o||typeof o!=='object')return o;
    if(Array.isArray(o)){if(o.length<60){for(var j=0;j<o.length;j++)clean(o[j]);}return o;}
    for(var i=0;i<K.length;i++){if(K[i] in o){try{delete o[K[i]];}catch(e){}}}
    if(o.playerResponse)clean(o.playerResponse);
    if(o.response)clean(o.response);
  }catch(e){}
  return o;
}
// Shorts / feed ads are ITEMS inside arrays (`entries`, `contents`, `items`): remove EVERY Shorts & feed ad entry!
var AK=['adSlotRenderer','promotedSparklesWebRenderer','promotedSparklesTextSearchRenderer','promotedVideoRenderer','compactPromotedVideoRenderer','displayAdRenderer','inFeedAdLayoutRenderer','adBreakServiceRenderer','shortsAdRenderer','reelAdRenderer','playerBytesAdLayoutRenderer','adLayoutRenderer','brandVideoSingletonRenderer','reelItemAdRenderer','shortsAdLayoutRenderer','adBadgeViewModel'];
function hasAnyKey(obj,keys){
  if(!obj||typeof obj!=='object')return false;
  for(var i=0;i<keys.length;i++){if(keys[i] in obj)return true;}
  return false;
}
function adItem(x){
  try{
    if(!x||typeof x!=='object')return false;
    if(x.isAd===true||x.adSlotMetadata||x.adSlotLoggingData)return true;
    if(hasAnyKey(x,AK))return true;
    var c=x.richItemRenderer&&x.richItemRenderer.content;
    if(hasAnyKey(c,AK))return true;
    var fc=x.fulfillmentContent&&x.fulfillmentContent.fulfilledLayout;
    if(hasAnyKey(fc,AK))return true;
    var cmd=x.command;
    if(cmd&&typeof cmd==='object'){
      if(hasAnyKey(cmd,AK))return true;
      var e=cmd.reelWatchEndpoint;
      if(e&&typeof e==='object'){
        if(e.adClientParams)return true;
        if(e.inputType&&String(e.inputType).toUpperCase().indexOf('AD')>=0)return true;
        if(e.adSlotLoggingData||e.adSlotMetadata)return true;
        var ov=e.overlay&&e.overlay.reelPlayerOverlayRenderer;
        if(ov&&(ov.isAd||ov.adBadge||ov.adBadgeViewModel))return true;
      }
    }
    var re=x.reelWatchEndpoint;
    if(re&&typeof re==='object'){
      if(re.adClientParams)return true;
      if(re.inputType&&String(re.inputType).toUpperCase().indexOf('AD')>=0)return true;
      if(re.adSlotLoggingData||re.adSlotMetadata)return true;
    }
    var rir=x.reelItemRenderer||x.shortsLockupViewModel;
    if(rir&&(rir.isAd||rir.adBadge||rir.adBadgeViewModel||hasAnyKey(rir,AK)))return true;
  }catch(e){}
  return false;
}
function deep(o,d){
  if(!o||typeof o!=='object'||d>18)return;
  if(Array.isArray(o)){
    for(var j=o.length-1;j>=0;j--){if(adItem(o[j]))o.splice(j,1);else deep(o[j],d+1);}
    return;
  }
  for(var i=0;i<K.length;i++){if(K[i] in o){try{delete o[K[i]];}catch(e){}}}
  for(var k in o){
    if(Object.prototype.hasOwnProperty.call(o,k)){var v=o[k];if(v&&typeof v==='object')deep(v,d+1);}
  }
}
function cleanBig(o){try{deep(o,0);}catch(e){}return o;}
var JP=JSON.parse;
JSON.parse=function(){
  var x=JP.apply(this,arguments);
  if(x&&typeof x==='object'){
    clean(x);
    if(x.entries&&Array.isArray(x.entries))cleanBig(x.entries);
    if(x.playerResponse)cleanBig(x.playerResponse);
  }
  return x;
};
try{
  var v;
  Object.defineProperty(window,'ytInitialPlayerResponse',{
    get:function(){return v;},
    set:function(x){v=cleanBig(clean(x));},
    configurable:true
  });
}catch(e){}
try{
  var vd;
  Object.defineProperty(window,'ytInitialData',{
    get:function(){return vd;},
    set:function(x){vd=cleanBig(x);},
    configurable:true
  });
}catch(e){}
var AD_HINT=/adPlacements|adSlots|playerAds|adBreak|adSlotRenderer|promotedSparkles|promotedVideo|PromotedVideo|WatchAds|displayAdRenderer|inFeedAdLayout|adClientParams|SEEDLESS_AD|shortsAd|reelAd|adBadge|adSlotLoggingData|fulfillmentContent|playerBytesAdLayout|brandVideoSingleton/i;
function isYtApiUrl(u){
  if(!u)return false;
  return u.indexOf('/youtubei/v1/player')>=0||u.indexOf('/youtubei/v1/next')>=0||
         u.indexOf('/youtubei/v1/reel/')>=0||u.indexOf('/youtubei/v1/browse')>=0||
         u.indexOf('/youtubei/v1/search')>=0;
}
var F=window.fetch;
if(typeof F==='function'){
  window.fetch=function(a){
    var p=F.apply(this,arguments);
    try{
      var u=(typeof a==='string')?a:((a&&a.url)||'');
      if(!isYtApiUrl(u))return p;
      return p.then(function(res){
        try{
          if(!res||!res.ok||res.status===204)return res;
          var ct=(res.headers&&res.headers.get('content-type'))||'';
          if(ct.indexOf('json')<0)return res;
          return res.clone().text().then(function(t){
            try{
              if(!t||!AD_HINT.test(t))return res;
              var j=cleanBig(clean(JP.call(JSON,t)));
              var hdrs=new Headers(res.headers);
              hdrs.delete('content-length');
              hdrs.delete('content-encoding');
              var nr=new Response(JSON.stringify(j),{status:res.status,statusText:res.statusText,headers:hdrs});
              try{Object.defineProperty(nr,'url',{value:res.url,configurable:true});}catch(e2){}
              return nr;
            }catch(e){return res;}
          },function(){return res;});
        }catch(e){return res;}
      });
    }catch(e){return p;}
  };
}
/* Also intercept XMLHttpRequest for m.youtube.com Shorts/player API calls! */
try{
  var XO=XMLHttpRequest.prototype.open;
  var RTDesc=Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype,'responseText');
  var RDesc=Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype,'response');
  XMLHttpRequest.prototype.open=function(m,u){
    try{this.__axYtUrl=typeof u==='string'?u:String(u||'');}catch(e){}
    return XO.apply(this,arguments);
  };
  if(RTDesc&&RTDesc.get){
    Object.defineProperty(XMLHttpRequest.prototype,'responseText',{
      get:function(){
        var raw=RTDesc.get.call(this);
        try{
          if(this.__axYtUrl&&isYtApiUrl(this.__axYtUrl)&&typeof raw==='string'&&AD_HINT.test(raw)){
            if(this.__axCleanRaw===raw)return this.__axCleanOut;
            var out=JSON.stringify(cleanBig(clean(JP.call(JSON,raw))));
            this.__axCleanRaw=raw;this.__axCleanOut=out;
            return out;
          }
        }catch(e){}
        return raw;
      },
      configurable:true
    });
  }
  if(RDesc&&RDesc.get){
    Object.defineProperty(XMLHttpRequest.prototype,'response',{
      get:function(){
        var raw=RDesc.get.call(this);
        try{
          if(this.__axYtUrl&&isYtApiUrl(this.__axYtUrl)){
            if(typeof raw==='string'&&AD_HINT.test(raw)){
              if(this.__axCleanRaw===raw)return this.__axCleanOut;
              var out=JSON.stringify(cleanBig(clean(JP.call(JSON,raw))));
              this.__axCleanRaw=raw;this.__axCleanOut=out;
              return out;
            }else if(raw&&typeof raw==='object'&&!this.__axCleanObj){
              this.__axCleanObj=1;
              cleanBig(clean(raw));
            }
          }
        }catch(e){}
        return raw;
      },
      configurable:true
    });
  }
}catch(e){}
}catch(e){}
})();
"""

        const val YT_JS = """(function(){
if(window.__liquidYt)return;window.__liquidYt=1;
var css=document.createElement('style');css.id='liquid-yt';
/* Hide feed/watch ads without collapsing active Shorts sequence slots (active Shorts ads are skipped cleanly by API.shorts!) */
css.textContent='.ytp-ad-module,.ytp-ad-overlay-slot,.ytp-ad-overlay-container,.ytp-ad-text,.ytp-ad-text-overlay,.ytp-ad-image,.ytp-ad-image-overlay,.ytp-ad-progress,.ytp-ad-progress-list,.ytp-ad-preview-container,.ytp-ad-survey,.ytp-ad-survey-answers,.ytp-ad-skip-button-slot,#masthead-ad,#player-ads,.ytd-mealbar-promo-renderer,ytd-banner-promo-renderer,ytd-statement-banner-renderer,ytd-companion-slot-renderer,ytd-action-companion-ad-renderer,ytd-promoted-video-renderer,ytd-promoted-sparkles-web-renderer,ytd-promoted-sparkles-text-search-renderer,ytd-ad-slot-renderer,ytd-display-ad-renderer,ytd-in-feed-ad-layout-renderer,ytd-ad-hover-text-button-renderer,ytd-engagement-panel-section-list-renderer[target-id="engagement-panel-ads"],ytd-ads-engagement-panel-content-renderer,ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,ytm-companion-slot,ytm-ad-slot-renderer,ytm-in-feed-ad-layout-renderer,ytm-display-ad-renderer,ytm-brand-video-singleton-renderer,ytm-promoted-sparkles-text-search-renderer,ytd-merch-shelf-renderer,#clarify-box,.ytp-suggested-action,.ytp-featured-product,ytm-shorts-lockup-view-model:has(ad-badge-view-model){display:none!important;height:0!important;max-height:0!important;overflow:hidden!important}';
(document.head||document.documentElement).appendChild(css);
var API=window.__liquidYtApi=window.__liquidYtApi||{};
function playerEl(){return document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');}

var AD_SEL='[is-ad],ytd-ad-slot-renderer,ytm-ad-slot-renderer,ad-badge-view-model,.ad-badge-view-model-wiz,ytm-ad-badge,.ytp-ad-badge,ad-button-view-model,ad-avatar-lockup-view-model,ytm-ad-player-overlay-renderer,ytm-shorts-ad-overlay-renderer,ytd-reel-video-renderer[is-ad],ytm-reel-item-renderer[is-ad],ytm-reel-player-renderer[is-ad],reel-player-overlay-renderer[is-ad]';
var AD_LINK_SEL='a[href*="googleadservices"],a[href*="doubleclick"],a[href*="/aclk"],ad-button-view-model,ad-badge-view-model,ytm-ad-badge';

function activeShortsSlide(){
  var vh=window.innerHeight||720;
  var cand=document.querySelectorAll('reel-video-in-sequence-new,reel-video-in-sequence,ytm-reel-video-renderer,ytd-reel-video-renderer,.reel-video-in-sequence-new,.reel-video-in-sequence');
  var best=null,bestScore=-1;
  for(var i=0;i<cand.length;i++){
    var el=cand[i],r=el.getBoundingClientRect();
    if(r.height<120||r.width<120||r.bottom<vh*0.25||r.top>vh*0.75)continue;
    var vis=Math.min(r.bottom,vh)-Math.max(r.top,0);
    if(vis>bestScore){bestScore=vis;best=el;}
  }
  return best;
}

function slideIsAd(slide){
  if(!slide)return false;
  if(slide.hasAttribute('is-ad')||slide.getAttribute('data-ad')==='1')return true;
  if(slide.querySelector(AD_SEL))return true;
  var pl=slide.querySelector('#shorts-player,.html5-video-player');
  if(pl&&pl.classList&&(pl.classList.contains('ad-showing')||pl.classList.contains('ad-interrupting')))return true;
  var badges=slide.querySelectorAll('badge-shape,.yt-badge-shape,.yt-core-attributed-string,span');
  var hasSponsoredWord=false;
  for(var i=0;i<badges.length&&i<120;i++){
    var tx=(badges[i].textContent||'').trim().toLowerCase();
    if(tx==='sponsored'||tx==='sponsored ·'||tx==='ad'){hasSponsoredWord=true;break;}
  }
  if(hasSponsoredWord&&(slide.querySelector(AD_LINK_SEL)||slide.querySelector('a[target="_blank"],button[aria-label*="Visit"],button[aria-label*="Shop"],button[aria-label*="Install"],button[aria-label*="Learn"]'))){
    return true;
  }
  return false;
}

function advanceShort(slide){
  var nb=document.querySelector('#navigation-button-down button,button[aria-label="Next video"],button[aria-label="Next"]');
  if(nb){nb.click();return;}
  if(slide){
    var nxt=slide.nextElementSibling;
    if(nxt&&nxt.scrollIntoView){
      try{nxt.scrollIntoView({behavior:'instant',block:'start'});return;}catch(e){try{nxt.scrollIntoView(true);return;}catch(e2){}}
    }
    var p=slide.parentElement,hops=0;
    while(p&&p!==document.body&&hops<10){
      hops++;
      if(p.scrollHeight>p.clientHeight+80){
        p.scrollTop+=(slide.getBoundingClientRect().height||window.innerHeight||720);
        return;
      }
      p=p.parentElement;
    }
  }
  var ev=new KeyboardEvent('keydown',{key:'ArrowDown',code:'ArrowDown',keyCode:40,which:40,bubbles:true});
  (document.activeElement||document.body).dispatchEvent(ev);
  document.dispatchEvent(ev);
}

var shortsAt=0;
API.shorts=function(){
  try{
    if(location.pathname.indexOf('/shorts')!==0)return;
    var slide=activeShortsSlide();
    var hit=false;
    if(slide){
      hit=slideIsAd(slide);
    }else{
      var sp=document.getElementById('shorts-player');
      if(sp&&sp.classList&&(sp.classList.contains('ad-showing')||sp.classList.contains('ad-interrupting')))hit=true;
      else if(document.querySelector(AD_SEL))hit=true;
    }
    if(!hit)return;
    var av=(slide&&slide.querySelector('video'))||document.querySelector('#shorts-player video,video');
    if(av){
      try{av.muted=true;av.pause();if(isFinite(av.duration)&&av.duration>0)av.currentTime=av.duration;}catch(e){}
    }
    var now=Date.now();
    if(now-shortsAt<650)return;
    shortsAt=now;
    advanceShort(slide);
  }catch(e){}
};

API.cheap=function(){
  try{API.shorts();}catch(e){}
  try{
    var player=playerEl();
    if(!player)return;
    var showing=!!(player.classList&&(player.classList.contains('ad-showing')||player.classList.contains('ad-interrupting')))||
      !!player.querySelector('.ytp-ad-player-overlay,.ytp-ad-player-overlay-layout,.ytp-ad-preview-container,.ytp-ad-text-overlay');
    var v=player.querySelector('video')||document.querySelector('video');
    if(showing&&v){
      if(!v.muted){v.muted=true;v.dataset.lqmuted='1';}
      if(v.playbackRate<16)v.playbackRate=16;
      if(isFinite(v.duration)&&v.duration>0&&v.currentTime<v.duration-0.25){
        v.currentTime=v.duration;
      }
    }else if(v&&v.dataset.lqmuted){
      v.muted=false;
      if(v.playbackRate>4)v.playbackRate=1;
      delete v.dataset.lqmuted;
    }
    if(showing){
      var b=player.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,.ytp-ad-skip-button-container button,.ytp-ad-skip-button-slot button');
      if(b){b.click();}
      var x=player.querySelector('.ytp-ad-overlay-close-button,.ytp-ad-overlay-close-container button,.ytp-ad-overlay-close-button-container button');
      if(x){x.click();}
    }
  }catch(e){}
};

var heavyAt=0,heavyTimer=0;
API.heavy=function(){
  heavyAt=Date.now();
  try{
    if(location.pathname.indexOf('/shorts')===0)API.shorts();
    document.querySelectorAll('ytd-ad-slot-renderer,ytm-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytm-in-feed-ad-layout-renderer,ytd-promoted-video-renderer,ytm-promoted-video-renderer,ytd-promoted-sparkles-web-renderer,ytm-promoted-sparkles-web-renderer,ytd-display-ad-renderer,ytm-display-ad-renderer,ytd-merch-shelf-renderer').forEach(function(e){
      if(!e.closest||!e.closest('reel-video-in-sequence-new,reel-video-in-sequence,ytm-reel-video-renderer,ytd-reel-video-renderer'))e.remove();
    });
    var hadNag=false;
    document.querySelectorAll('ytd-enforcement-message-view-model,ytm-enforcement-message-view-model').forEach(function(e){
      hadNag=true;
      var d=e.closest?e.closest('tp-yt-paper-dialog,ytd-popup-container,ytm-dialog'):null;
      if(d&&d.remove)d.remove();else e.remove();
    });
    if(hadNag){
      try{var bks=document.querySelectorAll('tp-yt-iron-overlay-backdrop');bks.forEach(function(b){b.remove();});}catch(e){}
      try{var pv=document.querySelector('video');if(pv&&pv.paused&&!window.__aurexExplicitUserPause)pv.play().catch(function(){});}catch(e){}
    }
  }catch(e){}
};
API.skip=function(){API.cheap();if(Date.now()-heavyAt>2500)API.heavy();};
function laterHeavy(){
  if(heavyTimer||window.__lqPipOn||document.hidden)return;
  heavyTimer=setTimeout(function(){heavyTimer=0;if(!document.hidden)API.heavy();},1200);
}
var pt=0;API.timer=setInterval(function(){
  if(document.hidden&&!window.__lqPipOn)return;
  var onShorts=location.pathname.indexOf('/shorts')===0;
  var p=playerEl();
  var inAd=!!(p&&p.classList&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')));
  if(!inAd&&!onShorts&&(++pt%3)!==0)return;
  API.cheap();
},300);
API.timer2=setInterval(function(){if(!window.__lqPipOn&&!document.hidden)API.heavy();},8000);
document.addEventListener('yt-navigate-finish',function(){setTimeout(API.skip,120);},{passive:true});
document.addEventListener('yt-page-data-updated',function(){setTimeout(API.skip,180);},{passive:true});
document.addEventListener('play',function(){setTimeout(API.cheap,60);},true);
try{new MutationObserver(laterHeavy).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}
API.skip();
})()"""
    }
}
