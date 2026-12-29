package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

data class WebAppConfig(
    val id: String,
    val title: String,
    val url: String,
    val host: String,
    val darkMode: Boolean = true,
    val darkPreset: String = "auto",
    val darkStrategy: String = "smart",
    val bgPlayback: Boolean = true,
    val pipEnabled: Boolean = true,
    val useAurexPlayer: Boolean = true,
    val adblock: Boolean = true,
    val pullToRefresh: Boolean = false,
    val desktopMode: Boolean = false,
    val keepScreenOn: Boolean = false,
    val edgeToEdge: Boolean = true,
    val captureLinks: Boolean = true,
    val externalInBrowser: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("url", url)
        put("host", host)
        put("darkMode", darkMode)
        put("darkPreset", darkPreset)
        put("darkStrategy", darkStrategy)
        put("bgPlayback", bgPlayback)
        put("pipEnabled", pipEnabled)
        put("useAurexPlayer", useAurexPlayer)
        put("adblock", adblock)
        put("pullToRefresh", pullToRefresh)
        put("desktopMode", desktopMode)
        put("keepScreenOn", keepScreenOn)
        put("edgeToEdge", edgeToEdge)
        put("captureLinks", captureLinks)
        put("externalInBrowser", externalInBrowser)
        put("createdAt", createdAt)
    }

    fun toMap(iconBase64: String? = null): Map<String, Any?> = mapOf(
        "id" to id,
        "title" to title,
        "url" to url,
        "host" to host,
        "darkMode" to darkMode,
        "darkPreset" to darkPreset,
        "darkStrategy" to darkStrategy,
        "bgPlayback" to bgPlayback,
        "pipEnabled" to pipEnabled,
        "useAurexPlayer" to useAurexPlayer,
        "adblock" to adblock,
        "pullToRefresh" to pullToRefresh,
        "desktopMode" to desktopMode,
        "keepScreenOn" to keepScreenOn,
        "edgeToEdge" to edgeToEdge,
        "captureLinks" to captureLinks,
        "externalInBrowser" to externalInBrowser,
        "createdAt" to createdAt,
        "iconBase64" to iconBase64,
    )

    companion object {
        fun fromJson(j: JSONObject): WebAppConfig? {
            val id = j.optString("id").trim()
            val url = j.optString("url").trim()
            if (id.isEmpty() || url.isEmpty()) return null
            val host = j.optString("host").trim().ifEmpty { AurexWebAppStore.canonicalHost(url) }
            val title = j.optString("title").trim().ifEmpty { host.ifEmpty { "Web App" } }
            return WebAppConfig(
                id = id,
                title = title,
                url = url,
                host = host,
                darkMode = j.optBoolean("darkMode", true),
                darkPreset = j.optString("darkPreset", "auto").trim().ifEmpty { "auto" },
                darkStrategy = j.optString("darkStrategy", "smart").trim().ifEmpty { "smart" },
                bgPlayback = j.optBoolean("bgPlayback", true),
                pipEnabled = j.optBoolean("pipEnabled", true),
                useAurexPlayer = j.optBoolean("useAurexPlayer", true),
                adblock = j.optBoolean("adblock", true),
                pullToRefresh = j.optBoolean("pullToRefresh", false),
                desktopMode = j.optBoolean("desktopMode", false),
                keepScreenOn = j.optBoolean("keepScreenOn", false),
                edgeToEdge = j.optBoolean("edgeToEdge", true),
                captureLinks = j.optBoolean("captureLinks", true),
                externalInBrowser = j.optBoolean("externalInBrowser", true),
                createdAt = j.optLong("createdAt", System.currentTimeMillis()),
            )
        }
    }
}

object AurexWebAppStore {
    const val EXTRA_APP_ID = "aurex_webapp_id"
    const val EXTRA_TARGET_URL = "aurex_webapp_target_url"
    const val EXTRA_BYPASS_WEBAPP = "aurex_bypass_webapp_route"

    private const val PREFS = "aurex_webapps_v1"
    private const val KEY_LIST = "apps_json"
    private const val KEY_PTR_MIGRATED = "ptr_default_off_migrated_v1"

    private val HOST_ALIASES = mapOf(
        "youtu.be" to "youtube.com",
        "music.youtube.com" to "youtube.com",
        "twitter.com" to "x.com",
        "mobile.twitter.com" to "x.com",
        "redd.it" to "reddit.com",
        "old.reddit.com" to "reddit.com",
        "instagr.am" to "instagram.com",
        "fb.me" to "facebook.com",
        "fb.watch" to "facebook.com",
        "fb.com" to "facebook.com",
    )

    fun canonicalHost(urlOrHost: String?): String {
        val raw = urlOrHost.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val parsed = if (raw.contains("://")) {
            runCatching { Uri.parse(raw).host }.getOrNull().orEmpty()
        } else {
            raw.substringBefore('/').substringBefore('?').substringBefore('#')
        }
        var h = parsed.lowercase(Locale.US).trimEnd('.')
        for (prefix in arrayOf("www.", "m.", "mobile.")) {
            if (h.startsWith(prefix)) h = h.substring(prefix.length)
        }
        return HOST_ALIASES[h] ?: h
    }

    fun hostsMatch(appHost: String, targetHostOrUrl: String): Boolean {
        val a = canonicalHost(appHost)
        val b = canonicalHost(targetHostOrUrl)
        if (a.isEmpty() || b.isEmpty()) return false
        return b == a || b.endsWith(".$a")
    }

    fun isOpenInWebAppsEnabled(context: Context): Boolean {
        val sp = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        return sp.getBoolean("flutter.openInWebApps", true)
    }

