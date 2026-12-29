package com.aurex.browser

/**
 * Native JNI bridge to the shared Rust `aurex_core` library (`libaurex_core.so`).
 *
 * Gracefully degrades when `libaurex_core.so` is not bundled yet (e.g. local dev
 * builds before running `rust/aurex_core/build_android.sh`), so the browser never
 * crashes and falls back seamlessly to the Kotlin engines.
 */
object AurexRustCore {
    @Volatile
    var isAvailable: Boolean = false
        private set

    init {
        isAvailable = runCatching {
            System.loadLibrary("aurex_core")
            true
        }.getOrDefault(false)
    }

    @Volatile
    var rustRulesLoaded: Boolean = false
        private set

    fun version(): String = if (isAvailable) runCatching { nativeVersion() }.getOrDefault("unavailable") else "kotlin-fallback"

    fun loadAdblockRules(rulesText: String): Int {
        if (!isAvailable) return 0
        val count = runCatching { nativeAdblockInit(rulesText) }.getOrDefault(0)
        if (count > 0) rustRulesLoaded = true
        return count
    }

    fun setHostAllowlisted(host: String, allowlisted: Boolean) {
        if (isAvailable && rustRulesLoaded) runCatching { nativeAdblockSetAllowlisted(host, allowlisted) }
    }

    fun shouldBlock(url: String, sourceUrl: String, requestType: String = "other"): Boolean =
        if (isAvailable && rustRulesLoaded) runCatching { nativeAdblockCheck(url, sourceUrl, requestType) }.getOrDefault(false) else false

    fun cosmeticHideCss(url: String): String =
        if (isAvailable) runCatching { nativeAdblockCosmeticCss(url) }.getOrDefault("") else ""

    fun sanitizeUrl(url: String): String =
        if (isAvailable) runCatching { nativeSanitizeUrl(url) }.getOrDefault(url) else url

    fun dnsCachePut(host: String, ip: String, ttlSecs: Long) {
        if (isAvailable) runCatching { nativeDnsCachePut(host, ip, ttlSecs) }
    }

    fun dnsCacheGet(host: String): String? =
        if (isAvailable) runCatching { nativeDnsCacheGet(host) }.getOrNull() else null

    fun dnsBuildQuery(host: String, qtype: Int = 1): ByteArray? =
        if (isAvailable) runCatching { nativeDnsBuildQuery(host, qtype) }.getOrNull() else null

    fun dnsParseAnswer(wire: ByteArray): Pair<String, Long>? {
        if (!isAvailable || wire.isEmpty()) return null
        val raw = runCatching { nativeDnsParseAnswer(wire) }.getOrNull() ?: return null
        val sep = raw.indexOf('|')
        if (sep <= 0) return null
        val ip = raw.substring(0, sep).trim()
        val ttl = raw.substring(sep + 1).trim().toLongOrNull() ?: 300L
        return if (ip.isNotEmpty()) ip to ttl.coerceIn(15L, 3600L) else null
    }

    fun vaultEncrypt(plaintext: String, passphrase: String): String? =
        if (isAvailable) runCatching { nativeVaultEncrypt(plaintext, passphrase) }.getOrNull() else null

    fun vaultDecrypt(encoded: String, passphrase: String): String? =
        if (isAvailable) runCatching { nativeVaultDecrypt(encoded, passphrase) }.getOrNull() else null

    fun parseManifestSummaryJson(manifestJson: String): String =
        if (isAvailable) runCatching { nativeParseManifestSummary(manifestJson) }.getOrDefault("") else ""

    fun dlFileSha256(path: String): String? =
        if (isAvailable && path.isNotEmpty()) runCatching { nativeDlFileSha256(path) }.getOrNull() else null

    fun adultLoadDomains(text: String): Int =
        if (isAvailable && text.isNotEmpty()) runCatching { nativeAdultLoadDomains(text) }.getOrDefault(0) else 0

    fun adultDomainCount(): Int =
        if (isAvailable) runCatching { nativeAdultDomainCount() }.getOrDefault(0) else 0

    fun adultSetUserAllowed(csv: String) {
        if (isAvailable) runCatching { nativeAdultSetUserAllowed(csv) }
    }

    fun adultAllowSession(host: String) {
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultAllowSession(host) }
    }

    fun adultClearSession() {
        if (isAvailable) runCatching { nativeAdultClearSession() }
    }

    fun adultIsSessionUnlocked(host: String): Boolean =
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultIsSessionUnlocked(host) }.getOrDefault(false) else false

    fun adultIsListed(host: String): Boolean =
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultIsListed(host) }.getOrDefault(false) else false

    fun adultIsAllowlisted(host: String): Boolean =
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultIsAllowlisted(host) }.getOrDefault(false) else false

    fun adultSkipsPageScan(host: String): Boolean =
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultSkipsPageScan(host) }.getOrDefault(false) else false

    fun adultIsAdultHost(host: String): Boolean =
        if (isAvailable && host.isNotEmpty()) runCatching { nativeAdultIsAdultHost(host) }.getOrDefault(false) else false

    fun adultMatchesUrl(url: String): Boolean =
        if (isAvailable && url.isNotEmpty()) runCatching { nativeAdultMatchesUrl(url) }.getOrDefault(false) else false

    @JvmStatic private external fun nativeVersion(): String
    @JvmStatic private external fun nativeAdblockInit(rules: String): Int
    @JvmStatic private external fun nativeAdblockSetAllowlisted(host: String, allowlisted: Boolean)
    @JvmStatic private external fun nativeAdblockCheck(url: String, sourceUrl: String, requestType: String): Boolean
    @JvmStatic private external fun nativeAdblockCosmeticCss(url: String): String
    @JvmStatic private external fun nativeSanitizeUrl(url: String): String
    @JvmStatic private external fun nativeDnsCachePut(host: String, ip: String, ttlSecs: Long)
    @JvmStatic private external fun nativeDnsCacheGet(host: String): String?
    @JvmStatic private external fun nativeDnsBuildQuery(host: String, qtype: Int): ByteArray?
    @JvmStatic private external fun nativeDnsParseAnswer(wire: ByteArray): String?
    @JvmStatic private external fun nativeVaultEncrypt(plaintext: String, passphrase: String): String?
    @JvmStatic private external fun nativeVaultDecrypt(encoded: String, passphrase: String): String?
    @JvmStatic private external fun nativeParseManifestSummary(manifestJson: String): String
    @JvmStatic private external fun nativeDlFileSha256(path: String): String?
    @JvmStatic private external fun nativeAdultLoadDomains(text: String): Int
    @JvmStatic private external fun nativeAdultDomainCount(): Int
    @JvmStatic private external fun nativeAdultSetUserAllowed(csv: String)
    @JvmStatic private external fun nativeAdultAllowSession(host: String)
    @JvmStatic private external fun nativeAdultClearSession()
    @JvmStatic private external fun nativeAdultIsSessionUnlocked(host: String): Boolean
    @JvmStatic private external fun nativeAdultIsListed(host: String): Boolean
    @JvmStatic private external fun nativeAdultIsAllowlisted(host: String): Boolean
    @JvmStatic private external fun nativeAdultSkipsPageScan(host: String): Boolean
    @JvmStatic private external fun nativeAdultIsAdultHost(host: String): Boolean
    @JvmStatic private external fun nativeAdultMatchesUrl(url: String): Boolean
}
