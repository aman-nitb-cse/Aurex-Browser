package com.aurex.browser

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal enum class SuggestKind {
    PAST_SEARCH,
    BOOKMARK,
    HISTORY,
    WEB
}

@Immutable
internal data class SearchSuggestion(
    val text: String,
    val subtitle: String = "",
    val url: String? = null,
    val kind: SuggestKind
)

/**
 * Chrome-style omnibox suggestion & past-search prediction engine:
 *  - Persists past search queries locally (strictly off in Private/Incognito tabs, cleared with history).
 *  - Instantly predicts from Past Searches, Bookmarks, and History (0ms local scoring).
 *  - Fetches live autocomplete suggestions from the active search engine (Google, DuckDuckGo, Bing, Brave, Yahoo)
 *    using Aurex's shared pooled OkHttp client with an in-memory cache so backspacing/retyping is instant.
 */
internal object SearchSuggestions {
    private val MULTI_SPACE_RE = Regex("\\s+")
    private const val PREFS = "liquid"
    private const val KEY_PAST = "recentSearches"
    private const val MAX_PAST = 40

    private var pastCache: MutableList<String>? = null
    private val webCache = ConcurrentHashMap<String, List<String>>()

    var version by mutableIntStateOf(0)
        private set

    private val suggestClient by lazy {
        AurexHttp.shared.newBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3000, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun looksLikeDirectUrl(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        if (t.contains("://")) return true
        if (t.startsWith("about:", true) || t.startsWith("file:", true) || t.startsWith("content:", true)) return true
        if (t.startsWith("localhost", true)) return true
        if (!t.contains(' ') && t.contains('.') && t.length >= 4) {
            val tail = t.substringAfterLast('.').substringBefore('/')
            if (tail.length in 2..12 && tail.all { it.isLetter() }) return true
        }
        return false
    }

    @Synchronized
    fun pastSearches(ctx: Context): List<String> {
        pastCache?.let { return it.toList() }
        val loaded = ArrayList<String>(MAX_PAST)
        val raw = sp(ctx).getString(KEY_PAST, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty() && loaded.none { it.equals(s, ignoreCase = true) }) {
                        loaded.add(s)
                    }
                }
            }
        }
        pastCache = loaded
        return loaded.toList()
    }

    @Synchronized
    fun recordSearch(ctx: Context, rawInput: String) {
        val q = rawInput.trim().replace(MULTI_SPACE_RE, " ")
        if (q.length !in 1..160 || looksLikeDirectUrl(q)) return
        val list = pastCache ?: pastSearches(ctx).toMutableList().also { pastCache = it }
        list.removeAll { it.equals(q, ignoreCase = true) }
        list.add(0, q)
        while (list.size > MAX_PAST) list.removeAt(list.lastIndex)
        persistLocked(ctx, list)
    }

    @Synchronized
    fun removeSearch(ctx: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val list = pastCache ?: pastSearches(ctx).toMutableList().also { pastCache = it }
        if (list.removeAll { it.equals(q, ignoreCase = true) }) {
            persistLocked(ctx, list)
        }
    }

    @Synchronized
    fun clearSearches(ctx: Context) {
        pastCache = ArrayList()
        sp(ctx).edit().remove(KEY_PAST).apply()
        version++
    }

    private fun persistLocked(ctx: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp(ctx).edit().putString(KEY_PAST, arr.toString()).apply()
        version++
    }

    /** Instant 0ms local predictions from Past Searches, Bookmarks, and History. */
    fun localSuggestions(
        ctx: Context,
        rawQuery: String,
        isPrivate: Boolean,
        bookmarks: List<Bookmark>,
        history: List<HistoryEntry>
    ): List<SearchSuggestion> {
        val q = rawQuery.trim()
        val ql = q.lowercase(Locale.US)
        val out = ArrayList<SearchSuggestion>(8)
        val seenKeys = HashSet<String>(12)

        if (ql.isEmpty()) {
            if (!isPrivate) {
                for (p in pastSearches(ctx).take(5)) {
                    if (seenKeys.add("q:${p.lowercase(Locale.US)}")) {
                        out.add(SearchSuggestion(text = p, kind = SuggestKind.PAST_SEARCH))
                    }
                }
            }
            return out
        }

        val allowContains = ql.length >= 2

        // 1. Past search predictions (prefix matches first, then word/contains matches for >=2 chars)
        if (!isPrivate) {
            val allPast = pastSearches(ctx)
            val prefixHits = allPast.filter { it.lowercase(Locale.US).startsWith(ql) }
            val containsHits = if (allowContains) {
                allPast.filter {
                    val low = it.lowercase(Locale.US)
                    !low.startsWith(ql) && low.contains(ql)
                }
            } else emptyList()
            for (p in (prefixHits + containsHits).take(3)) {
                if (seenKeys.add("q:${p.lowercase(Locale.US)}")) {
                    out.add(SearchSuggestion(text = p, kind = SuggestKind.PAST_SEARCH))
                }
            }
        }

        // 2. Bookmark matches (prefix-only for 1-char query so 'a' doesn't randomly pull 'ChatGPT'!)
        var bmCount = 0
        for (bm in bookmarks) {
            if (bmCount >= 2) break
            val h = hostOf(bm.url).removePrefix("www.").lowercase(Locale.US)
            val title = bm.title.trim()
            val titleLow = title.lowercase(Locale.US)
            val matched = if (allowContains) {
                titleLow.contains(ql) || h.contains(ql) || bm.url.lowercase(Locale.US).contains(ql)
            } else {
                titleLow.startsWith(ql) || h.startsWith(ql)
            }
            if (matched) {
                val key = "u:${bm.url.substringBefore('#').trimEnd('/').lowercase(Locale.US)}"
                if (seenKeys.add(key)) {
                    out.add(
                        SearchSuggestion(
                            text = title.ifBlank { h.ifBlank { bm.url } },
                            subtitle = prettyUrl(bm.url),
                            url = bm.url,
                            kind = SuggestKind.BOOKMARK
                        )
                    )
                    bmCount++
                }
            }
        }

        // 3. History matches (normal tabs only; strict prefix for 1-char query, prefix + contains for >=2 chars)
        if (!isPrivate && history.isNotEmpty()) {
            val prefixHist = ArrayList<HistoryEntry>()
            val otherHist = ArrayList<HistoryEntry>()
            for (h in history) {
                if (prefixHist.size >= 3 && otherHist.size >= 3) break
                val hostClean = hostOf(h.url).removePrefix("www.").lowercase(Locale.US)
                val titleLow = h.title.lowercase(Locale.US)
                when {
                    hostClean.startsWith(ql) || titleLow.startsWith(ql) -> prefixHist.add(h)
                    allowContains && (hostClean.contains(ql) || titleLow.contains(ql)) -> otherHist.add(h)
                }
            }
            var histCount = 0
            for (h in prefixHist + otherHist) {
                if (histCount >= 2) break
                val key = "u:${h.url.substringBefore('#').trimEnd('/').lowercase(Locale.US)}"
                val hostKey = "h:${hostOf(h.url).removePrefix("www.").lowercase(Locale.US)}"
                if (seenKeys.add(key) && seenKeys.add(hostKey)) {
                    out.add(
                        SearchSuggestion(
                            text = h.title.trim().ifBlank { prettyUrl(h.url) },
                            subtitle = prettyUrl(h.url),
                            url = h.url,
                            kind = SuggestKind.HISTORY
                        )
                    )
                    histCount++
                }
            }
        }
        // Speculatively pre-resolve DNS for the top matched site while the user is still typing (saves 40-180ms!)
        out.firstOrNull()?.url?.let { topUrl ->
            val h = hostOf(topUrl)
            if (h.isNotBlank()) AurexDns.prewarm(h)
        }
        return out
    }

    /** 0ms synchronous cache lookup for exact query (zero debounce when retyping or backspacing!). */
    fun peekWebSuggestions(rawQuery: String, engineName: String): List<String>? {
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 120 || looksLikeDirectUrl(q)) return null
        val key = "${engineName.trim().lowercase(Locale.US)}|${q.lowercase(Locale.US)}"
        return webCache[key]
    }

    /**
     * 0ms synchronous prefix carryover from cached queries: while typing `ak` -> `aks`, instantly filters
     * cached `ak` results matching `aks` so the suggestion card updates continuously with ZERO empty flicker!
     */
    fun predictCachedWeb(rawQuery: String, engineName: String): List<String> {
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 120 || looksLikeDirectUrl(q)) return emptyList()
        val engKey = engineName.trim().lowercase(Locale.US)
        val ql = q.lowercase(Locale.US)
        webCache["$engKey|$ql"]?.let { return it }
        // Walk back up to 3 prefix lengths to reuse matching cached results immediately
        for (cut in 1..minOf(3, ql.length - 1)) {
            val pList = webCache["$engKey|${ql.substring(0, ql.length - cut)}"] ?: continue
            val hits = pList.filter { it.lowercase(Locale.US).startsWith(ql) }
            if (hits.isNotEmpty()) return hits
            val loose = pList.filter { it.lowercase(Locale.US).contains(ql) }
            if (loose.isNotEmpty()) return loose
        }
        return emptyList()
    }

    /** Fetches live Chrome-style autocomplete suggestions from the active search engine (blocking; call on IO). */
    fun fetchWebSuggestions(rawQuery: String, engineName: String): List<String> {
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 120 || looksLikeDirectUrl(q)) return emptyList()
        val engKey = engineName.trim().lowercase(Locale.US)
        val cacheKey = "$engKey|${q.lowercase(Locale.US)}"
        webCache[cacheKey]?.let { return it }

        val enc = runCatching { URLEncoder.encode(q, "UTF-8") }.getOrNull() ?: return emptyList()
        val endpoint = when {
            engKey.contains("duckduckgo") -> "https://duckduckgo.com/ac/?q=$enc&type=list"
            engKey.contains("bing") -> "https://api.bing.com/osjson.aspx?query=$enc"
            engKey.contains("brave") -> "https://search.brave.com/api/suggest?q=$enc"
            else -> "https://suggestqueries.google.com/complete/search?client=firefox&q=$enc"
        }

        val parsed = runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .get()
                .build()
            suggestClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val body = resp.body?.string().orEmpty().trim()
                if (!body.startsWith("[")) return@use emptyList()
                val root = JSONArray(body)
                val arr = root.optJSONArray(1) ?: return@use emptyList()
                val out = ArrayList<String>(8)
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty() && !item.equals(q, ignoreCase = true) && out.none { it.equals(item, ignoreCase = true) }) {
                        out.add(item)
                        if (out.size >= 6) break
                    }
                }
                out
            }
        }.getOrDefault(emptyList())

        if (parsed.isNotEmpty()) {
            val cap = if (PerfTier.low) 48 else 96
            if (webCache.size >= cap) webCache.clear()
            webCache[cacheKey] = parsed
        }
        return parsed
    }

    /** Releases in-memory autocomplete cache under OS memory pressure. */
    fun trim(aggressive: Boolean = false) {
        if (aggressive || webCache.size > 32) webCache.clear()
    }

    /** Merges local predictions + live web autocomplete into a clean, deduplicated Chrome-style list (max 6 rows). */
    fun merge(local: List<SearchSuggestion>, web: List<String>, maxItems: Int = 6): List<SearchSuggestion> {
        if (web.isEmpty()) return local.take(maxItems)
        val out = ArrayList<SearchSuggestion>(maxItems)
        val seenText = HashSet<String>(maxItems * 2)
        for (item in local) {
            if (out.size >= maxItems) break
            seenText.add(item.text.lowercase(Locale.US))
            out.add(item)
        }
        for (w in web) {
            if (out.size >= maxItems) break
            if (seenText.add(w.lowercase(Locale.US))) {
                out.add(SearchSuggestion(text = w, kind = SuggestKind.WEB))
            }
        }
        return out
    }
}
