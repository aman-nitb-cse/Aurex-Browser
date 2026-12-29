import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';
import 'package:path_provider/path_provider.dart';
import 'aurex_http.dart';
import 'media_url_utils.dart';
import 'perf_tools.dart';

class _HostIconNotifier extends ValueNotifier<int> {
  _HostIconNotifier() : super(0);
  bool get inUse => hasListeners;
}

class _DecodedLogo {
  final Uint8List bytes;
  final int width;
  final int height;
  const _DecodedLogo(this.bytes, this.width, this.height);
  int get minDim => width < height ? width : height;
  int get score => minDim.clamp(0, 512) * 10000 + bytes.length.clamp(0, 9999);
}

/// Smart HD Favicon / Site Logo Engine:
///  - O(1) binary header dimension probing (PNG/JPEG/WebP/GIF/ICO) with zero pixel decoding
///  - HD-first tiered fetch so 16px/32px `.ico` fallbacks never race ahead and poison the cache
///  - Live page DOM `<link rel="apple-touch-icon" / "icon">` upgrade path (zero-cost once HD cached)
///  - Per-host `ValueListenable<int>` so only the affected badge rebuilds (zero global rebuild storms)
///  - Tier-aware LRU RAM cache + persistent disk cache under `<appSupport>/favicons_v8/<host>.img`
class FaviconEngine {
  static final FaviconEngine instance = FaviconEngine._();
  FaviconEngine._();

  static const int _failTtlMs = 20000;
  static const int _maxIconBytes = 512 * 1024;
  static const int _hdMinDim = 128;
  static const int _goodMinDim = 64;

  final Map<String, Uint8List> _mem = <String, Uint8List>{};
  final Map<String, MemoryImage> _images = <String, MemoryImage>{};
  final Map<String, int> _dims = <String, int>{};
  final Map<String, int> _failedAt = <String, int>{};
  final Map<String, Future<Uint8List?>> _inFlight = <String, Future<Uint8List?>>{};
  final Map<String, _HostIconNotifier> _hostNotifiers = <String, _HostIconNotifier>{};
  final Set<String> _pageIconAttempted = <String>{};
  final ValueNotifier<int> version = ValueNotifier<int>(0);
  Directory? _cacheDir;

  int get _maxEntries {
    switch (AurexPerfTier.instance.tier) {
      case AurexPerfTier.tierLow:
        return 64;
      case AurexPerfTier.tierBalanced:
        return 128;
      default:
        return 200;
    }
  }

  static String hostKey(String rawHostOrUrl) {
    var h = rawHostOrUrl.trim().toLowerCase();
    if (h.contains('://')) {
      try {
        h = Uri.parse(h).host.toLowerCase();
      } catch (_) {}
    }
    if (h.startsWith('www.')) h = h.substring(4);
    while (h.endsWith('.')) {
      h = h.substring(0, h.length - 1);
    }
    return h;
  }

  static String _registrableRoot(String host) {
    var h = host;
    if (h.startsWith('m.')) h = h.substring(2);
    if (h.startsWith('mobile.')) h = h.substring(7);
    final parts = h.split('.');
    if (parts.length <= 2) return h;
    const twoPartTlds = {'co', 'com', 'org', 'net', 'gov', 'edu', 'ac'};
    if (parts.length >= 3 &&
        parts.last.length == 2 &&
        twoPartTlds.contains(parts[parts.length - 2])) {
      return parts.sublist(parts.length - 3).join('.');
    }
    return parts.sublist(parts.length - 2).join('.');
  }

  static String _safeFilename(String host) =>
      host.replaceAll(RegExp(r'[^a-z0-9._-]'), '_');

  ValueListenable<int> listenableFor(String hostOrUrl) {
    final h = hostKey(hostOrUrl);
    if (h.isEmpty) return version;
    final existing = _hostNotifiers[h];
    if (existing != null) return existing;
    if (_hostNotifiers.length >= 160) {
      _hostNotifiers.removeWhere((_, n) => !n.inUse);
    }
    final created = _HostIconNotifier();
    _hostNotifiers[h] = created;
    return created;
  }

  void _notifyHost(String h) {
    _hostNotifiers[h]?.value++;
    version.value++;
  }

  Future<Directory?> _ensureCacheDir() async {
    if (_cacheDir != null) return _cacheDir;
    try {
      final support = await getApplicationSupportDirectory();
      final d = Directory('${support.path}/favicons_v8');
      if (!await d.exists()) await d.create(recursive: true);
      _cacheDir = d;
      return d;
    } catch (_) {
      try {
        final tmp = await getTemporaryDirectory();
        final d = Directory('${tmp.path}/favicons_v8');
        if (!await d.exists()) await d.create(recursive: true);
        _cacheDir = d;
        return d;
      } catch (_) {
        return null;
      }
    }
  }

