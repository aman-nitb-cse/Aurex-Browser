package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/** Filter categories shown in the Downloads panel (all types, multi-signal accurate detection). */
internal enum class DlCategory(val label: String) {
    ALL("All"),
    VIDEO("Videos"),
    AUDIO("Audio"),
    DOC("Docs"),
    IMAGE("Images"),
    ARCHIVE("Archives"),
    APK("APKs"),
    OTHER("Other");

    companion object {
        private val APK_EXT = setOf("apk", "apks", "xapk", "apkm", "aab", "obb")
        private val VIDEO_EXT = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "3gp", "3g2", "m4v", "ts", "m2ts",
            "mts", "flv", "wmv", "mpg", "mpeg", "ogv", "vob", "f4v", "rmvb", "m3u8", "mpd"
        )
        private val AUDIO_EXT = setOf(
            "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma",
            "amr", "mid", "midi", "aiff", "aif", "alac", "mka", "ac3", "weba"
        )
        private val IMAGE_EXT = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "heic", "heif",
            "avif", "ico", "tif", "tiff", "raw", "dng", "jfif", "psd"
        )
        private val ARCHIVE_EXT = setOf(
            "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz",
            "zst", "lz4", "cab", "iso", "img", "dmg", "jar", "cbz", "cbr"
        )
        private val DOC_EXT = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp",
            "txt", "csv", "tsv", "epub", "mobi", "azw", "azw3", "djvu", "md", "rtf",
            "tex", "log", "json", "xml", "yaml", "yml", "html", "htm", "ics", "vcf",
            "pages", "numbers", "key"
        )

        private fun validExt(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val clean = raw.trim().substringBefore('?').substringBefore('#').substringAfterLast('/')
            val dot = clean.lastIndexOf('.')
            if (dot <= 0 || dot >= clean.length - 1) return ""
            val ext = clean.substring(dot + 1).lowercase(Locale.US)
            if (ext.length !in 2..6 || ext.all { it.isDigit() }) return ""
            if (!ext.all { it in 'a'..'z' || it in '0'..'9' }) return ""
            return ext
        }

        private fun classifyExt(ext: String): DlCategory? = when (ext) {
            in APK_EXT -> APK
            in VIDEO_EXT -> VIDEO
            in AUDIO_EXT -> AUDIO
            in IMAGE_EXT -> IMAGE
            in ARCHIVE_EXT -> ARCHIVE
            in DOC_EXT -> DOC
            else -> null
        }

        private fun classifyMime(rawMime: String?): DlCategory? {
            val m = rawMime?.trim()?.lowercase(Locale.US)?.substringBefore(';').orEmpty()
            if (m.isEmpty() || m == "application/octet-stream" || m == "binary/octet-stream") return null
            return when {
                m == "application/vnd.android.package-archive" || m.contains("xapk") || m.contains("apks") -> APK
                m.startsWith("video/") || m == "application/vnd.apple.mpegurl" ||
                    m == "application/x-mpegurl" || m == "application/dash+xml" ||
                    m == "application/mp4" || m == "application/x-matroska" -> VIDEO
                m.startsWith("audio/") || m == "application/ogg" ||
                    m == "application/x-ogg" || m == "application/flac" -> AUDIO
                m.startsWith("image/") -> IMAGE
                m == "application/epub+zip" -> DOC
                m == "application/zip" || m.startsWith("application/x-zip") ||
                    m.contains("rar") || m.contains("7z") || m == "application/x-tar" ||
                    m == "application/gzip" || m == "application/x-gzip" ||
                    m == "application/x-bzip2" || m == "application/x-xz" ||
                    m == "application/x-iso9660-image" || m == "application/java-archive" -> ARCHIVE
                m == "application/pdf" || m == "application/msword" ||
                    m == "application/rtf" || m == "text/rtf" ||
                    m.startsWith("application/vnd.openxmlformats-officedocument.") ||
                    m.startsWith("application/vnd.ms-excel") ||
                    m.startsWith("application/vnd.ms-powerpoint") ||
                    m.startsWith("application/vnd.oasis.opendocument.") ||
                    m == "application/json" || m == "application/xml" ||
                    m.startsWith("text/") -> DOC
                else -> null
            }
        }

        /** Best real file extension for [d] (checks disk file -> original server name -> display name -> URL). */
        fun primaryExt(d: DlItem): String {
            for (cand in arrayOf(d.file.name, d.originalFileName, d.name, d.url)) {
                val e = validExt(cand)
                if (e.isNotEmpty()) return e
            }
            return ""
        }

        /**
         * Accurate multi-signal category resolver:
         *  1. Real file / server / display extension (ignores fake dots in video titles or version numbers)
         *  2. Engine type (`DlKind.YTDLP` / `DlKind.HLS` + `YtQuality.audio`)
         *  3. Server MIME type (`d.mime`)
         *  4. URL path extension fallback
         *  5. `OTHER` (never falsely dumps binaries/installers/unknown files into `DOC`)
         */
        fun of(d: DlItem): DlCategory {
            val fileExt = validExt(d.file.name)
            classifyExt(fileExt)?.let { return it }

            val origExt = validExt(d.originalFileName)
            classifyExt(origExt)?.let { return it }

            val nameExt = validExt(d.name)
            classifyExt(nameExt)?.let { return it }

            if (d.kind == DlKind.YTDLP) {
                val q = d.qualityLabel.trim().uppercase(Locale.US)
                if (d.ytQuality.audio || q == "M4A" || q == "MP3" || q == "AUDIO" || q == "OPUS") {
                    return AUDIO
                }
                return VIDEO
            }
            if (d.kind == DlKind.HLS) return VIDEO

            classifyMime(d.mime)?.let { return it }

            val urlExt = validExt(d.url)
            classifyExt(urlExt)?.let { return it }

            return OTHER
        }
    }
}

