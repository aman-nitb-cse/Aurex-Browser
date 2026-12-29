import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import '../rust_core_ffi.dart';
import 'aurex_http.dart';

class DohProvider {
  final int id;
  final String name;
  final String endpoint;
  final List<String> bootstrapIps;
  final bool isDot;

  const DohProvider(this.id, this.name, this.endpoint, this.bootstrapIps, {this.isDot = false});

  String get protocolLabel => id == 0 ? 'System' : (isDot ? 'DoT' : 'DoH');
}

class _DnsCacheEntry {
  final List<String> ips;
  final int expiresAtMs;
  const _DnsCacheEntry(this.ips, this.expiresAtMs);
}

class DohTestResult {
  final bool ok;
  final int latencyMs;
  final String detail;
  const DohTestResult({required this.ok, required this.latencyMs, required this.detail});
}

/// Pure-Dart DNS-over-HTTPS (DoH) & DNS-over-TLS (DoT, RFC 7858 port 853) resolver & tester.
class DnsEngine {
  static final DnsEngine instance = DnsEngine._();
  DnsEngine._();

  static const List<DohProvider> providers = [
    DohProvider(0, 'System / Private DNS', '', []),
    DohProvider(1, 'Cloudflare (1.1.1.1)', 'https://cloudflare-dns.com/dns-query', ['1.1.1.1', '1.0.0.1']),
    DohProvider(2, 'Quad9 (Malware blocking)', 'https://dns.quad9.net:5053/dns-query', ['9.9.9.9', '149.112.112.112']),
    DohProvider(3, 'AdGuard DNS', 'https://dns.adguard-dns.com/dns-query', ['94.140.14.14', '94.140.15.15']),
    DohProvider(4, 'Google (8.8.8.8)', 'https://dns.google/resolve', ['8.8.8.8', '8.8.4.4']),
    DohProvider(5, 'Custom DoH / DoT', '', []),
    DohProvider(6, 'Cloudflare DoT (1.1.1.1)', 'tls://1dot1dot1dot1.cloudflare-dns.com:853', ['1.1.1.1', '1.0.0.1'], isDot: true),
    DohProvider(7, 'Quad9 DoT (Malware blocking)', 'tls://dns.quad9.net:853', ['9.9.9.9', '149.112.112.112'], isDot: true),
    DohProvider(8, 'AdGuard DoT (Ad & tracker)', 'tls://dns.adguard-dns.com:853', ['94.140.14.14', '94.140.15.15'], isDot: true),
  ];

  int mode = 0;
  String customUrl = '';
  int _backoffUntilMs = 0;
  final Map<String, _DnsCacheEntry> _cache = <String, _DnsCacheEntry>{};

  static final RegExp _ipv4Re = RegExp(r'^\d{1,3}(\.\d{1,3}){3}$');

  static bool isIpLiteral(String host) {
    final h = host.trim();
    return h.contains(':') || _ipv4Re.hasMatch(h);
  }

  static bool isDotEndpoint(String ep) => ep.trim().toLowerCase().startsWith('tls://');

  void configure(int newMode, String newCustomUrl) {
    mode = newMode.clamp(0, providers.length - 1);
    customUrl = newCustomUrl.trim();
    _backoffUntilMs = 0;
    _cache.clear();
  }

  String activeEndpoint({int? overrideMode, String? overrideCustom}) {
    final m = (overrideMode ?? mode).clamp(0, providers.length - 1);
    final cu = (overrideCustom ?? customUrl).trim();
    if (m == 0) return '';
    if (m == 5) {
      final low = cu.toLowerCase();
      return (low.startsWith('https://') || low.startsWith('tls://')) ? cu : '';
    }
    return providers[m].endpoint;
  }

  void trimCache() => _cache.clear();

  Future<List<String>> resolve(String host) async {
    final h = host.trim().toLowerCase();
    if (h.isEmpty || isIpLiteral(h) || h == 'localhost') return const [];
    final endpoint = activeEndpoint();
    if (endpoint.isEmpty) return const [];
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now < _backoffUntilMs) return const [];
    final cached = _cache[h];
    if (cached != null && now < cached.expiresAtMs) return cached.ips;