  Uint8List? cached(String hostOrUrl) {
    final h = hostKey(hostOrUrl);
    if (h.isEmpty) return null;
    final hit = _mem.remove(h);
    if (hit != null) {
      _mem[h] = hit; // LRU touch
      final img = _images.remove(h);
      if (img != null) _images[h] = img;
    }
    return hit;
  }

  MemoryImage? cachedImage(String hostOrUrl) {
    final h = hostKey(hostOrUrl);
    if (h.isEmpty) return null;
    final img = _images.remove(h);
    if (img != null) {
      _images[h] = img;
      final hit = _mem.remove(h);
      if (hit != null) _mem[h] = hit;
      return img;
    }
    final bytes = cached(h);
    if (bytes == null) return null;
    final created = MemoryImage(bytes);
    _images[h] = created;
    return created;
  }

  void _putMem(String host, Uint8List bytes, int minDim) {
    _mem.remove(host);
    _mem[host] = bytes;
    _images[host] = MemoryImage(bytes);
    _dims[host] = minDim;
    final cap = _maxEntries;
    while (_mem.length > cap) {
      final oldest = _mem.keys.first;
      _mem.remove(oldest);
      _images.remove(oldest);
      _dims.remove(oldest);
    }
    _notifyHost(host);
  }

  static bool _isPng(Uint8List b, [int offset = 0]) {
    if (b.length - offset < 8) return false;
    return b[offset] == 0x89 &&
        b[offset + 1] == 0x50 &&
        b[offset + 2] == 0x4E &&
        b[offset + 3] == 0x47 &&
        b[offset + 4] == 0x0D &&
        b[offset + 5] == 0x0A &&
        b[offset + 6] == 0x1A &&
        b[offset + 7] == 0x0A;
  }

  static bool _isJpeg(Uint8List b) =>
      b.length >= 3 && b[0] == 0xFF && b[1] == 0xD8 && b[2] == 0xFF;

  static bool _isGif(Uint8List b) =>
      b.length >= 4 && b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x38;

  static bool _isWebP(Uint8List b) =>
      b.length >= 12 &&
      b[0] == 0x52 &&
      b[1] == 0x49 &&
      b[2] == 0x46 &&
      b[3] == 0x46 &&
      b[8] == 0x57 &&
      b[9] == 0x45 &&
      b[10] == 0x42 &&
      b[11] == 0x50;

  static bool _isIco(Uint8List b) =>
      b.length >= 22 && b[0] == 0x00 && b[1] == 0x00 && b[2] == 0x01 && b[3] == 0x00;

  static int _u32Be(Uint8List b, int o) =>
      (b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3];

  static int _u16Le(Uint8List b, int o) => b[o] | (b[o + 1] << 8);

  static (int, int)? _probePngSize(Uint8List b, [int offset = 0]) {
    if (b.length - offset < 24) return null;
    final w = _u32Be(b, offset + 16);
    final h = _u32Be(b, offset + 20);
    return (w > 0 && h > 0) ? (w, h) : null;
  }

  static (int, int)? _probeGifSize(Uint8List b) {
    if (b.length < 10) return null;
    final w = _u16Le(b, 6);
    final h = _u16Le(b, 8);
    return (w > 0 && h > 0) ? (w, h) : null;
  }

  static (int, int)? _probeJpegSize(Uint8List b) {
    var i = 2;
    while (i + 9 < b.length) {
      if (b[i] != 0xFF) {
        i++;
        continue;
      }
      while (i < b.length && b[i] == 0xFF) {
        i++;
      }
      if (i >= b.length) break;
      final marker = b[i++];
      if (marker == 0xD8 || marker == 0xD9 || marker == 0x01) continue;
      if (i + 2 > b.length) break;
      final segLen = (b[i] << 8) | b[i + 1];
      if (segLen < 2 || i + segLen > b.length) break;
      final isSof = (marker >= 0xC0 && marker <= 0xC3) ||
          (marker >= 0xC5 && marker <= 0xC7) ||
          (marker >= 0xC9 && marker <= 0xCB) ||
          (marker >= 0xCD && marker <= 0xCF);
      if (isSof && segLen >= 7) {
        final h = (b[i + 3] << 8) | b[i + 4];
        final w = (b[i + 5] << 8) | b[i + 6];
        if (w > 0 && h > 0) return (w, h);
      }
      i += segLen;
    }
    return null;
  }