/** Persisted Download Manager Pro settings (shared seamlessly between Downloader & Settings UI). */
internal object DlPrefs {
    val CONCURRENT_OPTIONS = listOf(1, 2, 3, 5)
    val SPEED_LIMIT_KBPS_OPTIONS = listOf(0, 512, 1024, 2048, 5120, 10240)

    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    fun maxConcurrent(ctx: Context): Int = sp(ctx).getInt("dlMaxConcurrent", 3).coerceIn(1, 5)
    fun setMaxConcurrent(ctx: Context, v: Int) {
        sp(ctx).edit().putInt("dlMaxConcurrent", v.coerceIn(1, 5)).apply()
        version++
    }

    fun wifiOnly(ctx: Context): Boolean = sp(ctx).getBoolean("dlWifiOnly", false)
    fun setWifiOnly(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("dlWifiOnly", on).apply()
        version++
    }

    @Volatile private var cachedSpeedLimitKbps: Int = -1

    fun speedLimitKbps(ctx: Context): Int {
        val c = cachedSpeedLimitKbps
        if (c >= 0) return c
        val v = sp(ctx).getInt("dlSpeedLimitKbps", 0).coerceAtLeast(0)
        cachedSpeedLimitKbps = v
        return v
    }

    fun setSpeedLimitKbps(ctx: Context, kbps: Int) {
        val clean = kbps.coerceAtLeast(0)
        cachedSpeedLimitKbps = clean
        sp(ctx).edit().putInt("dlSpeedLimitKbps", clean).apply()
        version++
    }

    const val SCHED_OFF = 0
    const val SCHED_NIGHT = 1       // Off-peak window: 12:00 AM – 6:00 AM
    const val SCHED_CHARGING = 2    // Only while connected to a charger

    fun autoRetry(ctx: Context): Boolean = true

    fun scheduleMode(ctx: Context): Int = sp(ctx).getInt("dlScheduleMode", SCHED_OFF).coerceIn(SCHED_OFF, SCHED_CHARGING)
    fun setScheduleMode(ctx: Context, mode: Int) {
        sp(ctx).edit().putInt("dlScheduleMode", mode.coerceIn(SCHED_OFF, SCHED_CHARGING)).apply()
        version++
    }

    fun scheduleLabel(mode: Int): String = when (mode) {
        SCHED_NIGHT -> "Night (12–6 AM)"
        SCHED_CHARGING -> "Charging only"
        else -> "Off"
    }

    fun nextScheduleMode(cur: Int): Int = (cur + 1) % 3

    fun reset(ctx: Context) {
        cachedSpeedLimitKbps = 0
        sp(ctx).edit()
            .remove("dlMaxConcurrent")
            .remove("dlMaxConn")
            .remove("dlWifiOnly")
            .remove("dlSpeedLimitKbps")
            .remove("dlAutoRetry")
            .remove("dlScheduleMode")
            .apply()
        version++
    }

