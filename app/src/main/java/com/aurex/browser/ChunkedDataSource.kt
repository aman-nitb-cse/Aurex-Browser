package com.aurex.browser

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.internal.http2.StreamResetException
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CDN-optimal DNS resolver for video streaming:
 *  - Uses Android's local ISP DNS first so YouTube, Cloudflare, Akamai, and streaming CDNs route to the
 *    nearest low-latency local POP matching the user's real IP (eliminates DoH geo-mismatch 403 & slow POPs).
 *  - Automatically falls back to [AurexDns] (DoH) if ISP DNS fails or returns a sinkhole/loopback IP
 *    (0.0.0.0 / 127.x.x.x), so ISP-blocked streaming sites still connect seamlessly.
 */
internal object StreamDns : Dns {
    private data class DnsEntry(val addrs: List<InetAddress>, val expiresAt: Long)
    private val cache = ConcurrentHashMap<String, DnsEntry>()
    private const val TTL_MS = 300_000L

    private fun isSinkhole(addr: InetAddress): Boolean {
        val b = addr.address
        if (b.size == 4) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            val b3 = b[3].toInt() and 0xFF
            if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) return true
            if (b0 == 127) return true
        }
        return addr.isAnyLocalAddress || addr.isLoopbackAddress
    }

    /** Prefer IPv4 ahead of IPv6 to eliminate 5-10s IPv6 blackhole stalls on mobile & dual-stack Wi-Fi networks. */
    private fun preferIpv4(list: List<InetAddress>): List<InetAddress> {
        if (list.size <= 1) return list
        val v4 = ArrayList<InetAddress>(list.size)
        val v6 = ArrayList<InetAddress>(list.size)
        for (a in list) {
            if (a is Inet4Address) v4.add(a) else v6.add(a)
        }
        if (v4.isEmpty() || v6.isEmpty()) return list
        v4.addAll(v6)
        return v4
    }

    fun clearCache() { cache.clear() }

    override fun lookup(hostname: String): List<InetAddress> {
        val h = hostname.trim()
        val key = h.lowercase()
        if (key == "localhost") return Dns.SYSTEM.lookup(h)
        val now = android.os.SystemClock.elapsedRealtime()
        cache[key]?.let { entry ->
            if (now < entry.expiresAt && entry.addrs.isNotEmpty()) return entry.addrs
        }
        val sys = runCatching { Dns.SYSTEM.lookup(h) }.getOrNull()
        val resolved = when {
            !sys.isNullOrEmpty() && sys.none { isSinkhole(it) } -> preferIpv4(sys)
            else -> {
                val doh = runCatching { AurexDns.lookup(h) }.getOrNull()
                when {
                    !doh.isNullOrEmpty() -> preferIpv4(doh)
                    !sys.isNullOrEmpty() -> preferIpv4(sys)
                    else -> null
                }
            }
        } ?: throw UnknownHostException("Unable to resolve host: $h")
        if (cache.size > 128) cache.clear()
        cache[key] = DnsEntry(resolved, now + TTL_MS)
        return resolved
    }
}

/**
 * Rock-solid pooled OkHttp DataSource for ExoPlayer / Media3 across ALL streaming websites:
 *  - Reuses warm TCP + TLS sessions across chunks, HLS/DASH segments, audio+video tracks, and seeks.
 *  - Handles up to 8 HTTP redirects safely, stripping `Cookie` & `Authorization` when crossing to a
 *    different host (prevents S3 / BunnyCDN / Cloudflare R2 / Streamtape 400/403 rejections).
 *  - Automatically falls back to HTTP/1.1 if a CDN drops HTTP/2 with `RST_STREAM` / `ProtocolException`.
 *  - Transparently reconnects mid-stream (`Range: bytes=curPos-`) on dropped keep-alive sockets.
 *  - Cancels in-flight sockets IMMEDIATELY on timeline seek / close (zero scrub stall).
 */
