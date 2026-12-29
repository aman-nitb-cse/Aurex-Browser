import 'dart:async';
import 'dart:convert';
import 'dart:io';
import '../browser_models.dart';
import '../rust_core_ffi.dart';
import 'aurex_http.dart';

/// Multi-signal download category filter matching Kotlin `DownloadTools.kt` (`DlCategory`).
enum DlCategory {
  all('All'),
  video('Videos'),
  audio('Audio'),
  doc('Docs'),
  image('Images'),
  archive('Archives'),
  apk('APKs'),
  other('Other');

  final String label;
  const DlCategory(this.label);
}

class DlCategoryClassifier {
  static const Set<String> _apkExt = {'apk', 'apks', 'xapk', 'apkm', 'aab', 'obb'};
  static const Set<String> _videoExt = {
    'mp4', 'mkv', 'webm', 'mov', 'avi', '3gp', '3g2', 'm4v', 'ts', 'm2ts',
    'mts', 'flv', 'wmv', 'mpg', 'mpeg', 'ogv', 'vob', 'f4v', 'rmvb', 'm3u8', 'mpd',
  };
  static const Set<String> _audioExt = {
    'mp3', 'm4a', 'aac', 'ogg', 'oga', 'opus', 'flac', 'wav', 'wma',
    'amr', 'mid', 'midi', 'aiff', 'aif', 'alac', 'mka', 'ac3', 'weba',
  };
  static const Set<String> _imageExt = {
    'png', 'jpg', 'jpeg', 'gif', 'webp', 'svg', 'bmp', 'heic', 'heif',
    'avif', 'ico', 'tif', 'tiff', 'raw', 'dng', 'jfif', 'psd',
  };
  static const Set<String> _archiveExt = {
    'zip', 'rar', '7z', 'tar', 'gz', 'tgz', 'bz2', 'tbz2', 'xz', 'txz',
    'zst', 'lz4', 'cab', 'iso', 'img', 'dmg', 'jar', 'cbz', 'cbr',
  };
  static const Set<String> _docExt = {
    'pdf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'odt', 'ods', 'odp',
    'txt', 'csv', 'tsv', 'epub', 'mobi', 'azw', 'azw3', 'djvu', 'md', 'rtf',
    'tex', 'log', 'json', 'xml', 'yaml', 'yml', 'html', 'htm', 'ics', 'vcf',
    'pages', 'numbers', 'key',
  };

  static final RegExp _alphaNumRe = RegExp(r'^[a-z0-9]+$');
  static final RegExp _digitsOnlyRe = RegExp(r'^[0-9]+$');

  static String validExt(String? raw) {
    if (raw == null || raw.trim().isEmpty) return '';
    var clean = raw.trim().split('?').first.split('#').first;
    final slash = clean.lastIndexOf('/');
    if (slash >= 0) clean = clean.substring(slash + 1);
    final dot = clean.lastIndexOf('.');
    if (dot <= 0 || dot >= clean.length - 1) return '';
    final ext = clean.substring(dot + 1).toLowerCase();
    if (ext.length < 2 || ext.length > 6 || _digitsOnlyRe.hasMatch(ext)) return '';
    if (!_alphaNumRe.hasMatch(ext)) return '';
    return ext;
  }

  static DlCategory? classifyExt(String ext) {
    if (_apkExt.contains(ext)) return DlCategory.apk;
    if (_videoExt.contains(ext)) return DlCategory.video;
    if (_audioExt.contains(ext)) return DlCategory.audio;
    if (_imageExt.contains(ext)) return DlCategory.image;
    if (_archiveExt.contains(ext)) return DlCategory.archive;
    if (_docExt.contains(ext)) return DlCategory.doc;
    return null;
  }