    final ips = isDotEndpoint(endpoint)
        ? await _queryDotWire(endpoint, h)
        : await _queryDohJson(endpoint, h);
    if (ips.isNotEmpty) {
      if (_cache.length > 256) _cache.clear();
      _cache[h] = _DnsCacheEntry(ips, now + 180000);
    } else {
      _backoffUntilMs = now + 15000;
    }
    return ips;
  }

  Future<List<String>> _queryDohJson(String endpoint, String host) async {
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.hasDohAcceleration) {
      final nativeIps = await ffi.resolveDohAsync(endpoint, host, timeoutMs: 5000);
      if (nativeIps != null && nativeIps.isNotEmpty) {
        return nativeIps;
      }
    }
    try {
      final sep = endpoint.contains('?') ? '&' : '?';
      final uri = Uri.parse('$endpoint${sep}name=${Uri.encodeQueryComponent(host)}&type=A');
      final res = await AurexHttp.shared
          .get(uri, headers: const {'Accept': 'application/dns-json'})
          .timeout(const Duration(seconds: 5));
      if (res.statusCode != 200 || res.body.isEmpty) return const [];
      final decoded = jsonDecode(res.body);
      if (decoded is! Map) return const [];
      final answers = decoded['Answer'];
      if (answers is! List) return const [];
      final ips = <String>[];
      for (final a in answers) {
        if (a is Map && (a['type'] == 1 || a['type'] == 28)) {
          final data = (a['data'] as String?)?.trim() ?? '';
          if (data.isNotEmpty && isIpLiteral(data)) ips.add(data);
        }
      }
      return ips;
    } catch (_) {
      return const [];
    }
  }

  /// RFC 7858 DNS-over-TLS (port 853) wire-format A-record lookup over TLS.
  Future<List<String>> _queryDotWire(String endpoint, String host) async {
    SecureSocket? socket;
    try {
      final uri = Uri.tryParse(endpoint);
      final dotHost = (uri?.host ?? '').trim();
      final dotPort = (uri != null && uri.hasPort) ? uri.port : 853;
      if (dotHost.isEmpty) return const [];

      final query = _buildDnsQueryPacket(host);
      final frame = BytesBuilder(copy: false)
        ..addByte((query.length >> 8) & 0xFF)
        ..addByte(query.length & 0xFF)
        ..add(query);

      socket = await SecureSocket.connect(
        dotHost,
        dotPort,
        timeout: const Duration(seconds: 5),
      );
      socket.add(frame.toBytes());
      await socket.flush();

      final buf = BytesBuilder(copy: false);
      final completer = Completer<Uint8List>();
      int expectedLen = -1;
      late final StreamSubscription<Uint8List> sub;
      sub = socket.listen(
        (chunk) {
          buf.add(chunk);
          final cur = buf.toBytes();
          if (expectedLen < 0 && cur.length >= 2) {
            expectedLen = (cur[0] << 8) | cur[1];
          }
          if (expectedLen >= 0 && cur.length >= expectedLen + 2) {
            sub.cancel();
            if (!completer.isCompleted) {
              completer.complete(Uint8List.sublistView(cur, 2, 2 + expectedLen));
            }
          }
        },
        onError: (_) {
          if (!completer.isCompleted) completer.complete(Uint8List(0));
        },
        onDone: () {
          if (!completer.isCompleted) completer.complete(Uint8List(0));
        },
        cancelOnError: true,
      );

      final resp = await completer.future.timeout(
        const Duration(seconds: 5),
        onTimeout: () {
          sub.cancel();
          return Uint8List(0);
        },
      );
      if (resp.length < 12) return const [];
      return _parseDnsARecords(resp);
    } catch (_) {
      return const [];
    } finally {
      try {
        socket?.destroy();
      } catch (_) {}
    }
  }

  static Uint8List _buildDnsQueryPacket(String host) {
    final out = BytesBuilder(copy: false);
    // Header: ID=0xA1B2, Flags=0x0100 (RD=1), QDCOUNT=1, AN/NS/AR=0
    out.add(const [0xA1, 0xB2, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);
    for (final label in host.split('.')) {
      if (label.isEmpty) continue;
      final bytes = utf8.encode(label);
      if (bytes.length > 63) continue;
      out.addByte(bytes.length);
      out.add(bytes);
    }
    out.addByte(0); // Root label
    out.add(const [0x00, 0x01, 0x00, 0x01]); // QTYPE=A (1), QCLASS=IN (1)
    return out.toBytes();
  }

  static List<String> _parseDnsARecords(Uint8List pkt) {
    final ips = <String>[];
    if (pkt.length < 12) return ips;
    final qdCount = (pkt[4] << 8) | pkt[5];
    final anCount = (pkt[6] << 8) | pkt[7];
    var off = 12;

    int skipName(int pos) {
      while (pos < pkt.length) {
        final len = pkt[pos];
        if (len == 0) return pos + 1;
        if ((len & 0xC0) == 0xC0) return pos + 2;
        pos += 1 + len;
      }
      return pkt.length;
    }

    for (var i = 0; i < qdCount && off < pkt.length; i++) {
      off = skipName(off) + 4;
    }
    for (var i = 0; i < anCount && off + 10 <= pkt.length; i++) {
      off = skipName(off);
      if (off + 10 > pkt.length) break;
      final type = (pkt[off] << 8) | pkt[off + 1];
      final rdLen = (pkt[off + 8] << 8) | pkt[off + 9];
      off += 10;
      if (off + rdLen > pkt.length) break;
      if (type == 1 && rdLen == 4) {
        ips.add('${pkt[off]}.${pkt[off + 1]}.${pkt[off + 2]}.${pkt[off + 3]}');
      }
      off += rdLen;
    }
    return ips;
  }

  Future<DohTestResult> testEndpoint({int? testMode, String? testCustom}) async {
    final m = (testMode ?? mode).clamp(0, providers.length - 1);
    if (m == 0) {
      return const DohTestResult(ok: true, latencyMs: 0, detail: 'Using Android System / Private DNS');
    }
    final ep = activeEndpoint(overrideMode: m, overrideCustom: testCustom);
    if (ep.isEmpty) {
      return const DohTestResult(ok: false, latencyMs: 0, detail: 'Enter a valid https:// (DoH) or tls:// (DoT) endpoint');
    }
    final dot = isDotEndpoint(ep);
    final proto = dot ? 'DoT' : 'DoH';
    final sw = Stopwatch()..start();
    final ips = dot ? await _queryDotWire(ep, 'example.com') : await _queryDohJson(ep, 'example.com');
    sw.stop();
    if (ips.isEmpty) {
      return DohTestResult(ok: false, latencyMs: sw.elapsedMilliseconds, detail: 'Could not reach $proto server');
    }
    return DohTestResult(
      ok: true,
      latencyMs: sw.elapsedMilliseconds,
      detail: '$proto resolved in ${sw.elapsedMilliseconds} ms (${ips.first})',
    );
  }
}
