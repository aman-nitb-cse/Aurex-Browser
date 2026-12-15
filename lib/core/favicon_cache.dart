import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;

/// Zero-lag RAM + Persistent Disk Favicon Cache across Android, macOS, Windows & Linux.
class FaviconCache {
  FaviconCache._();
  static final FaviconCache instance = FaviconCache._();

  static const _ch = MethodChannel('com.aurex.browser/native');
  final http.Client _client = http.Client();
  final Map<String, Uint8List> _mem = {};
  final Set<String> _misses = {};
  final Map<String, Future<Uint8List?>> _inFlight = {};
  final ValueNotifier<int> revision = ValueNotifier<int>(0);

  Directory? _cacheDir;
  bool _diskLoaded = false;

  static String _safeKey(String domain) =>
      domain.trim().toLowerCase().replaceAll(RegExp(r'[^a-z0-9._-]'), '_');

  Future<Directory?> _resolveDir() async {
    if (_cacheDir != null) return _cacheDir;
    String? basePath;
    if (!kIsWeb && Platform.isAndroid) {
      try {
        basePath = await _ch.invokeMethod<String>('getCacheDir');
      } catch (_) {}
    }
    basePath ??= Directory.systemTemp.path;
    final dir = Directory('$basePath${Platform.pathSeparator}aurex_browser_favicons');
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    _cacheDir = dir;
    return dir;
  }

  Future<void> preloadDisk() async {
    if (_diskLoaded || kIsWeb) return;
    _diskLoaded = true;
    try {
      final dir = await _resolveDir();
      if (dir == null || !await dir.exists()) return;
      var any = false;
      await for (final e in dir.list(followLinks: false)) {
        if (e is File && e.path.endsWith('.png')) {
          final name = e.uri.pathSegments.last;
          final key = name.substring(0, name.length - 4);
          if (_mem.containsKey(key)) continue;
          try {
            final b = await e.readAsBytes();
            if (b.length > 64) {
              _mem[key] = b;
              any = true;
            }
          } catch (_) {}
        }
      }
      if (any) revision.value++;
    } catch (_) {}
  }

  Future<void> clearAll() async {
    _mem.clear();
    _misses.clear();
    _diskLoaded = false;
    revision.value++;
    if (kIsWeb) return;
    try {
      final dir = await _resolveDir();
      if (dir != null && await dir.exists()) {
        await for (final e in dir.list(followLinks: false)) {
          if (e is File && e.path.endsWith('.png')) {
            try {
              await e.delete();
            } catch (_) {}
          }
        }
      }
    } catch (_) {}
  }

  Uint8List? getSync(String domain) {
    final clean = domain.trim().toLowerCase();
    if (clean.isEmpty) return null;
    return _mem[_safeKey(clean)];
  }

  Future<Uint8List?> ensure(String domain) {
    final clean = domain.trim().toLowerCase();
    if (clean.isEmpty || !clean.contains('.')) return Future<Uint8List?>.value(null);
    final key = _safeKey(clean);
    if (_mem.containsKey(key)) return Future<Uint8List?>.value(_mem[key]);
    if (_misses.contains(key)) return Future<Uint8List?>.value(null);

    return _inFlight.putIfAbsent(key, () async {
      try {
        final dir = await _resolveDir();
        final file = dir != null ? File('${dir.path}${Platform.pathSeparator}$key.png') : null;
        if (file != null && await file.exists()) {
          final bytes = await file.readAsBytes();
          if (bytes.length > 64) {
            _mem[key] = bytes;
            revision.value++;
            return bytes;
          }
        }
        final url = Uri.parse('https://www.google.com/s2/favicons?domain=${Uri.encodeComponent(clean)}&sz=128');
        final res = await _client.get(url).timeout(const Duration(seconds: 6));
        if (res.statusCode == 200 && res.bodyBytes.length > 64) {
          _mem[key] = res.bodyBytes;
          revision.value++;
          if (file != null) {
            unawaited(file.writeAsBytes(res.bodyBytes, flush: false).catchError((_) => file));
          }
          return res.bodyBytes;
        }
        _misses.add(key);
        return null;
      } catch (_) {
        return null;
      } finally {
        _inFlight.remove(key);
      }
    });
  }
}