  static (int, int)? _probeWebPSize(Uint8List b) {
    if (b.length < 30) return null;
    final c0 = b[12], c1 = b[13], c2 = b[14], c3 = b[15];
    if (c0 == 0x56 && c1 == 0x50 && c2 == 0x38 && c3 == 0x58) {
      final w = 1 + (b[24] | (b[25] << 8) | (b[26] << 16));
      final h = 1 + (b[27] | (b[28] << 8) | (b[29] << 16));
      return (w, h);
    }
    if (c0 == 0x56 && c1 == 0x50 && c2 == 0x38 && c3 == 0x4C && b.length >= 25) {
      final bits = b[21] | (b[22] << 8) | (b[23] << 16) | (b[24] << 24);
      return (1 + (bits & 0x3FFF), 1 + ((bits >> 14) & 0x3FFF));
    }
    if (c0 == 0x56 && c1 == 0x50 && c2 == 0x38 && c3 == 0x20) {
      final w = _u16Le(b, 26) & 0x3FFF;
      final h = _u16Le(b, 28) & 0x3FFF;
      if (w > 0 && h > 0) return (w, h);
    }
    return null;
  }

  /// Validates Flutter-decodable image bytes (PNG/JPEG/WebP/GIF) or extracts the
  /// highest-resolution embedded PNG frame from a Windows `.ico` file, reading
  /// exact pixel dimensions in O(1) directly from the header (zero bitmap decoding).
  static _DecodedLogo? _extractDecodableLogo(Uint8List raw) {
    if (raw.length < 24 || raw.length > _maxIconBytes) return null;
    Uint8List? clean;
    (int, int)? dims;
    if (_isPng(raw)) {
      clean = raw;
      dims = _probePngSize(raw);
    } else if (_isJpeg(raw)) {
      clean = raw;
      dims = _probeJpegSize(raw);
    } else if (_isWebP(raw)) {
      clean = raw;
      dims = _probeWebPSize(raw);
    } else if (_isGif(raw)) {
      clean = raw;
      dims = _probeGifSize(raw);
    } else if (_isIco(raw)) {
      final count = raw[4] | (raw[5] << 8);
      if (count <= 0 || count > 64) return null;
      Uint8List? bestPng;
      var bestW = 0;
      var bestH = 0;
      var bestScore = -1;
      for (var i = 0; i < count; i++) {
        final entry = 6 + i * 16;
        if (entry + 16 > raw.length) break;
        final w = raw[entry] == 0 ? 256 : raw[entry];
        final h = raw[entry + 1] == 0 ? 256 : raw[entry + 1];
        final size = raw[entry + 8] |
            (raw[entry + 9] << 8) |
            (raw[entry + 10] << 16) |
            (raw[entry + 11] << 24);
        final offset = raw[entry + 12] |
            (raw[entry + 13] << 8) |
            (raw[entry + 14] << 16) |
            (raw[entry + 15] << 24);
        if (size < 24 || offset < 6 || offset + size > raw.length) continue;
        if (_isPng(raw, offset)) {
          final probed = _probePngSize(raw, offset);
          final pw = probed?.$1 ?? w;
          final ph = probed?.$2 ?? h;
          final score = (pw < ph ? pw : ph) * 10000 + size;
          if (score > bestScore) {
            bestScore = score;
            bestW = pw;
            bestH = ph;
            bestPng = Uint8List.sublistView(raw, offset, offset + size);
          }
        }
      }
      if (bestPng != null) {
        clean = bestPng;
        dims = (bestW, bestH);
      }
    }
    if (clean == null) return null;
    final w = dims?.$1 ?? 32;
    final h = dims?.$2 ?? 32;
    if (w < 12 || h < 12 || w > 1024 || h > 1024) return null;
    final maxD = w > h ? w : h;
    final minD = w < h ? w : h;
    if (maxD / minD > 2.2) return null;
    return _DecodedLogo(clean, w, h);
  }

  /// Stores a live favicon bitmap/PNG received from a WebView or shortcut editor.
  Future<void> saveBytes(String hostOrUrl, Uint8List bytes, {bool onlyIfBetter = false}) async {
    final h = hostKey(hostOrUrl);
    if (h.isEmpty) return;
    final logo = _extractDecodableLogo(bytes);
    if (logo == null) return;
    if (onlyIfBetter && (_dims[h] ?? 0) >= logo.minDim) return;
    await _commitLogo(h, logo);
  }

