package com.aurex.browser

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Aurex Native WebExtension & Userscript Engine (MV2, MV3, .crx, .zip, Chrome Web Store, .user.js).
 *
 * Designed for zero-lag page loads:
 * - Pre-compiles URL match rules into O(1) host buckets + a global bucket.
 * - Exposes a volatile `hasEnabledExtensions` fast-path so WebView does ZERO work when none are active.
 * - Shares persistent `chrome.storage.local` / `chrome.storage.sync` / `GM_*` state between
 *   active page content scripts and the Extension Popup WebView.
 */
object AurexExtensionEngine {

    private val CHROME_EXT_ID_RE = Regex("^[a-p]{32}$")
    private val CHROME_STORE_ID_RE = Regex("(?:detail/(?:[^/]+/)?|id=)([a-p]{32})", RegexOption.IGNORE_CASE)
    private val I18N_MSG_RE = Regex("^__MSG_(.+)__$")
    private val USERSCRIPT_META_RE = Regex("^\\s*//\\s*@([\\w-]+)\\s+(.+?)\\s*$")
    private val ALL_URLS_RE = Regex("^https?://.*$", RegexOption.IGNORE_CASE)
    private val SANITIZE_ID_RE = Regex("[^a-zA-Z0-9_-]")

    data class ContentScriptRule(
        val matches: List<String>,
        val excludeMatches: List<String>,
        val jsFiles: List<String>,
        val cssFiles: List<String>,
        val runAt: String, // document_start | document_end | document_idle
        val allFrames: Boolean,
        val world: String = "ISOLATED" // ISOLATED | MAIN
    )

    data class ExtensionMeta(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val manifestVersion: Int,
        val kind: String, // "mv3" | "mv2" | "userscript"
        var enabled: Boolean,
        var pinned: Boolean,
        val iconRelPath: String,
        val popupRelPath: String,
        val permissions: List<String>,
        val contentScripts: List<ContentScriptRule>,
        val pausedHosts: MutableSet<String> = mutableSetOf(),
        val installedAtMs: Long = System.currentTimeMillis(),
        var allowInIncognito: Boolean = false,
        val backgroundScripts: List<String> = emptyList(),
        val backgroundPage: String = "",
        val backgroundModule: Boolean = false,
        val optionsPage: String = ""
    )

    private data class CompiledScript(
        val extId: String,
        val extName: String,
        val extVersion: String,
        val runAt: String,
        val matchRegexes: List<Regex>,
        val excludeRegexes: List<Regex>,
        val cssContents: List<String>,
        val jsContents: List<String>,
        val pausedHosts: Set<String>,
        val allowInIncognito: Boolean = false,
        val allFrames: Boolean = false,
        val world: String = "ISOLATED",
        val compiledPayload: String = ""
    )

    data class ExtLogEntry(
        val tsMs: Long,
        val level: String,
        val source: String,
        val message: String
    )

    @Volatile
    var hasEnabledExtensions: Boolean = false
        private set

    @Volatile
    var extensionRevision: Int = 0
        private set

    val BRIDGE_TOKEN: String = java.util.UUID.randomUUID().toString()

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val flushScheduler = Executors.newSingleThreadScheduledExecutor()
    private val pendingFlushTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val manifestCache = ConcurrentHashMap<String, String>()
    private val localeCache = ConcurrentHashMap<String, String>()
    private val shimCache = ConcurrentHashMap<String, String>()
    private val assetCache = object : android.util.LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val dynamicContentScripts = ConcurrentHashMap<String, MutableList<Pair<String, ContentScriptRule>>>()
    private val dynamicDnrRules = ConcurrentHashMap<String, MutableMap<Int, JSONObject>>()
    private val disabledStaticRulesets = ConcurrentHashMap<String, MutableSet<String>>()
    private val extLogs = ConcurrentHashMap<String, ArrayDeque<ExtLogEntry>>()
    private val lock = Any()
    private lateinit var appContext: Context
    private lateinit var rootDir: File
    private lateinit var storageDir: File
    private lateinit var indexFile: File

    private val extensions = LinkedHashMap<String, ExtensionMeta>()
    private val storageCache = ConcurrentHashMap<String, JSONObject>()

    // O(1) host-indexed compiled script buckets (immutable snapshots swapped atomically)
    @Volatile
    private var globalScripts: List<CompiledScript> = emptyList()

    @Volatile
    private var hostBuckets: Map<String, List<CompiledScript>> = emptyMap()

    fun init(context: Context) {
        synchronized(lock) {
            if (::appContext.isInitialized) return
            appContext = context.applicationContext
            rootDir = File(appContext.filesDir, "aurex_extensions").apply { mkdirs() }
            storageDir = File(appContext.filesDir, "aurex_extensions_storage").apply { mkdirs() }
            indexFile = File(rootDir, "index.json")
            loadIndexLocked()
            rebuildCompiledIndexLocked()
        }
    }

    private fun ensureInit(context: Context) {
        if (!::appContext.isInitialized) init(context)
    }

    fun extensionDir(extId: String): File = File(rootDir, sanitizeId(extId))

    fun listExtensions(context: Context): List<Map<String, Any?>> {
        ensureInit(context)
        synchronized(lock) {
            return extensions.values.map { metaToMap(it) }
        }
    }

    fun getExtension(context: Context, extId: String): ExtensionMeta? {
        ensureInit(context)
        synchronized(lock) { return extensions[extId] }
    }

    fun isInstalled(context: Context, extId: String): Boolean {
        ensureInit(context)
        val clean = extId.trim().lowercase(Locale.US)
        synchronized(lock) { return extensions.containsKey(clean) || extensions.containsKey(extId) }
    }

    fun listEnabledBackgroundIds(context: Context): Set<String> {
        ensureInit(context)
        synchronized(lock) {
            return extensions.values
                .filter { it.enabled && (it.backgroundScripts.isNotEmpty() || it.backgroundPage.isNotEmpty()) }
                .map { it.id }
                .toSet()
        }
    }