  static DlCategory? classifyMime(String? rawMime) {
    final m = (rawMime ?? '').trim().toLowerCase().split(';').first;
    if (m.isEmpty || m == 'application/octet-stream' || m == 'binary/octet-stream') return null;
    if (m == 'application/vnd.android.package-archive' || m.contains('xapk') || m.contains('apks')) {
      return DlCategory.apk;
    }
    if (m.startsWith('video/') ||
        m == 'application/vnd.apple.mpegurl' ||
        m == 'application/x-mpegurl' ||
        m == 'application/dash+xml' ||
        m == 'application/mp4' ||
        m == 'application/x-matroska') {
      return DlCategory.video;
    }
    if (m.startsWith('audio/') || m == 'application/ogg' || m == 'application/x-ogg' || m == 'application/flac') {
      return DlCategory.audio;
    }
    if (m.startsWith('image/')) return DlCategory.image;
    if (m == 'application/epub+zip') return DlCategory.doc;
    if (m == 'application/zip' ||
        m.startsWith('application/x-zip') ||
        m.contains('rar') ||
        m.contains('7z') ||
        m == 'application/x-tar' ||
        m == 'application/gzip' ||
        m == 'application/x-gzip' ||
        m == 'application/x-bzip2' ||
        m == 'application/x-xz' ||
        m == 'application/x-iso9660-image' ||
        m == 'application/java-archive') {
      return DlCategory.archive;
    }
    if (m == 'application/pdf' ||
        m == 'application/msword' ||
        m == 'application/rtf' ||
        m == 'text/rtf' ||
        m.startsWith('application/vnd.openxmlformats-officedocument.') ||
        m.startsWith('application/vnd.ms-excel') ||
        m.startsWith('application/vnd.ms-powerpoint') ||
        m.startsWith('application/vnd.oasis.opendocument.') ||
        m == 'application/json' ||
        m == 'application/xml' ||
        m.startsWith('text/')) {
      return DlCategory.doc;
    }
    return null;
  }

  static String primaryExt(DownloadItem d) {
    for (final cand in [d.filePath, d.fileName, d.url]) {
      final e = validExt(cand);
      if (e.isNotEmpty) return e;
    }
    return '';
  }

  static DlCategory of(DownloadItem d) {
    final pathExt = validExt(d.filePath);
    final byPath = classifyExt(pathExt);
    if (byPath != null) return byPath;

    final nameExt = validExt(d.fileName);
    final byName = classifyExt(nameExt);
    if (byName != null) return byName;

    if (d.isAudioOnly) return DlCategory.audio;
    if (d.isHls) return DlCategory.video;

    final byMime = classifyMime(d.mime);
    if (byMime != null) return byMime;

    final byUrl = classifyExt(validExt(d.url));
    if (byUrl != null) return byUrl;

    return DlCategory.other;
  }
}

/// Download Pro scheduler & preset helpers matching Kotlin `DlPrefs`.
class DlScheduleMode {
  static const int off = 0;
  static const int night = 1; // 12:00 AM – 6:00 AM
  static const int charging = 2; // While charging

  static const List<int> concurrentOptions = [1, 2, 3, 5];
  static const List<int> speedLimitKbpsOptions = [0, 512, 1024, 2048, 5120, 10240];

  static String scheduleLabel(int mode) {
    switch (mode) {
      case night:
        return 'Night (12–6 AM)';
      case charging:
        return 'While charging';
      default:
        return 'Off';
    }
  }

  static int nextScheduleMode(int cur) => (cur + 1) % 3;

  static String speedLimitLabel(int kbps) {
    if (kbps <= 0) return 'Unlimited';
    if (kbps < 1024) return '$kbps KB/s';
    final mb = kbps / 1024.0;
    return mb == mb.roundToDouble() ? '${mb.round()} MB/s' : '${mb.toStringAsFixed(1)} MB/s';
  }

  static int nextConcurrent(int cur) {
    final idx = concurrentOptions.indexOf(cur);
    return concurrentOptions[(idx < 0 ? 0 : idx + 1) % concurrentOptions.length];
  }

  static int nextSpeedLimit(int cur) {
    final idx = speedLimitKbpsOptions.indexOf(cur);
    return speedLimitKbpsOptions[(idx < 0 ? 0 : idx + 1) % speedLimitKbpsOptions.length];
  }
}

/// Shared token-bucket bandwidth throttler across parallel download workers matching Kotlin `BandwidthLimiter`.
class BandwidthLimiter {
  int _nextAllowedUs = 0;

  Future<void> consume(int bytes, int limitKbps) async {
    if (limitKbps <= 0 || bytes <= 0) return;
    final bytesPerSec = limitKbps * 1024;
    final costUs = (bytes * 1000000) ~/ bytesPerSec;
    final nowUs = DateTime.now().microsecondsSinceEpoch;
    final base = _nextAllowedUs > nowUs ? _nextAllowedUs : nowUs;
    _nextAllowedUs = base + costUs;
    final waitUs = (base - nowUs).clamp(0, 1500000);
    if (waitUs > 2000) {
      await Future<void>.delayed(Duration(microseconds: waitUs));
    }
  }

  void reset() => _nextAllowedUs = 0;
}

/// Pure-Dart Download diagnostics, SHA-256 header/GitHub verifier & clipboard detector matching Kotlin `DownloadTools`.
class DownloadTools {
  static const int autoHashMaxBytes = 2 * 1024 * 1024 * 1024;

