import 'dart:io';
import 'package:http/http.dart' as http;
import 'fast_transport.dart';

/// Single shared pure-Dart HTTP client pool powered by `FastTransport`:
///  - IPv4-first cached DNS (`FastDns`) + DoH sinkhole fallback
///  - `TCP_NODELAY` + HTTP/1.1 ALPN keep-alive reuse across extractors, Favicons,
///    AdBlocker, SponsorBlock, Subtitles, Cloud Backup, and Updater
///  - Evicts idle sockets and DNS/redirect caches cleanly under memory pressure
class AurexHttp {
  static HttpClient? _io;
  static http.Client? _client;

  static http.Client get shared {
    final existing = _client;
    if (existing != null) return existing;
    final managed = FastTransport.createManagedClient(
      maxConnectionsPerHost: FastTransport.sharedPoolCapacity(),
      connectionTimeout: const Duration(seconds: 12),
      idleTimeout: const Duration(minutes: 3),
      autoUncompress: true,
    );
    _io = managed.ioClient;
    _client = managed.client;
    return managed.client;
  }

  /// Closes idle keep-alive sockets & trims transport caches under OS memory pressure.
  static void trim() {
    try {
      _io?.close(force: false);
    } catch (_) {}
    _io = null;
    _client = null;
    FastTransport.trimCaches();
  }
}