  Future<void> _commitLogo(String h, _DecodedLogo logo) async {
    _failedAt.remove(h);
    _putMem(h, logo.bytes, logo.minDim);
    final dir = await _ensureCacheDir();
    if (dir != null) {
      try {
        await File('${dir.path}/${_safeFilename(h)}.img')
            .writeAsBytes(logo.bytes, flush: false);
      } catch (_) {}
    }
  }

  /// Upgrades a host's logo from a live webpage's `<link rel="apple-touch-icon">`
  /// or high-res `<link rel="icon">` URL. Completely free no-op if already HD (>=128px).
  Future<void> ingestPageIconUrl(String pageUrl, String iconUrl) async {
    final h = hostKey(pageUrl);
    final iu = iconUrl.trim();
    if (h.isEmpty || iu.isEmpty || isPrivateOrLocalHost(h)) return;
    if (!iu.startsWith('http://') && !iu.startsWith('https://')) return;
    if ((_dims[h] ?? 0) >= _hdMinDim) return;
    final dedupeKey = '$h|$iu';
    if (!_pageIconAttempted.add(dedupeKey)) return;
    if (_pageIconAttempted.length > 256) {
      _pageIconAttempted.clear();
      _pageIconAttempted.add(dedupeKey);
    }
    try {
      final logo = await _fetchLogo(iu, referer: pageUrl, timeoutMs: 2500);
      if (logo == null) return;
      if (logo.minDim > (_dims[h] ?? 0)) {
        await _commitLogo(h, logo);
      }
    } catch (_) {}
  }

  /// Ensures the favicon for [hostOrUrl] is loaded from disk or fetched asynchronously.
  Future<Uint8List?> ensureLoaded(String hostOrUrl, {bool allowNetwork = true}) {
    final h = hostKey(hostOrUrl);
    if (h.isEmpty || isPrivateOrLocalHost(h)) return Future<Uint8List?>.value(null);
    final memHit = cached(h);
    if (memHit != null) return Future<Uint8List?>.value(memHit);

    final existing = _inFlight[h];
    if (existing != null) return existing;

    final now = DateTime.now().millisecondsSinceEpoch;
    final failTs = _failedAt[h];
    if (failTs != null && (now - failTs) < _failTtlMs) {
      return Future<Uint8List?>.value(null);
    }

    final future = _loadHost(h, allowNetwork: allowNetwork);
    _inFlight[h] = future;
    future.whenComplete(() => _inFlight.remove(h));
    return future;
  }

  Future<Uint8List?> _loadHost(String h, {required bool allowNetwork}) async {
    try {
      // 1. Persistent disk cache check (validates bytes & probes pixel dimensions in O(1))
      final dir = await _ensureCacheDir();
      if (dir != null) {
        final f = File('${dir.path}/${_safeFilename(h)}.img');
        if (await f.exists()) {
          final raw = await f.readAsBytes();
          final valid = _extractDecodableLogo(raw);
          if (valid != null) {
            _putMem(h, valid.bytes, valid.minDim);
            return valid.bytes;
          } else {
            try {
              await f.delete();
            } catch (_) {}
          }
        }
      }
      if (!allowNetwork) return null;

      // 2. Tier 1: High-res sources ONLY so low-res 16px/32px `.ico` fallbacks
      //    never race ahead and poison the disk cache.
      final enc = Uri.encodeQueryComponent(h);
      final hdBase = 'https://www.google.com/s2/favicons?domain=$enc&sz=128';
      final tier1 = <String>[
        hdBase,
        Uri.https(h, '/apple-touch-icon.png').toString(),
      ];
      final root = _registrableRoot(h);
      if (root.isNotEmpty && root != h) {
        tier1.add(hdBase.replaceFirst(enc, Uri.encodeQueryComponent(root)));
      }
      _DecodedLogo? best = await _raceTier(tier1, earlyWinMinDim: _hdMinDim);

      // 3. Tier 2 fallback ONLY if Tier 1 didn't yield a crisp (>= 64px) logo
      if (best == null || best.minDim < _goodMinDim) {
        final tier2 = <String>[
          if (root.isNotEmpty && root != h)
            Uri.https(root, '/apple-touch-icon.png').toString(),
          'https://icons.duckduckgo.com/ip3/$h.ico',
          'https://$h/favicon.ico',
        ];
        final fallback = await _raceTier(tier2, earlyWinMinDim: _hdMinDim);
        if (fallback != null && (best == null || fallback.score > best.score)) {
          best = fallback;
        }
      }

      if (best != null) {
        await _commitLogo(h, best);
        return best.bytes;
      }
      _failedAt[h] = DateTime.now().millisecondsSinceEpoch;
      return null;
    } catch (_) {
      _failedAt[h] = DateTime.now().millisecondsSinceEpoch;
      return null;
    }
  }