    fun list(context: Context): List<WebAppConfig> {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_LIST, null) ?: return emptyList()
        val out = ArrayList<WebAppConfig>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                WebAppConfig.fromJson(obj)?.let { out.add(it) }
            }
        }
        if (!sp.getBoolean(KEY_PTR_MIGRATED, false)) {
            val migrated = out.map { if (it.pullToRefresh) it.copy(pullToRefresh = false) else it }
            saveList(context, migrated)
            sp.edit().putBoolean(KEY_PTR_MIGRATED, true).apply()
            return migrated
        }
        return out
    }

    private fun saveList(context: Context, items: List<WebAppConfig>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }

    fun getById(context: Context, id: String?): WebAppConfig? {
        if (id.isNullOrBlank()) return null
        return list(context).firstOrNull { it.id == id }
    }

    fun findByIdOrUrl(context: Context, id: String?, url: String?): WebAppConfig? {
        getById(context, id)?.let { return it }
        if (url.isNullOrBlank()) return null
        val targetHost = canonicalHost(url)
        if (targetHost.isEmpty()) return null
        return list(context).firstOrNull { hostsMatch(it.host, targetHost) }
    }

    fun findMatchingAppForUrl(context: Context, url: String?): WebAppConfig? {
        if (url.isNullOrBlank() || !url.startsWith("http", true)) return null
        val targetHost = canonicalHost(url)
        if (targetHost.isEmpty()) return null
        return list(context).firstOrNull { it.captureLinks && hostsMatch(it.host, targetHost) }
    }

    fun upsert(context: Context, app: WebAppConfig, iconBytes: ByteArray? = null): WebAppConfig {
        val cur = list(context).toMutableList()
        val idx = cur.indexOfFirst { it.id == app.id }
        if (idx >= 0) cur[idx] = app else cur.add(0, app)
        saveList(context, cur)
        if (iconBytes != null && iconBytes.isNotEmpty()) {
            saveIconBytes(context, app.id, iconBytes)
        }
        return app
    }

    fun delete(context: Context, id: String): Boolean {
        val cur = list(context).toMutableList()
        val removed = cur.removeAll { it.id == id }
        if (removed) {
            saveList(context, cur)
            runCatching { iconFile(context, id).delete() }
        }
        return removed
    }

    private fun iconFile(context: Context, id: String): File {
        val dir = File(context.filesDir, "webapp_icons")
        if (!dir.exists()) dir.mkdirs()
        val safe = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(dir, "$safe.png")
    }

    fun saveIconBytes(context: Context, id: String, rawBytes: ByteArray): ByteArray? {
        return runCatching {
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val maxSide = 256
            val scaled = if (bmp.width > maxSide || bmp.height > maxSide) {
                val ratio = minOf(maxSide.toFloat() / bmp.width, maxSide.toFloat() / bmp.height)
                val nw = maxOf(1, (bmp.width * ratio).toInt())
                val nh = maxOf(1, (bmp.height * ratio).toInt())
                Bitmap.createScaledBitmap(bmp, nw, nh, true).also {
                    if (it !== bmp) runCatching { bmp.recycle() }
                }
            } else bmp
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 95, baos)
            runCatching { scaled.recycle() }
            val outBytes = baos.toByteArray()
            iconFile(context, id).writeBytes(outBytes)
            outBytes
        }.getOrNull()
    }

    fun loadIconBytes(context: Context, id: String): ByteArray? {
        return runCatching {
            val f = iconFile(context, id)
            if (f.exists() && f.length() in 1..(1024 * 1024)) f.readBytes() else null
        }.getOrNull()
    }

    fun loadIconBase64(context: Context, id: String): String? {
        val bytes = loadIconBytes(context, id) ?: return null
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun buildShortcutInfo(context: Context, app: WebAppConfig, iconBytes: ByteArray? = null): ShortcutInfoCompat {
        val effectiveIconBytes = iconBytes ?: loadIconBytes(context, app.id)
        val launch = Intent(context, AurexWebAppActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(app.url)
            putExtra(AurexWebAppActivity.EXTRA_APP_TITLE, app.title.take(36))
            putExtra(EXTRA_APP_ID, app.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val adaptiveIcon = AurexShortcutIcon.buildAdaptiveIcon(effectiveIconBytes, app.title, app.host)
        return ShortcutInfoCompat.Builder(context, app.id)
            .setShortLabel(app.title.take(24))
            .setLongLabel(app.title.take(40))
            .setIcon(adaptiveIcon)
            .setIntent(launch)
            .build()
    }

    fun updatePinnedShortcut(context: Context, app: WebAppConfig, iconBytes: ByteArray? = null): Boolean {
        return runCatching {
            val sc = buildShortcutInfo(context, app, iconBytes)
            ShortcutManagerCompat.updateShortcuts(context, listOf(sc))
            true
        }.getOrDefault(false)
    }

    fun launchWebApp(context: Context, app: WebAppConfig, targetUrl: String? = null): Boolean {
        val url = targetUrl?.takeIf { it.startsWith("http", true) } ?: app.url
        return runCatching {
            val i = Intent(context, AurexWebAppActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                // Canonical app.url keeps 1 dedicated separate Recents window per Web App,
                // never merging with Aurex Browser's task.
                data = Uri.parse(app.url)
                putExtra(EXTRA_TARGET_URL, url)
                putExtra(AurexWebAppActivity.EXTRA_APP_TITLE, app.title.take(36))
                putExtra(EXTRA_APP_ID, app.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
            true
        }.getOrDefault(false)
    }
}
