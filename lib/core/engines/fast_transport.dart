import 'dart:async';
import 'dart:io';
import 'package:http/http.dart' as http;
import 'package:http/io_client.dart';
import '../rust_core_ffi.dart';
import 'dns_engine.dart';
import 'host_policy.dart';
import 'perf_tools.dart';

class _DnsCacheItem {
  final List<InternetAddress> addrs;
  final int expiresAtMs;
  const _DnsCacheItem(this.addrs, this.expiresAtMs);
}

class _RedirectEdgeItem {
  final String resolvedUrl;
  final int expiresAtMs;
  const _RedirectEdgeItem(this.resolvedUrl, this.expiresAtMs);
}

/// Pure-Dart IPv4-first cached DNS resolver matching Kotlin `StreamDns`:
///  - Prefers IPv4 over IPv6 to eliminate dual-stack YouTube/CDN 403s
///  - Transparently falls back to IPv6 on IPv6-only cellular carriers (NAT64)
///  - Detects ISP/adblock sinkhole IPs (`0.0.0.0`, `127.x.x.x`, `::1`) and falls back to DoH
///  - Tracks recently failed CDN edge IPs so retries immediately rotate to healthy edges
class FastDns {
  static const int _ttlMs = 300 * 1000;
  static const int _maxEntries = 256;
  static const int _failPenaltyMs = 30 * 1000;

  static final Map<String, _DnsCacheItem> _cache = <String, _DnsCacheItem>{};
  static final Map<String, Future<List<InternetAddress>>> _inFlight =
      <String, Future<List<InternetAddress>>>{};
  static final Map<String, int> _failedIps = <String, int>{};
  static bool _dohInProgress = false;

  static void trim() {
    _cache.clear();
    _failedIps.clear();
  }

  static void invalidate(String host) {
    final k = host.trim().toLowerCase();
    if (k.isNotEmpty) _cache.remove(k);
  }

  static void markIpFailed(String ip) {
    if (ip.isEmpty) return;
    if (_failedIps.length > 128) _failedIps.clear();
    _failedIps[ip] = DateTime.now().millisecondsSinceEpoch + _failPenaltyMs;
  }

  static void rotateHostEdge(String urlOrHost) {
    final h = HostPolicy.extractHostFast(urlOrHost);
    if (h.isEmpty) return;
    final cached = _cache[h];
    if (cached != null && cached.addrs.isNotEmpty) {
      markIpFailed(cached.addrs.first.address);
    }
    _cache.remove(h);
  }

  static bool _isSinkhole(InternetAddress addr) {
    if (addr.isLoopback) return true;
    final raw = addr.rawAddress;
    if (raw.length == 4) {
      if (raw[0] == 0 && raw[1] == 0 && raw[2] == 0 && raw[3] == 0) return true;
      if (raw[0] == 127) return true;
    } else if (raw.length == 16) {
      var allZero = true;
      for (final b in raw) {
        if (b != 0) {
          allZero = false;
          break;
        }
      }
      if (allZero) return true;
    }
    return false;
  }

  static List<InternetAddress> _orderIpv4First(List<InternetAddress> input) {
    if (input.length <= 1) return input;
    final now = DateTime.now().millisecondsSinceEpoch;
    final v4Good = <InternetAddress>[];
    final v4Bad = <InternetAddress>[];
    final v6Good = <InternetAddress>[];
    final v6Bad = <InternetAddress>[];

    for (final a in input) {
      final penalized = (_failedIps[a.address] ?? 0) > now;
      if (a.type == InternetAddressType.IPv4) {
        (penalized ? v4Bad : v4Good).add(a);
      } else {
        (penalized ? v6Bad : v6Good).add(a);
      }
    }
    return <InternetAddress>[...v4Good, ...v6Good, ...v4Bad, ...v6Bad];
  }

  static Future<List<InternetAddress>> resolve(String host) {
    final h = host.trim();
    final key = h.toLowerCase();
    if (key.isEmpty) {
      return Future<List<InternetAddress>>.error(const SocketException('Empty host'));
    }

    final parsedLiteral = InternetAddress.tryParse(h);
    if (parsedLiteral != null) {
      return Future<List<InternetAddress>>.value(<InternetAddress>[parsedLiteral]);
    }

    if (key == 'localhost') {
      return InternetAddress.lookup(h);
    }

    final now = DateTime.now().millisecondsSinceEpoch;
    final cached = _cache[key];
    if (cached != null && now < cached.expiresAtMs && cached.addrs.isNotEmpty) {
      return Future<List<InternetAddress>>.value(_orderIpv4First(cached.addrs));
    }

    // Shared Rust DNS TTL cache fast-path (warmed by WebView/Rust core).
    final rustFfi = AurexRustCoreFfi.instance;
    if (rustFfi.isAvailable) {
      final rustIp = rustFfi.dnsCacheGet(key);
      if (rustIp != null && rustIp.isNotEmpty) {
        final addr = InternetAddress.tryParse(rustIp);
        if (addr != null && !_isSinkhole(addr) && (_failedIps[addr.address] ?? 0) <= now) {
          final list = <InternetAddress>[addr];
          _cache[key] = _DnsCacheItem(list, now + 60 * 1000);
          return Future<List<InternetAddress>>.value(list);
        }
      }
    }

    final active = _inFlight[key];
    if (active != null) return active;

    final fut = _resolveUncached(h, key).whenComplete(() => _inFlight.remove(key));
    _inFlight[key] = fut;
    return fut;
  }