    fun speedLimitLabel(kbps: Int): String = when {
        kbps <= 0 -> "Unlimited"
        kbps < 1024 -> "$kbps KB/s"
        else -> "${kbps / 1024} MB/s"
    }

    fun nextConcurrent(cur: Int): Int {
        val i = CONCURRENT_OPTIONS.indexOf(cur)
        return CONCURRENT_OPTIONS[(i + 1) % CONCURRENT_OPTIONS.size]
    }

    fun nextSpeedLimit(cur: Int): Int {
        val i = SPEED_LIMIT_KBPS_OPTIONS.indexOf(cur)
        return SPEED_LIMIT_KBPS_OPTIONS[(i + 1) % SPEED_LIMIT_KBPS_OPTIONS.size]
    }
}

/**
 * Lightweight shared token-bucket bandwidth throttler for parallel download workers.
 * Zero overhead (instant return) when speed limit is Unlimited (`limitKbps <= 0`).
 */
internal class BandwidthLimiter {
    private val lock = Any()
    private var nextAllowedNs = 0L

    suspend fun consume(bytes: Int, limitKbps: Int) {
        if (limitKbps <= 0 || bytes <= 0) return
        val bytesPerSec = limitKbps.toLong() * 1024L
        val costNs = (bytes.toLong() * 1_000_000_000L) / bytesPerSec
        val waitNs: Long
        synchronized(lock) {
            val now = System.nanoTime()
            val base = if (nextAllowedNs > now) nextAllowedNs else now
            nextAllowedNs = base + costNs
            waitNs = (base - now).coerceAtMost(1_500_000_000L)
        }
        if (waitNs > 2_000_000L) {
            delay(waitNs / 1_000_000L)
        }
    }
}

internal object DownloadTools {
    private const val MIN_SAFE_FREE_BYTES = 150L * 1024L * 1024L
    private const val LOW_STORAGE_WARN_BYTES = 512L * 1024L * 1024L
    private const val STORAGE_MARGIN_BYTES = 64L * 1024L * 1024L
    private val FILE_URL_EXT_RE = Regex(
        """\.(mp4|mkv|webm|mov|m4v|mp3|m4a|aac|flac|wav|opus|pdf|zip|rar|7z|tar|gz|apk|xapk|iso|exe|dmg|epub|docx?|xlsx?|pptx?|png|jpe?g|webp|gif|m3u8|mpd)(\?|#|$)""",
        RegexOption.IGNORE_CASE
    )
    private val SHA256_HEX_RE = Regex("""^[0-9a-fA-F]{64}$""")
    private val REPR_DIGEST_SHA256_RE = Regex("""sha-256\s*=\s*:([A-Za-z0-9+/=]+):""", RegexOption.IGNORE_CASE)
    private val DIGEST_SHA256_RE = Regex("""sha-256\s*=\s*([A-Za-z0-9+/=]+)""", RegexOption.IGNORE_CASE)
    private val GH_RELEASE_DL_RE = Regex("""^https?://github\.com/([^/]+)/([^/]+)/releases/(?:download/([^/]+)|latest/download)/([^?#]+)""", RegexOption.IGNORE_CASE)
    private val GH_RELEASE_PAGE_RE = Regex("""^https?://github\.com/([^/]+)/([^/]+)/releases(?:/tag/([^/?#]+))?""", RegexOption.IGNORE_CASE)
    private val COPY_SUFFIX_RE = Regex("""\s*(?:\(\d+\)|_\d+)(?=\.[^.]+$)""")
    private val RCD_FILENAME_RE = Regex("""filename\*?=(?:UTF-8''|")?([^";&\s]+)""", RegexOption.IGNORE_CASE)

    /** True when the device is plugged into AC, USB, or wireless power. */
    fun isCharging(ctx: Context): Boolean {
        val intent = runCatching {
            ctx.applicationContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return true
        val plugged = intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
        return plugged != 0
    }

    /** True during off-peak night window (12:00 AM – 6:00 AM local time). */
    fun isInNightWindow(): Boolean {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return hour in 0..5
    }

    /** Milliseconds until the next 12:00 AM night window opens (0 if already inside window). */
    fun msUntilNightWindow(): Long {
        val cal = java.util.Calendar.getInstance()
        if (cal.get(java.util.Calendar.HOUR_OF_DAY) in 0..5) return 0L
        val now = cal.timeInMillis
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 5)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return (cal.timeInMillis - now).coerceAtLeast(1_000L)
    }