  /// Races [sources] in parallel, completing early ONLY when a true HD logo
  /// (`minDim >= earlyWinMinDim`) arrives; otherwise picks the highest-resolution logo.
  Future<_DecodedLogo?> _raceTier(
    List<String> sources, {
    required int earlyWinMinDim,
  }) {
    if (sources.isEmpty) return Future<_DecodedLogo?>.value(null);
    final completer = Completer<_DecodedLogo?>();
    var remaining = sources.length;
    _DecodedLogo? best;
    for (final src in sources) {
      _fetchLogo(src).then((logo) {
        remaining--;
        if (completer.isCompleted) return;
        if (logo != null) {
          if (best == null || logo.score > best!.score) {
            best = logo;
          }
          if (logo.minDim >= earlyWinMinDim) {
            completer.complete(logo);
            return;
          }
        }
        if (remaining <= 0 && !completer.isCompleted) {
          completer.complete(best);
        }
      }).catchError((_) {
        remaining--;
        if (remaining <= 0 && !completer.isCompleted) {
          completer.complete(best);
        }
      });
    }
    return completer.future;
  }

  Future<_DecodedLogo?> _fetchLogo(
    String url, {
    String? referer,
    int timeoutMs = 2600,
  }) async {
    try {
      final headers = referer != null && referer.isNotEmpty
          ? <String, String>{'Referer': referer}
          : null;
      final res = await AurexHttp.shared
          .get(Uri.parse(url), headers: headers)
          .timeout(Duration(milliseconds: timeoutMs));
      if (res.statusCode != 200) return null;
      final ct = (res.headers['content-type'] ?? '').toLowerCase();
      if (ct.contains('text/html') ||
          ct.contains('text/plain') ||
          ct.contains('svg') ||
          ct.contains('json') ||
          ct.contains('xml')) {
        return null;
      }
      return _extractDecodableLogo(res.bodyBytes);
    } catch (_) {
      return null;
    }
  }

  Future<void> prewarmHosts(Iterable<String> urls) async {
    final unique = <String>[];
    final seen = <String>{};
    for (final raw in urls) {
      final h = hostKey(raw);
      if (h.isEmpty || isPrivateOrLocalHost(h) || !seen.add(h)) continue;
      if (_mem.containsKey(h)) continue;
      unique.add(h);
    }
    if (unique.isEmpty) return;

    final missing = <String>[];
    await Future.wait(unique.map((h) async {
      final hit = await ensureLoaded(h, allowNetwork: false);
      if (hit == null) missing.add(h);
    }));
    if (missing.isEmpty) return;

    const workers = 4;
    var idx = 0;
    Future<void> worker() async {
      while (idx < missing.length) {
        final h = missing[idx++];
        await ensureLoaded(h, allowNetwork: true);
      }
    }

    await Future.wait(
      List<Future<void>>.generate(
        missing.length < workers ? missing.length : workers,
        (_) => worker(),
      ),
    );
  }

  void clearFailures() {
    _failedAt.clear();
  }

  void trim({bool aggressive = false}) {
    if (aggressive) {
      _mem.clear();
      _images.clear();
      _dims.clear();
      _failedAt.clear();
      _pageIconAttempted.clear();
      _hostNotifiers.removeWhere((_, n) => !n.inUse);
    } else {
      final keep = (_maxEntries ~/ 2).clamp(24, 96);
      while (_mem.length > keep) {
        final oldest = _mem.keys.first;
        _mem.remove(oldest);
        _images.remove(oldest);
        _dims.remove(oldest);
      }
      _hostNotifiers.removeWhere((_, n) => !n.inUse);
    }
  }

  Future<void> cleanLegacyCaches() async {
    try {
      final tmp = await getTemporaryDirectory();
      final support = await getApplicationSupportDirectory();
      for (final old in const [
        'favicons',
        'favicons_v2',
        'favicons_v3',
        'favicons_v4',
        'favicons_v5',
        'favicons_v6',
        'favicons_v7',
      ]) {
        for (final base in [tmp, support]) {
          final d = Directory('${base.path}/$old');
          if (await d.exists()) await d.delete(recursive: true);
        }
      }
    } catch (_) {}
  }
}
