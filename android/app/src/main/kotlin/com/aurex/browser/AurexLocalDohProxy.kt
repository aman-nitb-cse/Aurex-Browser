package com.aurex.browser

import android.os.Handler
import android.os.Looper
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.Dns
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight local loopback HTTP / HTTPS CONNECT proxy (`127.0.0.1:<ephemeralPort>`) wired into
 * Chromium WebView via `ProxyController.setProxyOverride` whenever Aurex DoH is enabled.
 *
 * - HTTPS (`CONNECT host:443`): resolves `host` via `AurexDns.lookup(host)` and pipes encrypted TLS
 *   bytes bidirectionally (zero MITM, 100% end-to-end TLS intact).
 * - Plain HTTP (`GET http://host/path`): resolves `host` via `AurexDns.lookup(host)` and forwards
 *   directly to the origin IP.
 * - Falls back automatically to `Dns.SYSTEM` if DoH is temporarily unreachable.
 */
object AurexLocalDohProxy {
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newCachedThreadPool { r ->
        Thread(r, "aurex-doh-proxy").apply { isDaemon = true }
    }

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var listenPort: Int = 0
    @Volatile private var proxyApplied: Boolean = false

    fun syncWithDns() {
        val dohActive = AurexDns.activeEndpoint().isNotEmpty()
        if (dohActive) {
            ensureStartedAndApplied()
        } else {
            stopAndClear()
        }
    }

    private fun ensureStartedAndApplied() {
        val port = synchronized(lock) {
            if (!running.get() || serverSocket == null || serverSocket?.isClosed == true) {
                val ss = runCatching {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                    }
                }.getOrNull() ?: return
                serverSocket = ss
                listenPort = ss.localPort
                running.set(true)
                ioExec.execute { acceptLoop(ss) }
            }
            listenPort
        }
        if (port > 0 && !proxyApplied) {
            applyWebViewProxy(port)
        }
    }

    private fun stopAndClear() {
        val hadProxy = synchronized(lock) {
            running.set(false)
            runCatching { serverSocket?.close() }
            serverSocket = null
            listenPort = 0
            val was = proxyApplied
            proxyApplied = false
            was
        }
        if (hadProxy) {
            clearWebViewProxy()
        }
    }

    private fun applyWebViewProxy(port: Int) {
        mainHandler.post {
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return@post
                val cfg = ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:$port")
                    .addBypassRule("<local>")
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("::1")
                    .addBypassRule("aurex-ext.local")
                    .build()
                ProxyController.getInstance().setProxyOverride(cfg, ioExec) {
                    proxyApplied = true
                }
            }
        }
    }

    private fun clearWebViewProxy() {
        mainHandler.post {
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return@post
                ProxyController.getInstance().clearProxyOverride(ioExec) {}
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val client = runCatching { ss.accept() }.getOrNull() ?: break
            ioExec.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = 90_000
            val cin = BufferedInputStream(client.getInputStream(), 8192)
            val cout = client.getOutputStream()

            val headerBytes = readHeaderBlock(cin) ?: return
            val headerText = String(headerBytes, Charsets.ISO_8859_1)
            val firstLineEnd = headerText.indexOf("\r\n")
            if (firstLineEnd <= 0) return
            val requestLine = headerText.substring(0, firstLineEnd)
            val parts = requestLine.split(' ')
            if (parts.size < 3) return
            val method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val version = parts[2]

            if (method == "CONNECT") {
                val (host, port) = parseHostPort(target, 443)
                if (host.isEmpty()) return
                val upstream = connectViaDoh(host, port)
                if (upstream == null) {
                    cout.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    cout.flush()
                    return
                }
                upstream.use { remote ->
                    cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    cout.flush()
                    tunnelBidirectional(client, cin, cout, remote)
                }
            } else {
                val parsed = parseHttpAbsoluteTarget(target)
                val host = parsed?.first ?: extractHostHeader(headerText).first
                val port = parsed?.second ?: extractHostHeader(headerText).second
                val path = parsed?.third ?: target
                if (host.isEmpty()) return
                val upstream = connectViaDoh(host, port)
                if (upstream == null) {
                    cout.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    cout.flush()
                    return
                }
                upstream.use { remote ->
                    val rout = remote.getOutputStream()
                    val restHeaders = headerText.substring(firstLineEnd + 2)
                        .replace(Regex("(?im)^Proxy-Connection:.*\\r\\n"), "")
                    val rewritten = "$method $path $version\r\n$restHeaders"
                    rout.write(rewritten.toByteArray(Charsets.ISO_8859_1))
                    rout.flush()
                    tunnelBidirectional(client, cin, cout, remote)
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
        }
    }

    private fun connectViaDoh(host: String, port: Int): Socket? {
        val addrs = runCatching { AurexDns.lookup(host) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: runCatching { Dns.SYSTEM.lookup(host) }.getOrNull()
            ?: return null
        // Prefer IPv4 first on mobile networks where IPv6 routes often blackhole.
        val ordered = addrs.sortedBy { if (it.address.size == 4) 0 else 1 }
        for (addr in ordered.take(3)) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.soTimeout = 90_000
                s.connect(InetSocketAddress(addr, port), 10_000)
                return s
            } catch (_: Throwable) {
                runCatching { s.close() }
            }
        }
        return null
    }

    private fun tunnelBidirectional(client: Socket, cin: InputStream, cout: OutputStream, remote: Socket) {
        val rin = remote.getInputStream()
        val rout = remote.getOutputStream()
        val f = ioExec.submit {
            copyStream(cin, rout)
            runCatching { remote.shutdownOutput() }
        }
        try {
            copyStream(rin, cout)
            runCatching { client.shutdownOutput() }
        } finally {
            runCatching { f.get() }
        }
    }

    private fun copyStream(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16_384)
        try {
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Throwable) {
        }
    }

    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(512)
        var state = 0
        while (out.size() < 32_768) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) return out.toByteArray()
        }
        return null
    }

    private fun parseHostPort(raw: String, defaultPort: Int): Pair<String, Int> {
        val t = raw.trim()
        if (t.startsWith("[")) {
            val end = t.indexOf(']')
            if (end > 1) {
                val host = t.substring(1, end)
                val port = t.substring(end + 1).removePrefix(":").toIntOrNull() ?: defaultPort
                return host to port
            }
        }
        val colon = t.lastIndexOf(':')
        return if (colon > 0) {
            val host = t.substring(0, colon)
            val port = t.substring(colon + 1).toIntOrNull() ?: defaultPort
            host to port
        } else {
            t to defaultPort
        }
    }

    private fun parseHttpAbsoluteTarget(target: String): Triple<String, Int, String>? {
        val low = target.lowercase(Locale.US)
        if (!low.startsWith("http://")) return null
        val rest = target.substring(7)
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else "/"
        val (h, p) = parseHostPort(authority, 80)
        return if (h.isNotEmpty()) Triple(h, p, path) else null
    }

    private fun extractHostHeader(headers: String): Pair<String, Int> {
        for (line in headers.split("\r\n")) {
            if (line.startsWith("Host:", ignoreCase = true)) {
                return parseHostPort(line.substring(5).trim(), 80)
            }
        }
        return "" to 80
    }
}