    /** True when the active network is Wi-Fi, Ethernet, or unmetered. */
    fun isWifiOrUnmetered(ctx: Context): Boolean {
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Available bytes on the downloads storage volume, or -1 if unavailable. */
    fun freeBytes(ctx: Context): Long = runCatching {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
        StatFs(dir.path).availableBytes
    }.getOrDefault(-1L)

    fun isLowStorage(ctx: Context): Boolean {
        val free = freeBytes(ctx)
        return free in 0L until LOW_STORAGE_WARN_BYTES
    }

    /** Throws a clear storage diagnostic error when device free space is insufficient for [neededBytes]. */
    fun ensureStorageSpace(ctx: Context, neededBytes: Long = -1L) {
        val free = freeBytes(ctx)
        if (free < 0L) return
        val required = if (neededBytes > 0L) neededBytes + STORAGE_MARGIN_BYTES else MIN_SAFE_FREE_BYTES
        if (free < required) {
            val msg = if (neededBytes > 0L) {
                "Not enough storage (need ${formatBytes(neededBytes)}, only ${formatBytes(free)} free)"
            } else {
                "Storage critically low (${formatBytes(free)} free) · Free up space and retry"
            }
            throw IllegalStateException(msg)
        }
    }

    private val githubApiClient: okhttp3.OkHttpClient by lazy {
        AurexHttp.shared.newBuilder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** Max file size for automatic background SHA-256 verification (2 GB) to avoid heavy flash churn on huge ISOs. */
    const val AUTO_HASH_MAX_BYTES = 2L * 1024L * 1024L * 1024L

    /** Computes SHA-256 hex digest of [file] with an adaptive buffer and abort check. Call off the main thread. */
    fun sha256(file: File, shouldAbort: () -> Boolean = { false }): String? {
        if (!file.isFile) return null
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            val bufSize = if (PerfTier.low) 64 * 1024 else 256 * 1024
            val buf = ByteArray(bufSize)
            FileInputStream(file).use { ins ->
                while (true) {
                    if (shouldAbort()) return@runCatching null
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            bytesToHex(md.digest())
        }.getOrNull()
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[b ushr 4]
            chars[i * 2 + 1] = hex[b and 0xF]
        }
        return chars.concatToString()
    }

    private fun decodeSha256Token(raw: String?): String? {
        val t = raw.orEmpty().trim().removePrefix("sha256:").removePrefix("SHA256:").trim()
        if (t.isEmpty()) return null
        if (SHA256_HEX_RE.matches(t)) return t.lowercase(Locale.US)
        val decoded = runCatching { android.util.Base64.decode(t, android.util.Base64.DEFAULT) }.getOrNull()
        return if (decoded != null && decoded.size == 32) bytesToHex(decoded) else null
    }

    /**
     * Zero-cost extraction of official SHA-256 from already-received HTTP headers
     * (`Repr-Digest`, `Digest`, `x-amz-checksum-sha256`, `x-checksum-sha256`, `x-sha256`).
     */
    fun extractHeaderSha256(headers: okhttp3.Headers): String? {
        headers["Repr-Digest"]?.let { v ->
            REPR_DIGEST_SHA256_RE.find(v)?.groupValues?.get(1)?.let { b64 ->
                decodeSha256Token(b64)?.let { return it }
            }
        }
        headers["Digest"]?.let { v ->
            DIGEST_SHA256_RE.find(v)?.groupValues?.get(1)?.let { b64 ->
                decodeSha256Token(b64)?.let { return it }
            }
        }
        for (name in listOf("x-amz-checksum-sha256", "x-checksum-sha256", "x-sha256")) {
            headers[name]?.let { v -> decodeSha256Token(v)?.let { return it } }
        }
        return null
    }

    /** Strips local duplicate numbering (`file (1).apk` -> `file.apk`) so multi-download matching stays exact. */
    fun cleanAssetName(name: String?): String =
        name.orEmpty().trim().replace(COPY_SUFFIX_RE, "")

    private fun extractRcdFilename(url: String): String {
        return runCatching {
            val q = url.substringAfter('?', "")
            if (q.isEmpty()) return@runCatching ""
            val decoded = java.net.URLDecoder.decode(q, "UTF-8")
            RCD_FILENAME_RE.find(decoded)?.groupValues?.get(1)?.trim('"')?.trim().orEmpty()
        }.getOrDefault("")
    }

    /**
     * For GitHub Release asset downloads ONLY (both `github.com/.../releases/download/...` AND
     * CDN-redirected `release-assets.githubusercontent.com` / `objects.githubusercontent.com` URLs),
     * fetches the exact per-asset `digest` ("sha256:...") from GitHub's Releases API.
     * Matches by exact asset filename (and byte size when searching across multiple releases).
     */
    fun fetchGithubReleaseSha256(
        downloadUrl: String,
        pageReferer: String? = null,
        originalFileName: String? = null,
        fileSizeBytes: Long = -1L
    ): String? {
        val dlUrl = downloadUrl.trim()
        val refUrl = pageReferer.orEmpty().trim()
        val mDl = GH_RELEASE_DL_RE.find(dlUrl)
        val isGhCdn = dlUrl.contains("githubusercontent.com", ignoreCase = true)
        val mRef = if (mDl == null && (isGhCdn || dlUrl.contains("github.com", true))) GH_RELEASE_PAGE_RE.find(refUrl) else null

        val owner: String
        val repo: String
        val tag: String
        val rawAsset: String
        if (mDl != null) {
            owner = mDl.groupValues[1]
            repo = mDl.groupValues[2]
            tag = mDl.groupValues[3]
            rawAsset = runCatching { java.net.URLDecoder.decode(mDl.groupValues[4], "UTF-8") }.getOrDefault(mDl.groupValues[4])
        } else if (mRef != null) {
            owner = mRef.groupValues[1]
            repo = mRef.groupValues[2]
            tag = mRef.groupValues[3]
            rawAsset = extractRcdFilename(dlUrl)
                .ifBlank { cleanAssetName(originalFileName) }
        } else {
            return null
        }

        val assetName = cleanAssetName(rawAsset.ifBlank { originalFileName })
        if (assetName.isBlank()) return null

        fun matchAssets(assets: org.json.JSONArray?, requireSize: Boolean): String? {
            if (assets == null) return null
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val n = a.optString("name")
                val dl = a.optString("browser_download_url")
                val sz = a.optLong("size", -1L)
                val nameHit = n.equals(assetName, ignoreCase = true) || dl == dlUrl
                if (!nameHit) continue
                if (requireSize && fileSizeBytes > 0L && sz > 0L && sz != fileSizeBytes) continue
                return decodeSha256Token(a.optString("digest"))
            }
            return null
        }

        val apiUrl = when {
            tag.isNotBlank() -> "https://api.github.com/repos/$owner/$repo/releases/tags/$tag"
            mDl != null -> "https://api.github.com/repos/$owner/$repo/releases/latest"
            else -> "https://api.github.com/repos/$owner/$repo/releases?per_page=10"
        }
        return runCatching {
            val req = okhttp3.Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AurexBrowser/4.1.0")
                .build()
            githubApiClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val body = r.body?.string().orEmpty().trim()
                if (body.isEmpty()) return@use null
                if (body.startsWith("[")) {
                    val rels = org.json.JSONArray(body)
                    // First pass: exact name + exact byte size (eliminates ambiguity across versions!)
                    for (j in 0 until rels.length()) {
                        val hit = matchAssets(rels.optJSONObject(j)?.optJSONArray("assets"), requireSize = true)
                        if (hit != null) return@use hit
                    }
                    // Second pass only if there's a unique single match by name across recent releases
                    var uniqueHit: String? = null
                    var hits = 0
                    for (j in 0 until rels.length()) {
                        val h = matchAssets(rels.optJSONObject(j)?.optJSONArray("assets"), requireSize = false)
                        if (h != null) { uniqueHit = h; hits++ }
                    }
                    if (hits == 1) uniqueHit else null
                } else {
                    matchAssets(org.json.JSONObject(body).optJSONArray("assets"), requireSize = false)
                }
            }
        }.getOrNull()
    }

