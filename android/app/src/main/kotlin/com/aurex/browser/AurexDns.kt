package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DohProvider(val id: Int, val name: String, val endpoint: String, val bootstrapIps: List<String>)

val DOH_PROVIDERS = listOf(
    DohProvider(0, "System / Private DNS", "", emptyList()),
    DohProvider(1, "Cloudflare (1.1.1.1)", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    DohProvider(2, "Quad9 (Malware blocking)", "https://dns.quad9.net:5053/dns-query", listOf("9.9.9.9", "149.112.112.112")),
    DohProvider(3, "AdGuard DNS", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15")),
    DohProvider(4, "Google (8.8.8.8)", "https://dns.google/resolve", listOf("8.8.8.8", "8.8.4.4")),
    DohProvider(5, "Custom DoH / DoT", "", emptyList()),
    DohProvider(6, "Cloudflare DoT (1.1.1.1)", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    DohProvider(7, "Quad9 DoT (Malware blocking)", "https://dns.quad9.net:5053/dns-query", listOf("9.9.9.9", "149.112.112.112")),
    DohProvider(8, "AdGuard DoT (Ad & tracker)", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15"))
)

object AurexDns : Dns {
    @Volatile var mode: Int = 0
        private set
    @Volatile var customUrl: String = ""
        private set

    private data class CacheEntry(val addrs: List<InetAddress>, val expiresAtMs: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    @Volatile private var dohBackoffUntilMs: Long = 0L

    private val dohHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val prov = DOH_PROVIDERS.firstOrNull { p ->
                        val h = p.endpoint.takeIf { it.isNotEmpty() }?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                        h != null && hostname.equals(h, ignoreCase = true)
                    }
                    if (prov != null && prov.bootstrapIps.isNotEmpty()) {
                        val parsed = prov.bootstrapIps.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
                        if (parsed.isNotEmpty()) return parsed
                    }
                    return Dns.SYSTEM.lookup(hostname)
                }
            })
            .build()
    }

    private val prewarmExec by lazy {
        Executors.newFixedThreadPool(2) { r -> Thread(r, "aurex-dns-warm").apply { isDaemon = true } }
    }
    private val recentPrewarm = ConcurrentHashMap<String, Long>(64)

    fun endpointFor(id: Int = mode, custom: String = customUrl): String {
        if (id <= 0) return ""
        if (id == 5) return custom.trim()
        return DOH_PROVIDERS.getOrNull(id)?.endpoint.orEmpty()
    }

    fun configure(newMode: Int, newCustomUrl: String) {
        val m = newMode.coerceIn(0, DOH_PROVIDERS.lastIndex)
        val c = newCustomUrl.trim()
        if (m != mode || c != customUrl) { mode = m; customUrl = c; dohBackoffUntilMs = 0L; cache.clear() }
        AurexLocalDohProxy.syncWithDns()
    }

    fun activeEndpoint(): String {
        val ep = endpointFor(mode, customUrl)
        return if (isSafeDohEndpoint(ep)) ep else ""
    }

    fun prewarm(host: String) {
        val h = host.trim().lowercase(Locale.US)
        if (h.isEmpty() || h.length > 180 || !h.contains('.') || h == "localhost" || isIpLiteral(h)) return
        val now = SystemClock.uptimeMillis()
        if ((recentPrewarm[h] ?: 0L).let { it > 0L && now - it < 180_000L }) return
        if (recentPrewarm.size > 200) recentPrewarm.clear()
        recentPrewarm[h] = now
        runCatching { prewarmExec.execute { runCatching { InetAddress.getAllByName(h); if (activeEndpoint().isNotEmpty()) lookup(h) } } }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val ep = activeEndpoint()
        if (ep.isEmpty() || hostname.equals("localhost", true) || isIpLiteral(hostname)) return Dns.SYSTEM.lookup(hostname)
        val key = hostname.lowercase(Locale.US)
        val now = System.currentTimeMillis()
        val cached = cache[key]
        if (cached != null && now < cached.expiresAtMs && cached.addrs.isNotEmpty()) return cached.addrs
        if (AurexRustCore.isAvailable) {
            AurexRustCore.dnsCacheGet(key)?.takeIf { it.isNotBlank() }?.let { rustIp ->
                val addr = runCatching { InetAddress.getByName(rustIp) }.getOrNull()
                if (addr != null) {
                    val list = listOf(addr)
                    cache[key] = CacheEntry(list, now + 300_000L)
                    return list
                }
            }
        }
        if (now < dohBackoffUntilMs) {
            return runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse { if (cached != null && cached.addrs.isNotEmpty()) cached.addrs else throw it }
        }
        val resolved = runCatching { queryDoh(ep, key) }.getOrNull()
        if (resolved != null && resolved.first.isNotEmpty()) {
            val (addrs, ttlSecs) = resolved
            val clampedTtl = ttlSecs.coerceIn(30L, 3600L)
            if (cache.size > 400) cache.clear()
            cache[key] = CacheEntry(addrs, now + clampedTtl * 1000L)
            addrs.firstOrNull()?.hostAddress?.takeIf { it.isNotBlank() }?.let { ip ->
                AurexRustCore.dnsCachePut(key, ip, clampedTtl)
            }
            return addrs
        }
        dohBackoffUntilMs = now + 45_000L
        return runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse { if (cached != null && cached.addrs.isNotEmpty()) cached.addrs else throw it }
    }

    /**
     * Resilient DNS lookup used for critical browser subsystems (e.g. Chrome Web Store CRX downloads):
     * tries normal lookup first, then automatically falls back to Cloudflare (1.1.1.1) and Google (8.8.8.8)
     * DNS-over-HTTPS via hardcoded bootstrap IPs if system/Private DNS fails or blocks the host.
     */
    fun resolveWithDohFallback(hostname: String): List<InetAddress> {
        val primary = runCatching { lookup(hostname) }.getOrNull()
        if (!primary.isNullOrEmpty()) return primary

        val key = hostname.lowercase(Locale.US)
        if (key.isEmpty() || key == "localhost" || isIpLiteral(key)) {
            return Dns.SYSTEM.lookup(hostname)
        }
        val now = System.currentTimeMillis()
        val cached = cache[key]
        if (cached != null && now < cached.expiresAtMs && cached.addrs.isNotEmpty()) {
            return cached.addrs
        }

        val fallbackEndpoints = listOf(
            "https://cloudflare-dns.com/dns-query",
            "https://dns.google/resolve"
        )
        for (ep in fallbackEndpoints) {
            val resolved = runCatching { queryDoh(ep, key) }.getOrNull()
            if (resolved != null && resolved.first.isNotEmpty()) {
                val (addrs, ttlSecs) = resolved
                val clampedTtl = ttlSecs.coerceIn(30L, 3600L)
                if (cache.size > 400) cache.clear()
                cache[key] = CacheEntry(addrs, now + clampedTtl * 1000L)
                addrs.firstOrNull()?.hostAddress?.takeIf { it.isNotBlank() }?.let { ip ->
                    if (AurexRustCore.isAvailable) AurexRustCore.dnsCachePut(key, ip, clampedTtl)
                }
                return addrs
            }
        }
        return Dns.SYSTEM.lookup(hostname)
    }

    private val DNS_WIRE_MEDIA_TYPE = "application/dns-message".toMediaType()

    /**
     * Primary RFC 8484 binary DoH (`application/dns-message`) encoded & parsed in Rust,
     * with seamless fallback to `application/dns-json` when Rust wire codec or endpoint
     * does not support binary DoH.
     */
    private fun queryDoh(endpoint: String, host: String): Pair<List<InetAddress>, Long> {
        val wire = runCatching { queryDohWire(endpoint, host) }.getOrNull()
        if (wire != null && wire.first.isNotEmpty()) return wire
        return queryDohJson(endpoint, host) to 600L
    }

    private fun queryDohWire(endpoint: String, host: String): Pair<List<InetAddress>, Long>? {
        val queryBytes = AurexRustCore.dnsBuildQuery(host, 1) ?: return null
        val wireEndpoint = if (endpoint.endsWith("/resolve", ignoreCase = true)) {
            endpoint.dropLast("/resolve".length) + "/dns-query"
        } else {
            endpoint
        }
        val req = Request.Builder()
            .url(wireEndpoint)
            .header("Accept", "application/dns-message")
            .post(queryBytes.toRequestBody(DNS_WIRE_MEDIA_TYPE))
            .build()
        return dohHttp.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val respBytes = r.body?.bytes() ?: return@use null
            val (ip, ttl) = AurexRustCore.dnsParseAnswer(respBytes) ?: return@use null
            val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return@use null
            listOf(addr) to ttl
        }
    }

    private fun queryDohJson(endpoint: String, host: String): List<InetAddress> {
        val sep = if ('?' in endpoint) "&" else "?"
        val req = Request.Builder().url("${endpoint}${sep}name=${URLEncoder.encode(host, "UTF-8")}&type=A").header("Accept", "application/dns-json").build()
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
                    if (data.isNotEmpty()) runCatching { InetAddress.getByName(data) }.getOrNull()?.let { out.add(it) }
                }
            }
            out
        }
    }

    private fun isIpLiteral(h: String): Boolean = (':' in h) || h.all { it.isDigit() || it == '.' }
    private fun isSafeDohEndpoint(ep: String): Boolean {
        if (ep.isBlank()) return false
        val u = runCatching { Uri.parse(ep) }.getOrNull() ?: return false
        if (!u.scheme.equals("https", true)) return false
        val host = u.host?.lowercase(Locale.US).orEmpty()
        return host.isNotEmpty() && host != "localhost" && host != "127.0.0.1" && host != "::1" && !host.endsWith(".local")
    }

    fun testProvider(id: Int, custom: String): Map<String, Any> {
        val ep = endpointFor(id, custom)
        if (ep.isEmpty()) return mapOf("ok" to true, "ms" to 0, "detail" to "System DNS active")
        if (!isSafeDohEndpoint(ep)) return mapOf("ok" to false, "ms" to 0, "detail" to "DoH URL must be a valid public https:// endpoint")
        val t0 = SystemClock.uptimeMillis()
        return try {
            val (addrs, _) = queryDoh(ep, "example.com")
            val ms = (SystemClock.uptimeMillis() - t0).toInt().coerceAtLeast(1)
            if (addrs.isNotEmpty()) mapOf("ok" to true, "ms" to ms, "detail" to "DoH verified · ${ms} ms (${addrs.first().hostAddress})")
            else mapOf("ok" to false, "ms" to ms, "detail" to "DoH server returned empty answer")
        } catch (e: Throwable) {
            mapOf("ok" to false, "ms" to 0, "detail" to (e.message ?: "DoH connection failed"))
        }
    }

    fun systemPrivateDnsStatus(ctx: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "Android 9+ required"
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching "Unknown"
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return@runCatching "Off"
            if (lp.isPrivateDnsActive) lp.privateDnsServerName?.takeIf { it.isNotBlank() }?.let { "Active · $it" } ?: "Active (Automatic)" else "Off"
        }.getOrDefault("Unknown")
    }

    fun openPrivateDnsSettings(ctx: Context): Boolean {
        for (i in listOf(Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))) {
            if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return true
        }
        return false
    }
}