  static final RegExp _fileUrlExtRe = RegExp(
    r'\.(mp4|mkv|webm|mov|m4v|mp3|m4a|aac|flac|wav|opus|pdf|zip|rar|7z|tar|gz|apk|xapk|iso|exe|dmg|epub|docx?|xlsx?|pptx?|png|jpe?g|webp|gif|m3u8|mpd|torrent)(\?|#|$)',
    caseSensitive: false,
  );
  static final RegExp _sha256HexRe = RegExp(r'^[0-9a-fA-F]{64}$');
  static final RegExp _reprDigestRe = RegExp(r'sha-256\s*=\s*:([A-Za-z0-9+/=]+):', caseSensitive: false);
  static final RegExp _digestRe = RegExp(r'sha-256\s*=\s*([A-Za-z0-9+/=]+)', caseSensitive: false);
  static final RegExp _ghReleaseDlRe = RegExp(
    r'^https?://github\.com/([^/]+)/([^/]+)/releases/(?:download/([^/]+)|latest/download)/([^?#]+)',
    caseSensitive: false,
  );
  static final RegExp _copySuffixRe = RegExp(r'\s*(?:\(\d+\)|_\d+)(?=\.[^.]+$)');

  static const Set<String> _hashableExts = {
    'apk', 'apks', 'xapk', 'aab', 'zip', 'tar', 'gz', 'tgz', 'xz', '7z', 'rar',
    'iso', 'img', 'exe', 'msi', 'dmg', 'deb', 'rpm', 'appimage', 'jar', 'bin', 'pdf',
  };

  static bool isInNightWindow() {
    final h = DateTime.now().hour;
    return h >= 0 && h <= 5;
  }

  static int msUntilNightWindow() {
    final now = DateTime.now();
    if (now.hour >= 0 && now.hour <= 5) return 0;
    final nextMidnight = DateTime(now.year, now.month, now.day + 1, 0, 0, 5);
    return nextMidnight.difference(now).inMilliseconds.clamp(1000, 86400000);
  }

  static bool isSha256Hex(String? raw) => raw != null && _sha256HexRe.hasMatch(raw.trim());

  static bool isHashableFile(String? fileName) {
    final ext = DlCategoryClassifier.validExt(fileName);
    return ext.isNotEmpty && _hashableExts.contains(ext);
  }

  /// Computes a streaming SHA-256 hex digest of [filePath] inside a background [Isolate]
  /// so multi-hundred-MB downloads never drop UI frames. Returns null if missing/unreadable
  /// or larger than [autoHashMaxBytes].
  static Future<String?> computeFileSha256InIsolate(String filePath) async {
    final clean = filePath.trim();
    if (clean.isEmpty) return null;
    try {
      final f = File(clean);
      if (!await f.exists()) return null;
      final len = await f.length();
      if (len <= 0 || len > autoHashMaxBytes) return null;
      final ffi = AurexRustCoreFfi.instance;
      if (!ffi.isAvailable) ffi.init();
      if (ffi.hasDownloaderAcceleration) {
        final rustHex = await ffi.dlFileSha256Async(clean);
        if (rustHex != null && rustHex.length == 64) return rustHex.toLowerCase();
      }
    } catch (_) {}
    return null;
  }

  static String? decodeSha256Token(String? raw) {
    final s = (raw ?? '').trim().replaceAll('"', '');
    if (s.isEmpty) return null;
    if (_sha256HexRe.hasMatch(s)) return s.toLowerCase();
    try {
      final bytes = base64Decode(s);
      if (bytes.length == 32) {
        final sb = StringBuffer();
        for (final b in bytes) {
          sb.write(b.toRadixString(16).padLeft(2, '0'));
        }
        return sb.toString();
      }
    } catch (_) {}
    return null;
  }

  static String? extractHeaderSha256(Map<String, String> headers) {
    final lower = <String, String>{};
    headers.forEach((k, v) => lower[k.toLowerCase()] = v);
    for (final key in const ['x-checksum-sha256', 'x-amz-checksum-sha256', 'x-goog-hash']) {
      final v = lower[key];
      if (v != null) {
        final hit = decodeSha256Token(v);
        if (hit != null) return hit;
      }
    }
    final repr = lower['repr-digest'];
    if (repr != null) {
      final m = _reprDigestRe.firstMatch(repr);
      if (m != null) return decodeSha256Token(m.group(1));
    }
    final dig = lower['digest'];
    if (dig != null) {
      final m = _digestRe.firstMatch(dig);
      if (m != null) return decodeSha256Token(m.group(1));
    }
    return null;
  }

