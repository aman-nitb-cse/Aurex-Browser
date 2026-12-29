package com.aurex.browser

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import okhttp3.Request
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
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
    private val ioExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "aurex-adblock-io").apply { isDaemon = true }
    }
    @Volatile private var pendingExtraRebuild: java.util.concurrent.ScheduledFuture<*>? = null

    /** Debounces custom/DNR rule updates so rapid startup calls trigger one unified Rust reload. */
    fun scheduleRebuildForExtraRules() {
        if (!AurexRustCore.isAvailable) return
        pendingExtraRebuild?.cancel(false)
        pendingExtraRebuild = ioExec.schedule({ rebuildEngine() }, 250L, TimeUnit.MILLISECONDS)
    }
    private val http = AurexHttp.shared.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    val engine = FilterEngine()

    @Volatile var hostCount: Int = 0
        private set

    /** Network + cosmetic rules currently active in the filter engine. */
    @Volatile var ruleCount: Int = 0
        private set

    /** When the downloaded filter lists were last refreshed (0 = never). */
    @Volatile var lastUpdate: Long = 0L
        private set

    @Volatile var updating: Boolean = false
        private set

    /** Runs on the main thread each time the rule set was rebuilt (tabs re-arm their start scripts). */
    @Volatile var onEngineReady: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val prefs = ctx.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    /** Built-in filter list ids toggled off by the user. */
    @Volatile var disabledLists: Set<String> = prefs.getStringSet("ab_disabled_lists", emptySet()).orEmpty().toSet()
        private set

    /** User-added custom EasyList / uBO / Hosts filter URLs. */
    val customLists = CopyOnWriteArrayList<CustomFilterList>()

    /** Automatic filter list update interval in days (1, 2, or 7). */
    @Volatile var updateDays: Int = prefs.getInt("ab_update_days", 2).coerceIn(1, 7)
        private set

    /** Dedicated badware/phishing host set parsed from uBO Badware list for proactive main-frame warnings. */
    private val badwareHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun listFile(id: String) = File(ctx.filesDir, "fl_${id}.txt")

    /** Reloads filter list toggles, custom filter URLs, and update interval immediately after a backup restore. */
    fun reloadFromPrefs() {
        disabledLists = prefs.getStringSet("ab_disabled_lists", emptySet()).orEmpty().toSet()
        updateDays = prefs.getInt("ab_update_days", 2).coerceIn(1, 7)
        customLists.clear()
        loadCustomLists()
        ioExec.execute { rebuildEngine() }
    }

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
        ioExec.execute {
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
        ioExec.execute { rebuildEngine() }
    }

    fun removeCustomList(id: String) {
        customLists.removeAll { it.id == id }
        saveCustomLists()
        runCatching { listFile(id).delete() }
        ioExec.execute { rebuildEngine() }
    }

    fun listFileBytes(id: String): Long = runCatching { listFile(id).takeIf { it.exists() }?.length() ?: 0L }.getOrDefault(0L)

    fun listUpdatedAtMs(id: String): Long = runCatching { listFile(id).takeIf { it.exists() }?.lastModified() ?: 0L }.getOrDefault(0L)

    fun statusMap(): Map<String, Any> = mapOf(
        "ruleCount" to ruleCount,
        "hostCount" to hostCount,
        "lastUpdateMs" to lastUpdate,
        "updating" to updating,
        "updateDays" to updateDays,
        "engineType" to if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) "rust" else "native",
        "builtinLists" to BUILTIN_LISTS.map { l ->
            mapOf(
                "id" to l.id,
                "name" to l.name,
                "category" to l.category,
                "source" to l.source,
                "enabled" to isBuiltinEnabled(l.id),
                "cachedBytes" to listFileBytes(l.id),
                "updatedAtMs" to listUpdatedAtMs(l.id)
            )
        }
    )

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
        ioExec.execute {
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
            ioExec.schedule({ refresh(false) }, 4_500L, TimeUnit.MILLISECONDS)
        }
    }

    fun refresh(force: Boolean = false, onDone: (() -> Unit)? = null) {
        ioExec.execute {
            if (!force) {
                // On slow/congested/offline/Data-Saver links, skip 15-20 MB background list refreshes;
                // bundled & cached lists already protect the user with zero latency!
                if (!NetworkAdvisor.isOnline(ctx) || NetworkAdvisor.isSlowOrDataSaver(ctx)) {
                    onDone?.let { cb -> main.post(cb) }
                    return@execute
                }
            }
            if (!busy.compareAndSet(false, true)) {
                onDone?.let { cb -> main.post(cb) }
                return@execute
            }
            try {
                main.post { updating = true }
                val now = System.currentTimeMillis()
                val intervalMs = updateDays.coerceIn(1, 7).toLong() * 86_400_000L
                var changed = false
                if (force || !cache.exists() || now - cache.lastModified() >= maxOf(intervalMs, 3L * 86_400_000L)) {
                    val out = StringBuilder()
                    LISTS.forEach { url ->
                        runCatching {
                            val rb = Request.Builder().url(url)
                                .header("User-Agent", "Mozilla/5.0 AurexBrowser/5.0.0")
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
                        changed = true
                    }
                }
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
                if (changed) {
                    rebuildEngine()
                } else if (force && NetworkAdvisor.isOnline(ctx)) {
                    val checkedAt = System.currentTimeMillis()
                    main.post { lastUpdate = checkedAt }
                }
            } finally {
                busy.set(false)
                main.post {
                    updating = false
                    onDone?.invoke()
                }
            }
        }
    }

    /** Downloads one list to disk (streamed, 304-aware). Returns true when new content was stored. */
    private fun download(url: String, f: File): Boolean {
        return try {
            val rb = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 AurexBrowser/5.0.0")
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
        var rustCount = 0
        if (AurexRustCore.isAvailable) {
            runCatching {
                val sb = StringBuilder(256 * 1024)
                for (openStream in inputs) {
                    openStream()?.bufferedReader()?.useLines { lines ->
                        lines.forEach { raw ->
                            val s = raw.trim()
                            if (s.isNotEmpty() && !s.startsWith('!')) {
                                sb.append(s).append('\n')
                            }
                        }
                    }
                }
                val extraAbp = AurexAdBlocker.extraRulesAsAbpText()
                if (extraAbp.isNotEmpty()) {
                    sb.append(extraAbp)
                }
                for (h in hosts) {
                    sb.append("||").append(h).append("^\n")
                }
                sb.append(RUST_URL_ABP_RULES)
                if (sb.isNotEmpty()) {
                    rustCount = AurexRustCore.loadAdblockRules(sb.toString())
                    if (rustCount > 0) AurexAdBlocker.markExtraRulesSyncedToRust(true)
                }
            }
        }
        // When Brave's Rust adblock-rust engine is loaded, skip duplicate Kotlin network rule indexing (~10-15 MB RAM saved)
        // while keeping generic cosmetic CSS (genericScript) + hostCss fallback intact.
        engine.rebuild(inputs, cosmeticOnly = rustCount > 0)
        trimCache()
        val rc = maxOf(engine.ruleCount, rustCount)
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
        if (host.isNotEmpty()) {
            if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) {
                if (AurexRustCore.shouldBlock(url, "https://aurex.invalid/", "document")) return true
            } else {
                val r = engine.check(url, host, "", 0, assumeThird = true, isMainFrame = true)
                if (r == 1) return true
                if (r == 2) return false
            }
        }
        if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) return false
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
        } else if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) {
            val srcUrl = if (pLow.isNotEmpty()) "https://$pLow/" else url
            AurexRustCore.shouldBlock(url, srcUrl, rustRequestType(type))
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

    private fun rustRequestType(type: Int): String = when (type) {
        FilterEngine.T_SCRIPT -> "script"
        FilterEngine.T_IMAGE -> "image"
        FilterEngine.T_CSS -> "stylesheet"
        FilterEngine.T_XHR -> "xmlhttprequest"
        FilterEngine.T_SUBDOC -> "subdocument"
        FilterEngine.T_MEDIA -> "media"
        FilterEngine.T_FONT -> "font"
        else -> "other"
    }

    /** Script that hides this site's own ad containers (domain-specific cosmetic filters, LRU-cached), or null. */
    fun hostCosmeticJs(host: String): String? {
        val h = host.lowercase()
        if (h.isEmpty()) return null
        cosmeticCache.get(h)?.let { return it.ifEmpty { null } }
        val rustCss = if (AurexRustCore.isAvailable && AurexRustCore.rustRulesLoaded) {
            AurexRustCore.cosmeticHideCss("https://$h/")
        } else ""
        val css = rustCss.ifEmpty { engine.hostCss(h) }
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
            "ttclid", "li_fat_id", "sclid", "epik", "scid", "irclickid", "clickid",
            "igshid", "igsh", "si", "ref_src", "ref_url", "feature", "spm",
            "mc_cid", "mc_eid", "_hsenc", "_hsmi", "oly_enc_id", "oly_anon_id",
            "vero_id", "wickedid", "rb_clickid", "s_cid", "mkt_tok",
            "__tn__", "mibextid", "_branch_match_id", "_branch_referrer"
        )
        private val TRACKING_PARAM_PREFIXES = arrayOf(
            "utm_", "hsa_", "ga_", "pk_", "mtm_", "matomo_",
            "pf_rd_", "pd_rd_", "mc_", "oly_", "vero_"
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
                var strip = key in TRACKING_PARAMS
                if (!strip) {
                    for (prefix in TRACKING_PARAM_PREFIXES) {
                        if (key.startsWith(prefix)) {
                            strip = true
                            break
                        }
                    }
                }
                if (strip) {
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
            BuiltinFilterList("adg_mobile", "AdGuard Mobile Ads", "Mobile Ads", "AdguardTeam", "https://filters.adtidy.org/extension/ublock/filters/11.txt"),
            BuiltinFilterList("ubo_annoyances", "uBlock Annoyances", "Annoyances", "uBlockOrigin/uAssets", "https://ublockorigin.github.io/uAssets/filters/annoyances.txt"),
            BuiltinFilterList("adg_annoyances", "AdGuard Annoyances", "Annoyances", "AdguardTeam", "https://filters.adtidy.org/extension/ublock/filters/14.txt")
        )

        // uBlock Origin-style Surrogate / Redirect Resource Engine:
        // Returns realistic 200 OK no-op stubs for blocked ad/tracker/anti-adblock SDKs so
        // sites never see script.onerror / img.onerror and never show "Please turn off your adblocker".
        private val SURROGATE_CORS = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "public, max-age=3600",
            "Timing-Allow-Origin" to "*"
        )
        private val TRANSPARENT_GIF_BYTES = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, -0x80, 0x00, 0x00,
            0x00, 0x00, 0x00, -0x01, -0x01, -0x01, 0x21, -0x07, 0x04, 0x01, 0x00, 0x00,
            0x00, 0x00, 0x2c, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02,
            0x02, 0x44, 0x01, 0x00, 0x3b
        )
        private val NOOP_CSS_BYTES = "/* noop */\n".toByteArray(Charsets.UTF_8)
        private val SURROGATE_ADSBYGOOGLE_BYTES = ("(function(){try{" +
            "window.google_ad_status=1;window.canRunAds=true;window.adsLoaded=true;" +
            "var q=Array.isArray(window.adsbygoogle)?window.adsbygoogle:[];" +
            "var api={loaded:true,push:function(o){try{if(o&&typeof o.callback==='function')o.callback();}catch(e){}return 1;}};" +
            "for(var i=0;i<q.length;i++){try{api.push(q[i]);}catch(e){}}" +
            "window.adsbygoogle=api;" +
            "var ins=document.querySelectorAll('ins.adsbygoogle');" +
            "for(var j=0;j<ins.length;j++){ins[j].setAttribute('data-adsbygoogle-status','done');ins[j].setAttribute('data-ad-status','filled');}" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_GPT_BYTES = ("(function(){try{" +
            "var n=function(){return this;},nil=function(){return null;},arr=function(){return [];};" +
            "var slot={addService:n,clearCategoryExclusions:n,clearTargeting:n,defineSizeMapping:n,get:nil,getAdUnitPath:function(){return '';},getAttributeKeys:arr,getCategoryExclusions:arr,getDomId:function(){return '';},getSlotElementId:function(){return '';},getSlotId:function(){return {};},getTargeting:arr,getTargetingKeys:arr,set:n,setCategoryExclusion:n,setClickUrl:n,setCollapseEmptyDiv:n,setForceSafeFrame:n,setSafeFrameConfig:n,setTargeting:n,updateTargetingFromMap:n};" +
            "var pub={addEventListener:n,clear:n,clearCategoryExclusions:n,clearNoRefreshState:n,clearTagForChildDirectedTreatment:n,clearTargeting:n,collapseEmptyDivs:n,definePassback:function(){return slot;},defineOutOfPagePassback:function(){return slot;},disableInitialLoad:n,display:n,enableAsyncRendering:n,enableLazyLoad:n,enableSingleRequest:n,enableSyncRendering:n,enableVideoAds:n,get:nil,getAttributeKeys:arr,getSlots:arr,getTargeting:arr,getTargetingKeys:arr,isInitialLoadDisabled:function(){return true;},refresh:n,removeEventListener:function(){return true;},set:n,setCategoryExclusion:n,setCentering:n,setCookieOptions:n,setForceSafeFrame:n,setLocation:n,setPrivacySettings:n,setPublisherProvidedId:n,setRequestNonPersonalizedAds:n,setSafeFrameConfig:n,setTagForChildDirectedTreatment:n,setTagForUnderAgeOfConsent:n,setTargeting:n,setVideoContent:n,updateCorrelator:n};" +
            "var sz={addSize:n,build:arr};" +
            "var g=window.googletag=window.googletag||{};" +
            "var oldQ=Array.isArray(g.cmd)?g.cmd:[];" +
            "g.apiReady=true;g.pubadsReady=true;" +
            "g.cmd={push:function(fn){if(typeof fn==='function')try{fn();}catch(e){}}};" +
            "g.companionAds=function(){return {addEventListener:n,enableSyncLoading:n,setRefreshUnfilledSlots:n};};" +
            "g.content=function(){return {addEventListener:n,setContent:n};};" +
            "g.defineOutOfPageSlot=function(){return slot;};" +
            "g.defineSlot=function(){return slot;};" +
            "g.destroySlots=function(){return true;};" +
            "g.disablePublisherConsole=n;g.display=n;g.enableServices=n;" +
            "g.getVersion=function(){return '';};g.openConsole=n;" +
            "g.pubads=function(){return pub;};" +
            "g.setAdIframeTitle=n;g.sizeMapping=function(){return sz;};" +
            "for(var i=0;i<oldQ.length;i++){g.cmd.push(oldQ[i]);}" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_IMA_BYTES = ("(function(){try{" +
            "var n=function(){};" +
            "window.google=window.google||{};" +
            "var ima=window.google.ima=window.google.ima||{};" +
            "ima.VERSION='3.650.0';" +
            "ima.ViewMode={FULLSCREEN:'fullscreen',NORMAL:'normal'};" +
            "ima.AdEvent={Type:{ALL_ADS_COMPLETED:'allAdsCompleted',CLICK:'click',COMPLETE:'complete',CONTENT_PAUSE_REQUESTED:'contentPauseRequested',CONTENT_RESUME_REQUESTED:'contentResumeRequested',LOADED:'loaded',SKIPPED:'skipped',STARTED:'started'}};" +
            "ima.AdErrorEvent={Type:{AD_ERROR:'adError'}};" +
            "ima.AdsManagerLoadedEvent={Type:{ADS_MANAGER_LOADED:'adsManagerLoaded'}};" +
            "ima.AdDisplayContainer=function(){this.initialize=n;this.destroy=n;};" +
            "ima.AdsRenderingSettings=function(){};" +
            "ima.AdsRequest=function(){this.setAdWillAutoPlay=n;this.setAdWillPlayMuted=n;this.setContinuousPlayback=n;};" +
            "ima.AdsManager=function(){var ls={};this.addEventListener=function(t,f){(ls[t]=ls[t]||[]).push(f);};this.removeEventListener=n;this.init=n;this.resize=n;this.setVolume=n;this.getVolume=function(){return 0;};this.getRemainingTime=function(){return 0;};this.destroy=n;this.stop=n;this.pause=n;this.resume=n;this.start=function(){['contentResumeRequested','allAdsCompleted'].forEach(function(k){(ls[k]||[]).forEach(function(f){try{f({type:k});}catch(e){}});});};};" +
            "ima.AdsLoader=function(){var ls={};this.addEventListener=function(t,f){(ls[t]=ls[t]||[]).push(f);};this.removeEventListener=n;this.contentComplete=n;this.destroy=n;this.getSettings=function(){return ima.settings;};this.requestAds=function(){var mgr=new ima.AdsManager();setTimeout(function(){(ls.adsManagerLoaded||[]).forEach(function(f){try{f({getAdsManager:function(){return mgr;}});}catch(e){}});},10);};};" +
            "ima.settings={setVpaidMode:n,setVpaidAllowed:n,setLocale:n,setPlayerType:n,setPlayerVersion:n,setAutoPlayAdBreaks:n,setCookiesEnabled:n,setDisableCustomPlaybackForIOS10Plus:n,setNumRedirects:n};" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_GA_BYTES = ("(function(){try{" +
            "var n=function(){};" +
            "var ga=function(){var a=arguments;var last=a[a.length-1];if(last&&typeof last==='object'&&typeof last.hitCallback==='function'){try{setTimeout(last.hitCallback,1);}catch(e){}}if(typeof a[0]==='function'){try{setTimeout(a[0],1);}catch(e){}}};" +
            "ga.q=[];ga.l=Date.now();ga.loaded=true;ga.create=function(){return {get:function(){return '';},set:n,send:n};};ga.getAll=function(){return [];};ga.getByName=function(){return null;};" +
            "if(typeof window.ga!=='function')window.ga=ga;" +
            "var dl=window.dataLayer=window.dataLayer||[];" +
            "if(!dl.__axWrapped){dl.__axWrapped=1;var op=dl.push.bind(dl);dl.push=function(o){try{if(o&&typeof o.eventCallback==='function')setTimeout(o.eventCallback,1);}catch(e){}return op(o);};}" +
            "if(typeof window.gtag!=='function')window.gtag=function(){dl.push(arguments);};" +
            "window.google_tag_manager=window.google_tag_manager||{};" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_FB_BYTES = ("(function(){try{" +
            "if(typeof window.fbq!=='function'){var f=function(){};f.callMethod=f;f.queue=[];f.loaded=true;f.version='2.0';f.push=f;window.fbq=f;window._fbq=f;}" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_PREBID_BYTES = ("(function(){try{" +
            "var n=function(){};" +
            "var pb=window.pbjs=window.pbjs||{};" +
            "var oldQ=Array.isArray(pb.que)?pb.que:[];" +
            "pb.que={push:function(fn){if(typeof fn==='function')try{fn();}catch(e){}}};" +
            "pb.addAdUnits=n;pb.removeAdUnit=n;pb.setConfig=n;pb.setTargetingForGPTAsync=n;pb.onEvent=n;pb.offEvent=n;" +
            "pb.getAdserverTargeting=function(){return {};};pb.getBidResponses=function(){return {};};" +
            "pb.requestBids=function(o){if(o&&typeof o.bidsBackHandler==='function')try{setTimeout(function(){o.bidsBackHandler({});},1);}catch(e){}};" +
            "for(var i=0;i<oldQ.length;i++){pb.que.push(oldQ[i]);}" +
            "var ap=window.apstag=window.apstag||{};ap.init=n;ap.setDisplayBids=n;" +
            "ap.fetchBids=function(cfg,cb){if(typeof cb==='function')try{setTimeout(function(){cb([]);},1);}catch(e){}};" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val SURROGATE_ANTI_AB_BYTES = ("(function(){try{" +
            "window.canRunAds=true;window.isAdBlockActive=false;window.adblock=false;window.adBlockEnabled=false;" +
            "window.adblockDetected=false;window.noAdBlock=true;window.adsLoaded=true;window.google_ad_status=1;" +
            "if(typeof window.admiral!=='function')window.admiral=function(){};" +
            "window.googlefc=window.googlefc||{callbackQueue:[]};" +
            "}catch(e){}})();").toByteArray(Charsets.UTF_8)
        private val NOOP_IFRAME_HTML_BYTES = (
            "<!doctype html><html><head><style>" +
                "html,body{display:none!important;margin:0!important;padding:0!important;width:0!important;height:0!important;overflow:hidden!important;background:transparent!important;}" +
                "</style></head><body></body></html>"
            ).toByteArray(Charsets.UTF_8)

        /**
         * Returns a 200 OK uBlock-style surrogate response for blocked ad/tracker/anti-adblock resources
         * and collapsed empty HTML for blocked subdocument iframes (eliminating 403 broken frame boxes),
         * or null to fall back to a standard blocked response.
         */
        fun surrogateResponse(
            url: String,
            reqHost: String,
            accept: String?,
            headers: Map<String, String>?
        ): WebResourceResponse? {
            val h = reqHost.lowercase()
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            val dest = (headers?.get("Sec-Fetch-Dest") ?: headers?.get("sec-fetch-dest")).orEmpty().lowercase()

            val isSubdoc = dest == "iframe" || dest == "frame" || dest == "fencedframe" ||
                (dest.isEmpty() && accept != null && accept.contains("text/html", ignoreCase = true))
            if (isSubdoc) {
                return WebResourceResponse(
                    "text/html", "utf-8", 200, "OK",
                    SURROGATE_CORS, ByteArrayInputStream(NOOP_IFRAME_HTML_BYTES)
                )
            }

            val isScript = dest == "script" || path.endsWith(".js") || path.endsWith(".mjs") ||
                path.contains("/gtag/js") || path.contains("/gtm.js")
            if (isScript) {
                val bytes = when {
                    (h.contains("googlesyndication") && (path.contains("adsbygoogle") || path.contains("show_ads"))) ||
                        path.endsWith("/adsbygoogle.js") -> SURROGATE_ADSBYGOOGLE_BYTES
                    (h.contains("googletagservices") || h.contains("doubleclick")) && path.contains("gpt") -> SURROGATE_GPT_BYTES
                    h.contains("imasdk") || path.endsWith("/ima3.js") -> SURROGATE_IMA_BYTES
                    h.contains("google-analytics") || h.contains("googletagmanager") ||
                        path.endsWith("/analytics.js") || path.contains("/gtag/js") || path.endsWith("/gtm.js") -> SURROGATE_GA_BYTES
                    h.contains("facebook") && path.contains("fbevents") -> SURROGATE_FB_BYTES
                    path.contains("prebid") || path.contains("/pbjs") ||
                        (h.contains("amazon-adsystem") && path.contains("apstag")) -> SURROGATE_PREBID_BYTES
                    h.contains("fundingchoices") || h.contains("admiral") || h.contains("btloader") ||
                        h.contains("blockthrough") || h.contains("adrecover") || h.contains("pagefair") ||
                        path.contains("fuckadblock") || path.contains("blockadblock") || path.contains("detectadblock") ||
                        path.endsWith("/ads.js") || path.endsWith("/adframe.js") || path.endsWith("/advert.js") -> SURROGATE_ANTI_AB_BYTES
                    else -> null
                }
                return WebResourceResponse(
                    "application/javascript", "utf-8", 200, "OK",
                    SURROGATE_CORS, ByteArrayInputStream(bytes ?: "/* blocked */".toByteArray())
                )
            }

            val isImage = dest == "image" || (accept != null && accept.contains("image/", ignoreCase = true)) ||
                path.endsWith(".gif") || path.endsWith(".png") || path.endsWith(".jpg") ||
                path.endsWith(".jpeg") || path.endsWith(".webp") || path.endsWith(".svg") || path.endsWith(".avif")
            if (isImage) {
                return WebResourceResponse(
                    "image/gif", null, 200, "OK",
                    SURROGATE_CORS, ByteArrayInputStream(TRANSPARENT_GIF_BYTES)
                )
            }

            val isCss = dest == "style" || path.endsWith(".css") || (accept != null && accept.contains("text/css"))
            if (isCss) {
                return WebResourceResponse(
                    "text/css", "utf-8", 200, "OK",
                    SURROGATE_CORS, ByteArrayInputStream(NOOP_CSS_BYTES)
                )
            }

            return null
        }

        private val LISTS = listOf(
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
            "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext"
        )

        private const val RUST_URL_ABP_RULES =
            "/pagead/\n/adsbygoogle\n/adserver\n/adservice\n/get_midroll\n/api/stats/ads\n" +
            "/popunder/\n/interstitial/\n/prebid\n/clicktrack\n/vast/\n/vpaid\n" +
            "/adrule\n/adrequest\n/adcall\n/adsystem\n/adunit\n/openads/\n" +
            "/clk?\naff_id=\naffid=\nutm_campaign=ad\nbanner_ad\nsponsorbox\nsponsor-box\n"

        private val URL_RULES = listOf(
            Regex("""/pagead/|/adsbygoogle|/adserver|/adservice|/get_midroll|/api/stats/ads""", RegexOption.IGNORE_CASE),
            Regex("""/(ad|ads|adv|advert|advertisement|sponsor|sponsored)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""/(tracker|tracking|pixel|beacon|telemetry|analytics)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""/(popunder|interstitial|in-?page-?push|vignette|prebid|bidder|rtb|clicktrack|clickid|afu\.php|400/\d+)(/|\?|$)""", RegexOption.IGNORE_CASE),
            Regex("""\.(gif|png|jpg|webp)(\?|#)?.*(utm_|ad_|adid|click|impression|track)""", RegexOption.IGNORE_CASE),
            Regex("""(doubleclick|googlesyndication|googleadservices|googleads|admob|adnxs|taboola|outbrain|popads|propellerads|exoclick|adsterra|monetag|hilltopads|clickadu|galaksion|acscdn|otieu|tzegilo|amazon-adsystem|adsrvr|rubiconproject|pubmatic|openx|criteo|moatads|teads|adform|yieldmo|smartadserver|spotxchange|spotxcdn|tritondigital|adswizz|springserve|innovid|connatix|aniview|primis)\.(net|com|org|io|tv|tech)""", RegexOption.IGNORE_CASE),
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
            "otieu.com|tzegilo.com|luglawhaulsano.net|highrevenuegate.com|topcreativeformat.com|profitablegatecpm.com|effectiveperformanceformat.com|highcpmgate.com|betteradsystem.com|onclickperformance.com|onclkds.com|propush.me|pushub.net|notix.io|pushground.com|adsco.re|xlirdr.com|mnaspm.com|reebr.com|rmhfrtnd.com|wayfarerorthodox.com|my.rtmark.net|rtmark.net|lospollos.com|crakrevenue.com|stripcash.com|bongacash.com|pushame.com|in-page-push.com|kixo9.com|1xbet.com|melbet.com|parimatch.com|mostbet.com|4rabet.com|1win.pro|bc.game|" +
            "tritondigital.com|spotx.tv|spotxcdn.com|admob.google.com|mobileads.google.com|ads.google.com|fundingchoicesmessages.google.com|app-measurement.com|crashlytics.com|alb.reddit.com|events.reddit.com|events.redditmedia.com|pixel.redditmedia.com|stats.wp.com|pixel.wp.com|freshmarketer.com|mouseflow.com|luckyorange.net|hotjar.io|bugsnag.com|sentry.io|sentry-cdn.com|getsentry.com|primis.tech|jwpltx.com|podtrac.com|chartable.com|chtbl.com|podsights.com|mintegral.com|pangle-global.com|fyber.com|inner-active.mobi|liftoff.io|moloco.com|nativo.com|lijit.com|adstudio.spotify.com|pixel.facebook.com|an.facebook.com|tr.snapchat.com|px.ads.linkedin.com|snap.licdn.com|ct.pinterest.com|trk.pinterest.com|ads.pinterest.com|log.pinterest.com|analytics.pinterest.com|static.ads-twitter.com|ads-api.twitter.com|analytics.twitter.com|analytics.tiktok.com|ads-api.tiktok.com|business-api.tiktok.com|ads.tiktok.com"

        // Cosmetic hiding + MutationObserver. Kept narrow so normal content stays visible.
        const val HIDE_JS = """(function(){
if(window.__liquidAdStyle)return;window.__liquidAdStyle=1;
var s=document.createElement('style');s.id='liquid-adblock';
s.textContent='img[data-ax-blk="1"],iframe[data-ax-blk="1"],[data-ax-ad-shell="1"],ins.adsbygoogle,[data-ad-slot],[data-ad-client],[id^="google_ads"],[id^="div-gpt-ad"],iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="/ads/"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="popads"],iframe[src*="juicyads"],iframe[src*="trafficjunky"],iframe[src*="mgid"],iframe[src*="taboola"],iframe[src*="outbrain"],iframe[src*="propellerads"],iframe[src*="monetag"],iframe[src*="otieu"],iframe[src*="hilltopads"],iframe[src*="clickadu"],iframe[src*="galaksion"],iframe[src*="acscdn"],.adsbygoogle,[class*="advert"],[class*="sponsored"],[id*="sponsored"],[class*="taboola"],[class*="outbrain"],[id*="taboola"],[id*="outbrain"],amp-ad,amp-sticky-ad,ytd-promoted-sparkles-web-renderer,ytd-display-ad-renderer,ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer{display:none!important;height:0!important;max-height:0!important;overflow:hidden!important}';
(document.head||document.documentElement).appendChild(s);
var kill=function(root){
  if(!root||!root.querySelectorAll)return;
  root.querySelectorAll('[class*="advert"],[id*="advert"],[class*="sponsored"],[id*="sponsored"],[class*="taboola"],[class*="outbrain"]').forEach(function(e){
    var t=(e.textContent||'').trim();
    if(!e.querySelector('video,article,main,form')&&t.length<180)e.style.display='none';
  });
};
kill(document);
var q=[],sch=0,scrAt=0,idle=window.requestIdleCallback||function(f){return setTimeout(f,120);};
window.addEventListener('scroll',function(){scrAt=Date.now();},{passive:true});
function flush(){
  sch=0;
  if(document.hidden)return;
  if(Date.now()-scrAt<320){sch=setTimeout(function(){sch=0;idle(flush);},360);return;}
  var n,c=0;
  while(c++<24&&(n=q.shift())){
    if(!n.isConnected)continue;
    var cl=(typeof n.className==='string'?n.className:'')+' '+(n.id||'');
    if(/adsbygoogle|sponsored|taboola|outbrain|advert/i.test(cl)&&!n.querySelector('video,article,main,form')){
      n.style.display='none';
    }
  }
  if(q.length)sch=idle(flush);
}
try{new MutationObserver(function(ms){
  if(document.hidden)return;
  for(var i=0;i<ms.length;i++){var a=ms[i].addedNodes;for(var j=0;j<a.length;j++){if(a[j].nodeType===1&&q.length<150)q.push(a[j]);}}
  if(!sch&&q.length)sch=setTimeout(function(){sch=0;idle(flush);},450);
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
      e.preventDefault();e.stopPropagation();
      t.style.setProperty('display','none','important');
      t.style.setProperty('pointer-events','none','important');
      t.style.setProperty('visibility','hidden','important');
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
var _ex=null;function isExempt(){if(_ex===null){try{_ex=B.exempt()===true;}catch(e){_ex=false;}}return _ex;}
function T(){return Date.now();}
var tap={t:0,last:0,gid:0,used:0,target:null,link:null,linkHref:''};
function linkOf(n){try{return n&&n.closest?n.closest('a[href]'):null;}catch(e){return null;}}
function trim(u){var s=String(u||'').split('#')[0].toLowerCase();while(s.length&&s.charAt(s.length-1)==='/')s=s.slice(0,-1);return s;}
function sameHref(a,b){return trim(a)===trim(b);}
function sameOrigin(h){try{return new URL(String(h),location.href).origin===location.origin;}catch(e){return true;}}
function note(k){try{B.note(k);}catch(e){}}
function isClearBg(bg){if(!bg||bg==='transparent'||bg==='rgba(0, 0, 0, 0)')return true;var m=/^rgba\(\s*\d+\s*,\s*\d+\s*,\s*\d+\s*,\s*([\d.]+)\s*\)$/i.exec(bg);return m?parseFloat(m[1])<0.08:false;}

/* Invisible full-screen layer put over the page to catch the first tap (click-hijack / pop-under trigger). */
function isOverlay(el){
 try{
  var n=el;
  var vids=null;
  var playerSel='.video-js,.jwplayer,.plyr,.fluid_video_wrapper,.artplayer-app,.dplayer,.vjs-tech,.fp-player,.html5-video-player,[class*="player"]';
  for(var i=0;n&&n.nodeType===1&&i<4;i++,n=n.parentElement){
   if(n===document.body||n===document.documentElement)break;
   var cs=getComputedStyle(n);
   if(cs.position!=='fixed'&&cs.position!=='absolute')continue;
   var zi=parseInt(cs.zIndex,10)||0;
   var r=n.getBoundingClientRect();
   var clear=parseFloat(cs.opacity)<0.08||isClearBg(cs.backgroundColor);
   if(!clear)continue;
   if(document.fullscreenElement)continue;
   if(n.closest&&n.closest(playerSel))continue;
   if(n.querySelector&&n.querySelector('video,audio,canvas,input,textarea,select,button,img,svg'))continue;
   if(n.tagName!=='IFRAME'&&(n.innerText||'').replace(/\s+/g,'')!=='')continue;
   if(n.tagName==='A'&&n.href&&sameOrigin(n.href)&&n.target!=='_blank')continue;
   var overVid=false;
   if((n.tagName==='A'||n.tagName==='DIV'||n.tagName==='SPAN'||n.tagName==='IFRAME')&&r.width>180&&r.height>120){
    var risky=(n.tagName!=='A');
    if(n.tagName==='A'){
     var href=n.getAttribute('href')||'';
     risky=!href||href==='#'||/^javascript:/i.test(href)||n.target==='_blank'||!sameOrigin(n.href);
    }
    if(risky){
     if(!vids)vids=document.querySelectorAll('video');
     for(var vi=0;vi<vids.length;vi++){
      var vr=vids[vi].getBoundingClientRect();
      if(vr.width<120||vr.height<80)continue;
      var ox=Math.max(0,Math.min(r.right,vr.right)-Math.max(r.left,vr.left));
      var oy=Math.max(0,Math.min(r.bottom,vr.bottom)-Math.max(r.top,vr.top));
      if(ox*oy>vr.width*vr.height*0.35){overVid=true;break;}
     }
    }
   }
   var fullCover=r.width>=innerWidth*0.60&&r.height>=innerHeight*0.60;
   var lowZAnchor=n.tagName==='A'&&fullCover&&(!n.href||n.target==='_blank'||!sameOrigin(n.href));
   var lowZEmpty=fullCover&&zi>=1&&(n.tagName==='DIV'||n.tagName==='SPAN'||n.tagName==='IFRAME');
   if(zi<5&&!overVid&&!lowZAnchor&&!lowZEmpty)continue;
   if(!overVid&&!fullCover)continue;
   if(n.parentElement&&n.parentElement.querySelector&&n.parentElement.querySelector('video')&&n.tagName!=='A'&&!overVid)continue;
   return n;
  }
 }catch(e){}
 return null;
}

/* What the user really touched, recorded before any page script sees the event. */
function mark(e){
 try{
  if(!e.isTrusted||isExempt())return;
  var t=T();
  if(t-tap.last>1000)tap.gid++;
  var ty=e.type;
  var curLink=linkOf(e.target);
  if(ty==='pointerdown'||ty==='mousedown'||ty==='touchstart'){
   tap.linkHref=curLink?(curLink.href||''):'';
  }
  tap.last=t;tap.t=t;tap.target=e.target;tap.link=curLink;
  if(ty==='pointerdown'||ty==='mousedown'||ty==='click'){
   var o=isOverlay(e.target)||findAdShellAncestor(e.target);
   if(o){
    e.stopImmediatePropagation();
    if(e.cancelable)e.preventDefault();
    nukeAdShell(o);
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
   var mutated=(a&&tap.linkHref&&/^https?:/i.test(h)&&!sameHref(h,tap.linkHref))?64:0;
   if(a&&/^https?:/i.test(h)&&(!sameOrigin(h)||mutated)){
    if(B.popup(h,4|1|16|mutated)===true){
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
function decide(u,extra){
 try{
  if(isExempt())return true;
  var s=String(u==null?'':u),abs=s;
  if(s!==''){try{abs=new URL(s,location.href).href;}catch(e){}}
  if(B.popup(abs,flagsFor(abs)|(extra||0))===true){note(1);return false;}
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
/* Deferred proxy for window.open('about:blank') -> w.location = adUrl pop-under pattern. */
function blankProxy(n,f){
 var d=decoy(),opened=null;
 function nav(v){
  var s=String(v==null?'':v).trim();
  if(!s||/^about:blank$/i.test(s))return;
  if(opened){try{opened.location.href=s;}catch(e){}return;}
  if(decide(s)){try{opened=ro.call(window,s,n,f);}catch(e){}}
 }
 var loc={assign:nav,replace:nav,reload:function(){}};
 try{
  Object.defineProperty(loc,'href',{configurable:true,get:function(){return opened?opened.location.href:'about:blank';},set:nav});
  Object.defineProperty(d,'location',{configurable:true,get:function(){return loc;},set:nav});
 }catch(e){}
 return d;
}
var ro=window.open;
if(typeof ro==='function'){
 window.open=function(u,n,f){
  var allow=true;
  try{
   var tn=String(n==null?'':n).toLowerCase();
   var isSelf=(tn==='_self'||tn==='_top'||tn==='_parent');
   var us=String(u==null?'':u).trim();
   if(!isSelf&&(!us||/^about:blank$/i.test(us))&&!isExempt()){
    return blankProxy(n,f);
   }
   if(!isSelf||(us&&!sameOrigin(us)))allow=decide(us);
  }catch(e){}
  if(!allow)return decoy();
  return ro.apply(window,arguments);
 };
 try{window.open.toString=function(){return 'function open() { [native code] }';};}catch(e){}
}

/* Script-made link clicks (a.click(), area.click(), dispatchEvent) and form.submit()/requestSubmit(). */
function linkOk(a){
 try{
  var h=a.href||'';
  if(!/^https?:/i.test(h)||a.hasAttribute('download'))return true;
  var tg=String(a.target||'').toLowerCase();
  var r=a.getBoundingClientRect?a.getBoundingClientRect():null;
  var det=!a.isConnected||(r&&r.width<2&&r.height<2);
  if(!det&&tg!=='_blank'&&tg!=='_new'&&sameOrigin(h))return true;
  if(!det&&tap.link===a&&(T()-tap.t)<4000)return true;
  return decide(h,det?32:0);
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
 if(typeof HTMLAreaElement!=='undefined'){
  var arc=HTMLAreaElement.prototype.click;
  HTMLAreaElement.prototype.click=function(){
   if(!linkOk(this))return;
   return arc.apply(this,arguments);
  };
 }
}catch(e){}
try{
 var de=EventTarget.prototype.dispatchEvent;
 EventTarget.prototype.dispatchEvent=function(x){
  try{if(x&&x.type==='click'&&x.isTrusted===false&&(this instanceof HTMLAnchorElement||(typeof HTMLAreaElement!=='undefined'&&this instanceof HTMLAreaElement))&&!linkOk(this))return false;}catch(e){}
  return de.apply(this,arguments);
 };
}catch(e){}
try{
 function formOk(frm){
  try{
   var act=frm.action||location.href;
   var tg=String(frm.target||'').toLowerCase();
   if(tg==='_blank'||tg==='_new')return decide(act);
   if(!sameOrigin(act)&&(T()-tap.t)>1500)return decide(act);
  }catch(e){}
  return true;
 }
 var fs=HTMLFormElement.prototype.submit;
 HTMLFormElement.prototype.submit=function(){
  if(!formOk(this))return;
  return fs.apply(this,arguments);
 };
 if(typeof HTMLFormElement.prototype.requestSubmit==='function'){
  var frs=HTMLFormElement.prototype.requestSubmit;
  HTMLFormElement.prototype.requestSubmit=function(){
   if(!formOk(this))return;
   return frs.apply(this,arguments);
  };
 }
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

/* Remove initial & scripted cross-origin <meta http-equiv="refresh"> ad redirects injected without a tap. */
try{
 function checkMeta(n){
  if(!n||n.nodeType!==1||n.tagName!=='META'||!/^refresh$/i.test(n.getAttribute('http-equiv')||''))return;
  var c=n.getAttribute('content')||'';
  var m=/url\s*=\s*['"]?([^'";\s]+)/i.exec(c);
  if(m&&m[1]&&!sameOrigin(m[1])){
   var abs=m[1];try{abs=new URL(m[1],location.href).href;}catch(e){}
   if(B.popup(abs,0)===true){try{n.remove();note(1);}catch(e){}}
  }
 }
 var _watchMeta=function(){
  var hd=document.head;
  if(!hd)return;
  if(!isExempt()){
   var existing=hd.querySelectorAll('meta[http-equiv]');
   for(var k=0;k<existing.length;k++)checkMeta(existing[k]);
  }
  new MutationObserver(function(ms){
   if(isExempt()||(T()-tap.t)<2500)return;
   for(var i=0;i<ms.length;i++){
    var a=ms[i].addedNodes;
    for(var j=0;j<a.length;j++){
     var nd=a[j];
     checkMeta(nd);
     if(nd&&nd.nodeType===1&&nd.tagName==='BASE'){
      var bt=String(nd.getAttribute('target')||'').toLowerCase();
      if(bt==='_blank'||bt==='_new'){try{nd.removeAttribute('target');note(1);}catch(e){}}
     }
    }
   }
  }).observe(hd,{childList:true,subtree:false});
 };
 if(document.head)_watchMeta();
 else document.addEventListener('DOMContentLoaded',_watchMeta,{once:true});
}catch(e){}

/* History trap: a page that stacks history entries by itself so Back never leaves. */
try{
 var ps=history.pushState,hb=[];
 history.pushState=function(){
  try{
   var t=T();
   hb=hb.filter(function(x){return t-x<3000;});
   if(t-tap.t>1500){
    hb.push(t);
    if(hb.length>2)return history.replaceState.apply(history,arguments);
   }
  }catch(e){}
  return ps.apply(history,arguments);
 };
}catch(e){}

/* Proactive root-level Ad Interstitial, Broken-Ad-Shell & Shadow-DOM Overlay Killer.
 * Eliminates Monetag / PropellerAds / Adsterra / HilltopAds / Vignette / In-Page-Push
 * overlays (including closed Shadow DOM hosts, borders, broken-image icons, and floating
 * CTA pills like 'Open 👀') before they render or steal touches, while strictly protecting
 * legit site modals, logins, video players, and navigation menus. */
var _axShadows=typeof WeakMap!=='undefined'?new WeakMap():null;
var _axShadowHosts=[];
function _attachImgErrWatch(root){
 try{
  if(!root||root.__axErrW||typeof root.addEventListener!=='function')return;
  root.__axErrW=true;
  root.addEventListener('error',function(ev){
   try{
    var t=ev&&ev.target;
    if(!t||t.nodeType!==1)return;
    var tag=t.tagName;
    if(tag!=='IMG'&&tag!=='IFRAME')return;
    var src=t.currentSrc||t.getAttribute('src')||'';
    if(!src&&tag==='IMG')return;
    var blocked=false;
    try{blocked=(B.blocked&&B.blocked(src,tag==='IFRAME'?16:2)===true)||t.hasAttribute('data-ax-blk');}catch(e){}
    if(blocked||/^blob:/i.test(src)||!sameOrigin(src)){
     t.setAttribute('data-ax-blk','1');
     if(t.style){
      t.style.setProperty('display','none','important');
      t.style.setProperty('visibility','hidden','important');
      t.style.setProperty('width','0','important');
      t.style.setProperty('height','0','important');
     }
     scheduleAdSweep(20);
    }
   }catch(e){}
  },true);
 }catch(e){}
}
try{_attachImgErrWatch(document);}catch(e){}
try{
 if(typeof Element!=='undefined'&&Element.prototype&&typeof Element.prototype.attachShadow==='function'&&!Element.prototype.attachShadow.__axHook){
  var _origAS=Element.prototype.attachShadow;
  var _hookAS=function(init){
   var sr=_origAS.apply(this,arguments);
   try{
    if(_axShadows)_axShadows.set(this,sr);
    if(_axShadowHosts.length>64)_axShadowHosts.shift();
    _axShadowHosts.push(this);
    _attachImgErrWatch(sr);
    scheduleAdSweep(45);
   }catch(e){}
   return sr;
  };
  _hookAS.__axHook=true;
  try{_hookAS.toString=function(){return 'function attachShadow() { [native code] }';};}catch(e){}
  Element.prototype.attachShadow=_hookAS;
 }
}catch(e){}

var _AD_CTA_RE=/(?:^|\b)(open|continue|install|download|claim|allow|watch now|play now|get app|view now|skip ad|visit site|learn more|unlock|proceed|spin now|bet now|register now|claim now|get bonus|open in app|install app)(?:\b|${'$'})|[👀🔥🎁👉🔞⚡💎🎰]/i;
var _AD_EMOJI_RE=/[👀🔥🎁👉🔞⚡💎🎰🎉💰🏆]/;
var _AD_PROMO_RE=/(?:add\s+to\s+wishlist|free\s+spins|upi\s+approved|instant\s+withdraw|deposit\s+bonus|welcome\s+bonus|claim\s+(?:your\s+)?bonus|cash\s+bonus|no\s+deposit|spin\s*(?:&|and)\s*win|play\s*(?:&|and)\s*win|real\s+cash|download\s+apk|jackpot|bet\s+now|aviator\s+game|rummy\s+bonus|teen\s+patti|kixo9|chicken\s+road|jilly|jili\s+slots|fairplay|lotus365|reddy\s*anna|91\s*club|daman\s*game|tiranga\s*game|bdg\s*game|ok\s*win|jalwa\s*game|51\s*game|bharat\s*club|tashan\s*win|1xbet|melbet|parimatch|mostbet|4rabet|1win|bc\.game|color\s+prediction|live\s+casino)/i;
var _SAFE_SEMANTIC_RE=/^(NAV|MAIN|ARTICLE|ASIDE)${'$'}/;
var _PLAYER_SEL='.video-js,.jwplayer,.plyr,.fluid_video_wrapper,.artplayer-app,.dplayer,.vjs-tech,.fp-player,.html5-video-player,[class*="player"]';

/* Suppress scareware vibrate spam & fake beforeunload trap dialogs on non-exempt pages. */
try{
 if(navigator&&typeof navigator.vibrate==='function'){
  var _origVib=navigator.vibrate.bind(navigator);
  navigator.vibrate=function(){try{if(!isExempt()&&(T()-tap.t)>1200)return false;}catch(e){}return _origVib.apply(navigator,arguments);};
 }
}catch(e){}
var _userEditedForm=false;
window.addEventListener('input',function(e){if(e&&e.isTrusted)_userEditedForm=true;},{capture:true,passive:true});
try{
 var _origAEL=window.addEventListener;
 window.addEventListener=function(type,fn,opts){
  if(type==='beforeunload'&&!isExempt()&&typeof fn==='function'){
   var wrap=function(ev){if(!_userEditedForm)return;return fn.apply(this,arguments);};
   return _origAEL.call(this,type,wrap,opts);
  }
  return _origAEL.apply(this,arguments);
 };
}catch(e){}

function _sweepOrphanBackdrops(){
 try{
  var hasLegitDlg=false;
  var dlgs=document.querySelectorAll('dialog[open],[role="dialog"]:not([data-ax-ad-shell])');
  for(var i=0;i<dlgs.length&&i<10;i++){
   var dr=dlgs[i].getBoundingClientRect();
   if(dr.width>100&&dr.height>80){hasLegitDlg=true;break;}
  }
  if(hasLegitDlg)return;
  var bd=document.body;
  if(bd){
   var bc=bd.children;
   for(var j=bc.length-1;j>=0&&j>=bc.length-35;j--){
    var c=bc[j];
    if(!c||!c.isConnected||c.id==='app'||c.id==='root'||c.id==='__next'||c.id==='__nuxt')continue;
    var cs=getComputedStyle(c);
    if(cs.position!=='fixed')continue;
    var r=c.getBoundingClientRect();
    if(r.width>=innerWidth*0.85&&r.height>=innerHeight*0.85&&!(c.innerText||'').trim()&&!c.querySelector('video,audio,img,input,button,svg')){
     c.style.setProperty('display','none','important');
     c.style.setProperty('visibility','hidden','important');
     c.style.setProperty('pointer-events','none','important');
    }
   }
  }
 }catch(e){}
}

function _unlockScrollIfSafe(){
 try{
  var hasLegitDlg=false;
  var dlgs=document.querySelectorAll('dialog[open],[role="dialog"]:not([data-ax-ad-shell])');
  for(var i=0;i<dlgs.length&&i<10;i++){
   var dr=dlgs[i].getBoundingClientRect();
   if(dr.width>100&&dr.height>80){hasLegitDlg=true;break;}
  }
  if(hasLegitDlg)return;
  if(getComputedStyle(document.documentElement).overflow==='hidden'){
   document.documentElement.style.setProperty('overflow','auto','important');
  }
  document.documentElement.style.setProperty('pointer-events','auto','important');
  if(document.body){
   if(getComputedStyle(document.body).overflow==='hidden'){
    document.body.style.setProperty('overflow','auto','important');
   }
   document.body.style.setProperty('pointer-events','auto','important');
  }
 }catch(e){}
}

function nukeAdShell(el){
 try{
  if(!el||!el.isConnected||el===document.body||el===document.documentElement)return;
  if(el.id==='app'||el.id==='root'||el.id==='__next'||el.id==='__nuxt')return;
  el.setAttribute('data-ax-ad-shell','1');
  el.style.setProperty('display','none','important');
  el.style.setProperty('visibility','hidden','important');
  el.style.setProperty('opacity','0','important');
  el.style.setProperty('width','0','important');
  el.style.setProperty('height','0','important');
  el.style.setProperty('pointer-events','none','important');
  el.style.setProperty('z-index','-99999','important');
  note(2);
  _sweepOrphanBackdrops();
  _unlockScrollIfSafe();
 }catch(e){}
}

function isAdInterstitial(el){
 try{
  if(!el||el.nodeType!==1||!el.isConnected||isExempt()||document.fullscreenElement)return false;
  if(el===document.body||el===document.documentElement||_SAFE_SEMANTIC_RE.test(el.tagName))return false;
  if(el.id==='app'||el.id==='root'||el.id==='__next'||el.id==='__nuxt')return false;
  if(el.hasAttribute('data-ax-ad-shell'))return true;
  var cs=getComputedStyle(el);
  if(cs.display==='none'||cs.visibility==='hidden')return false;
  var pos=cs.position;
  var directHtml=el.parentElement===document.documentElement&&el.tagName!=='HEAD'&&el.tagName!=='BODY'&&el.tagName!=='STYLE'&&el.tagName!=='SCRIPT'&&el.tagName!=='LINK';
  var directBody=el.parentElement===document.body;
  var zi=parseInt(cs.zIndex,10)||0;
  var isFloating=pos==='fixed'||(pos==='absolute'&&(zi>=50||directHtml||directBody))||directHtml;
  if(!isFloating)return false;
  var r=el.getBoundingClientRect();
  if(r.width<44||r.height<24)return false;
  var sr=(_axShadows&&_axShadows.get(el))||el.shadowRoot||null;
  var root=sr||el;
  /* Never touch legitimate media, auth inputs, search bars, or site navigation */
  if(root.querySelector&&root.querySelector('video,audio,input[type="password"],input[type="email"],input[type="search"],textarea,select,nav'))return false;
  var inPlayer=!!(el.closest&&el.closest(_PLAYER_SEL));
  var links=root.querySelectorAll?root.querySelectorAll('a[href]'):[];
  var sameLinks=0,hasBlockedLink=false,hasCrossLink=false;
  for(var li=0;li<links.length&&li<24;li++){
   var lh=links[li].href||'';
   if(!/^https?:/i.test(lh))continue;
   if(sameOrigin(lh)){sameLinks++;continue;}
   hasCrossLink=true;
   if((B.popup&&B.popup(lh,0)===true)||(B.blocked&&B.blocked(lh,16)===true)){hasBlockedLink=true;break;}
  }
  if(sameLinks>=4)return false;
  var tx=(root.textContent||'').replace(/\s+/g,' ').trim();
  if(tx.length>360)return false;
  var coversBig=r.width>=innerWidth*0.42&&r.height>=innerHeight*0.22;
  var coversFull=r.width>=innerWidth*0.65&&r.height>=innerHeight*0.55;
  /* Evidence A: Contains blocked/broken ad <img> (including 403, revoked blob:, OR 1x1 surrogate GIF) or blocked <iframe> */
  var brokenImgs=0,hasBlkAttr=false,hasBrokenAdMedia=false;
  if(root.querySelector){
   if(root.querySelector('img[data-ax-blk],iframe[data-ax-blk]')){
    hasBlkAttr=true;hasBrokenAdMedia=true;
   }
   var imgs=root.querySelectorAll('img');
   for(var ii=0;ii<imgs.length&&ii<10;ii++){
    var im=imgs[ii];
    var isrc=im.currentSrc||im.getAttribute('src')||'';
    if(!isrc||!im.complete)continue;
    var isZero=im.naturalWidth===0;
    var isOnePx=im.naturalWidth===1&&im.naturalHeight===1;
    if(isZero){
     brokenImgs++;
     if(/^blob:/i.test(isrc)||!sameOrigin(isrc)||(B.blocked&&B.blocked(isrc,2)===true)){
      hasBrokenAdMedia=true;
     }
    }else if(isOnePx&&(!sameOrigin(isrc)||(B.blocked&&B.blocked(isrc,2)===true))){
     brokenImgs++;
     hasBrokenAdMedia=true;
    }
   }
   if(brokenImgs>=2)hasBrokenAdMedia=true;
   if(!hasBrokenAdMedia){
    var frms=root.querySelectorAll('iframe');
    for(var fi=0;fi<frms.length&&fi<4;fi++){
     var fr=frms[fi],fsrc=fr.getAttribute('src')||'';
     if(!fsrc||/^about:blank${'$'}/i.test(fsrc)||/^blob:/i.test(fsrc)||(B.blocked&&B.blocked(fsrc,16)===true)){
      hasBrokenAdMedia=true;break;
     }
    }
   }
  }
  /* Protect genuine video player controls, while still nuking gambling/promo/broken-ad modals injected inside player wrappers */
  if(inPlayer&&!hasBrokenAdMedia&&!hasBlockedLink&&!_AD_PROMO_RE.test(tx))return false;
  if(hasBrokenAdMedia&&tx.length<=260&&(hasBlkAttr||brokenImgs>=2||coversBig||zi>=20||directHtml||directBody||sr!=null||_AD_CTA_RE.test(tx)))return true;
  /* Evidence B: Unmistakable gambling / fake app-store / in-page push interstitial */
  if(sameLinks<3&&tx.length<=320&&_AD_PROMO_RE.test(tx)&&(coversBig||zi>=20||directHtml||directBody||sr!=null||_AD_CTA_RE.test(tx)))return true;
  /* Evidence C: Cross-origin ad/popup link inside a floating overlay */
  if(hasBlockedLink&&tx.length<=220&&sameLinks<3&&(coversBig||zi>=20||directHtml||directBody||sr!=null||pos==='fixed'))return true;
  /* Evidence D: Direct child of <html> outside <body>, or high-z Shadow/Body interstitial with short CTA */
  if(directHtml&&sameLinks===0&&tx.length<=160&&(coversBig||zi>=10||_AD_CTA_RE.test(tx)||sr!=null))return true;
  if((directBody||sr!=null)&&sameLinks===0&&zi>=999&&tx.length<=160){
   if(coversFull&&(_AD_CTA_RE.test(tx)||hasCrossLink||tx.length===0))return true;
   if(sr!=null&&(_AD_CTA_RE.test(tx)||hasCrossLink||coversBig))return true;
   if(hasCrossLink&&_AD_CTA_RE.test(tx))return true;
  }
  /* Evidence E: Empty/transparent click-hijack full-screen layer */
  if(coversFull&&zi>=10&&tx.length===0&&!(root.querySelector&&root.querySelector('button,input,svg')))return true;
  /* Evidence F: Standalone floating ad CTA pill (e.g. 'Open 👀', 'Install', 'Continue') left behind or overlaid */
  if(pos==='fixed'&&sameLinks===0&&tx.length>=2&&tx.length<=42&&_AD_CTA_RE.test(tx)){
   if(_AD_EMOJI_RE.test(tx)||hasCrossLink||hasBlockedLink||hasBrokenAdMedia||zi>=1000||(directBody&&zi>=50))return true;
  }
 }catch(e){}
 return false;
}

function findAdShellAncestor(node){
 try{
  var cur=node;
  var best=null;
  for(var d=0;cur&&d<12;d++){
   if(cur.nodeType===1&&isAdInterstitial(cur))best=cur;
   if(cur.parentElement){cur=cur.parentElement;continue;}
   var rn=cur.getRootNode?cur.getRootNode():null;
   if(rn&&rn.host){cur=rn.host;continue;}
   break;
  }
  return best;
 }catch(e){}
 return null;
}

window.__axCheckAdShell=function(node){
 try{
  var hit=findAdShellAncestor(node);
  if(hit)nukeAdShell(hit);
 }catch(e){}
};

var _OVL_FAST_SEL='[style*="fixed"],[style*="z-index"],[style*="2147483"],[class*="popup"],[class*="modal"],[class*="overlay"],[class*="interstitial"],[class*="vignette"],[class*="inpage"],[class*="push-"],[id*="popup"],[id*="overlay"],[id*="interstitial"],[id*="vignette"]';
var _PROBE_PTS=[[0.5,0.5],[0.5,0.34],[0.5,0.72],[0.86,0.12],[0.86,0.26],[0.14,0.15],[0.5,0.88]];

function sweepAdInterstitials(){
 try{
  if(isExempt()||document.fullscreenElement||document.hidden)return;
  _adLastSweepAt=T();
  /* 1. Direct children of <html> outside <body> */
  var de=document.documentElement;
  if(de){
   var hc=de.children;
   for(var i=hc.length-1;i>=0;i--){
    var c=hc[i];
    if(c===document.body||c===document.head)continue;
    if(isAdInterstitial(c))nukeAdShell(c);
   }
  }
  /* 2. Tracked Shadow DOM hosts (including closed shadow roots) */
  for(var si=_axShadowHosts.length-1;si>=0;si--){
   var sh=_axShadowHosts[si];
   if(!sh||!sh.isConnected){_axShadowHosts.splice(si,1);continue;}
   if(isAdInterstitial(sh)){nukeAdShell(sh);_axShadowHosts.splice(si,1);}
  }
  /* 3. Direct children of <body> */
  var bd=document.body;
  if(bd){
   var bc=bd.children;
   var lim=Math.min(bc.length,80);
   for(var j=bc.length-1;j>=bc.length-lim&&j>=0;j--){
    var b=bc[j];
    if(b.id==='app'||b.id==='root'||b.id==='__next'||b.id==='__nuxt')continue;
    if(isAdInterstitial(b))nukeAdShell(b);
   }
  }
  /* 4. Any element containing a blocked ad img/iframe */
  var blks=document.querySelectorAll('img[data-ax-blk],iframe[data-ax-blk]');
  for(var k=0;k<blks.length&&k<24;k++){
   var anc=findAdShellAncestor(blks[k]);
   if(anc)nukeAdShell(anc);
  }
  /* 5. O(1) Multi-point viewport hit-test: catches SPA-nested (#app/#root), Tailwind & obfuscated-class overlays/CTA pills */
  if(typeof document.elementsFromPoint==='function'&&innerWidth>100&&innerHeight>100){
   var seenP=[];
   for(var pi=0;pi<_PROBE_PTS.length;pi++){
    var px=Math.round(innerWidth*_PROBE_PTS[pi][0]);
    var py=Math.round(innerHeight*_PROBE_PTS[pi][1]);
    var stack=document.elementsFromPoint(px,py);
    for(var st=0;st<stack.length&&st<5;st++){
     var pe=stack[st];
     if(!pe||pe===document.body||pe===document.documentElement||seenP.indexOf(pe)>=0)continue;
     seenP.push(pe);
     var hitP=findAdShellAncestor(pe);
     if(hitP){nukeAdShell(hitP);break;}
    }
   }
  }
  /* 6. Bounded fast scan of nested floating cards/modals (<0.5ms) */
  var ovls=document.querySelectorAll(_OVL_FAST_SEL);
  var oLim=Math.min(ovls.length,40);
  for(var oi=oLim-1;oi>=0;oi--){
   var oe=ovls[oi];
   if(oe&&oe.isConnected&&isAdInterstitial(oe))nukeAdShell(oe);
  }
 }catch(e){}
}

var _adSweepT=0,_adScrAt=0,_adBootAt=T(),_adLastSweepAt=0;
window.addEventListener('scroll',function(){_adScrAt=T();},{passive:true});
function scheduleAdSweep(ms){
 if(_adSweepT||document.hidden)return;
 var steady=(T()-_adBootAt)>6000;
 var delay=ms||(steady?450:45);
 if(steady){
  var since=_adLastSweepAt?(T()-_adLastSweepAt):9999;
  if(since<800)delay=Math.max(delay,800-since);
 }
 _adSweepT=setTimeout(function(){
  _adSweepT=0;
  if(document.hidden)return;
  if(T()-_adScrAt<220){scheduleAdSweep(240);return;}
  if(steady&&typeof requestIdleCallback==='function')requestIdleCallback(function(){if(!document.hidden)sweepAdInterstitials();},{timeout:600});
  else sweepAdInterstitials();
 },delay);
}

function _startAdShellObserver(){
 try{
  var obs=new MutationObserver(function(ms){
   if(isExempt()||document.hidden)return;
   for(var i=0;i<ms.length;i++){
    if(ms[i].addedNodes&&ms[i].addedNodes.length){scheduleAdSweep((T()-_adBootAt)>6000?450:55);break;}
   }
  });
  if(document.documentElement)obs.observe(document.documentElement,{childList:true,subtree:false});
  if(document.body)obs.observe(document.body,{childList:true,subtree:true});
  else document.addEventListener('DOMContentLoaded',function(){
   try{if(document.body)obs.observe(document.body,{childList:true,subtree:true});}catch(e){}
   sweepAdInterstitials();
  },{once:true});
  setTimeout(sweepAdInterstitials,180);
  setTimeout(sweepAdInterstitials,650);
  setTimeout(sweepAdInterstitials,1600);
  setTimeout(sweepAdInterstitials,3200);
  setTimeout(sweepAdInterstitials,5500);
 }catch(e){}
}
_startAdShellObserver();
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
var SURROGATE_PASS_RE=/(?:adsbygoogle|\/gpt\.js|\/ima3\.js|\/analytics\.js|\/gtag\/js|\/gtm\.js|\/fbevents\.js|\/prebid|\/pbjs|\/apstag|fundingchoices|admiral|btloader|blockthrough|adrecover|pagefair|fuckadblock|blockadblock|detectadblock|\/ads\.js|\/adframe|\/show_ads\.js|\/advert\.js)/i;
try{var bu=URL.createObjectURL(new Blob(['']));URL.revokeObjectURL(bu);dead=bu;}catch(e){}
try{
 var _st=document.createElement('style');_st.id='__axBlkHide';
 _st.textContent='img[data-ax-blk],iframe[data-ax-blk],object[data-ax-blk],embed[data-ax-blk],[data-ax-ad-shell]{display:none!important;visibility:hidden!important;opacity:0!important;width:0!important;height:0!important;max-width:0!important;max-height:0!important;border:0!important;padding:0!important;margin:0!important;pointer-events:none!important;}';
 (document.head||document.documentElement).appendChild(_st);
}catch(e){}
function hideBlkEl(el){
 try{
  el.setAttribute('data-ax-blk','1');
  if(el.style){
   el.style.setProperty('display','none','important');
   el.style.setProperty('visibility','hidden','important');
   el.style.setProperty('width','0','important');
   el.style.setProperty('height','0','important');
   el.style.setProperty('max-width','0','important');
   el.style.setProperty('max-height','0','important');
   el.style.setProperty('border','0','important');
   el.style.setProperty('padding','0','important');
   el.style.setProperty('margin','0','important');
   el.style.setProperty('pointer-events','none','important');
  }
  try{if(window.__axCheckAdShell)window.__axCheckAdShell(el);}catch(e){}
  setTimeout(function(){try{if(window.__axCheckAdShell)window.__axCheckAdShell(el);}catch(e){}},30);
 }catch(e){}
}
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
  if((kind===1||kind===8)&&SURROGATE_PASS_RE.test(a))return false;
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
function blkSrcset(v){
 try{
  var parts=String(v||'').split(',');
  for(var i=0;i<parts.length&&i<6;i++){
   var u=parts[i].trim().split(/\s+/)[0];
   if(u&&blk(u,2))return true;
  }
 }catch(e){}
 return false;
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
function guardProp(proto,prop,kind){
 try{
  if(!proto)return;
  var d=Object.getOwnPropertyDescriptor(proto,prop);
  if(!d||!d.set||!dead)return;
  Object.defineProperty(proto,prop,{configurable:true,enumerable:d.enumerable,get:d.get,set:function(v){
   var hit=false;
   try{hit=(prop==='srcset')?blkSrcset(v):blk(v,kind);}catch(e){}
   if(hit&&(kind===2||kind===16)){hideBlkEl(this);}
   d.set.call(this,hit?(prop==='srcset'?'':dead):v);
  }});
 }catch(e){}
}
guardProp(HTMLScriptElement.prototype,'src',1);
guardProp(HTMLImageElement.prototype,'src',2);
guardProp(HTMLImageElement.prototype,'srcset',2);
guardProp(HTMLIFrameElement.prototype,'src',16);
if(typeof HTMLSourceElement!=='undefined'){
 guardProp(HTMLSourceElement.prototype,'src',2);
 guardProp(HTMLSourceElement.prototype,'srcset',2);
}
if(typeof HTMLObjectElement!=='undefined')guardProp(HTMLObjectElement.prototype,'data',16);
if(typeof HTMLEmbedElement!=='undefined')guardProp(HTMLEmbedElement.prototype,'src',16);
var SA=Element.prototype.setAttribute;
Element.prototype.setAttribute=function(n,v){
 try{
  if(dead){
   var nl=String(n||'').toLowerCase();
   var t=this.tagName;
   if(nl==='src'){
    if(t==='SCRIPT'&&blk(v,1))return SA.call(this,n,dead);
    if(t==='IMG'&&blk(v,2)){hideBlkEl(this);return SA.call(this,n,dead);}
    if((t==='IFRAME'||t==='EMBED')&&blk(v,16)){hideBlkEl(this);return SA.call(this,n,dead);}
   }else if(nl==='srcset'&&(t==='IMG'||t==='SOURCE')&&blkSrcset(v)){
    hideBlkEl(this);return SA.call(this,n,'');
   }else if(nl==='data'&&t==='OBJECT'&&blk(v,16)){
    hideBlkEl(this);return SA.call(this,n,dead);
   }
  }
 }catch(e){}
 return SA.apply(this,arguments);
};
/* Catch HTML-parsed ad <img>/<iframe> failures (blocked at native shouldInterceptRequest) so no broken-image icon or ad shell lingers */
window.addEventListener('error',function(ev){
 try{
  var el=ev&&ev.target;
  if(!el||(el.tagName!=='IMG'&&el.tagName!=='IFRAME'))return;
  var u=el.currentSrc||el.getAttribute('src')||'';
  var kind=el.tagName==='IFRAME'?16:2;
  if(u&&(/^blob:/i.test(u)||blk(u,kind))){
   hideBlkEl(el);
  }else if(window.__axCheckAdShell){
   setTimeout(function(){try{window.__axCheckAdShell(el);}catch(e){}},30);
  }
 }catch(e){}
},true);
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
 var flags={canRunAds:true,isAdBlockActive:false,adblock:false,adBlockEnabled:false,adblockDetected:false,adBlockDetected:false,noAdBlock:true,adsLoaded:true,google_ad_status:1,adblock_detected:false};
 for(var fk in flags){(function(k,v){try{Object.defineProperty(window,k,{get:function(){return v;},set:function(){},configurable:true});}catch(e){}})(fk,flags[fk]);}
}catch(e){}
var noop=function(){return stub;};
var stub={onDetected:noop,on:function(d,fn){if(!d&&typeof fn==='function')try{fn();}catch(e){}return stub;},onNotDetected:function(fn){if(typeof fn==='function')try{fn();}catch(e){}return stub;},check:function(){return false;},setOption:noop};
['blockAdBlock','fuckAdBlock','sniffAdBlock','BlockAdBlock','FuckAdBlock','adBlockDetector'].forEach(function(k){
 try{Object.defineProperty(window,k,{get:function(){return stub;},set:function(){},configurable:true});}catch(e){}
});
try{
 var fcStub={callbackQueue:{push:function(){}},controlledMessagingFunction:function(){},ccpa:{},tcf:{}};
 Object.defineProperty(window,'googlefc',{get:function(){return fcStub;},set:function(){},configurable:true});
}catch(e){}
try{
 var admStub=function(){};
 Object.defineProperty(window,'admiral',{get:function(){return admStub;},set:function(){},configurable:true});
}catch(e){}
try{
 var btStub={loaded:true,init:function(){}};
 Object.defineProperty(window,'btloader',{get:function(){return btStub;},set:function(){},configurable:true});
}catch(e){}
try{
 var _abCss='.fc-ab-root,.fc-dialog-overlay,.fc-monetization-dialog-container,#admiral-modal,[class*="adblock-wall" i],[id*="adblock-wall" i],[class*="anti-adblock" i],[id*="anti-adblock" i]{display:none!important;visibility:hidden!important;pointer-events:none!important}';
 var _abApplied=false;
 if(typeof CSSStyleSheet==='function'&&'adoptedStyleSheets' in document){
  try{var _abS=new CSSStyleSheet();_abS.replaceSync(_abCss);document.adoptedStyleSheets=document.adoptedStyleSheets.concat([_abS]);_abApplied=true;}catch(eS){}
 }
 if(!_abApplied){
  var _insAb=function(){try{if(!document.head||document.getElementById('aurex-antiab-css'))return;var st=document.createElement('style');st.id='aurex-antiab-css';st.textContent=_abCss;document.head.appendChild(st);}catch(e){}};
  if(document.head)_insAb();else document.addEventListener('DOMContentLoaded',_insAb,{once:true});
 }
}catch(e){}
var RE=/(disable your ad ?blocker|turn off your ad ?blocker|pause your ad ?blocker|ad ?blocker detected|adblock detected|detected an ad ?blocker|ad-?blocker is enabled|please disable adblock|please turn off|whitelist us to continue|whitelist this site|allow ads on this site|support us by disabling|we noticed you.?re using an ad ?blocker|using an ad ?blocker|continue without disabling|disable ad ?block to continue|turn off ad ?block)/i;
function unlockPage(){
 try{
  document.documentElement.style.setProperty('overflow','auto','important');
  document.documentElement.style.setProperty('pointer-events','auto','important');
  if(document.body){
   document.body.style.setProperty('overflow','auto','important');
   document.body.style.setProperty('position','static','important');
   document.body.style.setProperty('pointer-events','auto','important');
   if(/blur/i.test(getComputedStyle(document.body).filter||''))document.body.style.setProperty('filter','none','important');
  }
  var blurred=document.querySelectorAll('main,article,#app,#root,.container,.wrapper,[style*="blur"]');
  for(var j=0;j<blurred.length&&j<24;j++){
   var b=blurred[j];
   if(/blur/i.test(getComputedStyle(b).filter||'')){
    b.style.setProperty('filter','none','important');
    b.style.setProperty('pointer-events','auto','important');
    b.style.setProperty('user-select','auto','important');
   }
  }
 }catch(e){}
}
function sweepWall(){
 try{
  var fc=document.querySelectorAll('.fc-ab-root,.fc-dialog-overlay,.fc-monetization-dialog-container');
  var hit=false;
  for(var f=0;f<fc.length;f++){try{fc[f].style.setProperty('display','none','important');fc[f].style.setProperty('pointer-events','none','important');hit=true;}catch(e){}}
  var deOv=getComputedStyle(document.documentElement).overflow;
  var bdOv=document.body?getComputedStyle(document.body).overflow:'';
  var locked=(deOv==='hidden'||bdOv==='hidden');
  var els=document.querySelectorAll('[class*="adblock" i],[id*="adblock" i],[class*="modal" i],[id*="modal" i],[class*="overlay" i],[id*="overlay" i],[class*="popup" i],[class*="wall" i],[id*="sp_message_container"],[role="dialog"],dialog');
  if(locked||els.length){
   var lim=Math.min(els.length,90);
   for(var i=0;i<lim;i++){
    var el=els[i];
    if(!el||!el.isConnected||el===document.body||el===document.documentElement)continue;
    var cs=getComputedStyle(el);
    if(cs.position!=='fixed'&&cs.position!=='sticky'&&cs.position!=='absolute')continue;
    var zi=parseInt(cs.zIndex,10)||0;
    if(zi<20&&el.tagName!=='DIALOG')continue;
    var r=el.getBoundingClientRect();
    if(r.width<innerWidth*0.45||r.height<innerHeight*0.25)continue;
    var tx=(el.innerText||'').slice(0,550);
    if(RE.test(tx)&&!el.querySelector('video,form[action*="login"],input[type="password"]')){
     el.style.setProperty('display','none','important');
     el.style.setProperty('visibility','hidden','important');
     el.style.setProperty('pointer-events','none','important');
     hit=true;
    }
   }
  }
  if(hit){
   var bds=document.querySelectorAll('[class*="backdrop" i],[class*="overlay" i],[class*="dim" i]');
   for(var k=0;k<bds.length&&k<20;k++){
    var bd=bds[k];
    if(!bd.isConnected||bd===document.body||bd===document.documentElement)continue;
    var bcs=getComputedStyle(bd);
    var br=bd.getBoundingClientRect();
    if(bcs.position==='fixed'&&br.width>=innerWidth*0.85&&br.height>=innerHeight*0.85&&!(bd.innerText||'').trim()&&!bd.querySelector('video,img,input,button')){
     bd.style.setProperty('display','none','important');
     bd.style.setProperty('pointer-events','none','important');
    }
   }
   unlockPage();
  }
 }catch(e){}
}
var _abDeb=0,_abObs=null;
var _schedWall=function(){
 var run=function(){if(window.requestIdleCallback){requestIdleCallback(sweepWall,{timeout:1500});}else{sweepWall();}};
 setTimeout(run,800);setTimeout(run,2200);setTimeout(run,4500);
 try{
  _abObs=new MutationObserver(function(){
   if(_abDeb)return;
   _abDeb=setTimeout(function(){_abDeb=0;sweepWall();},450);
  });
  _abObs.observe(document.documentElement,{childList:true,subtree:true});
  setTimeout(function(){if(_abObs){_abObs.disconnect();_abObs=null;}},12000);
 }catch(e){}
};
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',_schedWall,{once:true});}
else{_schedWall();}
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
var ytScrAt=0,ytIdle=window.requestIdleCallback||function(f){return setTimeout(f,120);};
window.addEventListener('scroll',function(){ytScrAt=Date.now();},{passive:true});
function runHeavyWhenIdle(){
  if(document.hidden||window.__lqPipOn)return;
  if(Date.now()-ytScrAt<400){laterHeavy();return;}
  ytIdle(function(){if(!document.hidden&&Date.now()-ytScrAt>=350)API.heavy();},{timeout:900});
}
function laterHeavy(){
  if(heavyTimer||window.__lqPipOn||document.hidden||(Date.now()-heavyAt)<3000)return;
  heavyTimer=setTimeout(function(){heavyTimer=0;runHeavyWhenIdle();},1200);
}
(function ytAdLoop(){
  var nextMs=2000;
  try{
    if(document.hidden&&!window.__lqPipOn){
      nextMs=4000;
    }else{
      var onShorts=location.pathname.indexOf('/shorts')===0;
      var p=playerEl();
      var inAd=!!(p&&p.classList&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')));
      if(inAd){
        API.cheap();
        nextMs=300;
      }else{
        if(Date.now()-ytScrAt>=350)API.cheap();
        nextMs=onShorts?1000:2000;
      }
    }
  }catch(e){}
  API.timer=setTimeout(ytAdLoop,nextMs);
})();
API.timer2=setInterval(function(){if(!window.__lqPipOn&&!document.hidden&&Date.now()-ytScrAt>=400)runHeavyWhenIdle();},10000);
document.addEventListener('yt-navigate-finish',function(){setTimeout(API.skip,120);},{passive:true});
document.addEventListener('yt-page-data-updated',function(){setTimeout(API.skip,180);},{passive:true});
document.addEventListener('play',function(){setTimeout(API.cheap,60);},true);
try{new MutationObserver(laterHeavy).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}
API.skip();
})()"""
    }
}