    fun serveExtensionAsset(extId: String, relPath: String): WebResourceResponse? {
        val dir = extensionDir(extId)
        val cleanRel = relPath.substringBefore('?').substringBefore('#').removePrefix("/")
        if (cleanRel.isEmpty()) return null
        val ext = cleanRel.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = when (ext) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "application/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "config", "drconf", "txt" -> "text/plain"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "ico" -> "image/x-icon"
            "webp" -> "image/webp"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "wasm" -> "application/wasm"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
        val charset = if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg")) "utf-8" else null
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "public, max-age=3600"
        )
        val cacheKey = "$extId|$cleanRel"
        val cachedBytes = synchronized(assetCache) { assetCache.get(cacheKey) }
        if (cachedBytes != null) {
            return WebResourceResponse(mime, charset, 200, "OK", headers, ByteArrayInputStream(cachedBytes))
        }
        val file = runCatching { File(dir, cleanRel).canonicalFile }.getOrNull() ?: return null
        val rootCanonical = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        if (!file.path.startsWith(rootCanonical.path) || !file.exists() || !file.isFile) return null
        val len = file.length()
        if (len in 1L..(256L * 1024L)) {
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            synchronized(assetCache) { assetCache.put(cacheKey, bytes) }
            return WebResourceResponse(mime, charset, 200, "OK", headers, ByteArrayInputStream(bytes))
        }
        return runCatching {
            WebResourceResponse(mime, charset, 200, "OK", headers, FileInputStream(file))
        }.getOrNull()
    }

    fun appendExtLog(extId: String, level: String, source: String, message: String) {
        if (extId.isBlank()) return
        val q = extLogs.getOrPut(extId) { ArrayDeque(64) }
        synchronized(q) {
            if (q.size >= 60) q.removeFirst()
            q.addLast(ExtLogEntry(System.currentTimeMillis(), level, source, message.take(500)))
        }
    }

    fun getExtLogs(extId: String): List<Map<String, Any?>> {
        val q = extLogs[extId] ?: return emptyList()
        synchronized(q) {
            return q.map { e ->
                mapOf(
                    "tsMs" to e.tsMs,
                    "level" to e.level,
                    "source" to e.source,
                    "message" to e.message
                )
            }
        }
    }

    fun clearExtLogs(extId: String) {
        extLogs[extId]?.let { q -> synchronized(q) { q.clear() } }
    }

    fun reorderExtensions(context: Context, orderedIds: List<String>): Boolean {
        ensureInit(context)
        synchronized(lock) {
            if (orderedIds.isEmpty() || extensions.isEmpty()) return false
            val next = LinkedHashMap<String, ExtensionMeta>(extensions.size)
            for (id in orderedIds) {
                extensions[id]?.let { next[id] = it }
            }
            for ((id, meta) in extensions) {
                if (!next.containsKey(id)) next[id] = meta
            }
            extensions.clear()
            extensions.putAll(next)
            saveIndexLocked()
            return true
        }
    }

    fun clearAllStorage(context: Context, extId: String): Boolean {
        ensureInit(context)
        pendingFlushTasks.remove("$extId|local")?.cancel(false)
        pendingFlushTasks.remove("$extId|sync")?.cancel(false)
        storageCache["$extId|local"] = JSONObject()
        storageCache["$extId|sync"] = JSONObject()
        ioExecutor.execute {
            runCatching { storageFileFor(extId, "local").delete() }
            runCatching { storageFileFor(extId, "sync").delete() }
        }
        AurexExtensionBackgroundHost.notifyStorageChanged(extId, "{}", "local")
        return true
    }

    fun toggleExtension(context: Context, extId: String, enabled: Boolean): Boolean {
        ensureInit(context)
        synchronized(lock) {
            val ext = extensions[extId] ?: return false
            ext.enabled = enabled
            saveIndexLocked()
            rebuildCompiledIndexLocked()
            return true
        }
    }

    fun setAllowInIncognito(context: Context, extId: String, allow: Boolean): Boolean {
        ensureInit(context)
        synchronized(lock) {
            val ext = extensions[extId] ?: return false
            ext.allowInIncognito = allow
            saveIndexLocked()
            rebuildCompiledIndexLocked()
            return true
        }
    }

    fun setPinned(context: Context, extId: String, pinned: Boolean): Boolean {
        ensureInit(context)
        synchronized(lock) {
            val ext = extensions[extId] ?: return false
            ext.pinned = pinned
            saveIndexLocked()
            return true
        }
    }

    fun setSitePaused(context: Context, extId: String, host: String, paused: Boolean): Boolean {
        ensureInit(context)
        val cleanHost = host.trim().lowercase(Locale.US).removePrefix("www.")
        if (cleanHost.isEmpty()) return false
        synchronized(lock) {
            val ext = extensions[extId] ?: return false
            if (paused) ext.pausedHosts.add(cleanHost) else ext.pausedHosts.remove(cleanHost)
            saveIndexLocked()
            rebuildCompiledIndexLocked()
            return true
        }
    }

    fun removeExtension(context: Context, extId: String): Boolean {
        ensureInit(context)
        synchronized(lock) {
            val removed = extensions.remove(extId) ?: return false
            saveIndexLocked()
            rebuildCompiledIndexLocked()
            storageCache.remove(removed.id)
            ioExecutor.execute {
                runCatching { extensionDir(removed.id).deleteRecursively() }
                runCatching { File(storageDir, "${sanitizeId(removed.id)}.json").delete() }
                runCatching { File(storageDir, "${sanitizeId(removed.id)}_sync.json").delete() }
            }
            storageCache.remove("${removed.id}|local")
            storageCache.remove("${removed.id}|sync")
            invalidateAssetCaches(removed.id)
            AurexExtensionBackgroundHost.clearLifecycleState(context, removed.id)
            return true
        }
    }

    // -------------------------------------------------------------------------
    // Cached Manifest & _locales JSON (0ms Popup / Background / Options Boot)
    // -------------------------------------------------------------------------

    fun invalidateAssetCaches(extId: String) {
        manifestCache.remove(extId)
        localeCache.remove("$extId|compact")
        localeCache.remove("$extId|full")
        shimCache.remove(extId)
        synchronized(assetCache) {
            val prefix = "$extId|"
            val keys = assetCache.snapshot().keys.filter { it.startsWith(prefix) }
            for (k in keys) assetCache.remove(k)
        }
    }

    fun registerDynamicContentScripts(context: Context, extId: String, scriptsJson: String) {
        ensureInit(context)
        val arr = runCatching { JSONArray(scriptsJson) }.getOrNull() ?: return
        val list = dynamicContentScripts.getOrPut(extId) { mutableListOf() }
        synchronized(lock) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val sid = o.optString("id", "dyn_${System.currentTimeMillis()}_$i")
                val matches = parseStringArray(o.optJSONArray("matches"))
                val excludes = parseStringArray(o.optJSONArray("excludeMatches"))
                val js = parseStringArray(o.optJSONArray("js")).map { it.removePrefix("/") }
                val css = parseStringArray(o.optJSONArray("css")).map { it.removePrefix("/") }
                val runAt = o.optString("runAt", "document_idle").ifBlank { "document_idle" }
                val allFrames = o.optBoolean("allFrames", false)
                val world = o.optString("world", "ISOLATED").uppercase(Locale.US).let { if (it == "MAIN") "MAIN" else "ISOLATED" }
                if (matches.isNotEmpty() && (js.isNotEmpty() || css.isNotEmpty())) {
                    list.removeAll { it.first == sid }
                    list.add(sid to ContentScriptRule(matches, excludes, js, css, runAt, allFrames, world))
                }
            }
            rebuildCompiledIndexLocked()
        }
    }

    fun unregisterDynamicContentScripts(context: Context, extId: String, idsJson: String?) {
        ensureInit(context)
        synchronized(lock) {
            val list = dynamicContentScripts[extId] ?: return
            if (idsJson.isNullOrBlank() || idsJson == "null") {
                list.clear()
            } else {
                val arr = runCatching { JSONArray(idsJson) }.getOrNull()
                if (arr != null) {
                    val ids = (0 until arr.length()).map { arr.optString(it) }.toSet()
                    list.removeAll { it.first in ids }
                }
            }
            rebuildCompiledIndexLocked()
        }
    }

    fun getDynamicContentScriptsJson(extId: String): String {
        val out = JSONArray()
        synchronized(lock) {
            val list = dynamicContentScripts[extId] ?: return "[]"
            for ((sid, rule) in list) {
                out.put(JSONObject().apply {
                    put("id", sid)
                    put("matches", JSONArray(rule.matches))
                    put("excludeMatches", JSONArray(rule.excludeMatches))
                    put("js", JSONArray(rule.jsFiles))
                    put("css", JSONArray(rule.cssFiles))
                    put("runAt", rule.runAt)
                    put("allFrames", rule.allFrames)
                    put("world", rule.world)
                })
            }
        }
        return out.toString()
    }

    fun updateDynamicDnrRules(context: Context, extId: String, removeIdsJson: String?, addRulesJson: String?) {
        ensureInit(context)
        synchronized(lock) {
            val map = dynamicDnrRules.getOrPut(extId) { linkedMapOf() }
            if (!removeIdsJson.isNullOrBlank()) {
                val rem = runCatching { JSONArray(removeIdsJson) }.getOrNull()
                if (rem != null) {
                    for (i in 0 until rem.length()) map.remove(rem.optInt(i))
                }
            }
            if (!addRulesJson.isNullOrBlank()) {
                val add = runCatching { JSONArray(addRulesJson) }.getOrNull()
                if (add != null) {
                    for (i in 0 until add.length()) {
                        val rule = add.optJSONObject(i) ?: continue
                        val rid = rule.optInt("id", -1)
                        if (rid > 0) map[rid] = rule
                    }
                }
            }
            rebuildCompiledIndexLocked()
        }
    }

    fun getDynamicDnrRulesJson(extId: String): String {
        val out = JSONArray()
        synchronized(lock) {
            dynamicDnrRules[extId]?.values?.forEach { out.put(it) }
        }
        return out.toString()
    }

    fun updateEnabledDnrRulesets(context: Context, extId: String, enableIdsJson: String?, disableIdsJson: String?) {
        ensureInit(context)
        synchronized(lock) {
            val disabled = disabledStaticRulesets.getOrPut(extId) { mutableSetOf() }
            if (!disableIdsJson.isNullOrBlank()) {
                val arr = runCatching { JSONArray(disableIdsJson) }.getOrNull()
                if (arr != null) for (i in 0 until arr.length()) disabled.add(arr.optString(i))
            }
            if (!enableIdsJson.isNullOrBlank()) {
                val arr = runCatching { JSONArray(enableIdsJson) }.getOrNull()
                if (arr != null) for (i in 0 until arr.length()) disabled.remove(arr.optString(i))
            }
            rebuildCompiledIndexLocked()
        }
    }

    fun getEnabledDnrRulesetsJson(extId: String): String {
        val out = JSONArray()
        val disabled = synchronized(lock) { disabledStaticRulesets[extId]?.toSet() ?: emptySet() }
        runCatching {
            val manifest = JSONObject(getCachedManifestJson(extId))
            val resources = manifest.optJSONObject("declarative_net_request")?.optJSONArray("rule_resources") ?: return "[]"
            for (i in 0 until resources.length()) {
                val r = resources.optJSONObject(i) ?: continue
                val id = r.optString("id", "")
                if (id.isNotEmpty() && r.optBoolean("enabled", true) && id !in disabled) {
                    out.put(id)
                }
            }
        }
        return out.toString()
    }

    fun getCachedManifestJson(extId: String): String {
        manifestCache[extId]?.let { return it }
        val file = File(extensionDir(extId), "manifest.json")
        val raw = runCatching {
            if (file.exists() && file.isFile) file.readText(Charsets.UTF_8) else "{}"
        }.getOrDefault("{}")
        manifestCache[extId] = raw
        return raw
    }

    fun getCachedLocaleMessagesJson(extId: String, compact: Boolean = true): String {
        val key = "$extId|${if (compact) "compact" else "full"}"
        localeCache[key]?.let { return it }
        val localesDir = File(extensionDir(extId), "_locales")
        if (!localesDir.exists() || !localesDir.isDirectory) {
            localeCache[key] = "{}"
            return "{}"
        }
        val candidates = listOf("en", "en_US", "en_GB")
        var msgFile: File? = null
        for (loc in candidates) {
            val f = File(File(localesDir, loc), "messages.json")
            if (f.exists() && f.isFile) {
                msgFile = f
                break
            }
        }
        if (msgFile == null) {
            val firstDir = localesDir.listFiles()?.firstOrNull { it.isDirectory }
            val f = firstDir?.let { File(it, "messages.json") }
            if (f != null && f.exists() && f.isFile) msgFile = f
        }
        val res = runCatching {
            val raw = msgFile?.readText(Charsets.UTF_8) ?: return@runCatching "{}"
            if (!compact) return@runCatching raw
            val parsed = JSONObject(raw)
            val out = JSONObject()
            val keys = parsed.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val msg = parsed.optJSONObject(k)?.optString("message", "") ?: ""
                if (msg.isNotEmpty()) out.put(k, msg)
            }
            out.toString()
        }.getOrDefault("{}")
        localeCache[key] = res
        return res
    }

    // -------------------------------------------------------------------------
    // Persistent chrome.storage.local / chrome.storage.sync / GM_* Store
    // (250ms Coalesced Disk Flush + Separate local & sync Areas)
    // -------------------------------------------------------------------------

    private fun normArea(area: String): String = if (area.equals("sync", ignoreCase = true)) "sync" else "local"

    private fun storageFileFor(extId: String, area: String): File {
        val safe = sanitizeId(extId)
        val suffix = if (normArea(area) == "sync") "_sync" else ""
        return File(storageDir, "${safe}${suffix}.json")
    }

    private fun loadStorageObj(extId: String, area: String = "local"): JSONObject {
        val a = normArea(area)
        val key = "$extId|$a"
        storageCache[key]?.let { return it }
        val file = storageFileFor(extId, a)
        val obj = runCatching {
            if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()
        }.getOrElse { JSONObject() }
        storageCache[key] = obj
        return obj
    }

    private fun schedulePersistStorage(extId: String, area: String, obj: JSONObject) {
        val a = normArea(area)
        val key = "$extId|$a"
        pendingFlushTasks.remove(key)?.cancel(false)
        val future = flushScheduler.schedule({
            pendingFlushTasks.remove(key)
            val snap = synchronized(obj) { obj.toString() }
            runCatching {
                val file = storageFileFor(extId, a)
                file.parentFile?.mkdirs()
                file.writeText(snap, Charsets.UTF_8)
            }
        }, 250L, TimeUnit.MILLISECONDS)
        pendingFlushTasks[key] = future
    }

    fun flushAllStorageSync() {
        val pendingKeys = pendingFlushTasks.keys.toList()
        for (key in pendingKeys) {
            pendingFlushTasks.remove(key)?.cancel(false)
            val obj = storageCache[key] ?: continue
            val parts = key.split('|', limit = 2)
            if (parts.size != 2) continue
            val snap = synchronized(obj) { obj.toString() }
            runCatching {
                val file = storageFileFor(parts[0], parts[1])
                file.parentFile?.mkdirs()
                file.writeText(snap, Charsets.UTF_8)
            }
        }
    }

    fun storageGetJson(context: Context, extId: String, keysJson: String?, area: String = "local"): String {
        ensureInit(context)
        val store = loadStorageObj(extId, area)
        synchronized(store) {
            if (keysJson.isNullOrBlank() || keysJson == "null") {
                return store.toString()
            }
            val out = JSONObject()
            val trimmed = keysJson.trim()
            when {
                trimmed.startsWith("[") -> {
                    val arr = runCatching { JSONArray(trimmed) }.getOrNull()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val k = arr.optString(i)
                            if (k.isNotEmpty() && store.has(k)) out.put(k, store.opt(k))
                        }
                    }
                }
                trimmed.startsWith("{") -> {
                    val defaults = runCatching { JSONObject(trimmed) }.getOrNull()
                    if (defaults != null) {
                        val it = defaults.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            out.put(k, if (store.has(k)) store.opt(k) else defaults.opt(k))
                        }
                    }
                }
                else -> {
                    val k = trimmed.trim('"')
                    if (k.isNotEmpty() && store.has(k)) out.put(k, store.opt(k))
                }
            }
            return out.toString()
        }
    }

    fun storageSetJson(context: Context, extId: String, itemsJson: String, area: String = "local"): Boolean {
        ensureInit(context)
        val a = normArea(area)
        val incoming = runCatching { JSONObject(itemsJson) }.getOrNull() ?: return false
        val changes = JSONObject()
        val store = loadStorageObj(extId, a)
        synchronized(store) {
            val it = incoming.keys()
            while (it.hasNext()) {
                val k = it.next()
                val oldVal = if (store.has(k)) store.opt(k) else null
                val newVal = incoming.opt(k)
                store.put(k, newVal)
                changes.put(k, JSONObject().apply {
                    if (oldVal != null) put("oldValue", oldVal)
                    put("newValue", newVal)
                })
            }
            schedulePersistStorage(extId, a, store)
        }
        if (changes.length() > 0) {
            AurexExtensionBackgroundHost.notifyStorageChanged(extId, changes.toString(), a)
        }
        return true
    }

    fun storageRemoveJson(context: Context, extId: String, keysJson: String, area: String = "local"): Boolean {
        ensureInit(context)
        val a = normArea(area)
        val store = loadStorageObj(extId, a)
        synchronized(store) {
            val trimmed = keysJson.trim()
            if (trimmed.startsWith("[")) {
                val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return false
                for (i in 0 until arr.length()) {
                    store.remove(arr.optString(i))
                }
            } else {
                store.remove(trimmed.trim('"'))
            }
            schedulePersistStorage(extId, a, store)
        }
        return true
    }

    fun storageClear(context: Context, extId: String, area: String = "local"): Boolean {
        ensureInit(context)
        val a = normArea(area)
        val empty = JSONObject()
        storageCache["$extId|$a"] = empty
        schedulePersistStorage(extId, a, empty)
        return true
    }

    // -------------------------------------------------------------------------
    // O(1) Host-Indexed Content Script & CSS Injection
    // -------------------------------------------------------------------------

    /**
     * Builds a single combined JS payload for all global `document_start` scripts
     * (e.g. Dark Reader) so WebViewCompat.addDocumentStartJavaScript can run them
     * before first paint with zero white flash.
     */
    fun buildGlobalDocumentStartScript(incognito: Boolean = false): String? {
        if (!hasEnabledExtensions) return null
        val globals = globalScripts
        val sb = StringBuilder()
        var any = false
        for (c in globals) {
            if (c.runAt != "document_start") continue
            if (incognito && !c.allowInIncognito) continue
            val pausedJson = JSONArray(c.pausedHosts.toList()).toString()
            sb.append("(function(){try{")
            sb.append("var __h=(location.hostname||'').toLowerCase().replace(/^www\\./,'');")
            sb.append("if(!/^https?:$/.test(location.protocol)||__h==='aurex-ext.local')return;")
            sb.append("var __p=$pausedJson;if(__p.indexOf(__h)>=0)return;\n")
            sb.append(c.compiledPayload)
            sb.append("}catch(__e){}})();\n")
            any = true
        }
        return if (any) sb.toString() else null
    }

    fun buildInjectionScript(
        url: String,
        runAt: String,
        incognito: Boolean = false,
        skipGlobalDocStart: Boolean = false
    ): String? {
        if (!hasEnabledExtensions) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.US) }.getOrNull() ?: return null
        if (host.isEmpty()) return null

        val candidates = ArrayList<CompiledScript>(4)
        // 1. Global scripts (<all_urls>, *://*/*)
        if (!(skipGlobalDocStart && runAt == "document_start")) {
            val globals = globalScripts
            for (s in globals) {
                if (s.runAt == runAt) candidates.add(s)
            }
        }
        // 2. O(1) exact host & parent domain bucket lookups
        val buckets = hostBuckets
        if (buckets.isNotEmpty()) {
            var h = host
            var hops = 0
            while (h.isNotEmpty() && hops < 5) {
                buckets[h]?.forEach { s ->
                    if (s.runAt == runAt) candidates.add(s)
                }
                val dot = h.indexOf('.')
                if (dot < 0 || dot >= h.length - 1) break
                h = h.substring(dot + 1)
                hops++
            }
        }
        if (candidates.isEmpty()) return null

        val cleanHost = host.removePrefix("www.")
        val sb = StringBuilder()
        var injectedAny = false
        for (c in candidates) {
            if (incognito && !c.allowInIncognito) continue
            if (c.pausedHosts.contains(cleanHost)) continue
            if (!matchesAny(url, c.matchRegexes)) continue
            if (c.excludeRegexes.isNotEmpty() && matchesAny(url, c.excludeRegexes)) continue
            appendCompiledScript(sb, c)
            injectedAny = true
        }
        return if (injectedAny) sb.toString() else null
    }

    /**
     * Manual 1-tap script execution triggered from the Extension Popup ("Run Script Now").
     */
    fun buildManualRunScript(context: Context, extId: String): String? {
        ensureInit(context)
        val meta = getExtension(context, extId) ?: return null
        val dir = extensionDir(meta.id)
        val sb = StringBuilder()
        var hasAny = false
        for (rule in meta.contentScripts) {
            val css = rule.cssFiles.mapNotNull { readTextSafe(File(dir, it)) }
            val js = rule.jsFiles.mapNotNull { readTextSafe(File(dir, it)) }
            if (css.isEmpty() && js.isEmpty()) continue
            val compiled = CompiledScript(
                extId = meta.id,
                extName = meta.name,
                extVersion = meta.version,
                runAt = rule.runAt,
                matchRegexes = emptyList(),
                excludeRegexes = emptyList(),
                cssContents = css,
                jsContents = js,
                pausedHosts = emptySet()
            )
            appendCompiledScript(sb, compiled)
            hasAny = true
        }
        return if (hasAny) sb.toString() else null
    }

    private fun compileScriptPayload(
        extId: String,
        extName: String,
        extVersion: String,
        cssContents: List<String>,
        jsContents: List<String>,
        allFrames: Boolean = false,
        world: String = "ISOLATED"
    ): String {
        val qId = JSONObject.quote(extId)
        val qName = JSONObject.quote(extName)
        val qVer = JSONObject.quote(extVersion)
        val sb = StringBuilder()
        sb.append("(function(){try{\n")
        if (!allFrames) {
            sb.append("if(window.top!==window.self)return;\n")
        }
        for ((idx, css) in cssContents.withIndex()) {
            val styleId = JSONObject.quote("__ax_ext_css_${extId}_$idx")
            val qCss = JSONObject.quote(css)
            sb.append(
                "var sid=$styleId;if(!document.getElementById(sid)){var st=document.createElement('style');st.id=sid;st.textContent=$qCss;(document.head||document.documentElement).appendChild(st);}\n"
            )
        }
        if (jsContents.isNotEmpty()) {
            if (world != "MAIN") {
                sb.append(buildContentShimJs(extId, qId, qName, qVer))
            }
            for (js in jsContents) {
                sb.append("try{\n").append(js).append("\n}catch(__axErr){console.warn('[AurexExt:$qId]',__axErr);}\n")
            }
        }
        sb.append("}catch(__e){}})();\n")
        return sb.toString()
    }

    private fun appendCompiledScript(sb: StringBuilder, c: CompiledScript) {
        if (c.compiledPayload.isNotEmpty()) {
            sb.append(c.compiledPayload)
        } else {
            sb.append(compileScriptPayload(c.extId, c.extName, c.extVersion, c.cssContents, c.jsContents, c.allFrames, c.world))
        }
    }

    fun buildContentShimForExt(extId: String): String {
        shimCache[extId]?.let { return it }
        val meta = synchronized(lock) { extensions[extId] }
        val qId = JSONObject.quote(extId)
        val qName = JSONObject.quote(meta?.name ?: "Extension")
        val qVer = JSONObject.quote(meta?.version ?: "1.0")
        val built = buildContentShimJs(extId, qId, qName, qVer)
        shimCache[extId] = built
        return built
    }

    private fun buildContentShimJs(extId: String, qId: String, qName: String, qVer: String): String {
        val manifestRaw = getCachedManifestJson(extId).takeIf { it.trimStart().startsWith("{") } ?: "{}"
        val i18nRaw = getCachedLocaleMessagesJson(extId, compact = true).takeIf { it.trimStart().startsWith("{") } ?: "{}"
        val qTok = JSONObject.quote(BRIDGE_TOKEN)
        return """
var __axExtId=$qId;
var __axTok=$qTok;
var __axB=window.AurexExtBridge||null;
function __axStoreArea(area){
 return {
  get:function(keys,cb){
   var p=new Promise(function(resolve){
    try{
     var kJson=keys==null?'null':JSON.stringify(keys);
     var raw=__axB&&__axB.storageGetArea?__axB.storageGetArea(__axTok,__axExtId,area,kJson):(__axB&&__axB.storageGet?__axB.storageGet(__axTok,__axExtId,kJson):'{}');
     var obj=JSON.parse(raw||'{}');
     if(typeof cb==='function')try{cb(obj);}catch(e){}
     resolve(obj);
    }catch(e){if(typeof cb==='function')try{cb({});}catch(e2){}resolve({});}
   });
   return p;
  },
  set:function(items,cb){
   var p=new Promise(function(resolve){
    try{
     var s=JSON.stringify(items||{});
     if(__axB&&__axB.storageSetArea)__axB.storageSetArea(__axTok,__axExtId,area,s);
     else if(__axB&&__axB.storageSet)__axB.storageSet(__axTok,__axExtId,s);
    }catch(e){}
    if(typeof cb==='function')try{cb();}catch(e){}
    resolve();
   });
   return p;
  },
  remove:function(keys,cb){
   var p=new Promise(function(resolve){
    try{
     var s=JSON.stringify(keys);
     if(__axB&&__axB.storageRemoveArea)__axB.storageRemoveArea(__axTok,__axExtId,area,s);
     else if(__axB&&__axB.storageRemove)__axB.storageRemove(__axTok,__axExtId,s);
    }catch(e){}
    if(typeof cb==='function')try{cb();}catch(e){}
    resolve();
   });
   return p;
  },
  clear:function(cb){
   var p=new Promise(function(resolve){
    try{
     if(__axB&&__axB.storageClearArea)__axB.storageClearArea(__axTok,__axExtId,area);
     else if(__axB&&__axB.storageClear)__axB.storageClear(__axTok,__axExtId);
    }catch(e){}
    if(typeof cb==='function')try{cb();}catch(e){}
    resolve();
   });
   return p;
  }
 };
}
var __axSessionMem={};
var __axSessionStore={
 get:function(keys,cb){
  var out={};
  if(keys==null){out=Object.assign({},__axSessionMem);}
  else if(typeof keys==='string'){if(keys in __axSessionMem)out[keys]=__axSessionMem[keys];}
  else if(Array.isArray(keys)){keys.forEach(function(k){if(k in __axSessionMem)out[k]=__axSessionMem[k];});}
  else if(typeof keys==='object'){Object.keys(keys).forEach(function(k){out[k]=(k in __axSessionMem)?__axSessionMem[k]:keys[k];});}
  if(typeof cb==='function')try{cb(out);}catch(e){}
  return Promise.resolve(out);
 },
 set:function(items,cb){
  if(items&&typeof items==='object')Object.keys(items).forEach(function(k){__axSessionMem[k]=items[k];});
  if(typeof cb==='function')try{cb();}catch(e){}
  return Promise.resolve();
 },
 remove:function(keys,cb){
  (Array.isArray(keys)?keys:[keys]).forEach(function(k){delete __axSessionMem[k];});
  if(typeof cb==='function')try{cb();}catch(e){}
  return Promise.resolve();
 },
 clear:function(cb){
  __axSessionMem={};
  if(typeof cb==='function')try{cb();}catch(e){}
  return Promise.resolve();
 }
};
var __axMsgListeners=window.__axExtMsgListeners||(window.__axExtMsgListeners={});
var __axMyListeners=__axMsgListeners[__axExtId]||(__axMsgListeners[__axExtId]=[]);
var __axConnListeners=window.__axExtConnectListeners||(window.__axExtConnectListeners={});
var __axMyConnListeners=__axConnListeners[__axExtId]||(__axConnListeners[__axExtId]=[]);
var __axRtPending=window.__axRtPending||(window.__axRtPending={});
var __axPorts=window.__axPagePorts||(window.__axPagePorts={});
var __axCsSeq=1;
if(!window.__axDeliverRuntimeReply){
 window.__axDeliverRuntimeReply=function(reqId,payload){
  var fn=__axRtPending[reqId];
  if(fn){
   delete __axRtPending[reqId];
   var v=undefined;
   if(payload&&payload!=='undefined'){try{v=typeof payload==='string'?JSON.parse(payload):payload;}catch(e){v=payload;}}
   try{fn(v);}catch(e){}
  }
 };
}
if(!window.__axDeliverPortMsg){
 window.__axDeliverPortMsg=function(portId,msg){
  var p=__axPorts[portId];
  if(p&&p.__axEmitMsg){
   var data=msg;
   if(typeof msg==='string'){try{data=JSON.parse(msg);}catch(e){data=msg;}}
   try{p.__axEmitMsg(data);}catch(e){}
  }
 };
}
if(!window.__axDeliverPortDisconnect){
 window.__axDeliverPortDisconnect=function(portId){
  var p=__axPorts[portId];
  if(p&&p.__axEmitDisc){delete __axPorts[portId];try{p.__axEmitDisc();}catch(e){}}
 };
}
if(!window.__axDeliverTabPortConnect){
 window.__axDeliverTabPortConnect=function(extId,portId,portName){
  try{
   var ls=(window.__axExtConnectListeners&&window.__axExtConnectListeners[extId])||[];
   var mls=[],dls=[];
   var port={
    name:portName||'',
    sender:{id:extId},
    onMessage:{addListener:function(fn){if(typeof fn==='function')mls.push(fn);},removeListener:function(fn){var i=mls.indexOf(fn);if(i>=0)mls.splice(i,1);}},
    onDisconnect:{addListener:function(fn){if(typeof fn==='function')dls.push(fn);},removeListener:function(fn){var i=dls.indexOf(fn);if(i>=0)dls.splice(i,1);}},
    postMessage:function(msg){
     try{
      var s=JSON.stringify(msg==null?null:msg);
      var b=window.AurexExt;
      if(b&&b.portPostMessage)b.portPostMessage(portId,s);
      else if(b&&b.sendRuntimeMessage)b.sendRuntimeMessage(extId,s);
     }catch(e){}
    },
    disconnect:function(){
     delete __axPorts[portId];
     try{var b=window.AurexExt;if(b&&b.portDisconnect)b.portDisconnect(portId);}catch(e){}
     dls.slice().forEach(function(fn){try{fn(port);}catch(e){}});
    },
    __axEmitMsg:function(m){mls.slice().forEach(function(fn){try{fn(m,port);}catch(e){}});},
    __axEmitDisc:function(){dls.slice().forEach(function(fn){try{fn(port);}catch(e){}});}
   };
   __axPorts[portId]=port;
   ls.slice().forEach(function(fn){try{fn(port);}catch(e){}});
  }catch(e){}
 };
}
var __axManifest=null;
try{__axManifest=$manifestRaw;}catch(e){__axManifest={name:$qName,version:$qVer,manifest_version:3};}
var __axI18n={};
try{__axI18n=$i18nRaw;}catch(e){__axI18n={};}
var __axStMap=window.__axExtStorageListeners||(window.__axExtStorageListeners={});
var __axMyStListeners=__axStMap[__axExtId]||(__axStMap[__axExtId]=[]);
if(!window.__axExtStorageChanged){
 window.__axExtStorageChanged=function(id,changesJson,areaName){
  try{
   var ls=__axStMap[id]||[];
   var ch=typeof changesJson==='string'?JSON.parse(changesJson||'{}'):(changesJson||{});
   var area=areaName||'local';
   ls.slice().forEach(function(fn){try{fn(ch,area);}catch(e){}});
  }catch(e){}
 };
}
var chrome={
 runtime:{
  id:__axExtId,
  lastError:null,
  getURL:function(p){return 'https://aurex-ext.local/'+__axExtId+'/'+String(p||'').replace(/^\/+/,'');},
  getManifest:function(){return __axManifest||{name:$qName,version:$qVer,manifest_version:3};},
  onMessage:{
   addListener:function(fn){if(typeof fn==='function'&&__axMyListeners.indexOf(fn)<0)__axMyListeners.push(fn);},
   removeListener:function(fn){var i=__axMyListeners.indexOf(fn);if(i>=0)__axMyListeners.splice(i,1);},
   hasListener:function(fn){return __axMyListeners.indexOf(fn)>=0;}
  },
  onConnect:{
   addListener:function(fn){if(typeof fn==='function'&&__axMyConnListeners.indexOf(fn)<0)__axMyConnListeners.push(fn);},
   removeListener:function(fn){var i=__axMyConnListeners.indexOf(fn);if(i>=0)__axMyConnListeners.splice(i,1);},
   hasListener:function(fn){return __axMyConnListeners.indexOf(fn)>=0;}
  },
  sendMessage:function(extIdOrMsg,msgOrOpts,optsOrCb,maybeCb){
   var msg=(typeof extIdOrMsg==='string'&&arguments.length>=2)?msgOrOpts:extIdOrMsg;
   var cb=typeof maybeCb==='function'?maybeCb:(typeof optsOrCb==='function'?optsOrCb:(typeof msgOrOpts==='function'?msgOrOpts:null));
   return new Promise(function(resolve){
    if(__axB&&__axB.sendRuntimeMessageAsync){
     var rid='cs_'+(__axCsSeq++)+'_'+Date.now();
     __axRtPending[rid]=function(val){
      if(typeof cb==='function')try{cb(val);}catch(e){}
      resolve(val);
     };
     try{__axB.sendRuntimeMessageAsync(__axTok,__axExtId,rid,JSON.stringify(msg==null?null:msg));}catch(e){
      delete __axRtPending[rid];
      if(typeof cb==='function')try{cb(undefined);}catch(e2){}
      resolve(undefined);
     }
     setTimeout(function(){
      if(__axRtPending[rid]){
       delete __axRtPending[rid];
       if(typeof cb==='function')try{cb(undefined);}catch(e){}
       resolve(undefined);
      }
     },2500);
    } else {
     try{if(__axB&&__axB.sendRuntimeMessage)__axB.sendRuntimeMessage(__axTok,__axExtId,JSON.stringify(msg==null?null:msg));}catch(e){}
     if(typeof cb==='function')try{cb(undefined);}catch(e){}
     resolve(undefined);
    }
   });
  },
  connect:function(info){
   var pname=(info&&info.name)||'content';
   var pid='cp_'+(__axCsSeq++)+'_'+Date.now();
   var ls=[],dls=[];
   var port={
    name:pname,
    onMessage:{addListener:function(fn){if(typeof fn==='function')ls.push(fn);},removeListener:function(fn){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);}},
    onDisconnect:{addListener:function(fn){if(typeof fn==='function')dls.push(fn);},removeListener:function(fn){var i=dls.indexOf(fn);if(i>=0)dls.splice(i,1);}},
    postMessage:function(msg){
     try{
      var s=JSON.stringify(msg==null?null:msg);
      if(__axB&&__axB.portPostMessage)__axB.portPostMessage(__axTok,pid,s);
      else if(__axB&&__axB.sendRuntimeMessage)__axB.sendRuntimeMessage(__axTok,__axExtId,s);
     }catch(e){}
    },
    disconnect:function(){
     delete __axPorts[pid];
     try{if(__axB&&__axB.portDisconnect)__axB.portDisconnect(__axTok,pid);}catch(e){}
     dls.slice().forEach(function(fn){try{fn(port);}catch(e){}});
    },
    __axEmitMsg:function(m){ls.slice().forEach(function(fn){try{fn(m,port);}catch(e){}});},
    __axEmitDisc:function(){dls.slice().forEach(function(fn){try{fn(port);}catch(e){}});}
   };
   __axPorts[pid]=port;
   try{if(__axB&&__axB.portOpen)__axB.portOpen(__axTok,__axExtId,pid,pname);}catch(e){}
   return port;
  }
 },
 storage:{
  local:__axStoreArea('local'),
  sync:__axStoreArea('sync'),
  session:__axSessionStore,
  onChanged:{
   addListener:function(fn){if(typeof fn==='function'&&__axMyStListeners.indexOf(fn)<0)__axMyStListeners.push(fn);},
   removeListener:function(fn){var i=__axMyStListeners.indexOf(fn);if(i>=0)__axMyStListeners.splice(i,1);},
   hasListener:function(fn){return __axMyStListeners.indexOf(fn)>=0;}
  }
 },
 i18n:{
  getMessage:function(name,subs){
   var v=__axI18n&&__axI18n[name];
   if(!v)return String(name||'');
   if(subs!=null){
    var arr=Array.isArray(subs)?subs:[subs];
    for(var i=0;i<arr.length;i++)v=v.replace(new RegExp('\\$'+(i+1),'g'),String(arr[i]));
   }
   return v;
  },
  getUILanguage:function(){return navigator.language||'en-US';},
  getAcceptLanguages:function(cb){var l=['en-US','en'];if(typeof cb==='function')try{cb(l);}catch(e){}return Promise.resolve(l);}
 }
};
var browser=chrome;
function GM_addStyle(css){var s=document.createElement('style');s.textContent=String(css||'');(document.head||document.documentElement).appendChild(s);return s;}
function GM_getValue(k,def){try{var raw=__axB&&__axB.storageGet?__axB.storageGet(__axTok,__axExtId,JSON.stringify([String(k)])):'{}';var o=JSON.parse(raw||'{}');return (k in o)?o[k]:def;}catch(e){return def;}}
function GM_setValue(k,v){try{var o={};o[String(k)]=v;if(__axB&&__axB.storageSet)__axB.storageSet(__axTok,__axExtId,JSON.stringify(o));}catch(e){}}
function GM_deleteValue(k){try{if(__axB&&__axB.storageRemove)__axB.storageRemove(__axTok,__axExtId,JSON.stringify([String(k)]));}catch(e){}}
function GM_openInTab(u){try{if(__axB&&__axB.openTab)__axB.openTab(__axTok,String(u||''));}catch(e){}}
var GM_info={script:{name:$qName,version:$qVer},scriptHandler:'Aurex Extensions',version:'1.0'};
"""
    }

    // -------------------------------------------------------------------------
    // Installers: Chrome Web Store, .crx (CRX2/CRX3), .zip, .user.js
    // -------------------------------------------------------------------------

    fun installFromChromeWebStore(context: Context, input: String): Map<String, Any?> {
        ensureInit(context)
        val extId = extractChromeExtensionId(input)
            ?: return mapOf("ok" to false, "error" to "Invalid Chrome Web Store URL or 32-character Extension ID")

        val webViewVer = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                WebView.getCurrentWebViewPackage()?.versionName
            } else null
        }.getOrNull()?.takeIf { it.contains('.') }

        val versionsToTry = listOfNotNull(webViewVer, "136.0.0.0", "134.0.6998.165").distinct()
        val osTargets = listOf(
            "os=linux&arch=x64&os_arch=x86_64&nacl_arch=x86-64&prod=chromecrx",
            "os=win&arch=x64&os_arch=x86_64&nacl_arch=x86-64&prod=chromecrx",
            "os=linux&arch=x64&os_arch=x86_64&nacl_arch=x86-64&prod=chromiumcrx"
        )

        var lastErr = "Chrome Web Store returned empty package for $extId"
        for (osParams in osTargets) {
            for (ver in versionsToTry) {
                val crxUrl = "https://clients2.google.com/service/update2/crx" +
                    "?response=redirect&$osParams" +
                    "&prodchannel=unknown&prodversion=$ver" +
                    "&acceptformat=crx2,crx3" +
                    "&x=id%3D$extId%26installsource%3Dondemand%26uc"
                val attempt = runCatching {
                    val bytes = downloadBytesFollowingRedirects(crxUrl, maxBytes = 40 * 1024 * 1024)
                    if (bytes.size >= 32) bytes else null
                }
                val bytes = attempt.getOrNull()
                if (bytes != null && bytes.size >= 32) {
                    return installFromBytes(context, bytes, "$extId.crx", forcedId = extId)
                }
                attempt.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }?.let { lastErr = it }
            }
        }
        return mapOf("ok" to false, "error" to lastErr)
    }

    fun installFromCrxUrl(context: Context, crxUrl: String, fileName: String? = null, forcedId: String? = null): Map<String, Any?> {
        ensureInit(context)
        return runCatching {
            val bytes = downloadBytesFollowingRedirects(crxUrl, maxBytes = 40 * 1024 * 1024)
            if (bytes.size < 32) {
                return mapOf("ok" to false, "error" to "Downloaded extension file is empty")
            }
            val name = fileName?.takeIf { it.isNotBlank() } ?: "extension.crx"
            installFromBytes(context, bytes, name, forcedId = forcedId)
        }.getOrElse { err ->
            mapOf("ok" to false, "error" to (err.message ?: "CRX download failed"))
        }
    }

    fun updateStoreExtension(context: Context, extId: String): Map<String, Any?> {
        ensureInit(context)
        if (!CHROME_EXT_ID_RE.matches(extId)) {
            return mapOf("ok" to false, "error" to "Not a Chrome Web Store extension")
        }
        val oldVer = getExtension(context, extId)?.version.orEmpty()
        val res = installFromChromeWebStore(context, extId)
        if (res["ok"] == true) {
            val newVer = getExtension(context, extId)?.version.orEmpty()
            return mapOf("ok" to true, "updated" to (newVer != oldVer), "version" to newVer)
        }
        return res
    }

    fun updateAllStoreExtensions(context: Context): Map<String, Any?> {
        ensureInit(context)
        val storeIds = synchronized(lock) {
            extensions.values.filter { CHROME_EXT_ID_RE.matches(it.id) }.map { it.id to it.version }
        }
        if (storeIds.isEmpty()) return mapOf("ok" to true, "checked" to 0, "updated" to 0)
        val pool = Executors.newFixedThreadPool(minOf(3, storeIds.size))
        return try {
            val futures = storeIds.map { (id, oldVer) ->
                pool.submit<Boolean> {
                    val res = installFromChromeWebStore(context, id)
                    if (res["ok"] == true) {
                        val newMeta = getExtension(context, id)
                        newMeta != null && newMeta.version != oldVer
                    } else false
                }
            }
            var updated = 0
            for (f in futures) {
                if (runCatching { f.get(45, TimeUnit.SECONDS) }.getOrDefault(false)) updated++
            }
            mapOf("ok" to true, "checked" to storeIds.size, "updated" to updated)
        } finally {
            pool.shutdownNow()
        }
    }

    fun installFromUri(context: Context, uri: Uri, displayName: String?): Map<String, Any?> {
        ensureInit(context)
        return runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { readAllBytesCapped(it, 40 * 1024 * 1024) }
                ?: return mapOf("ok" to false, "error" to "Could not read selected file")
            val name = displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "extension.zip"
            installFromBytes(context, bytes, name, forcedId = null)
        }.getOrElse { err ->
            mapOf("ok" to false, "error" to (err.message ?: "Install failed"))
        }
    }

    fun installFromBytes(
        context: Context,
        bytes: ByteArray,
        fileName: String,
        forcedId: String? = null
    ): Map<String, Any?> {
        ensureInit(context)
        val lower = fileName.lowercase(Locale.US)
        if (lower.endsWith(".user.js") || lower.endsWith(".js")) {
            val text = String(bytes, Charsets.UTF_8)
            return installUserscript(context, text, fileName)
        }

        val zipBytes = stripCrxHeaderIfPresent(bytes)
            ?: return mapOf("ok" to false, "error" to "Unsupported or corrupted CRX/ZIP archive")

        val tempDir = File(rootDir, "_tmp_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            unzipSafe(zipBytes, tempDir)
            val manifestFile = findManifestFile(tempDir)
                ?: return mapOf("ok" to false, "error" to "No manifest.json found inside package")
            val contentRoot = manifestFile.parentFile ?: tempDir
            val rawManifestText = manifestFile.readText(Charsets.UTF_8)
            val rustSummary = if (AurexRustCore.isAvailable) {
                runCatching {
                    AurexRustCore.parseManifestSummaryJson(rawManifestText)
                        .takeIf { it.startsWith("{") }
                        ?.let { JSONObject(it) }
                }.getOrNull()
            } else null
            val manifestJson = JSONObject(rawManifestText)

            val rawName = resolveLocalizedName(
                contentRoot,
                rustSummary?.optString("name")?.takeIf { it.isNotBlank() } ?: manifestJson.optString("name", "Extension")
            )
            val version = rustSummary?.optString("version")?.takeIf { it.isNotBlank() } ?: manifestJson.optString("version", "1.0.0")
            val desc = resolveLocalizedName(
                contentRoot,
                rustSummary?.optString("description")?.takeIf { it.isNotBlank() } ?: manifestJson.optString("description", "")
            )
            val mv = rustSummary?.optInt("manifest_version", 0)?.takeIf { it > 0 } ?: manifestJson.optInt("manifest_version", 3)

            val extId = forcedId?.takeIf { it.isNotBlank() }
                ?: sha256Hex("${rawName}_${manifestJson.optString("key", version)}").take(24)

            val targetDir = extensionDir(extId)
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.mkdirs()
            contentRoot.copyRecursively(targetDir, overwrite = true)

            val iconRel = pickBestIconPath(manifestJson, targetDir)
            val popupRel = pickPopupPath(manifestJson, targetDir)
            val perms = parseStringArray(manifestJson.optJSONArray("permissions")) +
                parseStringArray(manifestJson.optJSONArray("host_permissions"))
            val scripts = parseContentScripts(manifestJson.optJSONArray("content_scripts"))
            val bgObj = manifestJson.optJSONObject("background")
            val bgSw = bgObj?.optString("service_worker", "")?.trim()?.removePrefix("/").orEmpty()
            val bgScripts = if (bgSw.isNotEmpty()) listOf(bgSw) else parseStringArray(bgObj?.optJSONArray("scripts")).map { it.removePrefix("/") }
            val bgPage = bgObj?.optString("page", "")?.trim()?.removePrefix("/").orEmpty()
            val bgModule = bgObj?.optString("type", "")?.equals("module", ignoreCase = true) == true
            val optPage = (manifestJson.optJSONObject("options_ui")?.optString("page", "")
                ?.takeIf { it.isNotBlank() }
                ?: manifestJson.optString("options_page", ""))
                .trim().removePrefix("/")
            val validOptPage = if (optPage.isNotEmpty() && File(targetDir, optPage).exists()) optPage else ""
            val (prev, autoPin) = synchronized(lock) {
                extensions[extId] to (extensions.values.count { it.pinned } < 5)
            }

            val meta = ExtensionMeta(
                id = extId,
                name = rawName.ifBlank { "Extension" },
                version = version.ifBlank { "1.0" },
                description = desc,
                manifestVersion = mv,
                kind = if (mv >= 3) "mv3" else "mv2",
                enabled = prev?.enabled ?: true,
                pinned = prev?.pinned ?: autoPin,
                iconRelPath = iconRel,
                popupRelPath = popupRel,
                permissions = perms.distinct(),
                contentScripts = scripts,
                pausedHosts = prev?.pausedHosts ?: mutableSetOf(),
                allowInIncognito = prev?.allowInIncognito ?: false,
                backgroundScripts = bgScripts,
                backgroundPage = bgPage,
                backgroundModule = bgModule,
                optionsPage = validOptPage
            )

            invalidateAssetCaches(meta.id)
            synchronized(lock) {
                extensions[meta.id] = meta
                saveIndexLocked()
                rebuildCompiledIndexLocked()
            }
            mapOf("ok" to true, "extension" to metaToMap(meta))
        } catch (e: Exception) {
            mapOf("ok" to false, "error" to (e.message ?: "Failed to unpack extension"))
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun installUserscript(context: Context, source: String, fileName: String): Map<String, Any?> {
        if (source.isBlank()) return mapOf("ok" to false, "error" to "Empty userscript file")
        val header = parseUserscriptHeader(source)
        val name = header["name"]?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: fileName.removeSuffix(".user.js").removeSuffix(".js").ifBlank { "Userscript" }
        val version = header["version"]?.firstOrNull()?.ifBlank { "1.0" } ?: "1.0"
        val desc = header["description"]?.firstOrNull().orEmpty()
        val matches = ((header["match"] ?: emptyList()) + (header["include"] ?: emptyList()))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("<all_urls>") }
        val excludes = (header["exclude"] ?: emptyList()).map { it.trim() }.filter { it.isNotEmpty() }
        val runAtRaw = header["run-at"]?.firstOrNull()?.lowercase(Locale.US) ?: "document-end"
        val runAt = when {
            runAtRaw.contains("start") -> "document_start"
            runAtRaw.contains("idle") -> "document_idle"
            else -> "document_end"
        }

        val extId = "us_" + sha256Hex(name.lowercase(Locale.US)).take(20)
        val targetDir = extensionDir(extId)
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        File(targetDir, "userscript.js").writeText(source, Charsets.UTF_8)

        val autoPin = synchronized(lock) { extensions.values.count { it.pinned } < 5 }
        val meta = ExtensionMeta(
            id = extId,
            name = name,
            version = version,
            description = desc,
            manifestVersion = 3,
            kind = "userscript",
            enabled = true,
            pinned = autoPin,
            iconRelPath = "",
            popupRelPath = "",
            permissions = (header["grant"] ?: emptyList()).distinct(),
            contentScripts = listOf(
                ContentScriptRule(
                    matches = matches,
                    excludeMatches = excludes,
                    jsFiles = listOf("userscript.js"),
                    cssFiles = emptyList(),
                    runAt = runAt,
                    allFrames = false
                )
            )
        )

        invalidateAssetCaches(meta.id)
        synchronized(lock) {
            extensions[meta.id] = meta
            saveIndexLocked()
            rebuildCompiledIndexLocked()
        }
        return mapOf("ok" to true, "extension" to metaToMap(meta))
    }

    // -------------------------------------------------------------------------
    // Internal Helpers: CRX2/CRX3 Unpacking, Manifest Parsing, O(1) Indexing
    // -------------------------------------------------------------------------

    fun extractChromeExtensionId(raw: String): String? {
        val s = raw.trim()
        if (CHROME_EXT_ID_RE.matches(s)) return s
        val match = CHROME_STORE_ID_RE.find(s)
        return match?.groupValues?.getOrNull(1)?.lowercase(Locale.US)
    }

    private fun stripCrxHeaderIfPresent(bytes: ByteArray): ByteArray? {
        if (bytes.size < 4) return null
        // Raw ZIP magic: PK\x03\x04
        if (bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        ) {
            return bytes
        }
        // CRX magic: "Cr24"
        if (bytes[0] == 'C'.code.toByte() && bytes[1] == 'r'.code.toByte() &&
            bytes[2] == '2'.code.toByte() && bytes[3] == '4'.code.toByte()
        ) {
            if (bytes.size < 16) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(4)
            val version = bb.int
            val zipOffset: Long = when (version) {
                2 -> {
                    val pubKeyLen = bb.int.toLong()
                    val sigLen = bb.int.toLong()
                    if (pubKeyLen < 0L || sigLen < 0L) -1L else 16L + pubKeyLen + sigLen
                }
                3 -> {
                    val headerLen = bb.int.toLong()
                    if (headerLen < 0L) -1L else 12L + headerLen
                }
                else -> -1L
            }
            if (zipOffset >= 12L && zipOffset + 4L <= bytes.size.toLong()) {
                val off = zipOffset.toInt()
                if (bytes[off] == 0x50.toByte() && bytes[off + 1] == 0x4B.toByte()) {
                    return bytes.copyOfRange(off, bytes.size)
                }
            }
        }
        return null
    }

    private fun unzipSafe(zipBytes: ByteArray, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        val buf = ByteArray(16384)
        ZipInputStream(BufferedInputStream(ByteArrayInputStream(zipBytes))).use { zis ->
            var entry = zis.nextEntry
            var totalBytes = 0L
            var entryCount = 0
            while (entry != null) {
                entryCount++
                if (entryCount > 4096) {
                    throw IllegalStateException("Extension archive exceeds 4,096 entry limit")
                }
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalDest)) {
                    throw SecurityException("Blocked unsafe archive entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val r = zis.read(buf)
                            if (r <= 0) break
                            totalBytes += r
                            if (totalBytes > 80L * 1024L * 1024L) {
                                throw IllegalStateException("Extension archive exceeds 80 MB limit")
                            }
                            fos.write(buf, 0, r)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun findManifestFile(dir: File): File? {
        val direct = File(dir, "manifest.json")
        if (direct.exists() && direct.isFile) return direct
        val children = dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith("__MACOSX") } ?: emptyList()
        if (children.size == 1) {
            val nested = File(children.first(), "manifest.json")
            if (nested.exists() && nested.isFile) return nested
        }
        return null
    }

    private fun resolveLocalizedName(root: File, raw: String): String {
        val m = I18N_MSG_RE.find(raw.trim()) ?: return raw
        val key = m.groupValues[1]
        val candidates = listOf("_locales/en/messages.json", "_locales/en_US/messages.json", "_locales/en_GB/messages.json")
        for (rel in candidates) {
            val f = File(root, rel)
            if (f.exists()) {
                val msg = runCatching {
                    JSONObject(f.readText(Charsets.UTF_8)).optJSONObject(key)?.optString("message")
                }.getOrNull()
                if (!msg.isNullOrBlank()) return msg
            }
        }
        return raw
    }

    private fun pickBestIconPath(manifest: JSONObject, dir: File): String {
        val iconsObj = manifest.optJSONObject("icons")
            ?: manifest.optJSONObject("action")?.optJSONObject("default_icon")
            ?: manifest.optJSONObject("browser_action")?.optJSONObject("default_icon")
        if (iconsObj != null) {
            for (sz in listOf("128", "96", "64", "48", "32", "16")) {
                val rel = iconsObj.optString(sz).trim().removePrefix("/")
                if (rel.isNotEmpty() && File(dir, rel).exists()) return rel
            }
            val it = iconsObj.keys()
            while (it.hasNext()) {
                val rel = iconsObj.optString(it.next()).trim().removePrefix("/")
                if (rel.isNotEmpty() && File(dir, rel).exists()) return rel
            }
        }
        return ""
    }

    private fun pickPopupPath(manifest: JSONObject, dir: File): String {
        val candidates = listOf(
            manifest.optJSONObject("action")?.optString("default_popup"),
            manifest.optJSONObject("browser_action")?.optString("default_popup"),
            manifest.optJSONObject("page_action")?.optString("default_popup")
        )
        for (c in candidates) {
            val rel = c?.trim()?.removePrefix("/") ?: continue
            if (rel.isNotEmpty() && File(dir, rel).exists()) return rel
        }
        return ""
    }

    private fun parseContentScripts(arr: JSONArray?): List<ContentScriptRule> {
        if (arr == null) return emptyList()
        val list = ArrayList<ContentScriptRule>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val matches = parseStringArray(obj.optJSONArray("matches"))
            val excludes = parseStringArray(obj.optJSONArray("exclude_matches"))
            val js = parseStringArray(obj.optJSONArray("js")).map { it.removePrefix("/") }
            val css = parseStringArray(obj.optJSONArray("css")).map { it.removePrefix("/") }
            val runAt = obj.optString("run_at", "document_idle").ifBlank { "document_idle" }
            val allFrames = obj.optBoolean("all_frames", false)
            val world = obj.optString("world", "ISOLATED").uppercase(Locale.US).let { if (it == "MAIN") "MAIN" else "ISOLATED" }
            if (matches.isNotEmpty() && (js.isNotEmpty() || css.isNotEmpty())) {
                list.add(ContentScriptRule(matches, excludes, js, css, runAt, allFrames, world))
            }
        }
        return list
    }

    private fun parseUserscriptHeader(src: String): Map<String, MutableList<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        val start = src.indexOf("==UserScript==")
        val end = src.indexOf("==/UserScript==")
        if (start < 0 || end <= start) return map
        val block = src.substring(start + 14, end)
        for (line in block.lines()) {
            val m = USERSCRIPT_META_RE.find(line) ?: continue
            val k = m.groupValues[1].lowercase(Locale.US)
            val v = m.groupValues[2].trim()
            map.getOrPut(k) { mutableListOf() }.add(v)
        }
        return map
    }

    private fun addDnrRuleToSet(rule: JSONObject, out: MutableSet<String>) {
        val actType = rule.optJSONObject("action")?.optString("type", "") ?: ""
        if (actType != "block") return
        val cond = rule.optJSONObject("condition") ?: return
        val urlFilter = cond.optString("urlFilter", "").trim()
        if (urlFilter.startsWith("||")) {
            val host = urlFilter.substring(2)
                .substringBefore('^')
                .substringBefore('/')
                .substringBefore('*')
                .lowercase(Locale.US)
                .trim('.')
            if (host.contains('.') && !host.contains(' ')) out.add(host)
        }
        val domains = cond.optJSONArray("requestDomains")
        if (domains != null) {
            for (k in 0 until domains.length()) {
                val d = domains.optString(k, "").trim().lowercase(Locale.US).trim('.')
                if (d.contains('.')) out.add(d)
            }
        }
    }

    private fun extractDnrBlockDomains(extId: String, dir: File): Set<String> {
        val out = HashSet<String>()
        val disabled = disabledStaticRulesets[extId] ?: emptySet()
        val manifestFile = File(dir, "manifest.json")
        if (manifestFile.exists() && manifestFile.isFile) {
            runCatching {
                val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
                val dnr = manifest.optJSONObject("declarative_net_request")
                val resources = dnr?.optJSONArray("rule_resources")
                if (resources != null) {
                    for (i in 0 until resources.length()) {
                        val r = resources.optJSONObject(i) ?: continue
                        val rid = r.optString("id", "")
                        if (!r.optBoolean("enabled", true) || rid in disabled) continue
                        val path = r.optString("path", "").removePrefix("/")
                        if (path.isEmpty()) continue
                        val rf = File(dir, path)
                        if (!rf.exists() || !rf.isFile || rf.length() > 4 * 1024 * 1024) continue
                        val rulesArr = runCatching { JSONArray(rf.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
                        for (j in 0 until rulesArr.length()) {
                            val rule = rulesArr.optJSONObject(j) ?: continue
                            addDnrRuleToSet(rule, out)
                        }
                    }
                }
            }
        }
        dynamicDnrRules[extId]?.values?.forEach { rule -> addDnrRuleToSet(rule, out) }
        return out
    }

    private fun rebuildCompiledIndexLocked() {
        val nextGlobals = ArrayList<CompiledScript>()
        val nextBuckets = HashMap<String, MutableList<CompiledScript>>()
        val dnrBlockDomains = HashSet<String>()
        var anyEnabled = false

        for (ext in extensions.values) {
            if (!ext.enabled) continue
            anyEnabled = true
            val dir = extensionDir(ext.id)
            dnrBlockDomains.addAll(extractDnrBlockDomains(ext.id, dir))
            val dynRules = dynamicContentScripts[ext.id]?.map { it.second }.orEmpty()
            for (rule in ext.contentScripts + dynRules) {
                val cssContents = rule.cssFiles.mapNotNull { readTextSafe(File(dir, it)) }
                val jsContents = rule.jsFiles.mapNotNull { readTextSafe(File(dir, it)) }
                if (cssContents.isEmpty() && jsContents.isEmpty()) continue

                val matchRegexes = rule.matches.mapNotNull { compileMatchPattern(it) }
                if (matchRegexes.isEmpty()) continue
                val excludeRegexes = rule.excludeMatches.mapNotNull { compileMatchPattern(it) }
                val payload = compileScriptPayload(ext.id, ext.name, ext.version, cssContents, jsContents, rule.allFrames, rule.world)

                val compiled = CompiledScript(
                    extId = ext.id,
                    extName = ext.name,
                    extVersion = ext.version,
                    runAt = rule.runAt,
                    matchRegexes = matchRegexes,
                    excludeRegexes = excludeRegexes,
                    cssContents = cssContents,
                    jsContents = jsContents,
                    pausedHosts = ext.pausedHosts.toSet(),
                    allowInIncognito = ext.allowInIncognito,
                    allFrames = rule.allFrames,
                    world = rule.world,
                    compiledPayload = payload
                )

                var isGlobal = false
                val hosts = HashSet<String>()
                for (pat in rule.matches) {
                    val h = extractBucketHost(pat)
                    if (h == null) {
                        isGlobal = true
                        break
                    } else {
                        hosts.add(h)
                    }
                }
                if (isGlobal || hosts.isEmpty()) {
                    nextGlobals.add(compiled)
                } else {
                    for (h in hosts) {
                        nextBuckets.getOrPut(h) { mutableListOf() }.add(compiled)
                    }
                }
            }
        }

        globalScripts = nextGlobals
        hostBuckets = nextBuckets
        hasEnabledExtensions = anyEnabled && (nextGlobals.isNotEmpty() || nextBuckets.isNotEmpty())
        extensionRevision++
        AurexAdBlocker.setExtensionDnrHosts(dnrBlockDomains)
    }

    private fun extractBucketHost(pattern: String): String? {
        val p = pattern.trim().lowercase(Locale.US)
        if (p == "<all_urls>" || p == "*" || p.startsWith("*://*/*") || p.startsWith("http*://*/*") ||
            p.startsWith("http://*/*") || p.startsWith("https://*/*")
        ) return null
        val schemeIdx = p.indexOf("://")
        if (schemeIdx < 0) return null
        val afterScheme = p.substring(schemeIdx + 3)
        val hostPart = afterScheme.substringBefore('/').substringBefore(':')
        if (hostPart.isEmpty() || hostPart == "*") return null
        val cleaned = hostPart.removePrefix("*.")
        if (cleaned.contains('*') || cleaned.isEmpty()) return null
        return cleaned
    }

    private fun compileMatchPattern(pattern: String): Regex? {
        val p = pattern.trim()
        if (p.isEmpty()) return null
        if (p == "<all_urls>" || p == "*") return ALL_URLS_RE
        val sb = StringBuilder("^")
        var i = 0
        while (i < p.length) {
            val ch = p[i]
            if (ch == '*') {
                // Handle "*." in host so "*.example.com" also matches bare "example.com"
                if (i + 1 < p.length && p[i + 1] == '.' && p.substring(0, i).endsWith("://")) {
                    sb.append("(?:[^/]+\\.)?")
                    i += 2
                    continue
                }
                sb.append(".*")
            } else {
                if ("\\.^$|?+()[]{}".indexOf(ch) >= 0) sb.append('\\')
                sb.append(ch)
            }
            i++
        }
        sb.append('$')
        return runCatching { Regex(sb.toString(), RegexOption.IGNORE_CASE) }.getOrNull()
    }

    private fun matchesAny(url: String, regexes: List<Regex>): Boolean {
        for (r in regexes) {
            if (r.containsMatchIn(url)) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Index Persistence & Serialization
    // -------------------------------------------------------------------------

    private fun loadIndexLocked() {
        extensions.clear()
        if (!indexFile.exists()) return
        val arr = runCatching { JSONArray(indexFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank() || !extensionDir(id).exists()) continue
            val scripts = ArrayList<ContentScriptRule>()
            val csArr = o.optJSONArray("contentScripts")
            if (csArr != null) {
                for (j in 0 until csArr.length()) {
                    val so = csArr.optJSONObject(j) ?: continue
                    scripts.add(
                        ContentScriptRule(
                            matches = parseStringArray(so.optJSONArray("matches")),
                            excludeMatches = parseStringArray(so.optJSONArray("excludeMatches")),
                            jsFiles = parseStringArray(so.optJSONArray("jsFiles")),
                            cssFiles = parseStringArray(so.optJSONArray("cssFiles")),
                            runAt = so.optString("runAt", "document_idle"),
                            allFrames = so.optBoolean("allFrames", false),
                            world = so.optString("world", "ISOLATED")
                        )
                    )
                }
            }
            val meta = ExtensionMeta(
                id = id,
                name = o.optString("name", "Extension"),
                version = o.optString("version", "1.0"),
                description = o.optString("description", ""),
                manifestVersion = o.optInt("manifestVersion", 3),
                kind = o.optString("kind", "mv3"),
                enabled = o.optBoolean("enabled", true),
                pinned = o.optBoolean("pinned", true),
                iconRelPath = o.optString("iconRelPath", ""),
                popupRelPath = o.optString("popupRelPath", ""),
                permissions = parseStringArray(o.optJSONArray("permissions")),
                contentScripts = scripts,
                pausedHosts = parseStringArray(o.optJSONArray("pausedHosts")).toMutableSet(),
                installedAtMs = o.optLong("installedAtMs", System.currentTimeMillis()),
                allowInIncognito = o.optBoolean("allowInIncognito", false),
                backgroundScripts = parseStringArray(o.optJSONArray("backgroundScripts")),
                backgroundPage = o.optString("backgroundPage", ""),
                backgroundModule = o.optBoolean("backgroundModule", false),
                optionsPage = o.optString("optionsPage", "")
            )
            extensions[meta.id] = meta
        }
    }

    private fun saveIndexLocked() {
        val arr = JSONArray()
        for (e in extensions.values) {
            val o = JSONObject().apply {
                put("id", e.id)
                put("name", e.name)
                put("version", e.version)
                put("description", e.description)
                put("manifestVersion", e.manifestVersion)
                put("kind", e.kind)
                put("enabled", e.enabled)
                put("pinned", e.pinned)
                put("iconRelPath", e.iconRelPath)
                put("popupRelPath", e.popupRelPath)
                put("permissions", JSONArray(e.permissions))
                put("pausedHosts", JSONArray(e.pausedHosts.toList()))
                put("installedAtMs", e.installedAtMs)
                put("allowInIncognito", e.allowInIncognito)
                put("backgroundScripts", JSONArray(e.backgroundScripts))
                put("backgroundPage", e.backgroundPage)
                put("backgroundModule", e.backgroundModule)
                put("optionsPage", e.optionsPage)
                val csArr = JSONArray()
                for (s in e.contentScripts) {
                    csArr.put(JSONObject().apply {
                        put("matches", JSONArray(s.matches))
                        put("excludeMatches", JSONArray(s.excludeMatches))
                        put("jsFiles", JSONArray(s.jsFiles))
                        put("cssFiles", JSONArray(s.cssFiles))
                        put("runAt", s.runAt)
                        put("allFrames", s.allFrames)
                        put("world", s.world)
                    })
                }
                put("contentScripts", csArr)
            }
            arr.put(o)
        }
        runCatching { indexFile.writeText(arr.toString(), Charsets.UTF_8) }
    }

    private fun metaToMap(e: ExtensionMeta): Map<String, Any?> {
        val dir = extensionDir(e.id)
        val iconAbs = if (e.iconRelPath.isNotEmpty()) File(dir, e.iconRelPath).takeIf { it.exists() }?.absolutePath.orEmpty() else ""
        val allMatches = e.contentScripts.flatMap { it.matches }.distinct()
        return mapOf(
            "id" to e.id,
            "name" to e.name,
            "version" to e.version,
            "description" to e.description,
            "manifestVersion" to e.manifestVersion,
            "kind" to e.kind,
            "enabled" to e.enabled,
            "pinned" to e.pinned,
            "iconPath" to iconAbs,
            "popupPath" to e.popupRelPath,
            "hasPopup" to e.popupRelPath.isNotEmpty(),
            "hasContentScripts" to e.contentScripts.isNotEmpty(),
            "matches" to allMatches,
            "permissions" to e.permissions,
            "pausedHosts" to e.pausedHosts.toList(),
            "installedAtMs" to e.installedAtMs,
            "allowInIncognito" to e.allowInIncognito,
            "hasBackground" to (e.backgroundScripts.isNotEmpty() || e.backgroundPage.isNotEmpty()),
            "optionsPage" to e.optionsPage,
            "hasOptionsPage" to e.optionsPage.isNotEmpty()
        )
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotEmpty()) list.add(s)
        }
        return list
    }

    private fun readTextSafe(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() > 4 * 1024 * 1024) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun sanitizeId(id: String): String = id.replace(SANITIZE_ID_RE, "_")

    private fun sha256Hex(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private val extHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = AurexDns.resolveWithDohFallback(hostname)
            })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun downloadBytesFollowingRedirects(urlStr: String, maxBytes: Int): ByteArray {
        val req = Request.Builder()
            .url(urlStr)
            .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36")
            .header("Accept", "application/x-chrome-extension,application/octet-stream,*/*")
            .build()
        extHttpClient.newCall(req).execute().use { resp ->
            val code = resp.code
            if (code == 204) {
                throw IllegalStateException("Chrome Web Store returned HTTP 204 (no CRX for this version)")
            }
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code downloading extension")
            }
            val body = resp.body ?: throw IllegalStateException("Empty response downloading extension")
            return body.byteStream().use { readAllBytesCapped(it, maxBytes) }
        }
    }

    private fun readAllBytesCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val r = input.read(buf)
            if (r <= 0) break
            total += r
            if (total > maxBytes) throw IllegalStateException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }
}
