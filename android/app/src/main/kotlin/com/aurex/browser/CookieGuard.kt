package com.aurex.browser

import okhttp3.Interceptor
import java.util.Locale

/** Tag on a request whose manually attached Cookie header belongs to one site only. */
internal class CookieHome(val host: String) {
    companion object {
        fun of(url: String): CookieHome =
            CookieHome(runCatching { java.net.URI(url).host }.getOrNull().orEmpty().lowercase(Locale.US))
    }
}

/**
 * OkHttp keeps a hand-written `Cookie` header when it follows a redirect, so a session cookie
 * meant for site A would be sent to whatever host A redirects to (CDN, tracker, shortener).
 * This network interceptor drops the header as soon as a hop leaves the site it was meant for.
 */
internal object CookieGuard {
    private val MULTI_PART_TLDS = setOf(
        "co.in", "ac.in", "org.in", "gov.in", "edu.in", "net.in", "res.in", "nic.in",
        "co.uk", "ac.uk", "org.uk", "gov.uk", "com.au", "net.au", "org.au", "edu.au",
        "co.jp", "ne.jp", "or.jp", "com.br", "com.mx", "com.cn", "com.sg", "com.hk",
        "co.nz", "co.kr", "co.za", "com.tr", "com.tw", "com.my", "com.pk", "com.bd"
    )

    private fun registrableDomain(host: String): String {
        val clean = host.trim().lowercase(Locale.US).removePrefix("www.").removePrefix("m.").trim('.')
        if (clean.isEmpty() || clean.all { it.isDigit() || it == '.' }) return clean
        val parts = clean.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return clean
        val last2 = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (last2 in MULTI_PART_TLDS && parts.size >= 3) {
            "${parts[parts.size - 3]}.$last2"
        } else {
            last2
        }
    }

    private fun sameSite(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val ra = registrableDomain(a)
        val rb = registrableDomain(b)
        return ra.isNotEmpty() && ra == rb
    }

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val home = req.tag(CookieHome::class.java)
        if (home != null && req.header("Cookie") != null &&
            !sameSite(req.url.host.lowercase(Locale.US), home.host)
        ) {
            chain.proceed(req.newBuilder().removeHeader("Cookie").build())
        } else {
            chain.proceed(req)
        }
    }
}