class OkHttpStreamDataSource(
    private val defaultHeaders: Map<String, String> = emptyMap(),
    private val userAgent: String? = null
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentCall: Call? = null
    private var currentResponse: Response? = null
    private var responseStream: InputStream? = null
    private var activeSpec: DataSpec? = null
    private var opened = false
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var currentPos = 0L
    private var lastUri: Uri? = null
    private var respHeaders: Map<String, List<String>> = emptyMap()
    private var useHttp1 = false
    private var supportsRange = false
    @Volatile var lastResponseCode: Int = 0
        private set

    private fun sameSiteHost(h1: String?, h2: String?): Boolean {
        val a = h1?.lowercase()?.removePrefix("www.").orEmpty()
        val b = h2?.lowercase()?.removePrefix("www.").orEmpty()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val pa = a.split('.')
        val pb = b.split('.')
        if (pa.size >= 2 && pb.size >= 2) {
            return pa[pa.lastIndex] == pb[pb.lastIndex] && pa[pa.lastIndex - 1] == pb[pb.lastIndex - 1]
        }
        return false
    }

    private fun buildRequest(
        targetUrl: String,
        dataSpec: DataSpec,
        pos: Long,
        len: Long,
        stripSensitive: Boolean = false
    ): Request {
        val rb = Request.Builder().url(targetUrl)
        val ua = userAgent?.takeIf { it.isNotBlank() } ?: defaultHeaders["User-Agent"]
        if (!ua.isNullOrBlank()) rb.header("User-Agent", ua)
        var hasAccept = false
        for ((k, v) in defaultHeaders) {
            if (k.equals("User-Agent", true)) continue
            if (stripSensitive && (k.equals("Cookie", true) || k.equals("Authorization", true))) continue
            if (k.equals("Accept", true)) hasAccept = true
            rb.header(k, v)
        }
        for ((k, v) in dataSpec.httpRequestHeaders) {
            if (stripSensitive && (k.equals("Cookie", true) || k.equals("Authorization", true))) continue
            if (k.equals("Accept", true)) hasAccept = true
            rb.header(k, v)
        }
        if (!hasAccept) rb.header("Accept", "*/*")
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            rb.header("Accept-Encoding", "identity")
        }
        if (pos > 0L || len != C.LENGTH_UNSET.toLong()) {
            val start = pos.coerceAtLeast(0L)
            val range = if (len != C.LENGTH_UNSET.toLong()) {
                "bytes=$start-${start + len - 1L}"
            } else {
                "bytes=$start-"
            }
            rb.header("Range", range)
        }
        if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD) rb.head() else rb.get()
        return rb.build()
    }

    private fun executeSingle(req: Request, dataSpec: DataSpec): Response {
        val client = if (useHttp1) streamClientH1 else streamClient
        val call = client.newCall(req)
        currentCall = call
        return try {
            call.execute()
        } catch (e: IOException) {
            val isH2Reset = !useHttp1 && (e is StreamResetException || e is ProtocolException || e is EOFException)
            if (isH2Reset && !Thread.currentThread().isInterrupted) {
                useHttp1 = true
                closeConnectionOnly()
                val h1Call = streamClientH1.newCall(req)
                currentCall = h1Call
                try {
                    h1Call.execute()
                } catch (e2: IOException) {
                    closeQuietly()
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e2, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN
                    )
                }
            } else {
                closeQuietly()
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
        }
    }

    private fun executeFollowingRedirects(dataSpec: DataSpec, pos: Long, len: Long): Response {
        var curUrl = dataSpec.uri.toString()
        val origHost = dataSpec.uri.host
        var stripSensitive = false
        for (hop in 0 until 8) {
            val req = buildRequest(curUrl, dataSpec, pos, len, stripSensitive)
            val resp = executeSingle(req, dataSpec)
            val code = resp.code
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = resp.header("Location")?.trim()
                val resolved = if (!loc.isNullOrEmpty()) resp.request.url.resolve(loc)?.toString() else null
                runCatching { resp.close() }
                if (resolved.isNullOrEmpty()) {
                    throw HttpDataSource.InvalidResponseCodeException(
                        code, resp.message, null, resp.headers.toMultimap(), dataSpec, ByteArray(0)
                    )
                }
                val nextHost = runCatching { Uri.parse(resolved).host }.getOrNull()
                if (!sameSiteHost(origHost, nextHost)) stripSensitive = true
                curUrl = resolved
                continue
            }
            return resp
        }
        closeQuietly()
        throw HttpDataSource.HttpDataSourceException(
            "Too many redirects",
            dataSpec,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
    }

    override fun open(dataSpec: DataSpec): Long {
        activeSpec = dataSpec
        lastUri = dataSpec.uri
        currentPos = dataSpec.position.coerceAtLeast(0L)
        lastResponseCode = 0
        supportsRange = false
        transferInitializing(dataSpec)

        val response = executeFollowingRedirects(dataSpec, currentPos, dataSpec.length)
        currentResponse = response
        respHeaders = response.headers.toMultimap()
        lastUri = Uri.parse(response.request.url.toString())

        val code = response.code
        lastResponseCode = code
        if (code == 416) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "Requested range not satisfiable (416)",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        if (code < 200 || code > 299) {
            val bodyBytes = runCatching { response.body?.bytes() ?: ByteArray(0) }.getOrDefault(ByteArray(0))
            closeQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                code, response.message, null, respHeaders, dataSpec, bodyBytes
            )
        }

        val body = response.body ?: run {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "Empty HTTP body", dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        val ins = body.byteStream()
        var contentLen = body.contentLength()
        supportsRange = code == 206 || response.header("Accept-Ranges").equals("bytes", ignoreCase = true)

        // If server ignored Range and returned 200 from byte 0 on a small offset, skip cleanly;
        // never synchronously drain huge byte offsets inside open().
        if (code == 200 && dataSpec.position > 0L) {
            if (dataSpec.position > 1_536L * 1024L) {
                closeQuietly()
                throw HttpDataSource.HttpDataSourceException(
                    "Server ignored Range header at offset ${dataSpec.position}",
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            var toSkip = dataSpec.position
            val scratch = ByteArray(16384)
            while (toSkip > 0L) {
                val r = ins.read(scratch, 0, minOf(toSkip, scratch.size.toLong()).toInt())
                if (r < 0) break
                toSkip -= r
            }
            if (contentLen >= 0L) contentLen = (contentLen - dataSpec.position).coerceAtLeast(0L)
        }

        responseStream = ins
        bytesRemaining = when {
            code == 200 -> if (contentLen >= 0L) contentLen else C.LENGTH_UNSET.toLong()
            contentLen >= 0L -> contentLen
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    /** Seamlessly reconnects at [currentPos] if a keep-alive / HTTP/2 socket drops mid-read. */
    private fun tryReconnectMidStream(): Boolean {
        val sp = activeSpec ?: return false
        if (!supportsRange || sp.httpMethod != DataSpec.HTTP_METHOD_GET) return false
        if (bytesRemaining == 0L || Thread.currentThread().isInterrupted) return false
        val targetUrl = (lastUri ?: sp.uri).toString()
        val strip = !sameSiteHost(sp.uri.host, lastUri?.host)
        val remLen = if (bytesRemaining == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else bytesRemaining
        closeConnectionOnly()
        useHttp1 = true
        return runCatching {
            val req = buildRequest(targetUrl, sp, currentPos, remLen, stripSensitive = strip)
            val call = streamClientH1.newCall(req)
            currentCall = call
            val resp = call.execute()
            if (resp.code != 206 && !(resp.code == 200 && currentPos == 0L)) {
                runCatching { resp.close() }
                return@runCatching false
            }
            val b = resp.body ?: run {
                runCatching { resp.close() }
                return@runCatching false
            }
            currentResponse = resp
            responseStream = b.byteStream()
            lastResponseCode = resp.code
            val cl = b.contentLength()
            if (bytesRemaining == C.LENGTH_UNSET.toLong() && cl >= 0L) {
                bytesRemaining = cl
            }
            true
        }.getOrDefault(false)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        var retries = 0
        while (true) {
            val stream = responseStream ?: return C.RESULT_END_OF_INPUT
            val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), bytesRemaining).toInt()
            val n = try {
                stream.read(buffer, offset, toRead)
            } catch (e: IOException) {
                if (retries < 2 && tryReconnectMidStream()) {
                    retries++
                    continue
                }
                val sp = activeSpec
                if (sp != null) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e, sp, HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                throw e
            }
            if (n < 0) {
                if (bytesRemaining != C.LENGTH_UNSET.toLong() && bytesRemaining > 0L && retries < 2 && tryReconnectMidStream()) {
                    retries++
                    continue
                }
                return C.RESULT_END_OF_INPUT
            }
            currentPos += n
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= n
            bytesTransferred(n)
            return n
        }
    }

    override fun getUri(): Uri? = lastUri

    override fun getResponseHeaders(): Map<String, List<String>> = respHeaders

    override fun close() {
        val wasOpen = opened
        opened = false
        closeQuietly()
        if (wasOpen) transferEnded()
    }

    private fun closeConnectionOnly() {
        runCatching { currentCall?.cancel() }
        currentCall = null
        runCatching { responseStream?.close() }
        responseStream = null
        runCatching { currentResponse?.close() }
        currentResponse = null
    }

    private fun closeQuietly() {
        closeConnectionOnly()
        activeSpec = null
    }

    class Factory(
        private val headers: Map<String, String>,
        private val userAgent: String? = headers["User-Agent"]
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = OkHttpStreamDataSource(headers, userAgent)
    }

    companion object {
        private val streamPool = ConnectionPool(
            if (PerfTier.low) 8 else 24,
            5,
            TimeUnit.MINUTES
        )

        val streamClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(streamPool)
                .dispatcher(Dispatcher().apply {
                    maxRequests = if (PerfTier.low) 16 else 64
                    maxRequestsPerHost = if (PerfTier.low) 8 else 32
                })
                .dns(StreamDns)
                .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build()
        }

        /** Dedicated HTTP/1.1 fallback client for CDNs that drop HTTP/2 streams mid-seek. */
        val streamClientH1: OkHttpClient by lazy {
            streamClient.newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .build()
        }

        /** Standard redirect-following client for Innertube API & CDN verification probes. */
        val apiClient: OkHttpClient by lazy {
            streamClient.newBuilder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .build()
        }

        fun trim() {
            runCatching { streamPool.evictAll() }
            runCatching { StreamDns.clearCache() }
        }
    }
}

/**
 * High-speed adaptive chunked + double-buffered read-ahead HTTP DataSource for throttled CDNs:
 *  - On YouTube (`googlevideo.com` with `clen=`): uses YouTube's native `&range=start-end&rn=N` query
 *    ranged fetches (NO conflicting HTTP Range header!) -> zero throttling, 0ms seeking to any minute,
 *    and exact `Content-Length` without `200 OK` Range quirks!
 *  - On other throttled CDNs (Meta, TikTok, Reddit): splits open-ended streams into ranged chunks
 *    (512 KB -> 2 MB -> 4 MB) with parallel background read-ahead at 15% of each chunk.
 *  - Every other streaming website passes straight through [OkHttpStreamDataSource] with zero overhead.
 */
class ChunkedDataSource(
    private val upstream: DataSource,
    private val prefetchFactory: DataSource.Factory? = null,
    private val chunkBytes: Long = DEFAULT_CHUNK,
    private val slowNetwork: Boolean = false
) : DataSource {

    private val unset = C.LENGTH_UNSET.toLong()
    private var spec: DataSpec? = null
    private var lastUri: Uri? = null
    private var chunked = false
    private var ytQueryRange = false
    private var upOpen = false
    private var pos = 0L
    private var reqEnd = unset
    private var total = unset
    private var gotInChunk = false
    private var chunksDone = 0
    private var curChunkStart = 0L
    private var curChunkEnd = 0L

    private var memBuf: ByteArray? = null
    private var memPos = 0
    private var memLen = 0

    private var prefFuture: Future<PrefetchedChunk?>? = null
    private var prefStart = -1L
    private var prefCancel: AtomicBoolean? = null

    private class PrefetchedChunk(val start: Long, val data: ByteArray, val length: Int)

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    private fun isYoutubeGvs(uri: Uri): Boolean {
        val h = (uri.host ?: "").lowercase()
        return h == "googlevideo.com" || h.endsWith(".googlevideo.com")
    }

    private fun isManifestOrSeg(uri: Uri): Boolean {
        val path = (uri.path ?: "").lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".ts") ||
            path.endsWith(".m4s") || path.endsWith(".cmfv") || path.endsWith(".cmfa") ||
            path.endsWith(".vtt") || path.endsWith(".srt")
    }

    private fun shouldChunk(dataSpec: DataSpec): Boolean {
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) return false
        val uri = dataSpec.uri
        if (isManifestOrSeg(uri)) return false
        val host = (uri.host ?: "").lowercase()
        // For YouTube GVS with `clen=`, use query-range chunking even on bounded seeks so seeking never stalls!
        if (isYoutubeGvs(uri)) {
            val clen = uri.getQueryParameter("clen")?.toLongOrNull() ?: -1L
            if (clen > 0L && uri.getQueryParameter("range") == null) return true
        }
        if (dataSpec.length != unset && dataSpec.length <= INITIAL_CHUNK) return false
        return THROTTLED_CDNS.any { host == it || host.endsWith(".$it") }
    }

    private fun buildChunkSpec(base: DataSpec, startPos: Long, len: Long, seq: Int): DataSpec {
        if (ytQueryRange) {
            val endByte = (startPos + len - 1L).coerceAtLeast(startPos)
            val baseStr = base.uri.toString()
            val sep = if ('?' in baseStr) "&" else "?"
            val rangedUri = Uri.parse("${baseStr}${sep}range=${startPos}-${endByte}&rn=${seq}")
            return base.buildUpon()
                .setUri(rangedUri)
                .setPosition(0L)
                .setLength(unset)
                .build()
        }
        return base.buildUpon().setPosition(startPos).setLength(len).build()
    }

    /** Parses `Content-Range: bytes start-end/total` -> Pair(chunkLen, totalSize). */
    private fun parseContentRange(headers: Map<String, List<String>>): Pair<Long, Long>? {
        val cr = headers.entries.firstOrNull { it.key.equals("Content-Range", true) }?.value?.firstOrNull()
            ?: return null
        val afterBytes = cr.substringAfter(' ', "").trim()
        val rangePart = afterBytes.substringBefore('/').trim()
        val totalPart = afterBytes.substringAfter('/', "").trim()
        val tot = totalPart.toLongOrNull() ?: unset
        val start = rangePart.substringBefore('-').trim().toLongOrNull() ?: return null
        val end = rangePart.substringAfter('-', "").trim().toLongOrNull() ?: return null
        val len = (end - start + 1L).coerceAtLeast(0L)
        return len to tot
    }

    override fun open(dataSpec: DataSpec): Long {
        cancelPrefetch()
        clearMemBuf()
        spec = dataSpec
        lastUri = dataSpec.uri
        chunksDone = 0
        ytQueryRange = false
        chunked = shouldChunk(dataSpec)
        if (!chunked) {
            upOpen = true
            return upstream.open(dataSpec)
        }
        pos = dataSpec.position
        reqEnd = if (dataSpec.length == unset) unset else pos + dataSpec.length
        total = unset
        if (isYoutubeGvs(dataSpec.uri) && dataSpec.uri.getQueryParameter("range") == null) {
            val clen = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() ?: -1L
            if (clen > 0L) {
                total = clen
                ytQueryRange = true
            }
        }
        if (total != unset && pos >= total) {
            return 0L
        }
        openChunkWithRetry()
        if (total == unset) {
            if (pos == 0L && upOpen) {
                chunked = false
                val cl = upstream.responseHeaders.entries
                    .firstOrNull { it.key.equals("Content-Length", true) }?.value?.firstOrNull()?.trim()?.toLongOrNull()
                return cl ?: unset
            }
            runCatching { upstream.close() }
            upOpen = false
            chunked = false
            upOpen = true
            return upstream.open(dataSpec)
        }
        maybeStartPrefetch(curChunkEnd)
        val end = if (reqEnd == unset) total else minOf(reqEnd, total)
        return (end - pos).coerceAtLeast(0L)
    }

    private fun currentChunkSize(index: Int): Long = when (index) {
        0 -> minOf(INITIAL_CHUNK, chunkBytes)
        1 -> minOf(SECOND_CHUNK, chunkBytes)
        else -> chunkBytes
    }

    private fun maxPrefetchBytes(): Long = when {
        prefetchFactory == null -> 0L
        slowNetwork -> 512L * 1024
        PerfTier.low -> 1_024L * 1024
        PerfTier.balanced -> 2_560L * 1024
        else -> 4L * 1024 * 1024
    }

    private fun clearMemBuf() {
        memBuf = null
        memPos = 0
        memLen = 0
    }

    private fun cancelPrefetch() {
        prefCancel?.set(true)
        prefFuture?.cancel(true)
        prefFuture = null
        prefCancel = null
        prefStart = -1L
    }

    private fun maybeStartPrefetch(nextPos: Long) {
        val cap = maxPrefetchBytes()
        val factory = prefetchFactory ?: return
        val s = spec ?: return
        if (cap <= 0L || total == unset || prefFuture != null) return
        val limit = if (reqEnd == unset) total else minOf(reqEnd, total)
        if (nextPos >= limit) return
        val wantLen = minOf(currentChunkSize(chunksDone + 1), cap, limit - nextPos)
        if (wantLen < 64L * 1024L) return

        val cancelFlag = AtomicBoolean(false)
        prefCancel = cancelFlag
        prefStart = nextPos
        val useYtQuery = ytQueryRange
        val seq = chunksDone + 1
        val reqSpec = buildChunkSpec(s, nextPos, wantLen, seq)
        prefFuture = runCatching {
            prefetchExec.submit<PrefetchedChunk?> {
                if (cancelFlag.get()) return@submit null
                val ds = factory.createDataSource()
                try {
                    val openedLen = ds.open(reqSpec)
                    if (!useYtQuery && ds is OkHttpStreamDataSource && ds.lastResponseCode != 206) {
                        return@submit null
                    }
                    val targetLen = if (openedLen > 0L) minOf(wantLen, openedLen).toInt() else wantLen.toInt()
                    if (targetLen <= 0) return@submit null
                    val out = ByteArray(targetLen)
                    var got = 0
                    while (got < out.size && !cancelFlag.get() && !Thread.currentThread().isInterrupted) {
                        val k = ds.read(out, got, out.size - got)
                        if (k == C.RESULT_END_OF_INPUT) break
                        if (k > 0) got += k
                    }
                    if (cancelFlag.get() || got <= 0) null else PrefetchedChunk(nextPos, out, got)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { ds.close() }
                }
            }
        }.getOrNull()
    }

    private fun tryConsumePrefetch(): Boolean {
        val f = prefFuture ?: return false
        val expected = prefStart
        prefFuture = null
        prefStart = -1L
        prefCancel = null
        if (expected != pos) {
            f.cancel(true)
            return false
        }
        val res = runCatching { f.get() }.getOrNull() ?: return false
        if (res.start != pos || res.length <= 0) return false
        memBuf = res.data
        memPos = 0
        memLen = res.length
        curChunkStart = pos
        curChunkEnd = pos + res.length
        gotInChunk = true
        return true
    }

    private fun openChunkWithRetry() {
        var attempt = 0
        while (true) {
            try {
                openChunkOnce()
                return
            } catch (e: IOException) {
                runCatching { if (upOpen) upstream.close() }
                upOpen = false
                if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in listOf(401, 403, 404, 410, 416)) {
                    throw e
                }
                if (++attempt > MAX_CHUNK_RETRIES || Thread.currentThread().isInterrupted) throw e
                try {
                    Thread.sleep(160L * (1L shl (attempt - 1)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
    }

    private fun openChunkOnce() {
        val s = spec ?: return
        var len = currentChunkSize(chunksDone)
        if (reqEnd != unset) len = minOf(len, reqEnd - pos)
        if (total != unset) len = minOf(len, total - pos)
        val safeLen = len.coerceAtLeast(1L)
        val d = buildChunkSpec(s, pos, safeLen, chunksDone)
        val openedLen = upstream.open(d)
        upOpen = true
        gotInChunk = false
        curChunkStart = pos
        if (ytQueryRange) {
            val actualLen = openedLen.takeIf { it > 0L } ?: safeLen
            curChunkEnd = pos + minOf(actualLen, safeLen)
        } else {
            val parsedCr = parseContentRange(upstream.responseHeaders)
            if (parsedCr != null) {
                if (total == unset && parsedCr.second != unset) total = parsedCr.second
                val actualLen = parsedCr.first.takeIf { it > 0L } ?: openedLen.takeIf { it > 0L } ?: safeLen
                curChunkEnd = pos + actualLen
            } else {
                curChunkEnd = pos + (openedLen.takeIf { it > 0L } ?: safeLen)
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!chunked) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        var ioRetries = 0
        while (true) {
            val mb = memBuf
            if (mb != null) {
                val avail = memLen - memPos
                if (avail > 0) {
                    val take = minOf(length, avail)
                    System.arraycopy(mb, memPos, buffer, offset, take)
                    memPos += take
                    pos += take
                    if (memPos >= (memLen * 15) / 100) maybeStartPrefetch(curChunkEnd)
                    return take
                }
                clearMemBuf()
                chunksDone++
                if ((reqEnd != unset && pos >= reqEnd) || pos >= total) return C.RESULT_END_OF_INPUT
            }

            if (!upOpen) {
                if ((reqEnd != unset && pos >= reqEnd) || pos >= total) return C.RESULT_END_OF_INPUT
                if (tryConsumePrefetch()) continue
                openChunkWithRetry()
            }

            // Trigger chunk N+1 prefetch at 15% of chunk N for zero-stall chunk boundaries!
            val chunkLen = (curChunkEnd - curChunkStart).coerceAtLeast(1L)
            if (prefFuture == null && (pos - curChunkStart) * 20L >= chunkLen * 3L) {
                maybeStartPrefetch(curChunkEnd)
            }

            val n = try {
                upstream.read(buffer, offset, length)
            } catch (e: IOException) {
                runCatching { upstream.close() }
                upOpen = false
                if (++ioRetries > MAX_CHUNK_RETRIES || Thread.currentThread().isInterrupted) throw e
                try {
                    Thread.sleep(160L * (1L shl (ioRetries - 1)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
                continue
            }
            if (n == C.RESULT_END_OF_INPUT) {
                runCatching { upstream.close() }
                upOpen = false
                if (!gotInChunk && !((reqEnd != unset && pos >= reqEnd) || pos >= total)) {
                    if (++ioRetries <= MAX_CHUNK_RETRIES && !Thread.currentThread().isInterrupted) {
                        try { Thread.sleep(150L * ioRetries) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw IOException("Empty range response at byte $pos")
                        }
                        continue
                    }
                    val sp = spec
                    if (sp != null) {
                        throw HttpDataSource.HttpDataSourceException.createForIOException(
                            IOException("Empty range response at byte $pos"),
                            sp,
                            HttpDataSource.HttpDataSourceException.TYPE_READ
                        )
                    }
                    throw IOException("Empty range response at byte $pos")
                }
                chunksDone++
                if ((reqEnd != unset && pos >= reqEnd) || pos >= total) return C.RESULT_END_OF_INPUT
                continue
            }
            pos += n
            gotInChunk = true
            return n
        }
    }

    override fun getUri(): Uri? = if (chunked) (spec?.uri ?: lastUri) else upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        cancelPrefetch()
        clearMemBuf()
        spec = null
        if (upOpen) runCatching { upstream.close() }
        upOpen = false
    }

    companion object {
        const val INITIAL_CHUNK = 256L * 1024
        const val SECOND_CHUNK = 1_536L * 1024
        const val DEFAULT_CHUNK = 4L * 1024 * 1024
        private const val MAX_CHUNK_RETRIES = 3

        private val THROTTLED_CDNS = arrayOf(
            "googlevideo.com",
            "fbcdn.net",
            "cdninstagram.com",
            "tiktokcdn.com",
            "v.redd.it"
        )

        private val prefetchExec by lazy {
            Executors.newFixedThreadPool(if (PerfTier.low) 1 else 3, ThreadFactory { r ->
                Thread(r, "aurex-stream-prefetch").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY + 1
                }
            })
        }
    }
}