  static String cleanAssetName(String? name) =>
      (name ?? '').trim().replaceAll(_copySuffixRe, '').toLowerCase();

  /// Queries GitHub's official Releases API for an asset's published `sha256:` digest.
  static Future<String?> fetchGithubReleaseSha256(
    String url,
    String fileName, {
    int fileSize = -1,
  }) async {
    final m = _ghReleaseDlRe.firstMatch(url);
    if (m == null) return null;
    final owner = m.group(1)!;
    final repo = m.group(2)!;
    final tag = m.group(3);
    final urlAsset = Uri.decodeComponent(m.group(4) ?? '');
    final apiUrl = tag != null && tag.isNotEmpty
        ? 'https://api.github.com/repos/$owner/$repo/releases/tags/$tag'
        : 'https://api.github.com/repos/$owner/$repo/releases/latest';
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse(apiUrl), headers: const {'Accept': 'application/vnd.github+json'})
          .timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return null;
      final obj = jsonDecode(res.body);
      if (obj is! Map) return null;
      final assets = obj['assets'];
      if (assets is! List) return null;
      final targetNames = {cleanAssetName(fileName), cleanAssetName(urlAsset)}..remove('');
      for (final a in assets.whereType<Map>()) {
        final name = cleanAssetName(a['name']?.toString());
        final size = (a['size'] as num?)?.toInt() ?? -1;
        final digest = (a['digest'] as String?)?.trim() ?? '';
        if (!digest.toLowerCase().startsWith('sha256:')) continue;
        final hex = digest.substring(7).trim();
        if (!isSha256Hex(hex)) continue;
        if (targetNames.contains(name) || (fileSize > 0 && size == fileSize)) {
          return hex.toLowerCase();
        }
      }
    } catch (_) {}
    return null;
  }

  static String diagnoseFailure(Object? error) {
    final raw = (error?.toString() ?? '').replaceFirst('Exception: ', '').trim();
    final low = raw.toLowerCase();
    if (raw.startsWith('Not enough storage') || raw.startsWith('Storage critically low')) return raw;
    if (low.contains('enospc') || low.contains('no space left')) {
      return 'Storage full · Free up space and retry';
    }
    if (low.contains('failed host lookup') || low.contains('unable to resolve host')) {
      return 'No internet or DNS unreachable · Check your connection';
    }
    if (low.contains('timed out') || low.contains('timeout')) {
      return 'Connection timed out · Server was too slow to respond';
    }
    if (low.contains('handshake') || low.contains('certificate') || low.contains('tls') || low.contains('ssl')) {
      return 'Secure SSL handshake failed · Check system clock or network';
    }
    if (low.contains('403') || low.contains('forbidden')) {
      return 'Access denied (HTTP 403) · Link may have expired, reload page and retry';
    }
    if (low.contains('404') || low.contains('not found')) {
      return 'File not found on server (HTTP 404)';
    }
    if (low.contains('410') || low.contains('gone')) {
      return 'Download link expired (HTTP 410) · Reload source page';
    }
    if (low.contains('429')) {
      return 'Too many requests (HTTP 429) · Lower connections or retry in a moment';
    }
    if (low.contains('503') || low.contains('502') || low.contains('500')) {
      return 'Server temporarily unavailable · Retry in a moment';
    }
    if (low.contains('connection reset') || low.contains('broken pipe') || low.contains('connection closed')) {
      return 'Connection dropped mid-transfer · Tap retry to resume';
    }
    if (raw.isNotEmpty) return raw.length > 160 ? raw.substring(0, 160) : raw;
    return 'Download failed · Tap retry';
  }

  static String? extractDownloadableClipboardUrl(String? raw) {
    final t = (raw ?? '').trim();
    if (t.length < 12 || t.contains('\n') || t.contains(' ')) return null;
    final low = t.toLowerCase();
    if (t.length > 1024 || (!low.startsWith('http://') && !low.startsWith('https://'))) return null;
    final isDirect = _fileUrlExtRe.hasMatch(t);
    final isVideoHost = low.contains('youtube.com/watch') ||
        low.contains('youtu.be/') ||
        low.contains('youtube.com/shorts/') ||
        low.contains('instagram.com/reel') ||
        low.contains('instagram.com/p/') ||
        low.contains('vimeo.com/') ||
        low.contains('dailymotion.com/video/');
    return (isDirect || isVideoHost) ? t : null;
  }
}