  static Future<List<InternetAddress>> _resolveUncached(String host, String key) async {
    List<InternetAddress> sys = const [];
    try {
      sys = await InternetAddress.lookup(host, type: InternetAddressType.any)
          .timeout(const Duration(seconds: 4));
    } catch (_) {}

    final sysClean = sys.where((a) => !_isSinkhole(a)).toList(growable: false);
    List<InternetAddress> resolved = sysClean;

    if (resolved.isEmpty && !_dohInProgress && !_isDohHost(key)) {
      _dohInProgress = true;
      try {
        final dohIps = await DnsEngine.instance.resolve(host);
        final parsed = <InternetAddress>[];
        for (final ip in dohIps) {
          final a = InternetAddress.tryParse(ip);
          if (a != null && !_isSinkhole(a)) parsed.add(a);
        }
        if (parsed.isNotEmpty) resolved = parsed;
      } catch (_) {
      } finally {
        _dohInProgress = false;
      }
    }

    if (resolved.isEmpty && sys.isNotEmpty) {
      resolved = sys;
    }
    if (resolved.isEmpty) {
      throw SocketException('Unable to resolve host: $host');
    }

    final ordered = _orderIpv4First(resolved);
    if (_cache.length >= _maxEntries) _cache.clear();
    _cache[key] = _DnsCacheItem(ordered, DateTime.now().millisecondsSinceEpoch + _ttlMs);
    final rustFfi = AurexRustCoreFfi.instance;
    if (rustFfi.isAvailable && ordered.isNotEmpty) {
      rustFfi.dnsCachePut(key, ordered.first.address, ttlSecs: 300);
    }
    return ordered;
  }

  static bool _isDohHost(String key) {
    if (key == 'cloudflare-dns.com' ||
        key == 'dns.quad9.net' ||
        key == 'dns.adguard-dns.com' ||
        key == 'dns.google') {
      return true;
    }
    final customEp = DnsEngine.instance.activeEndpoint();
    if (customEp.isNotEmpty) {
      final epHost = HostPolicy.extractHostFast(customEp);
      if (epHost.isNotEmpty && epHost == key) return true;
    }
    return false;
  }

  static void prewarm(String urlOrHost) {
    final h = HostPolicy.extractHostFast(urlOrHost);
    if (h.isEmpty || h == 'localhost' || InternetAddress.tryParse(h) != null) return;
    unawaited(resolve(h).then<void>((_) {}).catchError((_) {}));
  }
}

/// Caches final CDN edge URLs after HTTP 301/302/303/307/308 redirects so multi-part
/// download workers hit the resolved edge directly with zero redirect roundtrips.
class RedirectEdgeCache {
  static const int _ttlMs = 4 * 60 * 1000;
  static const int _maxEntries = 128;
  static final Map<String, _RedirectEdgeItem> _cache = <String, _RedirectEdgeItem>{};

  static void trim() => _cache.clear();

  static void invalidate(String url) {
    final k = _key(url);
    if (k.isNotEmpty) _cache.remove(k);
  }

  static String? peek(String url) {
    final k = _key(url);
    if (k.isEmpty) return null;
    final hit = _cache[k];
    if (hit == null) return null;
    if (DateTime.now().millisecondsSinceEpoch >= hit.expiresAtMs) {
      _cache.remove(k);
      return null;
    }
    return hit.resolvedUrl;
  }

  static void put(String originalUrl, String resolvedUrl) {
    final k = _key(originalUrl);
    final r = resolvedUrl.trim();
    if (k.isEmpty || !r.startsWith('http')) return;
    if (_cache.length >= _maxEntries) {
      _cache.remove(_cache.keys.first);
    }
    _cache[k] = _RedirectEdgeItem(r, DateTime.now().millisecondsSinceEpoch + _ttlMs);
  }

  static String _key(String url) => url.trim().split('#').first;