    fun isSha256Hex(raw: String?): Boolean = !raw.isNullOrBlank() && SHA256_HEX_RE.matches(raw.trim())

    private val NON_HASH_EXT = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv", "m3u8", "mpd",
        "mp3", "m4a", "aac", "ogg", "oga", "flac", "wav", "opus", "wma",
        "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "heic", "avif", "ico"
    )

    /** True for software/archive/document files that websites actually publish SHA-256 checksums for (skips videos/audio/images). */
    fun isHashableFile(fileName: String?): Boolean {
        val ext = fileName.orEmpty().substringAfterLast('.', "").lowercase(Locale.US)
        return ext.isEmpty() || ext !in NON_HASH_EXT
    }

    /**
     * Zero-reflow DOM checksum scanner run once on the active downloading webpage:
     *  1. Checks `document.body.textContent` first (0 layout reflow): exits in <0.1ms when no
     *     checksum keyword exists on the page (99% of websites).
     *  2. Only when a checksum keyword exists, reads visible `innerText` and scores 64-hex SHA-256
     *     candidates against both the local filename and URL filename while excluding signing certs.
     */
    fun pageSha256Script(fileName: String, urlFileName: String = ""): String {
        val safeName = org.json.JSONObject.quote(cleanAssetName(fileName))
        val safeUrlName = org.json.JSONObject.quote(cleanAssetName(urlFileName))
        return """(function(){try{
var host=(location.hostname||'').toLowerCase();
// GitHub Releases is verified authoritatively via the GitHub Releases API (zero multi-file DOM guesswork).
if(host==='github.com'||host.endsWith('.github.com'))return '';
var b=document.body;if(!b)return '';
var raw=b.textContent||'';
if(raw.length<64)return '';
var probe=raw.length>300000?raw.slice(0,300000).toLowerCase():raw.toLowerCase();
if(probe.indexOf('sha256')<0&&probe.indexOf('sha-256')<0&&probe.indexOf('sha 256')<0&&probe.indexOf('checksum')<0&&probe.indexOf('digest')<0)return '';
var txt=b.innerText||raw;
if(txt.length>250000)txt=txt.slice(0,250000);
var fn=($safeName||'').toLowerCase(),un=($safeUrlName||'').toLowerCase();
var names=[];
if(fn.length>=4)names.push(fn);
if(un.length>=4&&un!==fn)names.push(un);
function hasExactName(s){
 for(var i=0;i<names.length;i++){
  var nm=names[i],p=s.indexOf(nm);
  while(p>=0){
   var bef=p>0?s.charAt(p-1):' ',aft=(p+nm.length<s.length)?s.charAt(p+nm.length):' ';
   if(!/[a-z0-9._-]/.test(bef)&&!/[a-z0-9._-]/.test(aft))return true;
   p=s.indexOf(nm,p+1);
  }
 }
 return false;
}
var HEX=/\b[0-9a-fA-F]{64}\b/g;
var CERT_RE=/(certificate|signer|signing|signature|public\s*key|fingerprint)/i;
var OTHER_HASH_RE=/sha[-_\s]?(1|512|384)|md5/i;
var lines=txt.split(/\r?\n/);
var allHashes={},allCount=0,singleCandidate='';
// Pass 1: Strict same-line match ("<sha256>  filename.apk" or "filename.apk: <sha256>") — 100% accurate on multi-file pages!
var lineMatches=[];
for(var li=0;li<lines.length;li++){
 var ln=lines[li];
 if(ln.length<64)continue;
 var llow=ln.toLowerCase();
 HEX.lastIndex=0;
 var hs=[],m;
 while((m=HEX.exec(ln))!==null){
  var h=m[0].toLowerCase();
  if(!/[0-9]/.test(h)||!/[a-f]/.test(h))continue;
  if(CERT_RE.test(llow.slice(Math.max(0,m.index-60),m.index)))continue;
  if(OTHER_HASH_RE.test(llow.slice(Math.max(0,m.index-24),m.index))&&!/sha[-_\s]?256/.test(llow.slice(Math.max(0,m.index-24),m.index)))continue;
  hs.push(h);
  if(!allHashes[h]){allHashes[h]=1;allCount++;singleCandidate=h;}
 }
 if(hs.length===1&&hasExactName(llow)){
  lineMatches.push(hs[0]);
 }
}
if(lineMatches.length===1)return lineMatches[0];
if(lineMatches.length>1){
 var first=lineMatches[0],same=true;
 for(var j=1;j<lineMatches.length;j++){if(lineMatches[j]!==first){same=false;break;}}
 if(same)return first;
 return '';
}
// Pass 2: Same DOM row/card (<tr> or <li>) containing exact filename AND exactly 1 hash!
if(names.length>0){
 var rows=document.querySelectorAll('tr,li');
 var rowMatches=[];
 for(var ri=0;ri<rows.length&&ri<400;ri++){
  var rt=(rows[ri].innerText||'');
  if(rt.length<64||rt.length>600)continue;
  var rlow=rt.toLowerCase();
  if(!hasExactName(rlow))continue;
  HEX.lastIndex=0;
  var rhs=[],rm;
  while((rm=HEX.exec(rt))!==null){
   var rh=rm[0].toLowerCase();
   if(!/[0-9]/.test(rh)||!/[a-f]/.test(rh))continue;
   if(CERT_RE.test(rlow.slice(Math.max(0,rm.index-60),rm.index)))continue;
   if(rhs.indexOf(rh)<0)rhs.push(rh);
  }
  if(rhs.length===1)rowMatches.push(rhs[0]);
 }
 if(rowMatches.length===1)return rowMatches[0];
}
// Pass 3: Multi-file pages (2+ distinct hashes) WITHOUT an exact same-line/same-row filename match -> NEVER guess!
if(allCount!==1)return '';
// Single-hash page only: accept if explicitly labelled SHA-256 near the sole hash
var low=txt.toLowerCase();
var idx=low.indexOf(singleCandidate);
if(idx<0)return '';
var near=low.slice(Math.max(0,idx-100),Math.min(low.length,idx+164));
if(/sha[-_\s]?256/.test(near)&&!CERT_RE.test(low.slice(Math.max(0,idx-70),idx)))return singleCandidate;
return '';
}catch(e){return '';}})()"""
    }

    /** Converts raw network / HTTP / disk exceptions into concise, actionable failure diagnostics. */
    fun diagnoseFailure(e: Throwable?): String {
        val raw = e?.message.orEmpty().trim()
        val low = raw.lowercase(Locale.US)
        return when {
            raw.startsWith("Not enough storage") || raw.startsWith("Storage critically low") -> raw
            low.contains("enospc") || low.contains("no space left") ->
                "Storage full · Free up space and retry"
            e is java.net.UnknownHostException || low.contains("unable to resolve host") ->
                "No internet or DNS unreachable · Check your connection"
            e is java.net.SocketTimeoutException || low.contains("timed out") || low.contains("timeout") ->
                "Connection timed out · Server was too slow to respond"
            e is javax.net.ssl.SSLException || low.contains("ssl") || low.contains("handshake") ->
                "Secure SSL handshake failed · Check system clock or network"
            low.contains("403") || low.contains("forbidden") ->
                "Access denied (HTTP 403) · Link may have expired, reload page and retry"
            low.contains("404") || low.contains("not found") ->
                "File not found on server (HTTP 404)"
            low.contains("410") || low.contains("gone") ->
                "Download link expired (HTTP 410) · Reload source page"
            low.contains("429") ->
                "Too many requests (HTTP 429) · Lower connections or retry in a moment"
            low.contains("503") || low.contains("502") || low.contains("500") ->
                "Server temporarily unavailable · Retry in a moment"
            low.contains("connection reset") || low.contains("broken pipe") || low.contains("ended early") ->
                "Connection dropped mid-transfer · Tap retry to resume"
            raw.isNotBlank() -> raw.take(160)
            else -> "Download failed · Tap retry"
        }
    }

    /** Extracts a downloadable HTTP(S) URL from clipboard text (direct file link or supported video page). */
    fun extractDownloadableClipboardUrl(raw: String?): String? {
        val t = raw.orEmpty().trim()
        if (t.length !in 12..1024 || t.contains('\n') || t.contains(' ')) return null
        if (!t.startsWith("http://", true) && !t.startsWith("https://", true)) return null
        val isDirectFile = FILE_URL_EXT_RE.containsMatchIn(t)
        val isSupportedVideo = YtDlpEngine.isItemUrl(t)
        return if (isDirectFile || isSupportedVideo) t else null
    }

    /** Opens the public Downloads/AurexBrowser folder in Android's Files app (with safe fallback). */
    fun openDownloadsFolder(ctx: Context): Boolean {
        val intents = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 26) {
            val docUri = DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Download/AurexBrowser"
            )
            intents.add(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        intents.add(
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (i in intents) {
            if (runCatching { ctx.startActivity(i) }.isSuccess) return true
        }
        return false
    }
}
