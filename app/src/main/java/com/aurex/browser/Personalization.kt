package com.aurex.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.Locale

/** Configurable new-tab behavior: 0 = Start page, 1 = Address bar ready, 2 = Custom URL. */
internal object NewTabModes {
    const val START_PAGE = 0
    const val SEARCH_READY = 1
    const val CUSTOM_URL = 2
}

/** Website-specific Desktop/Mobile preference (remembered per host, independent of global Desktop switch). */
internal object SiteDesktopPrefs {
    private const val KEY = "siteDesktopMap"
    private var cache: LinkedHashMap<String, Boolean>? = null
    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    fun hostKey(urlOrHost: String?): String {
        val raw = urlOrHost.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val h = if (raw.contains("://")) hostOf(raw) else raw
        return h.lowercase(Locale.US).removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
    }

    @Synchronized
    private fun map(ctx: Context): LinkedHashMap<String, Boolean> {
        cache?.let { return it }
        val m = LinkedHashMap<String, Boolean>()
        val raw = sp(ctx).getString(KEY, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val o = JSONObject(raw)
                val ks = o.keys()
                while (ks.hasNext()) {
                    val k = ks.next()
                    if (k.isNotBlank()) m[k] = o.optBoolean(k, false)
                }
            }
        }
        cache = m
        return m
    }

    /** Returns `true` (always Desktop), `false` (always Mobile), or `null` (follow global setting). */
    @Synchronized
    fun get(ctx: Context, urlOrHost: String?): Boolean? {
        val k = hostKey(urlOrHost)
        if (k.isEmpty()) return null
        return map(ctx)[k]
    }

    fun effectiveDesktop(ctx: Context, urlOrHost: String?, globalDesktop: Boolean): Boolean =
        get(ctx, urlOrHost) ?: globalDesktop

    @Synchronized
    fun set(ctx: Context, urlOrHost: String?, desktop: Boolean?) {
        val k = hostKey(urlOrHost)
        if (k.isEmpty()) return
        val m = LinkedHashMap(map(ctx))
        if (desktop == null) m.remove(k) else m[k] = desktop
        val obj = JSONObject()
        m.entries.take(64).forEach { (h, v) -> obj.put(h, v) }
        cache = m
        sp(ctx).edit().putString(KEY, obj.toString()).apply()
        version++
    }

    @Synchronized
    fun clearAll(ctx: Context) {
        cache = LinkedHashMap()
        sp(ctx).edit().remove(KEY).apply()
        version++
    }
}