  static Future<String> resolveEdge(
    http.Client client,
    String url, {
    required Map<String, String> headers,
    int maxHops = 6,
  }) async {
    final cached = peek(url);
    if (cached != null) return cached;

    var current = url.trim();
    if (!current.startsWith('http')) return current;

    final startHost = HostPolicy.extractHostFast(current);
    var curHeaders = Map<String, String>.from(headers);

    for (var hop = 0; hop < maxHops; hop++) {
      try {
        final uri = Uri.parse(current);
        final req = http.Request('GET', uri)
          ..followRedirects = false
          ..headers.addAll(curHeaders)
          ..headers['Range'] = 'bytes=0-0';
        final resp = await client.send(req).timeout(const Duration(seconds: 7));
        await resp.stream.drain<void>();
        final code = resp.statusCode;
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
          final loc = (resp.headers['location'] ?? '').trim();
          if (loc.isEmpty) break;
          final nextUri = uri.resolve(loc);
          final nextUrl = nextUri.toString();
          if (!nextUrl.startsWith('http') || nextUrl == current) break;
          final nextHost = HostPolicy.extractHostFast(nextUrl);
          if (nextHost != startHost || HostPolicy.isNoCookieReplayHost(nextUrl)) {
            curHeaders.remove('Cookie');
            curHeaders.remove('Authorization');
          }
          current = nextUrl;
          continue;
        }
        break;
      } catch (_) {
        break;
      }
    }

    if (current != url.trim()) {
      put(url, current);
      FastDns.prewarm(current);
    }
    return current;
  }
}

/// Centralized request header hygiene for downloads, streams, and extractors.
class FastHeaders {
  static bool isGoogleVideoUrl(String url) => url.toLowerCase().contains('googlevideo.com');

  static bool isNativeYtAppUa(String ua) {
    final low = ua.toLowerCase();
    return low.startsWith('com.google.android.') || low.startsWith('com.google.ios.');
  }

  static String deriveOrigin(String refererOrUrl) {
    final u = Uri.tryParse(refererOrUrl.trim());
    if (u == null || !u.hasScheme || u.host.isEmpty) return '';
    final scheme = u.scheme.toLowerCase();
    if (scheme != 'http' && scheme != 'https') return '';
    final defaultPort = scheme == 'https' ? 443 : 80;
    final portPart = (u.hasPort && u.port != defaultPort) ? ':${u.port}' : '';
    return '$scheme://${u.host}$portPart';
  }

  static Map<String, String> build({
    required String targetUrl,
    String userAgent = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    String? range,
    bool identityEncoding = true,
  }) {
    final allowCookie = cookie.isNotEmpty && !HostPolicy.isNoCookieReplayHost(targetUrl);
    final dropRef = isGoogleVideoUrl(targetUrl) && isNativeYtAppUa(userAgent);
    final effOrigin = origin.trim().isNotEmpty ? origin.trim() : '';
    return <String, String>{
      if (userAgent.isNotEmpty) 'User-Agent': userAgent,
      if (referer.isNotEmpty && !dropRef) 'Referer': referer,
      if (effOrigin.isNotEmpty && !dropRef) 'Origin': effOrigin,
      if (allowCookie) 'Cookie': cookie,
      'Accept': '*/*',
      if (identityEncoding) 'Accept-Encoding': 'identity',
      if (range != null && range.isNotEmpty) 'Range': range,
    };
  }
}

/// Scratch pure-Dart high-throughput HTTP/1.1 transport factory:
///  - IPv4-first cached DNS (`FastDns`) with DoH sinkhole bypass & IPv6-only fallback
///  - `TCP_NODELAY` enabled on every socket for instant Range/segment ACKs
///  - Explicit TLS SNI (`host: uri.host`) + ALPN `['http/1.1']` so parallel chunks never
///    coalesce onto a single flow-controlled HTTP/2 socket
class FastTransport {
  static HttpClient createIoClient({
    int maxConnectionsPerHost = 12,
    Duration connectionTimeout = const Duration(seconds: 24),
    Duration idleTimeout = const Duration(seconds: 35),
    bool autoUncompress = false,
  }) {
    final cap = maxConnectionsPerHost.clamp(2, 36);
    final io = HttpClient()
      ..maxConnectionsPerHost = cap
      ..connectionTimeout = connectionTimeout
      ..idleTimeout = idleTimeout
      ..autoUncompress = autoUncompress;
    io.connectionFactory = _connectionFactory;
    return io;
  }

  static ({HttpClient ioClient, IOClient client}) createManagedClient({
    int maxConnectionsPerHost = 12,
    Duration connectionTimeout = const Duration(seconds: 24),
    Duration idleTimeout = const Duration(seconds: 35),
    bool autoUncompress = false,
  }) {
    final io = createIoClient(
      maxConnectionsPerHost: maxConnectionsPerHost,
      connectionTimeout: connectionTimeout,
      idleTimeout: idleTimeout,
      autoUncompress: autoUncompress,
    );
    return (ioClient: io, client: IOClient(io));
  }

  /// RFC 8305 Happy Eyeballs v2 Multi-Edge IP Racing:
  /// Starts primary IP immediately; if it hasn't connected within 220ms and a
  /// backup edge IP exists, races the backup in parallel so stalled CDN edges
  /// fail over in ~250ms instead of waiting 12 seconds for socket timeout.
  static Future<ConnectionTask<Socket>> _raceConnect(
    List<InternetAddress> addrs,
    int port,
  ) async {
    final primary = addrs.first;
    final primaryTask = await Socket.startConnect(primary, port);
    if (addrs.length < 2) {
      final wrapped = primaryTask.socket.then<Socket>(
        (s) => s,
        onError: (Object e, StackTrace st) {
          FastDns.markIpFailed(primary.address);
          Error.throwWithStackTrace(e, st);
        },
      );
      return ConnectionTask.fromSocket(wrapped, primaryTask.cancel);
    }

    final backup = addrs[1];
    final winner = Completer<Socket>();
    ConnectionTask<Socket>? backupTask;
    var cancelled = false;
    var failures = 0;
    Object? firstErr;
    StackTrace? firstSt;
    Timer? hedgeTimer;

    void cancelAll() {
      cancelled = true;
      hedgeTimer?.cancel();
      try { primaryTask.cancel(); } catch (_) {}
      try { backupTask?.cancel(); } catch (_) {}
    }

    void onWin(Socket sock, ConnectionTask<Socket>? loser) {
      hedgeTimer?.cancel();
      if (winner.isCompleted || cancelled) {
        try { sock.destroy(); } catch (_) {}
        return;
      }
      winner.complete(sock);
      try { loser?.cancel(); } catch (_) {}
    }

    var backupStarted = false;
    late final Future<void> Function() startBackup;

    void onFail(InternetAddress addr, Object e, StackTrace st, {required bool bothStarted}) {
      FastDns.markIpFailed(addr.address);
      firstErr ??= e;
      firstSt ??= st;
      failures++;
      if (!bothStarted && !winner.isCompleted && !cancelled) {
        hedgeTimer?.cancel();
        unawaited(startBackup());
        return;
      }
      if (failures >= 2 && !winner.isCompleted) {
        winner.completeError(firstErr!, firstSt);
      }
    }

    startBackup = () async {
      if (backupStarted || winner.isCompleted || cancelled) return;
      backupStarted = true;
      try {
        final t = await Socket.startConnect(backup, port);
        if (winner.isCompleted || cancelled) {
          try { t.cancel(); } catch (_) {}
          return;
        }
        backupTask = t;
        unawaited(t.socket.then<void>(
          (sock) => onWin(sock, primaryTask),
          onError: (Object e, StackTrace st) => onFail(backup, e, st, bothStarted: true),
        ));
      } catch (e, st) {
        onFail(backup, e, st, bothStarted: true);
      }
    };

    hedgeTimer = Timer(const Duration(milliseconds: 220), () => unawaited(startBackup()));
    unawaited(primaryTask.socket.then<void>(
      (sock) => onWin(sock, backupTask),
      onError: (Object e, StackTrace st) => onFail(primary, e, st, bothStarted: backupStarted),
    ));

    return ConnectionTask.fromSocket(winner.future, cancelAll);
  }

  static Future<ConnectionTask<Socket>> _connectionFactory(
    Uri url,
    String? proxyHost,
    int? proxyPort,
  ) async {
    final isHttps = url.scheme.toLowerCase() == 'https';
    if (proxyHost != null && proxyHost.isNotEmpty) {
      return Socket.startConnect(proxyHost, proxyPort ?? (isHttps ? 443 : 80));
    }

    final host = url.host;
    final port = url.hasPort ? url.port : (isHttps ? 443 : 80);
    final addrs = await FastDns.resolve(host);
    final rawTask = await _raceConnect(addrs, port);

    if (!isHttps) {
      final tuned = rawTask.socket.then<Socket>((sock) {
        try {
          sock.setOption(SocketOption.tcpNoDelay, true);
        } catch (_) {}
        return sock;
      });
      return ConnectionTask.fromSocket(tuned, rawTask.cancel);
    }

    final secureFuture = rawTask.socket.then<Socket>((sock) async {
      try {
        sock.setOption(SocketOption.tcpNoDelay, true);
      } catch (_) {}
      try {
        return await SecureSocket.secure(
          sock,
          host: host,
          supportedProtocols: const <String>['http/1.1'],
        );
      } catch (_) {
        try {
          sock.destroy();
        } catch (_) {}
        rethrow;
      }
    });
    return ConnectionTask.fromSocket(secureFuture, rawTask.cancel);
  }

  static int sharedPoolCapacity() => AurexPerfTier.instance.low ? 8 : 16;

  static void trimCaches() {
    FastDns.trim();
    RedirectEdgeCache.trim();
  }
}
