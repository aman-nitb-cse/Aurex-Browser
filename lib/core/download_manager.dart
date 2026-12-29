import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:http/io_client.dart';
import 'package:path_provider/path_provider.dart';
import 'aurex_blob_store.dart';
import 'aurex_prefs.dart';
import 'browser_models.dart';
import 'engines/aurex_http.dart';
import 'engines/fast_transport.dart';
import 'engines/chunk_scheduler.dart';
import 'engines/download_tools_engine.dart';
import 'engines/stream_downloader.dart';
import 'engines/host_policy.dart';
import 'engines/media_tools_engine.dart';
import 'engines/media_url_utils.dart';
import 'engines/perf_tools.dart';
import 'native_bridge.dart';
import 'rust_core_ffi.dart';
import 'social_extractor.dart';

part 'download_manager_streams.dart';

class _DownloadClientEntry {
  final HttpClient ioClient;
  final IOClient client;
  int maxConnections;

  _DownloadClientEntry._(this.ioClient, this.client, this.maxConnections);

  factory _DownloadClientEntry.create(int maxConns) {
    final bounded = maxConns.clamp(2, ChunkScheduler.effectivePoolCap());
    final managed = FastTransport.createManagedClient(
      maxConnectionsPerHost: bounded,
      idleTimeout: const Duration(seconds: 30),
      connectionTimeout: const Duration(seconds: 12),
      autoUncompress: false,
    );
    return _DownloadClientEntry._(managed.ioClient, managed.client, bounded);
  }

  void ensureCapacity(int needed) {
    final target = needed.clamp(2, ChunkScheduler.effectivePoolCap());
    if (target > maxConnections) {
      maxConnections = target;
      ioClient.maxConnectionsPerHost = target;
    }
  }

  void close() {
    try {
      client.close();
    } catch (_) {}
  }
}

class _RangeUnsupportedException implements Exception {
  const _RangeUnsupportedException();
}

class _UrlExpiredException implements Exception {
  final int statusCode;
  const _UrlExpiredException([this.statusCode = 403]);

  @override
  String toString() => statusCode > 0
      ? 'Link expired (HTTP $statusCode) · tap Refresh link to resume'
      : 'Link expired · tap Refresh link to resume';
}

class _BlobSession {
  final DownloadItem item;
  final IOSink sink;
  final SpeedEstimator speed = SpeedEstimator();
  Future<void> chain = Future<void>.value();
  bool closed = false;
  _BlobSession(this.item, this.sink);
}

class AurexDownloadManager extends ChangeNotifier {
  static const _kStoreKey = 'downloads_v1';
  static const _kDeleteLocalKey = 'dl_delete_local_v1';
  static const _kFileVisibilityKey = 'dl_file_visibility_v1';

  final List<DownloadItem> items = [];
  final Map<int, _DownloadClientEntry> _activeClients = {};
  final Map<int, Set<DirectOffsetWriter>> _activeWriters = {};
  final Map<String, _BlobSession> _blobSessions = {};
  final Set<int> _runningIds = {};
  final Map<int, int> _dispatchGen = {};
  int _dispatchSeq = 0;

  Future<void> flushWritersFor(int itemId) async {
    final set = _activeWriters[itemId];
    if (set == null || set.isEmpty) return;
    for (final w in set.toList()) {
      try {
        await w.flush();
      } catch (_) {}
    }
  }

  void _reconcileRunningSlots() {
    if (_runningIds.isEmpty) return;
    final activeIds = <int>{};
    for (final d in items) {
      if (d.status == DlStatus.running || d.status == DlStatus.merging) {
        activeIds.add(d.id);
      }
    }
    _runningIds.removeWhere((id) => !activeIds.contains(id));
  }

  void _registerWriter(int itemId, DirectOffsetWriter writer) {
    _activeWriters.putIfAbsent(itemId, () => <DirectOffsetWriter>{}).add(writer);
  }

  void _unregisterWriter(int itemId, DirectOffsetWriter writer) {
    final set = _activeWriters[itemId];
    if (set == null) return;
    set.remove(writer);
    if (set.isEmpty) _activeWriters.remove(itemId);
  }

  void _cancelWriters(int itemId) {
    final set = _activeWriters[itemId];
    if (set == null) return;
    for (final w in set.toList()) {
      w.cancel();
    }
  }
  int _nextId = 1;
  int _lastNotifMs = 0;
  int _lastUiNotifyMs = 0;
  bool _notifPermAsked = false;
  Timer? _schedulerTimer;
  Timer? _persistDebounce;
  Completer<void>? _networkWake;
  bool _disposed = false;

  /// Called by OS-level ConnectivityManager.NetworkCallback when internet returns.
  /// Wakes up any download in the Reconnecting loop in 0ms instead of waiting for backoff.
  void onNetworkRestored() {
    if (_disposed) return;
    final wake = _networkWake;
    if (wake != null && !wake.isCompleted) {
      wake.complete();
    }
    _networkWake = null;
  }

  String _lastPersistedJson = '';

  void _notifyThrottled({bool force = false}) {
    if (_disposed || !hasListeners) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force && now - _lastUiNotifyMs < 400) return;
    _lastUiNotifyMs = now;
    notifyListeners();
  }

  void _notifyStateChanged() {
    if (!_disposed) notifyListeners();
  }

  // User-configurable 1DM download settings
  bool wifiOnly = false;
  bool showInGallery = true;
  bool deleteLocalFiles = true;
  bool fileVisibility = true;
  int speedLimitKbps = 0; // 0 = unlimited

  Future<void> setDeleteLocalFiles(bool value) async {
    if (deleteLocalFiles == value) return;
    deleteLocalFiles = value;
    notifyListeners();
    try {
      final sp = await AurexPrefs.get();
      await sp.setBool(_kDeleteLocalKey, value);
    } catch (_) {}
  }

  Future<void> setFileVisibility(bool value) async {
    if (fileVisibility == value) return;
    fileVisibility = value;
    notifyListeners();
    try {
      final sp = await AurexPrefs.get();
      await sp.setBool(_kFileVisibilityKey, value);
    } catch (_) {}
  }
  int maxParts = 0; // 0 = Auto (2..48 parts), or manual 1..64

  static int computePartCount(int totalBytes, int configuredMaxParts) =>
      ChunkScheduler.computeInitialPartCount(totalBytes, configuredMaxParts);
  int maxConcurrent = 3; // 1..5 parallel active downloads
  int scheduleMode = DlScheduleMode.off; // 0=Off, 1=Night (12–6 AM), 2=Charging
  final BandwidthLimiter _limiter = BandwidthLimiter();

  /// Loads persisted download history & converts any interrupted in-flight jobs to `paused` for 1-tap kill-recovery.
  Future<void> init() async {
    AurexRustCoreFfi.instance.init();
    AurexRustCoreFfi.instance.configureWorkerPool(
      AurexPerfTier.instance.lightGpu
          ? 8
          : (AurexPerfTier.instance.tier == AurexPerfTier.tierHigh ? 24 : 16),
    );
    NativeBridge.addNetworkStateListener(_onNetworkStateChanged);
    NativeBridge.addNetworkProfileListener(_onNetworkProfileChanged);
    NativeBridge.addPowerStateListener(_onPowerStateChanged);
    NativeBridge.addBlobEventListener(_onBlobDownloadEvent);
    unawaited(NetworkAdvisor.readSnap(force: true));
    try {
      final sp = await AurexPrefs.get();
      await ChunkScheduler.initFromPrefs();
      await HostCdnProfiler.initFromPrefs((k) async => sp.getString(k));
      deleteLocalFiles = sp.getBool(_kDeleteLocalKey) ?? true;
      fileVisibility = sp.getBool(_kFileVisibilityKey) ?? true;
      final raw = await AurexBlobStore.readString(_kStoreKey, legacyPrefs: sp);
      if (raw == null || raw.isEmpty) {
        notifyListeners();
        return;
      }
      final list = jsonDecode(raw) as List;
      for (final entry in list.whereType<Map>()) {
        final m = Map<String, dynamic>.from(entry);
        final id = (m['id'] as num?)?.toInt() ?? _nextId++;
        if (id >= _nextId) _nextId = id + 1;
        final statusStr = (m['status'] as String?) ?? 'paused';
        var status = DlStatus.values.firstWhere((e) => e.name == statusStr, orElse: () => DlStatus.paused);
        // Any download that was running or queued when the OS killed the app becomes cleanly resumable (`paused`)
        if (status == DlStatus.running || status == DlStatus.merging || status == DlStatus.queued) {
          status = DlStatus.paused;
        }
        final item = DownloadItem(
          id: id,
          url: (m['url'] as String?) ?? '',
          fileName: (m['fileName'] as String?) ?? 'Download',
          filePath: (m['filePath'] as String?) ?? '',
          publicUri: (m['publicUri'] as String?) ?? '',
          mime: (m['mime'] as String?) ?? 'application/octet-stream',
          qualityLabel: (m['qualityLabel'] as String?) ?? '',
          userAgent: (m['userAgent'] as String?) ?? '',
          referer: (m['referer'] as String?) ?? '',
          origin: (m['origin'] as String?) ?? '',
          sourcePageUrl: (m['sourcePageUrl'] as String?) ?? '',
          thumbnailUrl: (m['thumbnailUrl'] as String?) ?? '',
          cookie: (m['cookie'] as String?) ?? '',
          isHls: (m['isHls'] as bool?) ?? false,
          isDash: (m['isDash'] as bool?) ?? false,
          isAudioOnly: (m['isAudioOnly'] as bool?) ?? false,
          dashVideoRepId: (m['dashVideoRepId'] as String?) ?? '',
          dashAudioRepId: (m['dashAudioRepId'] as String?) ?? '',
          downloadedBytes: (m['downloadedBytes'] as num?)?.toInt() ?? 0,
          totalBytes: (m['totalBytes'] as num?)?.toInt() ?? -1,
          partCount: (m['partCount'] as num?)?.toInt() ?? 1,
          hlsDoneSegments: (m['hlsDoneSegments'] as num?)?.toInt() ?? 0,
          hlsTotalSegments: (m['hlsTotalSegments'] as num?)?.toInt() ?? 0,
          scheduledAtMs: (m['scheduledAtMs'] as num?)?.toInt() ?? 0,
          audioUrl: (m['audioUrl'] as String?) ?? '',
          etag: m['etag'] as String?,
          urlExpired: (m['urlExpired'] as bool?) ?? false,
          sha256: m['sha256'] as String?,
          expectedSha256: m['expectedSha256'] as String?,
          status: status,
          error: m['error'] as String?,
        );
        final rawChunks = (m['chunks'] as List?) ?? const [];
        for (final rc in rawChunks.whereType<Map>()) {
          item.chunks.add(DlChunk(
            start: (rc['s'] as num?)?.toInt() ?? 0,
            end: (rc['e'] as num?)?.toInt() ?? 0,
            done: (rc['d'] as num?)?.toInt() ?? 0,
          ));
        }
        final rawAudioChunks = (m['audioChunks'] as List?) ?? const [];
        for (final rc in rawAudioChunks.whereType<Map>()) {
          item.audioChunks.add(DlChunk(
            start: (rc['s'] as num?)?.toInt() ?? 0,
            end: (rc['e'] as num?)?.toInt() ?? 0,
            done: (rc['d'] as num?)?.toInt() ?? 0,
          ));
        }
        if (item.status != DlStatus.done && item.chunks.isEmpty && item.filePath.isNotEmpty) {
          final ckpt = await ChunkScheduler.readCheckpoint(item.filePath) ??
              await ChunkScheduler.readCheckpoint('${item.filePath}.vid.tmp');
          if (ckpt != null && ckpt.chunks.isNotEmpty) {
            item.chunks = ckpt.chunks;
            if (item.partCount < ckpt.chunks.length) item.partCount = ckpt.chunks.length;
          }
          if (item.audioChunks.isEmpty && item.audioUrl.isNotEmpty) {
            final ackpt = await ChunkScheduler.readCheckpoint('${item.filePath}.aud.tmp');
            if (ackpt != null && ackpt.chunks.isNotEmpty) {
              item.audioChunks = ackpt.chunks;
            }
          }
        }
        if (item.url.isNotEmpty) items.add(item);
      }
      notifyListeners();
      _ensureSchedulerTimer();
      checkScheduledNow();
    } catch (_) {}
  }

  Future<void> _persist({bool immediate = false}) async {
    if (_disposed) return;
    if (!immediate) {
      _persistDebounce?.cancel();
      _persistDebounce = Timer(const Duration(milliseconds: 400), () => unawaited(_persistNow()));
      return;
    }
    _persistDebounce?.cancel();
    await _persistNow();
  }

  Future<void> _persistNow() async {
    try {
      final encoded = items.take(80).map((d) => {
            'id': d.id,
            'url': d.url,
            'fileName': d.fileName,
            'filePath': d.filePath,
            'publicUri': d.publicUri,
            'mime': d.mime,
            'qualityLabel': d.qualityLabel,
            'userAgent': d.userAgent,
            'referer': d.referer,
            'origin': d.origin,
            'sourcePageUrl': d.sourcePageUrl,
            'thumbnailUrl': d.thumbnailUrl,
            'cookie': d.cookie,
            'isHls': d.isHls,
            'isDash': d.isDash,
            'isAudioOnly': d.isAudioOnly,
            'dashVideoRepId': d.dashVideoRepId,
            'dashAudioRepId': d.dashAudioRepId,
            'downloadedBytes': d.downloadedBytes,
            'totalBytes': d.totalBytes,
            'partCount': d.partCount,
            'hlsDoneSegments': d.hlsDoneSegments,
            'hlsTotalSegments': d.hlsTotalSegments,
            'scheduledAtMs': d.scheduledAtMs,
            'audioUrl': d.audioUrl,
            'etag': d.etag,
            'urlExpired': d.urlExpired,
            'sha256': d.sha256,
            'expectedSha256': d.expectedSha256,
            'status': d.status.name,
            'error': d.error,
            'chunks': d.status == DlStatus.done
                ? const <Map<String, int>>[]
                : d.chunks.map((c) => {'s': c.start, 'e': c.end, 'd': c.done}).toList(),
            'audioChunks': d.status == DlStatus.done
                ? const <Map<String, int>>[]
                : d.audioChunks.map((c) => {'s': c.start, 'e': c.end, 'd': c.done}).toList(),
          }).toList();
      final raw = jsonEncode(encoded);
      if (raw == _lastPersistedJson) return;
      _lastPersistedJson = raw;
      await AurexBlobStore.writeString(_kStoreKey, raw);
    } catch (_) {}
  }

  Future<Directory> _downloadsDir() async {
    final ext = await getExternalStorageDirectories(type: StorageDirectory.downloads);
    final dir = (ext != null && ext.isNotEmpty) ? ext.first : await getApplicationDocumentsDirectory();
    if (!await dir.exists()) await dir.create(recursive: true);
    return dir;
  }

  static const Set<String> _scriptLikeExts = {
    'php', 'asp', 'aspx', 'jsp', 'jspx', 'cgi', 'pl', 'do', 'action', 'cfm',
    'bin', 'm3u8', 'mpd', 'tmp', 'part', 'crdownload', 'download',
  };

  static const Set<String> _genericStems = {
    'download', 'file', 'index', 'get', 'fetch', 'attachment', 'media',
    'content', 'document', 'blob', 'object', 'stream', 'export', 'view', 'open',
  };

  static String _normalizeMime(String? mime) {
    if (mime == null) return '';
    return mime.split(';').first.trim().toLowerCase();
  }

  static bool _isGenericMime(String? mime) {
    final m = _normalizeMime(mime);
    return m.isEmpty ||
        m == 'application/octet-stream' ||
        m == 'binary/octet-stream' ||
        m == 'application/force-download' ||
        m == 'application/x-download' ||
        m == 'application/download' ||
        m == 'application/unknown' ||
        m == 'octet/stream' ||
        m == '*/*';
  }

  static String? extractDispositionFileName(String? disposition) {
    if (disposition == null || disposition.trim().isEmpty) return null;
    String? raw;
    final extMatch = RegExp(
      r'''filename\*\s*=\s*([^'\s;]*)'[^']*?'([^;\r\n]+)''',
      caseSensitive: false,
    ).firstMatch(disposition);
    if (extMatch != null) {
      raw = extMatch.group(2)?.trim();
    }
    if (raw == null || raw.isEmpty) {
      final quoted = RegExp(
        r'''filename\s*=\s*"([^"]+)"''',
        caseSensitive: false,
      ).firstMatch(disposition);
      if (quoted != null) {raw = quoted.group(1)?.trim();}
    }
    if (raw == null || raw.isEmpty) {
      final unquoted = RegExp(
        r'''filename\s*=\s*([^;\r\n]+)''',
        caseSensitive: false,
      ).firstMatch(disposition);
      if (unquoted != null) {raw = unquoted.group(1)?.trim();}
    }
    if (raw == null || raw.isEmpty) return null;
    var clean = raw.replaceAll('"', '').trim();
    try {
      clean = Uri.decodeComponent(clean);
    } catch (_) {}
    // Strip any directory prefix sent by buggy servers.
    final slash = clean.lastIndexOf(RegExp(r'[/\\]'));
    if (slash >= 0 && slash < clean.length - 1) clean = clean.substring(slash + 1);
    clean = clean.trim();
    return clean.isEmpty ? null : clean;
  }

  static String? _validExtOf(String name) {
    final trimmed = name.trim();
    final dot = trimmed.lastIndexOf('.');
    if (dot <= 0 || dot >= trimmed.length - 1) return null;
    final e = trimmed.substring(dot + 1).toLowerCase();
    if (e.length < 2 || e.length > 10) return null;
    if (!RegExp(r'^[a-z0-9]+$').hasMatch(e)) return null;
    if (_scriptLikeExts.contains(e)) return null;
    return e;
  }

  static String? _extractUrlFileName(String url) {
    final uri = Uri.tryParse(url);
    if (uri == null) return null;
    // 1. S3/R2/GCS signed URLs often carry `response-content-disposition`.
    for (final entry in uri.queryParameters.entries) {
      final k = entry.key.toLowerCase();
      if (k == 'response-content-disposition' || k == 'content-disposition') {
        final d = extractDispositionFileName(entry.value);
        if (d != null && d.isNotEmpty) return d;
      }
    }
    // 2. Common explicit filename query parameters.
    const nameKeys = ['filename', 'file_name', 'file', 'download', 'attachment', 'name', 'fn'];
    for (final key in nameKeys) {
      for (final entry in uri.queryParameters.entries) {
        if (entry.key.toLowerCase() == key) {
          var v = entry.value.trim();
          if (v.isEmpty || v == '1' || v == 'true') continue;
          try {
            v = Uri.decodeComponent(v);
          } catch (_) {}
          final slash = v.lastIndexOf(RegExp(r'[/\\]'));
          if (slash >= 0 && slash < v.length - 1) v = v.substring(slash + 1);
          if (_validExtOf(v) != null) return v;
        }
      }
    }
    // 3. Last URL path segment.
    if (uri.pathSegments.isNotEmpty) {
      for (var i = uri.pathSegments.length - 1; i >= 0; i--) {
        var seg = uri.pathSegments[i].trim();
        if (seg.isEmpty) continue;
        try {
          seg = Uri.decodeComponent(seg);
        } catch (_) {}
        if (seg.isNotEmpty) return seg;
      }
    }
    return null;
  }

  static String? _extFromMime(String? mime) {
    final m = _normalizeMime(mime);
    if (_isGenericMime(m)) return null;
    const exact = <String, String>{
      'application/pdf': 'pdf',
      'application/vnd.android.package-archive': 'apk',
      'application/zip': 'zip',
      'application/x-zip-compressed': 'zip',
      'application/vnd.rar': 'rar',
      'application/x-rar-compressed': 'rar',
      'application/x-rar': 'rar',
      'application/x-7z-compressed': '7z',
      'application/gzip': 'gz',
      'application/x-gzip': 'gz',
      'application/x-tar': 'tar',
      'application/x-bzip2': 'bz2',
      'application/x-xz': 'xz',
      'application/epub+zip': 'epub',
      'application/msword': 'doc',
      'application/vnd.openxmlformats-officedocument.wordprocessingml.document': 'docx',
      'application/vnd.ms-excel': 'xls',
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet': 'xlsx',
      'application/vnd.ms-powerpoint': 'ppt',
      'application/vnd.openxmlformats-officedocument.presentationml.presentation': 'pptx',
      'application/rtf': 'rtf',
      'application/json': 'json',
      'application/xml': 'xml',
      'application/x-bittorrent': 'torrent',
      'application/x-msdownload': 'exe',
      'application/vnd.microsoft.portable-executable': 'exe',
      'application/x-msi': 'msi',
      'application/x-apple-diskimage': 'dmg',
      'application/vnd.debian.binary-package': 'deb',
      'application/x-iso9660-image': 'iso',
      'application/x-chrome-extension': 'crx',
      'application/x-subrip': 'srt',
      'application/javascript': 'js',
      'application/x-sqlite3': 'sqlite',
      'application/vnd.sqlite3': 'sqlite',
      'video/mp4': 'mp4',
      'video/webm': 'webm',
      'video/x-matroska': 'mkv',
      'video/quicktime': 'mov',
      'video/x-msvideo': 'avi',
      'video/x-flv': 'flv',
      'video/3gpp': '3gp',
      'video/mp2t': 'ts',
      'video/x-m4v': 'm4v',
      'audio/mpeg': 'mp3',
      'audio/mp3': 'mp3',
      'audio/mp4': 'm4a',
      'audio/x-m4a': 'm4a',
      'audio/aac': 'aac',
      'audio/ogg': 'ogg',
      'audio/opus': 'opus',
      'audio/flac': 'flac',
      'audio/x-flac': 'flac',
      'audio/wav': 'wav',
      'audio/x-wav': 'wav',
      'audio/webm': 'weba',
      'image/jpeg': 'jpg',
      'image/jpg': 'jpg',
      'image/png': 'png',
      'image/gif': 'gif',
      'image/webp': 'webp',
      'image/avif': 'avif',
      'image/bmp': 'bmp',
      'image/svg+xml': 'svg',
      'image/x-icon': 'ico',
      'image/vnd.microsoft.icon': 'ico',
      'image/heic': 'heic',
      'image/heif': 'heif',
      'image/tiff': 'tiff',
      'text/plain': 'txt',
      'text/csv': 'csv',
      'text/tab-separated-values': 'tsv',
      'text/html': 'html',
      'text/xml': 'xml',
      'text/css': 'css',
      'text/javascript': 'js',
      'text/vtt': 'vtt',
      'text/calendar': 'ics',
      'text/vcard': 'vcf',
      'text/markdown': 'md',
      'text/yaml': 'yaml',
      'font/ttf': 'ttf',
      'font/otf': 'otf',
      'font/woff': 'woff',
      'font/woff2': 'woff2',
    };
    final direct = exact[m];
    if (direct != null) return direct;
    if (m.contains('mp4')) return m.startsWith('audio/') ? 'm4a' : 'mp4';
    if (m.contains('webm')) return m.startsWith('audio/') ? 'weba' : 'webm';
    if (m.contains('matroska')) return 'mkv';
    if (m.contains('android.package-archive')) return 'apk';
    if (m.contains('pdf')) return 'pdf';
    if (m.contains('zip')) return 'zip';
    if (m.contains('rar')) return 'rar';
    if (m.contains('7z')) return '7z';
    if (m.contains('png')) return 'png';
    if (m.contains('jpeg') || m.contains('jpg')) return 'jpg';
    if (m.contains('webp')) return 'webp';
    if (m.contains('gif')) return 'gif';
    if (m.contains('svg')) return 'svg';
    if (m.contains('json')) return 'json';
    if (m.contains('csv')) return 'csv';
    if (m.contains('torrent')) return 'torrent';
    return null;
  }

  String _sanitizeBase(String raw) {
    var clean = raw
        .replaceAll(RegExp(r'[\\/:*?"<>|\x00-\x1F]'), ' ')
        .replaceAll(RegExp(r'\s+'), ' ')
        .replaceAll(RegExp(r'^[.\s]+|[.\s]+$'), '')
        .trim();
    if (clean.length > 140) clean = clean.substring(0, 140).trim();
    return clean;
  }

  String _sanitizeName(String raw, String fallbackExt) {
    var clean = _sanitizeBase(raw);
    if (clean.isEmpty) return 'aurex_${DateTime.now().millisecondsSinceEpoch}.$fallbackExt';
    final existingExt = _validExtOf(clean);
    if (existingExt != null) return clean;
    // Strip meaningless script/bin extension if we have a better fallbackExt.
    final dot = clean.lastIndexOf('.');
    if (dot > 0 && dot < clean.length - 1) {
      final tailExt = clean.substring(dot + 1).toLowerCase();
      if (_scriptLikeExts.contains(tailExt) && fallbackExt != 'bin') {
        clean = clean.substring(0, dot).trim();
      }
    }
    if (clean.isEmpty) clean = 'aurex_${DateTime.now().millisecondsSinceEpoch}';
    if (!clean.contains('.') || (fallbackExt != 'bin' && _validExtOf(clean) == null)) {
      return '$clean.$fallbackExt';
    }
    return clean;
  }

  String _resolveInitialFileName({
    required String url,
    String? disposition,
    String? title,
    String? fallbackTitle,
    String? mime,
    String qualityLabel = '',
    bool isHls = false,
    bool isAudioOnly = false,
  }) {
    final dispName = extractDispositionFileName(disposition);
    final urlName = _extractUrlFileName(url);
    final explicitTitle = (title != null && title.trim().isNotEmpty) ? title.trim() : null;
    final pageFallback = (fallbackTitle != null && fallbackTitle.trim().isNotEmpty) ? fallbackTitle.trim() : null;

    final urlExt = urlName != null ? _validExtOf(urlName) : null;
    final dispExt = dispName != null ? _validExtOf(dispName) : null;
    final titleExt = explicitTitle != null ? _validExtOf(explicitTitle) : null;
    final mimeExt = _extFromMime(mime);

    // Determine best target extension.
    String targetExt;
    if (isAudioOnly) {
      targetExt = 'm4a';
    } else if (isHls) {
      targetExt = 'ts';
    } else {
      targetExt = dispExt ?? titleExt ?? urlExt ?? mimeExt ?? 'bin';
    }

    // Choose best raw filename candidate:
    // 1. Content-Disposition  2. Explicit title (media grabber / <a download>)
    // 3. URL filename (if non-generic or has real extension)  4. Page title fallback.
    String chosenRaw;
    if (dispName != null) {
      chosenRaw = dispName;
    } else if (explicitTitle != null) {
      chosenRaw = explicitTitle;
    } else if (urlName != null && (urlExt != null || !_genericStems.contains(urlName.toLowerCase().split('.').first))) {
      chosenRaw = urlName;
    } else if (pageFallback != null) {
      chosenRaw = pageFallback;
    } else if (urlName != null) {
      chosenRaw = urlName;
    } else {
      chosenRaw = 'aurex_${DateTime.now().millisecondsSinceEpoch}';
    }

    var clean = _sanitizeBase(chosenRaw);
    if (clean.isEmpty) clean = 'aurex_${DateTime.now().millisecondsSinceEpoch}';

    // Separate stem and existing extension so we NEVER create `foo.pdf.bin` or `foo.mp4.mp4`.
    String stem = clean;
    String? existingExt = _validExtOf(clean);
    if (existingExt != null) {
      stem = clean.substring(0, clean.length - existingExt.length - 1).trim();
    } else {
      final dot = clean.lastIndexOf('.');
      if (dot > 0 && dot < clean.length - 1) {
        final tailExt = clean.substring(dot + 1).toLowerCase();
        if (_scriptLikeExts.contains(tailExt)) {
          stem = clean.substring(0, dot).trim();
        }
      }
    }
    if (stem.isEmpty) stem = 'aurex_${DateTime.now().millisecondsSinceEpoch}';
    final finalExt = (isAudioOnly || isHls) ? targetExt : (existingExt ?? targetExt);
    final qTag = qualityLabel.trim().isNotEmpty ? ' [${qualityLabel.trim()}]' : '';
    return '$stem$qTag.$finalExt';
  }

  Future<String> _uniquePath(Directory dir, String name) async {
    var candidate = '${dir.path}/$name';
    if (!await File(candidate).exists()) return candidate;
    final dot = name.lastIndexOf('.');
    final base = dot > 0 ? name.substring(0, dot) : name;
    final ext = dot > 0 ? name.substring(dot) : '';
    for (var i = 1; i <= 99; i++) {
      candidate = '${dir.path}/$base ($i)$ext';
      if (!await File(candidate).exists()) return candidate;
    }
    return '${dir.path}/${base}_${DateTime.now().millisecondsSinceEpoch}$ext';
  }

  String _guessExt(String tail, String? mime, {bool isHls = false, bool isAudioOnly = false}) {
    if (isAudioOnly) return 'm4a';
    if (isHls) return 'ts';
    final tailExt = _validExtOf(tail);
    if (tailExt != null) return tailExt;
    return _extFromMime(mime) ?? 'bin';
  }

  static String _mimeForSniffedExt(String ext, String fallback) {
    switch (ext.toLowerCase()) {
      case 'apk': return 'application/vnd.android.package-archive';
      case 'mp4': case 'm4v': return 'video/mp4';
      case 'mkv': return 'video/x-matroska';
      case 'webm': return 'video/webm';
      case 'mov': return 'video/quicktime';
      case 'avi': return 'video/x-msvideo';
      case 'flv': return 'video/x-flv';
      case '3gp': return 'video/3gpp';
      case 'ts': return 'video/mp2t';
      case 'm4a': return 'audio/mp4';
      case 'mp3': return 'audio/mpeg';
      case 'aac': return 'audio/aac';
      case 'flac': return 'audio/flac';
      case 'ogg': case 'opus': return 'audio/ogg';
      case 'wav': return 'audio/wav';
      case 'pdf': return 'application/pdf';
      case 'png': return 'image/png';
      case 'jpg': case 'jpeg': return 'image/jpeg';
      case 'gif': return 'image/gif';
      case 'webp': return 'image/webp';
      case 'avif': return 'image/avif';
      case 'heic': return 'image/heic';
      case 'zip': return 'application/zip';
      case '7z': return 'application/x-7z-compressed';
      case 'rar': return 'application/vnd.rar';
      case 'gz': return 'application/gzip';
      case 'tar': return 'application/x-tar';
      case 'bz2': return 'application/x-bzip2';
      case 'xz': return 'application/x-xz';
      case 'epub': return 'application/epub+zip';
      case 'doc': return 'application/msword';
      case 'docx': return 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';
      case 'xls': return 'application/vnd.ms-excel';
      case 'xlsx': return 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
      case 'ppt': return 'application/vnd.ms-powerpoint';
      case 'pptx': return 'application/vnd.openxmlformats-officedocument.presentationml.presentation';
      case 'torrent': return 'application/x-bittorrent';
      case 'bmp': return 'image/bmp';
      case 'ico': return 'image/x-icon';
      case 'svg': return 'image/svg+xml';
      case 'json': return 'application/json';
      case 'xml': return 'application/xml';
      case 'html': case 'htm': return 'text/html';
      case 'csv': return 'text/csv';
      case 'tsv': return 'text/tab-separated-values';
      case 'txt': case 'md': case 'log': return 'text/plain';
      case 'yaml': case 'yml': return 'text/yaml';
      case 'srt': return 'application/x-subrip';
      case 'vtt': return 'text/vtt';
      case 'ics': return 'text/calendar';
      case 'vcf': return 'text/vcard';
      case 'rtf': return 'application/rtf';
      case 'exe': return 'application/vnd.microsoft.portable-executable';
      case 'sqlite': return 'application/vnd.sqlite3';
      default: return fallback;
    }
  }

  /// Pure-Dart magic-byte + ZIP-entry fallback sniffer when Rust FFI is unavailable or misses a format.
  static Future<String?> _sniffExtensionDart(File file) async {
    RandomAccessFile? raf;
    try {
      final len = await file.length();
      if (len <= 0) return null;
      raf = await file.open(mode: FileMode.read);
      final headLen = len < 65536 ? len : 65536;
      final b = await raf.read(headLen);
      if (b.length < 4) return null;

      bool matchAt(int off, List<int> sig) {
        if (off + sig.length > b.length) return false;
        for (var i = 0; i < sig.length; i++) {
          if (b[off + i] != sig[i]) return false;
        }
        return true;
      }

      // PDF: %PDF-
      if (matchAt(0, const [0x25, 0x50, 0x44, 0x46, 0x2D])) return 'pdf';
      // PNG
      if (matchAt(0, const [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])) return 'png';
      // JPEG
      if (matchAt(0, const [0xFF, 0xD8, 0xFF])) return 'jpg';
      // GIF
      if (matchAt(0, const [0x47, 0x49, 0x46, 0x38])) return 'gif';
      // RIFF containers: WEBP, WAV, AVI
      if (matchAt(0, const [0x52, 0x49, 0x46, 0x46]) && b.length >= 12) {
        if (matchAt(8, const [0x57, 0x45, 0x42, 0x50])) return 'webp';
        if (matchAt(8, const [0x57, 0x41, 0x56, 0x45])) return 'wav';
        if (matchAt(8, const [0x41, 0x56, 0x49, 0x20])) return 'avi';
      }
      // ISO BMFF (ftyp): MP4 / M4A / MOV / AVIF / HEIC / 3GP
      if (b.length >= 12 && matchAt(4, const [0x66, 0x74, 0x79, 0x70])) {
        final brand = String.fromCharCodes(b.sublist(8, 12)).toLowerCase();
        if (brand == 'avif' || brand == 'avis') return 'avif';
        if (brand == 'heic' || brand == 'heix' || brand == 'mif1') return 'heic';
        if (brand == 'm4a ' || brand == 'm4b ') return 'm4a';
        if (brand == 'qt  ') return 'mov';
        if (brand.startsWith('3gp')) return '3gp';
        return 'mp4';
      }
      // EBML: MKV / WEBM
      if (matchAt(0, const [0x1A, 0x45, 0xDF, 0xA3])) {
        final ascii = latin1.decode(b.sublist(0, b.length < 128 ? b.length : 128), allowInvalid: true).toLowerCase();
        if (ascii.contains('webm')) return 'webm';
        return 'mkv';
      }
      // MP3 (ID3 or MPEG frame sync)
      if (matchAt(0, const [0x49, 0x44, 0x33]) || (b[0] == 0xFF && (b[1] & 0xE0) == 0xE0 && (b[1] & 0x06) != 0)) {
        return 'mp3';
      }
      // FLAC / OGG
      if (matchAt(0, const [0x66, 0x4C, 0x61, 0x43])) return 'flac';
      if (matchAt(0, const [0x4F, 0x67, 0x67, 0x53])) return 'ogg';
      // ZIP-based formats (APK, DOCX, XLSX, PPTX, EPUB, ZIP)
      if (matchAt(0, const [0x50, 0x4B, 0x03, 0x04]) || matchAt(0, const [0x50, 0x4B, 0x05, 0x06])) {
        final probe = latin1.decode(b, allowInvalid: true);
        if (probe.contains('AndroidManifest.xml') || probe.contains('classes.dex')) return 'apk';
        if (probe.contains('application/epub+zip') || probe.contains('META-INF/container.xml')) return 'epub';
        if (probe.contains('word/document.xml') || probe.contains('word/')) return 'docx';
        if (probe.contains('xl/workbook.xml') || probe.contains('xl/')) return 'xlsx';
        if (probe.contains('ppt/presentation.xml') || probe.contains('ppt/')) return 'pptx';
        return 'zip';
      }
      // RAR / 7Z / GZ / BZ2 / XZ / TAR
      if (matchAt(0, const [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07])) return 'rar';
      if (matchAt(0, const [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C])) return '7z';
      if (matchAt(0, const [0x1F, 0x8B])) return 'gz';
      if (matchAt(0, const [0x42, 0x5A, 0x68])) return 'bz2';
      if (matchAt(0, const [0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00])) return 'xz';
      if (b.length > 262 && matchAt(257, const [0x75, 0x73, 0x74, 0x61, 0x72])) return 'tar';
      // BMP / ICO / EXE / SQLite
      if (matchAt(0, const [0x42, 0x4D])) return 'bmp';
      if (matchAt(0, const [0x00, 0x00, 0x01, 0x00])) return 'ico';
      if (matchAt(0, const [0x4D, 0x5A])) return 'exe';
      if (matchAt(0, const [0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x20, 0x66])) return 'sqlite';
      // Bencode torrent
      if (matchAt(0, const [0x64, 0x38, 0x3A, 0x61, 0x6E, 0x6E, 0x6F, 0x75, 0x6E, 0x63, 0x65]) ||
          matchAt(0, const [0x64, 0x34, 0x3A, 0x69, 0x6E, 0x66, 0x6F])) {
        return 'torrent';
      }
      // Text-based formats (UTF-8 printable check on first 2 KB)
      final textLen = b.length < 2048 ? b.length : 2048;
      var binaryBytes = 0;
      for (var i = 0; i < textLen; i++) {
        final c = b[i];
        if (c == 0 || (c < 0x09) || (c > 0x0D && c < 0x20)) binaryBytes++;
      }
      if (binaryBytes == 0) {
        final txt = utf8.decode(b.sublist(0, textLen), allowMalformed: true).trimLeft();
        final low = txt.toLowerCase();
        if (low.startsWith('<!doctype html') || low.startsWith('<html')) return 'html';
        if (low.startsWith('<svg') || (low.startsWith('<?xml') && low.contains('<svg'))) return 'svg';
        if (low.startsWith('<?xml')) return 'xml';
        if (low.startsWith('webvtt')) return 'vtt';
        if (low.startsWith('{\\rtf')) return 'rtf';
        if ((txt.startsWith('{') || txt.startsWith('[')) && txt.contains('"')) return 'json';
        if (RegExp(r'^1\r?\n\d{2}:\d{2}:\d{2},\d{3}\s*-->').hasMatch(txt)) return 'srt';
        return 'txt';
      }
      return null;
    } catch (_) {
      return null;
    } finally {
      try { await raf?.close(); } catch (_) {}
    }
  }

  /// Refines `item.fileName`, `item.filePath`, and `item.mime` from live HTTP response headers
  /// (`Content-Disposition`, `Content-Type`) and redirect `finalUri` before bytes are written.
  Future<void> _refineMetaFromResponse(
    DownloadItem item,
    Map<String, String> headers,
    String? finalUri, {
    bool allowRenameOnDisk = true,
  }) async {
    if (item.isHls || item.isDash || item.isAudioOnly) return;
    final dispHeader = headers['content-disposition'];
    final ctHeader = headers['content-type'];
    final dispName = extractDispositionFileName(dispHeader);
    final cleanCt = _normalizeMime(ctHeader);
    final ctExt = _extFromMime(cleanCt);
    final redirName = (finalUri != null && finalUri.isNotEmpty) ? _extractUrlFileName(finalUri) : null;
    final redirExt = redirName != null ? _validExtOf(redirName) : null;

    if (!_isGenericMime(cleanCt) && _isGenericMime(item.mime)) {
      item.mime = cleanCt;
    }

    final curName = item.fileName;
    final curLow = curName.toLowerCase();
    final curExt = _validExtOf(curName);
    final curStem = curName.contains('.') ? curName.substring(0, curName.lastIndexOf('.')).toLowerCase() : curLow;
    final needsBetterName = curLow.endsWith('.bin') ||
        curExt == null ||
        curStem.startsWith('aurex_') ||
        _genericStems.contains(curStem);

    String? newName;
    if (dispName != null && (needsBetterName || curLow.endsWith('.bin'))) {
      newName = _resolveInitialFileName(
        url: finalUri ?? item.url,
        disposition: dispHeader,
        mime: !_isGenericMime(cleanCt) ? cleanCt : item.mime,
        qualityLabel: item.qualityLabel,
      );
    } else if (needsBetterName && redirName != null && redirExt != null) {
      newName = _resolveInitialFileName(
        url: finalUri ?? item.url,
        mime: !_isGenericMime(cleanCt) ? cleanCt : item.mime,
        qualityLabel: item.qualityLabel,
      );
    } else if ((curLow.endsWith('.bin') || curExt == null) && ctExt != null && ctExt != 'html') {
      final base = curLow.endsWith('.bin') ? curName.substring(0, curName.length - 4) : curName;
      final cleanBase = _sanitizeBase(base);
      if (cleanBase.isNotEmpty) {
        final baseExt = _validExtOf(cleanBase);
        newName = baseExt != null ? cleanBase : '$cleanBase.$ctExt';
      }
    }

    if (newName == null || newName.isEmpty || newName == item.fileName) return;
    final newExt = _validExtOf(newName);
    if (newExt == null && !curLow.endsWith('.bin')) return;

    try {
      final curFile = File(item.filePath);
      final dir = curFile.parent;
      final nextPath = await _uniquePath(dir, newName);
      if (await curFile.exists()) {
        if (!allowRenameOnDisk) return;
        await curFile.rename(nextPath);
      }
      item.filePath = nextPath;
      item.fileName = nextPath.split('/').last;
      if (newExt != null) {
        item.mime = _mimeForSniffedExt(newExt, item.mime);
      }
      _notifyThrottled(force: true);
      unawaited(_persist());
    } catch (_) {}
  }

  int _ytRangeSeq = 0;

  static bool _isGoogleVideoUrl(String url) => FastHeaders.isGoogleVideoUrl(url);

  static int _extractGoogleVideoClen(String url) {
    if (!_isGoogleVideoUrl(url) || !url.contains('clen=')) return -1;
    final u = Uri.tryParse(url);
    return int.tryParse(u?.queryParameters['clen'] ?? '') ?? -1;
  }

  static const String _kDefaultBrowserUa =
      'Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36';

  Map<String, String> _headersFor(
    DownloadItem item, {
    String? range,
    String? targetUrl,
    bool omitOrigin = false,
    bool omitReferer = false,
  }) {
    final effUrl = targetUrl ?? item.url;
    final ua = item.userAgent.trim().isNotEmpty ? item.userAgent.trim() : _kDefaultBrowserUa;
    final isGv = _isGoogleVideoUrl(effUrl);
    final allowCookie = item.cookie.isNotEmpty && !isGv && !HostPolicy.isNoCookieReplayHost(effUrl);
    final dropRef = omitReferer || (isGv && FastHeaders.isNativeYtAppUa(ua));
    final origin = (!omitOrigin && !isGv && !dropRef)
        ? (item.origin.isNotEmpty ? item.origin : (item.referer.isNotEmpty ? FastHeaders.deriveOrigin(item.referer) : ''))
        : '';
    final strongEtag = (item.etag != null && item.etag!.isNotEmpty && !item.etag!.startsWith('W/')) ? item.etag : null;
    return {
      'User-Agent': ua,
      if (item.referer.isNotEmpty && !dropRef) 'Referer': item.referer,
      if (origin.isNotEmpty) 'Origin': origin,
      if (allowCookie) 'Cookie': item.cookie,
      'Accept': '*/*',
      'Accept-Encoding': 'identity',
      if (range != null) 'Range': range,
      if (range != null && range != 'bytes=0-0' && strongEtag != null) 'If-Range': strongEtag,
    };
  }

  ({http.Request request, bool usedQueryRange}) _buildRangeRequest(
    DownloadItem item,
    String targetUrl,
    int start,
    int end, {
    bool forceHeaderRange = false,
    bool omitOrigin = false,
  }) {
    final useQueryRange = !forceHeaderRange &&
        _isGoogleVideoUrl(targetUrl) &&
        targetUrl.contains('clen=') &&
        !targetUrl.contains('range=');
    if (useQueryRange) {
      final rn = _ytRangeSeq++ & 0x7fff;
      final sep = targetUrl.contains('?') ? '&' : '?';
      final req = http.Request('GET', Uri.parse('$targetUrl${sep}range=$start-$end&rn=$rn'));
      req.headers.addAll(_headersFor(item, targetUrl: targetUrl, omitOrigin: omitOrigin));
      return (request: req, usedQueryRange: true);
    }
    final req = http.Request('GET', Uri.parse(targetUrl));
    req.headers.addAll(_headersFor(item, range: 'bytes=$start-$end', targetUrl: targetUrl, omitOrigin: omitOrigin));
    return (request: req, usedQueryRange: false);
  }

  static List<DlChunk> _buildChunksForUrl(String url, int totalBytes, int partCount, {bool isAudio = false}) {
    if (_isGoogleVideoUrl(url)) {
      // YouTube/GoogleVideo throttles single HTTP range requests above ~8-10 MB to ~30 KB/s.
      // Keep every video chunk <= 6 MB and audio chunk <= 2 MB so throttling never triggers.
      final maxSlice = isAudio ? 2 * 1024 * 1024 : 6 * 1024 * 1024;
      final minParts = max(partCount, (totalBytes / maxSlice).ceil());
      final capped = minParts.clamp(1, ChunkScheduler.maxDynamicChunks);
      final chunkSize = (totalBytes / capped).ceil();
      final built = <DlChunk>[];
      for (var i = 0; i < capped; i++) {
        final s = i * chunkSize;
        if (s >= totalBytes) break;
        final e = min(totalBytes - 1, s + chunkSize - 1);
        built.add(DlChunk(start: s, end: e));
      }
      return built;
    }
    return ChunkScheduler.buildInitialChunks(totalBytes, partCount);
  }

  DownloadItem? findActiveDuplicate(String url) {
    final clean = url.trim().split('#').first;
    for (final d in items) {
      if (d.url.trim().split('#').first == clean &&
          (d.status == DlStatus.running || d.status == DlStatus.queued || d.status == DlStatus.merging)) {
        return d;
      }
    }
    return null;
  }

  void attachExpectedSha256(DownloadItem item, String? rawHash) {
    final clean = rawHash?.trim();
    if (clean == null || !DownloadTools.isSha256Hex(clean)) return;
    item.expectedSha256 = clean.toLowerCase();
    unawaited(_persist());
    notifyListeners();
  }

  Future<DownloadItem> startDownload({
    required String url,
    String? title,
    String? disposition,
    String? fallbackTitle,
    String? mime,
    String? userAgent,
    String? referer,
    String? origin,
    String? sourcePageUrl,
    String? cookie,
    String thumbnailUrl = '',
    String qualityLabel = '',
    bool isHls = false,
    bool isDash = false,
    bool isAudioOnly = false,
    String inlinePlaylist = '',
    String dashVideoRepId = '',
    String dashAudioRepId = '',
    String audioUrl = '',
    int estBytes = -1,
    int scheduledAtMs = 0,
  }) async {
    if (!_notifPermAsked) {
      _notifPermAsked = true;
      unawaited(NativeBridge.ensureNotificationPermission());
    }
    if (url.trim().toLowerCase().startsWith('data:')) {
      return _startDataUriDownload(
        url: url.trim(),
        title: title ?? extractDispositionFileName(disposition) ?? fallbackTitle,
        mime: mime,
        referer: referer,
      );
    }
    final dir = await _downloadsDir();
    final hls = isHls || url.toLowerCase().contains('.m3u8') || (mime?.toLowerCase().contains('mpegurl') ?? false);
    final dash = !hls && (isDash || url.toLowerCase().contains('.mpd') || (mime?.toLowerCase().contains('dash+xml') ?? false));
    final cleanName = _resolveInitialFileName(
      url: url,
      disposition: disposition,
      title: title,
      fallbackTitle: fallbackTitle,
      mime: mime,
      qualityLabel: qualityLabel,
      isHls: hls || dash,
      isAudioOnly: isAudioOnly,
    );
    final filePath = await _uniquePath(dir, cleanName);
    final finalName = filePath.split('/').last;
    final resolvedExt = _validExtOf(finalName);
    final cleanMime = _normalizeMime(mime);
    final effectiveMime = isAudioOnly
        ? 'audio/mp4'
        : ((hls || dash)
            ? 'video/mp4'
            : (!_isGenericMime(cleanMime)
                ? cleanMime
                : (resolvedExt != null
                    ? _mimeForSniffedExt(resolvedExt, 'application/octet-stream')
                    : 'application/octet-stream')));

    var resolvedThumb = thumbnailUrl.trim();
    if (resolvedThumb.isEmpty) {
      final ytId = MediaToolsEngine.ytThumbIdOf(sourcePageUrl ?? '') ??
          MediaToolsEngine.ytThumbIdOf(referer ?? '') ??
          MediaToolsEngine.ytThumbIdOf(url);
      if (ytId != null) {
        final cands = MediaToolsEngine.ytThumbCandidates(ytId);
        if (cands.isNotEmpty) resolvedThumb = cands.last;
      }
    }

    final nowMs = DateTime.now().millisecondsSinceEpoch;
    final waitForNight = scheduleMode == DlScheduleMode.night && !DownloadTools.isInNightWindow();
    final waitForCharger = scheduleMode == DlScheduleMode.charging && !(await NativeBridge.isCharging());
    final isScheduled = scheduledAtMs > nowMs || waitForNight || waitForCharger;
    final item = DownloadItem(
      id: _nextId++,
      url: url,
      fileName: finalName,
      filePath: filePath,
      mime: effectiveMime,
      qualityLabel: qualityLabel,
      userAgent: userAgent ?? '',
      referer: referer ?? '',
      origin: origin ?? '',
      sourcePageUrl: sourcePageUrl ?? '',
      thumbnailUrl: resolvedThumb,
      cookie: cookie ?? '',
      isHls: hls,
      isDash: dash,
      isAudioOnly: isAudioOnly,
      dashVideoRepId: dashVideoRepId,
      dashAudioRepId: dashAudioRepId,
      inlinePlaylist: inlinePlaylist,
      audioUrl: audioUrl,
      totalBytes: estBytes,
      scheduledAtMs: scheduledAtMs > nowMs
          ? scheduledAtMs
          : (waitForNight ? nowMs + DownloadTools.msUntilNightWindow() : 0),
      status: isScheduled
          ? DlStatus.scheduled
          : (() {
              _reconcileRunningSlots();
              return _runningIds.length >= maxConcurrent.clamp(1, 5) ? DlStatus.queued : DlStatus.running;
            })(),
      error: waitForCharger ? 'Waiting for charger…' : null,
    );
    items.insert(0, item);
    notifyListeners();
    unawaited(_persist());
    if (item.status == DlStatus.scheduled) {
      _ensureSchedulerTimer();
      _syncForegroundNotif(force: true);
    } else if (item.status == DlStatus.running) {
      unawaited(_dispatch(item));
    } else {
      _syncForegroundNotif(force: true);
      _pumpQueue();
    }
    return item;
  }

  /// Losslessly extracts the audio track from a completed video download into `.m4a`.
  Future<DownloadItem?> extractAudioFromDownload(DownloadItem source) async {
    if (source.status != DlStatus.done || source.filePath.isEmpty) return null;
    final srcFile = File(source.filePath);
    if (!await srcFile.exists()) return null;
    final dot = source.filePath.lastIndexOf('.');
    final baseNoExt = dot > 0 ? source.filePath.substring(0, dot) : source.filePath;
    var outPath = '$baseNoExt (Audio).m4a';
    var suffix = 2;
    while (await File(outPath).exists()) {
      outPath = '$baseNoExt (Audio $suffix).m4a';
      suffix++;
    }
    final ok = await NativeBridge.extractAudioToM4a(source.filePath, outPath);
    if (!ok || !await File(outPath).exists()) return null;
    final sz = await File(outPath).length();
    final audioItem = DownloadItem(
      id: _nextId++,
      url: source.url,
      fileName: outPath.split('/').last,
      filePath: outPath,
      mime: 'audio/mp4',
      qualityLabel: 'M4A',
      userAgent: source.userAgent,
      referer: source.referer,
      origin: source.origin,
      sourcePageUrl: source.sourcePageUrl,
      thumbnailUrl: source.thumbnailUrl,
      isAudioOnly: true,
      totalBytes: sz,
      downloadedBytes: sz,
      status: DlStatus.merging,
    );
    items.insert(0, audioItem);
    notifyListeners();
    await _finalizeCompleted(audioItem);
    unawaited(_persist(immediate: true));
    return audioItem;
  }

  void _pumpQueue() {
    if (_disposed) return;
    _reconcileRunningSlots();
    final cap = maxConcurrent.clamp(1, 5);
    var promoted = false;
    while (_runningIds.length < cap) {
      final idx = items.lastIndexWhere((d) => d.status == DlStatus.queued);
      if (idx < 0) break;
      final next = items[idx];
      next.status = DlStatus.running;
      next.error = null;
      promoted = true;
      unawaited(_dispatch(next));
    }
    if (promoted) {
      unawaited(_persist());
      notifyListeners();
      _syncForegroundNotif(force: true);
    }
  }

  Future<void> _dispatch(DownloadItem item) async {
    final gen = ++_dispatchSeq;
    _dispatchGen[item.id] = gen;
    _runningIds.add(item.id);
    try {
      await _dispatchGuarded(item);
    } finally {
      if (_dispatchGen[item.id] == gen) {
        _dispatchGen.remove(item.id);
        _runningIds.remove(item.id);
      }
      _pumpQueue();
    }
  }

  static bool _isTransientNetworkError(String? errMsg) {
    if (errMsg == null || errMsg.isEmpty) return false;
    final low = errMsg.toLowerCase();
    if (low.contains('404') ||
        low.contains('not found') ||
        low.contains('storage') ||
        low.contains('disk full') ||
        low.contains('permission') ||
        low.contains('401') ||
        low.contains('unauthorized') ||
        low.contains('mux failed')) {
      return false;
    }
    return low.contains('timed out') ||
        low.contains('timeout') ||
        low.contains('socket') ||
        low.contains('connection') ||
        low.contains('reset') ||
        low.contains('closed') ||
        low.contains('stalled') ||
        low.contains('dns') ||
        low.contains('host lookup') ||
        low.contains('network') ||
        low.contains('incomplete') ||
        low.contains('rate-limited') ||
        low.contains('429') ||
        low.contains('502') ||
        low.contains('503') ||
        low.contains('504') ||
        low.contains('eof');
  }

  int _effectiveWorkerCap(String url, int requestedCap) {
    final active = max(1, _runningIds.length);
    final isGv = _isGoogleVideoUrl(url);
    final tier = ChunkScheduler.currentSpeedTier;
    var globalBudget = isGv
        ? switch (tier) {
            NetSpeedTier.ultraSlow => 4,
            NetSpeedTier.slow => 6,
            NetSpeedTier.medium => 8,
            NetSpeedTier.fast => 10,
            NetSpeedTier.ultra => 12,
          }
        : switch (tier) {
            NetSpeedTier.ultraSlow => 6,
            NetSpeedTier.slow => 10,
            NetSpeedTier.medium => 18,
            NetSpeedTier.fast => 24,
            NetSpeedTier.ultra => 32,
          };
    if (ChunkScheduler.isDataSaverActive) {
      globalBudget = min(globalBudget, 3);
    }
    if (ChunkScheduler.isThermalOrPowerConstrained) {
      globalBudget = max(2, (globalBudget * 0.6).round());
    }
    final perDownload = max(1, globalBudget ~/ active);
    final rawCap = min(requestedCap, perDownload).clamp(1, requestedCap);
    return HostCdnProfiler.recommendedMaxWorkers(url, rawCap);
  }

  Future<void> _dispatchGuarded(DownloadItem item, {bool allowAutoRefresh = true}) async {
    const backoffSecs = <int>[3, 6, 12, 20, 30, 45];
    var recoveryRound = 0;
    var autoRefreshLeft = allowAutoRefresh ? 3 : 0;

    while (!_disposed) {
      item.urlExpired = false;
      if (wifiOnly) {
        final onWifi = await NativeBridge.isOnWifi();
        if (!onWifi) {
          item.status = DlStatus.queuedWifi;
          item.statusNote = null;
          item.speedBytesPerSec = 0;
          item.etaSeconds = -1;
          notifyListeners();
          unawaited(_persist());
          _syncForegroundNotif(force: true);
          return;
        }
      }
      if (scheduleMode == DlScheduleMode.charging) {
        final charging = await NativeBridge.isCharging();
        if (!charging) {
          item.status = DlStatus.scheduled;
          item.scheduledAtMs = 0;
          item.statusNote = null;
          item.error = 'Waiting for charger…';
          item.speedBytesPerSec = 0;
          item.etaSeconds = -1;
          _ensureSchedulerTimer();
          notifyListeners();
          unawaited(_persist());
          _syncForegroundNotif(force: true);
          return;
        }
      }

      if (item.downloadedBytes == 0 && item.hlsDoneSegments == 0) {
        item.statusNote = 'Connecting…';
        _notifyThrottled(force: true);
      }

      if (item.isHls) {
        await _runHlsDownload(item);
      } else if (item.isDash) {
        await _runDashDownload(item);
      } else if (item.audioUrl.isNotEmpty && !item.isAudioOnly) {
        await _runAdaptivePairDownload(item);
      } else {
        await _runHttpDownload(item);
      }

      if (item.status != DlStatus.failed || _disposed) {
        item.statusNote = null;
        return;
      }

      if (autoRefreshLeft > 0 && item.urlExpired) {
        autoRefreshLeft--;
        item.urlExpired = false;
        item.status = DlStatus.running;
        item.statusNote = 'Refreshing link…';
        item.error = null;
        notifyListeners();
        var refreshed = false;
        while (!_disposed && item.status == DlStatus.running) {
          refreshed = await _trySilentReExtractUrl(item);
          if (refreshed || autoRefreshLeft <= 0) break;
          autoRefreshLeft--;
          await Future<void>.delayed(const Duration(milliseconds: 900));
        }
        if (refreshed && !_disposed && item.status == DlStatus.running) {
          item.urlExpired = false;
          item.statusNote = 'Link refreshed · resuming…';
          notifyListeners();
          unawaited(_persist());
          continue;
        }
        if (item.status == DlStatus.running) {
          item.urlExpired = true;
          item.status = DlStatus.failed;
          item.statusNote = null;
          item.error = 'Link expired · tap Refresh link to resume';
          notifyListeners();
          unawaited(_persist());
        }
        return;
      }

      if (!item.urlExpired && recoveryRound < backoffSecs.length && _isTransientNetworkError(item.error)) {
        final waitSec = backoffSecs[recoveryRound];
        recoveryRound++;
        item.status = DlStatus.running;
        item.error = null;
        item.speedBytesPerSec = 0;
        item.etaSeconds = -1;
        final wake = (_networkWake == null || _networkWake!.isCompleted)
            ? (_networkWake = Completer<void>())
            : _networkWake!;
        for (var rem = waitSec; rem > 0; rem--) {
          if (_disposed || item.status != DlStatus.running) {
            item.statusNote = null;
            return;
          }
          item.statusNote = 'Reconnecting ($recoveryRound/${backoffSecs.length}) · ${rem}s…';
          notifyListeners();
          await Future.any<void>([
            Future<void>.delayed(const Duration(seconds: 1)),
            wake.future,
          ]);
          if (wake.isCompleted) break;
        }
        if (_disposed || item.status != DlStatus.running) {
          item.statusNote = null;
          return;
        }
        item.statusNote = 'Resuming download…';
        notifyListeners();
        continue;
      }

      item.statusNote = null;
      return;
    }
  }

  Future<bool> _trySilentReExtractUrl(DownloadItem item) async {
    final pageUrl = item.sourcePageUrl.startsWith('http')
        ? item.sourcePageUrl
        : (item.referer.startsWith('http') ? item.referer : '');
    if (pageUrl.isEmpty || pageUrl == item.url) return false;
    try {
      RedirectEdgeCache.invalidate(item.url);
      if (item.audioUrl.isNotEmpty) RedirectEdgeCache.invalidate(item.audioUrl);
      final fresh = await SocialMediaExtractor.extractRichForPage(
        pageUrl,
        ua: item.userAgent,
        forceRefresh: true,
      ).timeout(const Duration(seconds: 12));
      if (fresh.choices.isEmpty) return false;

      final targetH = int.tryParse(RegExp(r'(\d{3,4})').firstMatch(item.qualityLabel)?.group(1) ?? '') ?? 0;
      MediaQualityChoice? best;
      var bestScore = -100000;
      for (final c in fresh.choices) {
        if (c.isAudioOnly != item.isAudioOnly) continue;
        if (!c.url.startsWith('http')) continue;
        var sc = 0;
        if (c.isHls == item.isHls) sc += 300;
        if (c.isDash == item.isDash) sc += 300;
        if ((c.audioUrl.isNotEmpty) == (item.audioUrl.isNotEmpty)) sc += 200;
        if (item.qualityLabel.isNotEmpty && c.label.toLowerCase() == item.qualityLabel.toLowerCase()) sc += 500;
        if (targetH > 0 && c.height > 0) {
          sc += 250 - (c.height - targetH).abs();
        } else {
          sc += c.height ~/ 10;
        }
        if (sc > bestScore) {
          bestScore = sc;
          best = c;
        }
      }
      final sameVideo = best?.url == item.url;
      final sameAudio = item.audioUrl.isEmpty || best?.audioUrl == item.audioUrl;
      if (best == null || (sameVideo && sameAudio)) return false;
      item.url = best.url;
      FastDns.rotateHostEdge(best.url);
      if (best.audioUrl.isNotEmpty) {
        item.audioUrl = best.audioUrl;
        FastDns.rotateHostEdge(best.audioUrl);
      }
      if (best.ua.isNotEmpty) item.userAgent = best.ua;
      if (best.referer.isNotEmpty) item.referer = best.referer;
      if (best.origin.isNotEmpty) item.origin = best.origin;
      if (best.cookie.isNotEmpty) item.cookie = best.cookie;
      return true;
    } catch (_) {
      return false;
    }
  }

  static bool _isVolatileSignedUrl(String url) {
    final low = url.toLowerCase();
    return low.contains('release-assets.githubusercontent.com') ||
        low.contains('objects.githubusercontent.com') ||
        low.contains('x-amz-signature=') ||
        low.contains('x-amz-credential=') ||
        low.contains('x-goog-signature=') ||
        low.contains('&sig=') ||
        low.contains('?sig=') ||
        low.contains('&signature=') ||
        low.contains('?signature=') ||
        low.contains('&se=') ||
        low.contains('?se=') ||
        low.contains('&expires=') ||
        low.contains('?expires=') ||
        low.contains('&token=') ||
        low.contains('?token=');
  }

  IOClient _clientFor(int id, {int maxConnections = 8}) {
    final existing = _activeClients[id];
    if (existing != null) {
      existing.ensureCapacity(maxConnections);
      return existing.client;
    }
    final created = _DownloadClientEntry.create(maxConnections);
    _activeClients[id] = created;
    return created.client;
  }

  void _closeClients(int id) {
    _activeClients.remove(id)?.close();
  }

  Future<({int total, bool acceptRanges, String? etag, int statusCode})> _probeFile(DownloadItem item) async {
    final client = _clientFor(item.id, maxConnections: 12);
    Future<void> finishProbeStream(http.StreamedResponse r) async {
      if (r.statusCode == 206 || (r.contentLength != null && r.contentLength! <= 8192)) {
        await r.stream.drain<void>();
      } else {
        unawaited(r.stream.listen((_) {}).cancel());
      }
    }
    Future<int> resolve206Total(http.StreamedResponse r, String url, int fallbackEst) async {
      final cr = r.headers['content-range'] ?? '';
      final parsed = int.tryParse(cr.split('/').last.trim()) ?? -1;
      if (parsed > 0) return parsed;
      if (fallbackEst > 0) return fallbackEst;
      try {
        final headResp = await client.head(Uri.parse(url), headers: _headersFor(item, targetUrl: url)).timeout(const Duration(seconds: 5));
        final cl = headResp.contentLength ?? int.tryParse(headResp.headers['content-length'] ?? headResp.headers['estimated-content-length'] ?? '') ?? -1;
        if (cl > 0) return cl;
      } catch (_) {}
      return -1;
    }
    try {
      final ytClen = _extractGoogleVideoClen(item.url);
      if (ytClen > 0) {
        // 0ms fast-start: googlevideo URLs with clen= always know exact byte length & support ranges;
        // workers handle 403/410 expiry & header-range fallback directly without an extra probe RTT.
        return (total: ytClen, acceptRanges: true, etag: null, statusCode: 206);
      }
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      var req = http.Request('GET', Uri.parse(item.url));
      req.headers.addAll(_headersFor(item, range: 'bytes=0-0'));
      http.StreamedResponse resp;
      var probeT0 = DateTime.now().millisecondsSinceEpoch;
      try {
        resp = await client.send(req).timeout(const Duration(seconds: 15));
      } catch (_) {
        if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
        req = http.Request('GET', Uri.parse(item.url));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0'));
        probeT0 = DateTime.now().millisecondsSinceEpoch;
        resp = await client.send(req).timeout(const Duration(seconds: 15));
      }
      final probeRtt = DateTime.now().millisecondsSinceEpoch - probeT0;
      ChunkScheduler.recordProbeRtt(probeRtt);
      HostCdnProfiler.recordOutcome(
        item.url,
        ttfbMs: probeRtt,
        supportsRange: resp.statusCode == 206,
        writer: _writeHostCdnPref,
      );
      await finishProbeStream(resp);
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      if (resp.statusCode == 403 && req.headers.containsKey('Origin')) {
        req = http.Request('GET', Uri.parse(item.url));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0', omitOrigin: true));
        resp = await client.send(req).timeout(const Duration(seconds: 6));
        await finishProbeStream(resp);
        if (resp.statusCode == 200 || resp.statusCode == 206) {
          item.origin = '';
        }
      }
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      if (resp.statusCode == 403 && req.headers.containsKey('Referer')) {
        req = http.Request('GET', Uri.parse(item.url));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0', omitOrigin: true, omitReferer: true));
        resp = await client.send(req).timeout(const Duration(seconds: 6));
        await finishProbeStream(resp);
        if (resp.statusCode == 200 || resp.statusCode == 206) {
          // Strict CDN rejects hotlink Referer: clear Referer/Origin for all workers
          // while keeping sourcePageUrl intact for silent link refresh.
          item.referer = '';
          item.origin = '';
        }
      }
      final finalUri = resp.request?.url.toString() ?? '';
      if ((resp.statusCode == 200 || resp.statusCode == 206) &&
          finalUri.startsWith('http') &&
          finalUri != item.url &&
          !_isGoogleVideoUrl(item.url)) {
        RedirectEdgeCache.put(item.url, finalUri);
        FastDns.prewarm(finalUri);
        // Never overwrite a permanent redirect URL (e.g. GitHub Releases) with a
        // short-lived signed CDN URL, otherwise retry/resume hits HTTP 410 Gone.
        if (!_isVolatileSignedUrl(finalUri)) {
          item.url = finalUri;
        }
      }
      if (resp.statusCode == 200 || resp.statusCode == 206) {
        await _refineMetaFromResponse(
          item,
          resp.headers,
          finalUri.isNotEmpty ? finalUri : null,
          allowRenameOnDisk: item.chunks.isEmpty && item.downloadedBytes == 0,
        );
      }
      final hdrSha = DownloadTools.extractHeaderSha256(resp.headers);
      if (hdrSha != null && item.expectedSha256 == null) {
        item.expectedSha256 = hdrSha;
      }
      final etag = resp.headers['etag'] ?? resp.headers['last-modified'];
      if (resp.statusCode == 206) {
        final total = await resolve206Total(resp, item.url, item.totalBytes);
        return (total: total, acceptRanges: total > 0, etag: etag, statusCode: 206);
      }
      if (resp.statusCode == 200) {
        final rawCl = resp.contentLength ?? int.tryParse(resp.headers['content-length'] ?? resp.headers['estimated-content-length'] ?? '') ?? -1;
        final cl = rawCl > 0 ? rawCl : item.totalBytes;
        final ar = (resp.headers['accept-ranges'] ?? '').toLowerCase().contains('bytes');
        if (ar && cl > 0) {
          return (total: cl, acceptRanges: true, etag: etag, statusCode: 200);
        }
        // Non-zero offset fallback probe: many CDNs, PHP scripts, and reverse proxies ignore
        // bytes=0-0 / bytes=0-* or strip Accept-Ranges, but honor bytes=1-1024 with 206 + Content-Range.
        if (!ar && (cl >= ChunkScheduler.minMultiPartBytes || cl <= 0)) {
          try {
            final r1kReq = http.Request('GET', Uri.parse(item.url));
            r1kReq.headers.addAll(_headersFor(item, range: 'bytes=1-1024'));
            final r1k = await client.send(r1kReq).timeout(const Duration(seconds: 6));
            await finishProbeStream(r1k);
            if (r1k.statusCode == 206) {
              final t1k = await resolve206Total(r1k, item.url, cl);
              final effTotal = t1k > 0 ? t1k : cl;
              return (total: effTotal, acceptRanges: effTotal > 0, etag: r1k.headers['etag'] ?? r1k.headers['last-modified'] ?? etag, statusCode: 206);
            }
          } catch (_) {}
        }
        return (total: cl, acceptRanges: false, etag: etag, statusCode: 200);
      }
      if (resp.statusCode == 400 || resp.statusCode == 405 || resp.statusCode == 416) {
        try {
          final r1kReq = http.Request('GET', Uri.parse(item.url));
          r1kReq.headers.addAll(_headersFor(item, range: 'bytes=1-1024'));
          final r1k = await client.send(r1kReq).timeout(const Duration(seconds: 6));
          await finishProbeStream(r1k);
          if (r1k.statusCode == 206) {
            final t1k = await resolve206Total(r1k, item.url, item.totalBytes);
            if (t1k > 0) {
              return (total: t1k, acceptRanges: true, etag: r1k.headers['etag'] ?? r1k.headers['last-modified'] ?? etag, statusCode: 206);
            }
          }
        } catch (_) {}
        final headResp = await client.head(Uri.parse(item.url), headers: _headersFor(item)).timeout(const Duration(seconds: 6));
        final rawCl = headResp.contentLength ?? int.tryParse(headResp.headers['content-length'] ?? headResp.headers['estimated-content-length'] ?? '') ?? -1;
        final cl = rawCl > 0 ? rawCl : item.totalBytes;
        final ar = (headResp.headers['accept-ranges'] ?? '').toLowerCase().contains('bytes');
        return (total: cl, acceptRanges: ar && cl > 0, etag: headResp.headers['etag'] ?? headResp.headers['last-modified'], statusCode: headResp.statusCode);
      }
      return (total: item.totalBytes, acceptRanges: false, etag: etag, statusCode: resp.statusCode);
    } catch (_) {}
    return (total: item.totalBytes, acceptRanges: false, etag: null, statusCode: 0);
  }

  Future<void> _ensureEnoughStorage(DownloadItem item, int requiredBytes) async {
    if (requiredBytes <= 0) return;
    const headroomBytes = 32 * 1024 * 1024;
    final free = await NativeBridge.getFreeStorageBytes(path: File(item.filePath).parent.path);
    if (free > 0 && free < requiredBytes + headroomBytes) {
      throw Exception('Not enough storage (${formatBytes(free)} free, need ${formatBytes(requiredBytes + headroomBytes)})');
    }
  }

  Future<void> _throttleIfNeeded(int bytesJustRead, int parts) async {
    if (speedLimitKbps <= 0 || bytesJustRead <= 0) return;
    await _limiter.consume(bytesJustRead, speedLimitKbps);
  }

  /// Downloads an adaptive video-only URL + audio-only URL in parallel using Ghost+Gopeed
  /// multi-part direct-offset writes, then losslessly muxes them via Android native MediaMuxer.
  void _clearLiveWorkerState(DownloadItem item) {
    item.activeWorkerCount = 0;
    for (final c in item.chunks) {
      c.active = false;
      c.speedBps = 0;
      c.retryCount = 0;
      c.state = c.completed ? DlChunkState.done : DlChunkState.queued;
    }
    for (final c in item.audioChunks) {
      c.active = false;
      c.speedBps = 0;
      c.retryCount = 0;
      c.state = c.completed ? DlChunkState.done : DlChunkState.queued;
    }
    for (var i = 0; i < item.segmentStates.length; i++) {
      if (item.segmentStates[i] == 1) item.segmentStates[i] = 0;
    }
  }

  Timer _startSpeedHeartbeat(DownloadItem item, SpeedEstimator speed) {
    return Timer.periodic(const Duration(seconds: 1), (t) {
      if (_disposed || item.status != DlStatus.running) {
        t.cancel();
        return;
      }
      final nowMs = DateTime.now().millisecondsSinceEpoch;
      if (speed.isStale(nowMs)) {
        var changed = false;
        if (item.speedBytesPerSec != 0 || item.etaSeconds != -1) {
          item.speedBytesPerSec = 0;
          item.etaSeconds = -1;
          speed.reset();
          changed = true;
        }
        for (final c in item.chunks) {
          if (c.active && c.speedBps != 0) {
            c.speedBps = 0;
            changed = true;
          }
        }
        for (final c in item.audioChunks) {
          if (c.active && c.speedBps != 0) {
            c.speedBps = 0;
            changed = true;
          }
        }
        if (changed) {
          _notifyThrottled(force: true);
          _syncForegroundNotif();
        }
      }
    });
  }

  Future<void> _consumeChunkStream({
    required http.StreamedResponse resp,
    required DownloadItem item,
    required DlChunk chunk,
    required DirectOffsetWriter writer,
    required int workerId,
    required int bufCap,
    required StallWatchdog watchdog,
    required Map<DlChunk, double> chunkSpeedBps,
    required int Function() activeWorkersProvider,
    required bool Function() shouldStop,
    required void Function(int bytes) onBytes,
    void Function(int nowMs)? onWindowTick,
  }) async {
    final buf = BytesBuilder(copy: false);
    var bufOffset = chunk.currentOffset;
    var unflushed = 0;
    var winStartMs = DateTime.now().millisecondsSinceEpoch;
    var winBytes = 0;
    var finished = false;
    final done = Completer<void>();
    StreamSubscription<List<int>>? sub;

    Future<void> flushBuf() async {
      if (buf.isEmpty) return;
      final data = buf.takeBytes();
      await writer.writeAt(bufOffset, data);
      bufOffset += data.length;
      unflushed -= data.length;
      final flushedNow = bufOffset - chunk.start;
      if (flushedNow > chunk.flushedDone) {
        chunk.flushedDone = flushedNow;
      }
    }

    Future<void> completeOk() async {
      if (finished) return;
      finished = true;
      watchdog.unregister(workerId);
      final s = sub;
      sub = null;
      try {
        await s?.cancel();
      } catch (_) {}
      try {
        await flushBuf();
        if (chunk.completed) {
          chunk.state = DlChunkState.done;
          chunk.speedBps = 0;
        }
        if (!done.isCompleted) done.complete();
      } catch (e) {
        if (unflushed > 0) {
          chunk.done = max(0, chunk.done - unflushed);
          item.downloadedBytes = max(0, item.downloadedBytes - unflushed);
          unflushed = 0;
        }
        if (!done.isCompleted) done.completeError(e);
      }
    }

    Future<void> completeErr(Object error, {bool preserveBuffered = false}) async {
      if (finished) return;
      finished = true;
      watchdog.unregister(workerId);
      final s = sub;
      sub = null;
      try {
        await s?.cancel();
      } catch (_) {}
      if (preserveBuffered && buf.isNotEmpty) {
        try {
          await flushBuf();
        } catch (_) {}
      }
      if (unflushed > 0) {
        chunk.done = max(0, chunk.done - unflushed);
        item.downloadedBytes = max(0, item.downloadedBytes - unflushed);
        unflushed = 0;
      }
      if (!done.isCompleted) done.completeError(error);
    }

    watchdog.register(workerId, chunk, (reason) {
      unawaited(completeErr(WorkerStallException(reason), preserveBuffered: true));
    });

    sub = resp.stream.listen(
      (packet) {
        if (finished) return;
        if (item.status != DlStatus.running || shouldStop()) {
          unawaited(completeOk());
          return;
        }
        final rem = chunk.remaining;
        if (rem <= 0) {
          unawaited(completeOk());
          return;
        }
        final slice = packet.length <= rem ? packet : packet.sublist(0, rem);
        buf.add(slice);
        unflushed += slice.length;
        winBytes += slice.length;
        chunk.done += slice.length;
        if (chunk.state != DlChunkState.downloading) {
          chunk.state = DlChunkState.downloading;
          _notifyThrottled();
        }
        onBytes(slice.length);
        watchdog.touch(workerId);

        final nowMs = DateTime.now().millisecondsSinceEpoch;
        if (nowMs - winStartMs >= 400) {
          final inst = (winBytes * 1000.0) / (nowMs - winStartMs);
          final prev = chunkSpeedBps[chunk];
          final ewma = prev == null ? inst : (prev * 0.6 + inst * 0.4);
          chunkSpeedBps[chunk] = ewma;
          chunk.speedBps = ewma.round();
          watchdog.touch(workerId, speedBps: ewma);
          winStartMs = nowMs;
          winBytes = 0;
          onWindowTick?.call(nowMs);
        }

        final needFlush = buf.length >= bufCap;
        final needThrottle = speedLimitKbps > 0;
        if (needFlush || needThrottle) {
          sub?.pause();
          unawaited(() async {
            try {
              if (needFlush) await flushBuf();
              if (needThrottle) {
                await _throttleIfNeeded(slice.length, max(1, activeWorkersProvider()));
              }
              if (finished) return;
              if (chunk.completed || item.status != DlStatus.running || shouldStop()) {
                await completeOk();
              } else {
                sub?.resume();
              }
            } catch (e) {
              await completeErr(e);
            }
          }());
        } else if (chunk.completed) {
          unawaited(completeOk());
        }
      },
      onDone: () {
        unawaited(completeOk());
      },
      onError: (Object e, StackTrace _) {
        unawaited(completeErr(e, preserveBuffered: true));
      },
      cancelOnError: true,
    );

    return done.future;
  }

  Future<void> _runAdaptivePairDownload(DownloadItem item) async {
    final vidPath = '${item.filePath}.vid.tmp';
    final audPath = '${item.filePath}.aud.tmp';
    try {
      item.urlExpired = false;
      FastDns.prewarm(item.url);
      FastDns.prewarm(item.audioUrl);
      final isYtPair = _isGoogleVideoUrl(item.url) || _isGoogleVideoUrl(item.audioUrl);
      final isHandsOff = HostPolicy.isHandsOffHost(item.url) || HostPolicy.isHandsOffHost(item.audioUrl);
      _clientFor(item.id, maxConnections: isHandsOff ? 4 : (isYtPair ? 12 : 16));
      final probes = await Future.wait([
        _probeUrl(item.id, item.url, item),
        _probeUrl(item.id, item.audioUrl, item),
      ]);
      final vidProbe = probes[0];
      final audProbe = probes[1];
      if (item.status != DlStatus.running) return;
      if (ChunkScheduler.isLikelyExpiredUrlStatus(vidProbe.statusCode) ||
          ChunkScheduler.isLikelyExpiredUrlStatus(audProbe.statusCode)) {
        final code = ChunkScheduler.isLikelyExpiredUrlStatus(vidProbe.statusCode)
            ? vidProbe.statusCode
            : audProbe.statusCode;
        throw _UrlExpiredException(code);
      }

      final combinedTotal = (vidProbe.total > 0 ? vidProbe.total : 0) + (audProbe.total > 0 ? audProbe.total : 0);
      if (combinedTotal > 0) {
        item.totalBytes = combinedTotal;
        await _ensureEnoughStorage(item, combinedTotal);
      }
      item.downloadedBytes = 0;
      item.chunks = [];
      item.audioChunks = [];
      item.activeWorkerCount = 0;

      final speed = SpeedEstimator();
      final speedHb = _startSpeedHeartbeat(item, speed);
      // Already-downloaded bytes restored from disk on resume must NEVER feed
      // SpeedEstimator (otherwise resuming a 104 MB video track causes a fake
      // 170+ MB/s speed spike).
      void onSeedBytes(int n) {
        if (n <= 0) return;
        item.downloadedBytes += n;
        _notifyThrottled();
      }
      void onAnyBytes(int n) {
        item.downloadedBytes += n;
        if (n > 0 && item.statusNote != null) item.statusNote = null;
        final res = speed.record(n, item.downloadedBytes, item.totalBytes);
        if (res.ticked) {
          item.speedBytesPerSec = res.speedBps;
          item.etaSeconds = res.etaSec;
          _syncForegroundNotif();
        }
        _notifyThrottled();
      }

      try {
        await Future.wait([
          _downloadTrackDirect(
            item: item,
            trackUrl: item.url,
            destPath: vidPath,
            probe: vidProbe,
            workerCap: isHandsOff ? 2 : (isYtPair ? 6 : 10),
            onBytes: onAnyBytes,
            onSeedBytes: onSeedBytes,
            updateItemChunks: true,
          ),
          _downloadTrackDirect(
            item: item,
            trackUrl: item.audioUrl,
            destPath: audPath,
            probe: audProbe,
            workerCap: isHandsOff ? 1 : (isYtPair ? (audProbe.total >= 1024 * 1024 ? 2 : 1) : 3),
            onBytes: onAnyBytes,
            onSeedBytes: onSeedBytes,
            updateItemChunks: false,
          ),
        ]);
      } finally {
        speedHb.cancel();
      }

      if (item.status != DlStatus.running) return;

      _clearLiveWorkerState(item);
      item.status = DlStatus.merging;
      item.speedBytesPerSec = 0;
      item.etaSeconds = -1;
      _notifyThrottled(force: true);
      _syncForegroundNotif(force: true);

      final muxRes = await NativeBridge.muxVideoAndAudio(
        videoPath: vidPath,
        audioPath: audPath,
        outPath: item.filePath,
        exportToPublic: fileVisibility,
        displayName: item.fileName,
      );
      if (muxRes['ok'] != true) {
        throw Exception((muxRes['error'] as String?) ?? 'Native mux failed');
      }
      final newPath = (muxRes['path'] as String?) ?? item.filePath;
      final newMime = (muxRes['mime'] as String?) ?? 'video/mp4';
      final newName = (muxRes['fileName'] as String?) ?? '';
      final directUri = (muxRes['publicUri'] as String?) ?? '';
      final muxBytes = (muxRes['bytes'] as num?)?.toInt() ?? 0;
      item.filePath = newPath;
      item.fileName = newName.isNotEmpty ? newName : newPath.split('/').last;
      item.mime = newMime;
      if (directUri.isNotEmpty) item.publicUri = directUri;
      if (muxBytes > 0) {
        item.totalBytes = muxBytes;
        item.downloadedBytes = muxBytes;
      }

      for (final p in [vidPath, audPath]) {
        try { final f = File(p); if (await f.exists()) await f.delete(); } catch (_) {}
        await ChunkScheduler.cleanupSidecars(p);
      }

      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        await _finalizeCompleted(item);
      }
    } catch (e) {
      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        if (e is _UrlExpiredException) item.urlExpired = true;
        item.status = DlStatus.failed;
        item.error = item.urlExpired ? e.toString().replaceFirst('Exception: ', '') : DownloadTools.diagnoseFailure(e);
        item.speedBytesPerSec = 0;
        item.etaSeconds = -1;
      }
    } finally {
      _closeClients(item.id);
      _clearLiveWorkerState(item);
      if (item.status == DlStatus.done) {
        for (final p in [vidPath, audPath]) {
          try { final f = File(p); if (await f.exists()) await f.delete(); } catch (_) {}
          await ChunkScheduler.cleanupSidecars(p);
        }
      }
      unawaited(_persist());
      notifyListeners();
      _syncForegroundNotif(force: true);
    }
  }

  Future<({int total, bool acceptRanges, String? etag, int statusCode})> _probeUrl(
    int itemId,
    String targetUrl,
    DownloadItem item,
  ) async {
    final client = _clientFor(itemId, maxConnections: 6);
    Future<void> finishProbeStream(http.StreamedResponse r) async {
      if (r.statusCode == 206 || (r.contentLength != null && r.contentLength! <= 8192)) {
        await r.stream.drain<void>();
      } else {
        unawaited(r.stream.listen((_) {}).cancel());
      }
    }
    Future<int> resolve206Total(http.StreamedResponse r, int fallbackEst) async {
      final cr = r.headers['content-range'] ?? '';
      final parsed = int.tryParse(cr.split('/').last.trim()) ?? -1;
      if (parsed > 0) return parsed;
      if (fallbackEst > 0) return fallbackEst;
      try {
        final headResp = await client.head(Uri.parse(targetUrl), headers: _headersFor(item, targetUrl: targetUrl)).timeout(const Duration(seconds: 5));
        final cl = headResp.contentLength ?? int.tryParse(headResp.headers['content-length'] ?? headResp.headers['estimated-content-length'] ?? '') ?? -1;
        if (cl > 0) return cl;
      } catch (_) {}
      return -1;
    }
    try {
      final ytClen = _extractGoogleVideoClen(targetUrl);
      if (ytClen > 0) {
        // 0ms fast-start: skip blocking pre-probe when googlevideo clen= is already known.
        return (total: ytClen, acceptRanges: true, etag: null, statusCode: 206);
      }
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      var req = http.Request('GET', Uri.parse(targetUrl));
      req.headers.addAll(_headersFor(item, range: 'bytes=0-0', targetUrl: targetUrl));
      http.StreamedResponse resp;
      var probeT0 = DateTime.now().millisecondsSinceEpoch;
      try {
        resp = await client.send(req).timeout(const Duration(seconds: 15));
      } catch (_) {
        if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
        req = http.Request('GET', Uri.parse(targetUrl));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0', targetUrl: targetUrl));
        probeT0 = DateTime.now().millisecondsSinceEpoch;
        resp = await client.send(req).timeout(const Duration(seconds: 15));
      }
      final probeRtt = DateTime.now().millisecondsSinceEpoch - probeT0;
      ChunkScheduler.recordProbeRtt(probeRtt);
      HostCdnProfiler.recordOutcome(
        targetUrl,
        ttfbMs: probeRtt,
        supportsRange: resp.statusCode == 206,
        writer: _writeHostCdnPref,
      );
      await finishProbeStream(resp);
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      if (resp.statusCode == 403 && req.headers.containsKey('Origin')) {
        req = http.Request('GET', Uri.parse(targetUrl));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0', targetUrl: targetUrl, omitOrigin: true));
        resp = await client.send(req).timeout(const Duration(seconds: 6));
        await finishProbeStream(resp);
        if (resp.statusCode == 200 || resp.statusCode == 206) {
          item.origin = '';
        }
      }
      if (item.status != DlStatus.running) return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
      if (resp.statusCode == 403 && req.headers.containsKey('Referer')) {
        req = http.Request('GET', Uri.parse(targetUrl));
        req.headers.addAll(_headersFor(item, range: 'bytes=0-0', targetUrl: targetUrl, omitOrigin: true, omitReferer: true));
        resp = await client.send(req).timeout(const Duration(seconds: 6));
        await finishProbeStream(resp);
        if (resp.statusCode == 200 || resp.statusCode == 206) {
          item.referer = '';
          item.origin = '';
        }
      }
      final etag = resp.headers['etag'] ?? resp.headers['last-modified'];
      if (resp.statusCode == 206) {
        final total = await resolve206Total(resp, -1);
        return (total: total, acceptRanges: total > 0, etag: etag, statusCode: 206);
      }
      if (resp.statusCode == 200) {
        final cl = resp.contentLength ?? int.tryParse(resp.headers['content-length'] ?? resp.headers['estimated-content-length'] ?? '') ?? -1;
        final ar = (resp.headers['accept-ranges'] ?? '').toLowerCase().contains('bytes');
        if (ar && cl > 0) {
          return (total: cl, acceptRanges: true, etag: etag, statusCode: 200);
        }
        if (!ar && (cl >= ChunkScheduler.minMultiPartBytes || cl <= 0)) {
          try {
            final r1kReq = http.Request('GET', Uri.parse(targetUrl));
            r1kReq.headers.addAll(_headersFor(item, range: 'bytes=1-1024', targetUrl: targetUrl));
            final r1k = await client.send(r1kReq).timeout(const Duration(seconds: 6));
            await finishProbeStream(r1k);
            if (r1k.statusCode == 206) {
              final t1k = await resolve206Total(r1k, cl);
              final effTotal = t1k > 0 ? t1k : cl;
              return (total: effTotal, acceptRanges: effTotal > 0, etag: r1k.headers['etag'] ?? r1k.headers['last-modified'] ?? etag, statusCode: 206);
            }
          } catch (_) {}
        }
        return (total: cl, acceptRanges: false, etag: etag, statusCode: 200);
      }
      if (resp.statusCode == 400 || resp.statusCode == 405 || resp.statusCode == 416) {
        try {
          final r1kReq = http.Request('GET', Uri.parse(targetUrl));
          r1kReq.headers.addAll(_headersFor(item, range: 'bytes=1-1024', targetUrl: targetUrl));
          final r1k = await client.send(r1kReq).timeout(const Duration(seconds: 6));
          await finishProbeStream(r1k);
          if (r1k.statusCode == 206) {
            final t1k = await resolve206Total(r1k, -1);
            if (t1k > 0) {
              return (total: t1k, acceptRanges: true, etag: r1k.headers['etag'] ?? r1k.headers['last-modified'] ?? etag, statusCode: 206);
            }
          }
        } catch (_) {}
      }
      return (total: -1, acceptRanges: false, etag: etag, statusCode: resp.statusCode);
    } catch (_) {}
    return (total: -1, acceptRanges: false, etag: null, statusCode: 0);
  }

  Future<void> _downloadTrackDirect({
    required DownloadItem item,
    required String trackUrl,
    required String destPath,
    required ({int total, bool acceptRanges, String? etag, int statusCode}) probe,
    required int workerCap,
    required void Function(int bytes) onBytes,
    required void Function(int bytes) onSeedBytes,
    required bool updateItemChunks,
  }) async {
    final existingDone = File(destPath);
    if (await existingDone.exists() && probe.total > 0 && await existingDone.length() == probe.total) {
      final doneChunk = DlChunk(start: 0, end: probe.total - 1, done: probe.total);
      if (updateItemChunks) {
        item.chunks = [doneChunk];
      } else {
        item.audioChunks = [doneChunk];
      }
      item.partCount = max(1, item.chunks.length + item.audioChunks.length);
      onSeedBytes(probe.total);
      return;
    }
    if (probe.acceptRanges && probe.total >= ChunkScheduler.minMultiPartBytes && workerCap >= 2) {
      final ckpt = await ChunkScheduler.readCheckpoint(destPath);
      final chunks = (ckpt != null && ckpt.totalBytes == probe.total)
          ? ckpt.chunks
          : _buildChunksForUrl(
              trackUrl,
              probe.total,
              min(computePartCount(probe.total, maxParts), max(16, workerCap * 2)),
              isAudio: !updateItemChunks,
            );
      if (updateItemChunks) {
        item.chunks = chunks;
      } else {
        item.audioChunks = chunks;
      }
      item.partCount = max(1, item.chunks.length + item.audioChunks.length);
      _notifyThrottled(force: true);
      final already = chunks.fold(0, (s, c) => s + c.done);
      if (already > 0) onSeedBytes(already);

      final axdlPath = ChunkScheduler.tempDataPath(destPath);
      final writer = await DirectOffsetWriter.open(axdlPath, preallocateBytes: probe.total);
      _registerWriter(item.id, writer);
      final queue = <DlChunk>[for (final c in chunks) if (!c.completed) c];
      final budgetedCap = _effectiveWorkerCap(trackUrl, workerCap);
      final workers = min(budgetedCap, max(1, chunks.length));
      final initTrackWorkers = HostCdnProfiler.recommendedInitWorkers(trackUrl, workers, workers);
      final tuner = AimdWorkerTuner(hardMax: workers, initial: initTrackWorkers);
      final requeueCounts = <DlChunk, int>{};
      final bufCap = ChunkScheduler.effectiveWriteBufferBytes();
      final chunkSpeedBps = <DlChunk, double>{};
      var lastCkptMs = DateTime.now().millisecondsSinceEpoch;
      var forceHdrRange = false;
      var omitOrigin = false;
      var rustHttpEnabled = true;
      var activeTrackUrl = _isGoogleVideoUrl(trackUrl)
          ? trackUrl
          : (RedirectEdgeCache.peek(trackUrl) ?? trackUrl);
      Object? err;
      final watchdog = StallWatchdog(
        enableSlowEdgeKill: true,
        onEdgeStall: (stalls) {
          FastDns.rotateHostEdge(activeTrackUrl);
          if (stalls >= 2) {
            RedirectEdgeCache.invalidate(trackUrl);
            activeTrackUrl = trackUrl;
          }
        },
      )..start();
      try {
        final client = _clientFor(item.id, maxConnections: workers + 4);
        if (!_isGoogleVideoUrl(trackUrl) && activeTrackUrl == trackUrl) {
          unawaited(RedirectEdgeCache.resolveEdge(
            client,
            trackUrl,
            headers: _headersFor(item, targetUrl: trackUrl, omitOrigin: omitOrigin),
          ).then((u) {
            if (u.isNotEmpty) activeTrackUrl = u;
          }).catchError((_) {}));
        }
        await Future.wait(List.generate(workers, (wId) async {
          if (wId > 0) await Future<void>.delayed(Duration(milliseconds: min(wId * 8, 56)));
          item.activeWorkerCount++;
          final wdId = (updateItemChunks ? 0 : 1000) + wId;
          try {
            while (item.status == DlStatus.running && err == null) {
              if (wId > 0 && !tuner.canRunWorker(wId)) {
                await Future<void>.delayed(const Duration(milliseconds: 500));
                if (queue.isEmpty && chunks.every((c) => c.completed)) break;
                continue;
              }
              final isGv = _isGoogleVideoUrl(trackUrl);
              final chunk = queue.isNotEmpty
                  ? queue.removeAt(0)
                  : ChunkScheduler.stealFromLargest(
                      chunks,
                      activeSpeeds: chunkSpeedBps,
                      minRemainingBytes: isGv ? 512 * 1024 : null,
                      minHalfBytes: isGv ? 256 * 1024 : null,
                    );
              if (chunk == null) break;
              if (chunk.completed) {
                chunk.state = DlChunkState.done;
                continue;
              }
              chunk.active = true;
              chunk.speedBps = 0;
              chunk.retryCount = 0;
              chunk.state = DlChunkState.connecting;
              item.partCount = max(1, item.chunks.length + item.audioChunks.length);
              _notifyThrottled();
              try {
                final canUseRustRange = rustHttpEnabled &&
                    writer.rustHandle > 0 &&
                    AurexRustCoreFfi.instance.hasHttpAcceleration &&
                    speedLimitKbps == 0 &&
                    !_isGoogleVideoUrl(activeTrackUrl);
                if (canUseRustRange) {
                  while (rustHttpEnabled && item.status == DlStatus.running && !chunk.completed && err == null && speedLimitKbps == 0) {
                    final curSpd = chunkSpeedBps[chunk] ?? 0.0;
                    final rustWindowBytes = ChunkScheduler.rustSubWindowBytes(curSpd);
                    final wStart = chunk.currentOffset;
                    final wEnd = min(chunk.end, wStart + rustWindowBytes - 1);
                    final want = (wEnd - wStart) + 1;
                    if (want <= 0) break;
                    if (chunk.state != DlChunkState.downloading) {
                      chunk.state = DlChunkState.downloading;
                      _notifyThrottled();
                    }
                    final t0 = DateTime.now().millisecondsSinceEpoch;
                    final rRes = await AurexRustCoreFfi.instance.dlHttpFetchToWriterAsync(
                      activeTrackUrl,
                      writer.rustHandle,
                      wStart,
                      headers: _headersFor(item, range: 'bytes=$wStart-$wEnd', targetUrl: activeTrackUrl, omitOrigin: omitOrigin),
                      maxBytes: want,
                      timeoutMs: ChunkScheduler.rustWindowTimeoutMs(want, curSpd),
                    );
                    if (rRes.statusCode != 206 || rRes.bytesWritten <= 0) {
                      rustHttpEnabled = false;
                      break;
                    }
                    final written = min(rRes.bytesWritten, chunk.remaining);
                    chunk.done += written;
                    chunk.flushedDone = chunk.done;
                    chunk.state = chunk.completed ? DlChunkState.done : DlChunkState.downloading;
                    final dt = max(1, DateTime.now().millisecondsSinceEpoch - t0);
                    final inst = (written * 1000.0) / dt;
                    final prev = chunkSpeedBps[chunk];
                    final ewma = prev == null ? inst : (prev * 0.6 + inst * 0.4);
                    chunkSpeedBps[chunk] = ewma;
                    chunk.speedBps = chunk.completed ? 0 : ewma.round();
                    onBytes(written);
                  }
                }
                final isGvTrack = _isGoogleVideoUrl(activeTrackUrl);
                final ytMaxReqBytes = !updateItemChunks ? 2 * 1024 * 1024 : 6 * 1024 * 1024;
                while (item.status == DlStatus.running && !chunk.completed && err == null) {
                  var windowProgressed = false;
                  var expiredHits = 0;
                  for (var attempt = 0; attempt < 6; attempt++) {
                    if (item.status != DlStatus.running || chunk.completed || err != null) break;
                    chunk.state = attempt == 0 ? DlChunkState.connecting : DlChunkState.retrying;
                    chunk.retryCount = attempt;
                    _notifyThrottled();
                    try {
                      final reqStart = chunk.currentOffset;
                      final reqEnd = isGvTrack ? min(chunk.end, reqStart + ytMaxReqBytes - 1) : chunk.end;
                      if (reqStart > reqEnd) break;
                      final built = _buildRangeRequest(
                        item,
                        activeTrackUrl,
                        reqStart,
                        reqEnd,
                        forceHeaderRange: forceHdrRange,
                        omitOrigin: omitOrigin,
                      );
                      final sendTimeout = Duration(seconds: chunk.remaining <= 512 * 1024 ? 10 : 14);
                      final resp = await client.send(built.request).timeout(sendTimeout);
                      if (resp.statusCode == 403 && built.usedQueryRange && !forceHdrRange) {
                        await resp.stream.drain<void>();
                        forceHdrRange = true;
                        continue;
                      }
                      if (resp.statusCode == 403 && !omitOrigin && built.request.headers.containsKey('Origin')) {
                        await resp.stream.drain<void>();
                        omitOrigin = true;
                        continue;
                      }
                      if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
                        await resp.stream.drain<void>();
                        if (activeTrackUrl != trackUrl) {
                          RedirectEdgeCache.invalidate(trackUrl);
                          activeTrackUrl = trackUrl;
                          continue;
                        }
                        if (expiredHits < 2) {
                          expiredHits++;
                          FastDns.rotateHostEdge(activeTrackUrl);
                          tuner.onRateLimited();
                          chunk.state = DlChunkState.retrying;
                          chunk.retryCount = attempt + 1;
                          _notifyThrottled();
                          await Future<void>.delayed(Duration(milliseconds: expiredHits == 1 ? 450 : 1100));
                          continue;
                        }
                        throw _UrlExpiredException(resp.statusCode);
                      }
                      if (resp.statusCode == 429 || resp.statusCode == 503) {
                        final ra = resp.headers['retry-after'];
                        await resp.stream.drain<void>();
                        if (attempt == 5) throw Exception('Server rate-limited (HTTP ${resp.statusCode})');
                        chunk.state = DlChunkState.retrying;
                        chunk.retryCount = attempt + 1;
                        _notifyThrottled();
                        await Future<void>.delayed(
                          ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
                        );
                        continue;
                      }
                      final okRange = resp.statusCode == 206 || (built.usedQueryRange && resp.statusCode == 200);
                      if (!okRange) {
                        await resp.stream.drain<void>();
                        throw Exception('Range HTTP ${resp.statusCode}');
                      }
                      final bytesBefore = chunk.done;
                      await _consumeChunkStream(
                        resp: resp,
                        item: item,
                        chunk: chunk,
                        writer: writer,
                        workerId: wdId,
                        bufCap: bufCap,
                        watchdog: watchdog,
                        chunkSpeedBps: chunkSpeedBps,
                        activeWorkersProvider: () => workers,
                        shouldStop: () => err != null,
                        onBytes: onBytes,
                        onWindowTick: (nowMs) {
                          if (nowMs - lastCkptMs >= 4500) {
                            lastCkptMs = nowMs;
                            unawaited(writer.flush().then((_) => ChunkScheduler.writeCheckpoint(
                                  finalPath: destPath,
                                  url: trackUrl,
                                  totalBytes: probe.total,
                                  chunks: chunks,
                                  etag: probe.etag,
                                  resolvedUrl: activeTrackUrl,
                                )));
                          }
                        },
                      );
                      if (chunk.completed || item.status != DlStatus.running) break;
                      if (chunk.done > bytesBefore) {
                        windowProgressed = true;
                        break;
                      }
                      if (chunk.done == bytesBefore) {
                        if (built.usedQueryRange) forceHdrRange = true;
                        FastDns.rotateHostEdge(activeTrackUrl);
                        throw const WorkerStallException('Empty range response (0 bytes)');
                      }
                    } catch (e) {
                      if (e is _UrlExpiredException || item.urlExpired || item.status != DlStatus.running) {
                        err = e;
                        rethrow;
                      }
                      chunk.speedBps = 0;
                      chunk.state = e is WorkerStallException ? DlChunkState.stalled : DlChunkState.retrying;
                      chunk.retryCount = attempt + 1;
                      _notifyThrottled();
                      if (attempt >= 2 && (e is WorkerStallException || _isTransientNetworkError(e.toString()))) {
                        tuner.onRateLimited();
                      }
                      if (attempt == 5) {
                        final rq = requeueCounts[chunk] ?? 0;
                        if ((e is WorkerStallException || _isTransientNetworkError(e.toString())) && rq < 2) {
                          requeueCounts[chunk] = rq + 1;
                          tuner.onRateLimited();
                          FastDns.rotateHostEdge(activeTrackUrl);
                          chunk.state = DlChunkState.queued;
                          item.statusNote = 'Retrying slow part…';
                          _notifyThrottled();
                          queue.add(chunk);
                          await Future<void>.delayed(Duration(milliseconds: 900 + rq * 900));
                          break;
                        }
                        err = e;
                        rethrow;
                      }
                      if (e is WorkerStallException) {
                        await Future<void>.delayed(Duration(milliseconds: 300 + attempt * 200));
                      } else {
                        await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
                      }
                    }
                  }
                  if (!windowProgressed) break;
                }
              } finally {
                chunk.active = false;
                chunk.speedBps = 0;
                chunk.state = chunk.completed ? DlChunkState.done : DlChunkState.queued;
                chunkSpeedBps.remove(chunk);
                _notifyThrottled();
              }
            }
          } finally {
            item.activeWorkerCount = max(0, item.activeWorkerCount - 1);
          }
        }));
        await writer.flush();
      } finally {
        watchdog.dispose();
        _unregisterWriter(item.id, writer);
        await writer.close();
        if (item.status != DlStatus.running) {
          await ChunkScheduler.writeCheckpoint(finalPath: destPath, url: trackUrl, totalBytes: probe.total, chunks: chunks, etag: probe.etag);
        }
      }
      if (item.status != DlStatus.running) return;
      if (err != null) throw err!;
      if (chunks.any((c) => !c.completed)) throw Exception('Incomplete track download');
      HostCdnProfiler.recordOutcome(
        trackUrl,
        bestWorkers: tuner.bestObservedWorkers,
        rateLimitCeiling: tuner.rateLimitHits > 0 ? tuner.ceiling : null,
        writer: _writeHostCdnPref,
      );
      if (await existingDone.exists()) await existingDone.delete();
      await File(axdlPath).rename(destPath);
      await ChunkScheduler.cleanupSidecars(destPath);
      return;
    }

    final singleChunk = probe.total > 0 ? DlChunk(start: 0, end: probe.total - 1, active: true) : null;
    if (singleChunk != null) {
      if (updateItemChunks) {
        item.chunks = [singleChunk];
      } else {
        item.audioChunks = [singleChunk];
      }
      item.partCount = max(1, item.chunks.length + item.audioChunks.length);
      _notifyThrottled(force: true);
    }
    var reportedExisting = false;
    final client = _clientFor(item.id, maxConnections: 8);
    item.activeWorkerCount++;
    try {
    var expiredHits = 0;
    for (var attempt = 0; attempt < 4; attempt++) {
      if (item.status != DlStatus.running) return;
      RandomAccessFile? raf;
      try {
        var existing = await existingDone.exists() ? await existingDone.length() : 0;
        final req = http.Request('GET', Uri.parse(trackUrl));
        req.headers.addAll(_headersFor(item, range: existing > 0 ? 'bytes=$existing-' : null));
        final resp = await client.send(req).timeout(const Duration(seconds: 15));
        if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
          await resp.stream.drain<void>();
          if (expiredHits < 2) {
            expiredHits++;
            FastDns.rotateHostEdge(trackUrl);
            await Future<void>.delayed(Duration(milliseconds: expiredHits == 1 ? 450 : 1100));
            continue;
          }
          throw _UrlExpiredException(resp.statusCode);
        }
        if (resp.statusCode == 429 || resp.statusCode == 503) {
          final ra = resp.headers['retry-after'];
          await resp.stream.drain<void>();
          if (attempt == 3) throw Exception('Server rate-limited (HTTP ${resp.statusCode})');
          await Future<void>.delayed(
            ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
          );
          continue;
        }
        if (resp.statusCode >= 400) {
          await resp.stream.drain<void>();
          throw Exception('HTTP ${resp.statusCode}');
        }
        final append = resp.statusCode == 206 && existing > 0;
        if (!append) existing = 0;
        if (existing > 0 && !reportedExisting) {
          reportedExisting = true;
          onSeedBytes(existing);
        }
        raf = await existingDone.open(mode: append ? FileMode.append : FileMode.write);
        final buf = BytesBuilder(copy: false);
        await for (final pkt in resp.stream.timeout(const Duration(seconds: 20))) {
          if (item.status != DlStatus.running) break;
          buf.add(pkt);
          if (buf.length >= 64 * 1024) await raf.writeFrom(buf.takeBytes());
          if (singleChunk != null) {
            singleChunk.done = min(singleChunk.length, singleChunk.done + pkt.length);
          }
          onBytes(pkt.length);
          await _throttleIfNeeded(pkt.length, 1);
        }
        if (buf.isNotEmpty) await raf.writeFrom(buf.takeBytes());
        if (singleChunk != null && item.status == DlStatus.running) {
          singleChunk.done = singleChunk.length;
        }
        return;
      } catch (e) {
        if (e is _UrlExpiredException || item.urlExpired || item.status != DlStatus.running || attempt == 3) rethrow;
        await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
      } finally {
        try { await raf?.close(); } catch (_) {}
      }
    }
    } finally {
      if (singleChunk != null) {
        singleChunk.active = false;
        singleChunk.speedBps = 0;
      }
      item.activeWorkerCount = max(0, item.activeWorkerCount - 1);
    }
  }

  Future<void> _runHttpDownload(DownloadItem item) async {
    try {
      item.urlExpired = false;

      // 1. Recover atomic `.axdl.meta` checkpoint if resuming after OS kill/pause
      if (item.chunks.isEmpty) {
        final ckpt = await ChunkScheduler.readCheckpoint(item.filePath);
        if (ckpt != null && ckpt.chunks.isNotEmpty) {
          item.totalBytes = ckpt.totalBytes;
          item.etag ??= ckpt.etag;
          item.chunks = ckpt.chunks;
          item.partCount = ckpt.chunks.length;
        }
      }

      // 2. Probe remote server (size, range support, ETag validator, expired CDN detection)
      final probe = await _probeFile(item);
      if (item.status != DlStatus.running) return;
      if (ChunkScheduler.isLikelyExpiredUrlStatus(probe.statusCode)) {
        throw _UrlExpiredException(probe.statusCode);
      }

      // If resuming an existing `.axdl` download, validate ETag/size didn't change on server
      final etagMismatch = item.chunks.isNotEmpty &&
          item.etag != null &&
          probe.etag != null &&
          item.etag != probe.etag;
      final sizeMismatch = item.chunks.isNotEmpty &&
          probe.total > 0 &&
          item.totalBytes > 0 &&
          probe.total != item.totalBytes;
      if (etagMismatch || sizeMismatch || (item.chunks.isNotEmpty && !probe.acceptRanges)) {
        _clearLiveWorkerState(item);
        item.chunks.clear();
        item.audioChunks.clear();
        item.segmentStates = [];
        item.downloadedBytes = 0;
        await ChunkScheduler.cleanupSidecars(item.filePath);
        for (final tp in ['${item.filePath}.vid.tmp', '${item.filePath}.aud.tmp']) {
          final tf = File(tp);
          if (await tf.exists()) await tf.delete();
          await ChunkScheduler.cleanupSidecars(tp);
        }
      }

      if (probe.total > 0) {
        item.totalBytes = probe.total;
        final alreadyOnDisk = item.chunks.fold(0, (s, c) => s + c.done);
        await _ensureEnoughStorage(item, max(0, probe.total - alreadyOnDisk));
      }
      if (probe.etag != null && probe.etag!.isNotEmpty) item.etag = probe.etag;

      if (item.chunks.isEmpty) {
        final desired = probe.acceptRanges ? ChunkScheduler.computeInitialPartCount(item.totalBytes, maxParts, url: item.url) : 1;
        if (probe.acceptRanges && desired >= 2 && item.totalBytes > 0) {
          item.chunks = _buildChunksForUrl(item.url, item.totalBytes, desired, isAudio: item.isAudioOnly);
          item.partCount = item.chunks.length;
          _notifyThrottled(force: true);
        } else {
          item.partCount = 1;
        }
        unawaited(_persist());
      }

      if (item.chunks.length >= 2 && item.totalBytes > 0) {
        try {
          await _runMultiPartDirect(item);
        } on _RangeUnsupportedException {
          _clearLiveWorkerState(item);
          item.chunks.clear();
          item.partCount = 1;
          item.downloadedBytes = 0;
          await ChunkScheduler.cleanupSidecars(item.filePath);
          _notifyThrottled(force: true);
          unawaited(_persist());
          if (item.status == DlStatus.running) {
            await _runSingleStream(item);
          }
        }
      } else {
        await _runSingleStream(item);
      }

      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        await _finalizeCompleted(item);
      }
    } catch (e) {
      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        if (e is _UrlExpiredException) item.urlExpired = true;
        item.status = DlStatus.failed;
        item.error = item.urlExpired ? e.toString().replaceFirst('Exception: ', '') : DownloadTools.diagnoseFailure(e);
        item.speedBytesPerSec = 0;
        item.etaSeconds = -1;
      }
    } finally {
      _closeClients(item.id);
      unawaited(_persist());
      notifyListeners();
      _syncForegroundNotif(force: true);
    }
  }

  /// Ghost-Downloader-3 + Gopeed Direct-Offset Dynamic Work-Stealing Engine:
  ///  - All workers write directly to exact offsets in `<filePath>.axdl` (0ms merge at 100%, 1× disk space)
  ///  - Idle workers steal & bisect the largest remaining chunk mid-flight (eliminates slow tail chunks)
  ///  - Squared ramp-up + 429/503 Retry-After backoff + atomic `.axdl.meta` checkpoints
  Future<void> _runMultiPartDirect(DownloadItem item) async {
    FastDns.prewarm(item.url);
    final axdlPath = ChunkScheduler.tempDataPath(item.filePath);
    final writer = await DirectOffsetWriter.open(axdlPath, preallocateBytes: item.totalBytes);
    _registerWriter(item.id, writer);
    final speed = SpeedEstimator();
    var lastCkptMs = DateTime.now().millisecondsSinceEpoch;

    final pendingQueue = <DlChunk>[
      for (final c in item.chunks)
        if (!c.completed) c,
    ];
    item.downloadedBytes = item.chunks.fold(0, (sum, c) => sum + c.done);

    final maxWorkers = _effectiveWorkerCap(
      item.url,
      ChunkScheduler.computeMaxWorkers(
        item.totalBytes,
        item.chunks.length,
        url: item.url,
      ),
    );
    final speedTier = ChunkScheduler.currentSpeedTier;
    final isUltra = speedTier == NetSpeedTier.ultra;
    final defaultInit = HostPolicy.isHandsOffHost(item.url)
        ? min(maxWorkers, 2)
        : (_isGoogleVideoUrl(item.url)
            ? min(maxWorkers, isUltra ? 6 : (speedTier == NetSpeedTier.ultraSlow ? 2 : 4))
            : min(
                maxWorkers,
                isUltra
                    ? max(12, maxWorkers ~/ 2)
                    : (speedTier == NetSpeedTier.ultraSlow
                        ? 3
                        : (maxWorkers >= 16 ? 10 : 6)),
              ));
    final initWorkers = HostPolicy.isHandsOffHost(item.url)
        ? defaultInit
        : HostCdnProfiler.recommendedInitWorkers(item.url, defaultInit, maxWorkers);
    final tuner = AimdWorkerTuner(hardMax: maxWorkers, initial: initWorkers);
    final bufCap = ChunkScheduler.effectiveWriteBufferBytes();
    final chunkSpeedBps = <DlChunk, double>{};
    var activeWorkers = 0;
    Object? fatalError;

    var activeUrl = _isGoogleVideoUrl(item.url)
        ? item.url
        : (RedirectEdgeCache.peek(item.url) ?? item.url);
    var forceHdrRange = false;
    var omitOrigin = false;

    final client = _clientFor(item.id, maxConnections: maxWorkers + 2);
    if (!_isGoogleVideoUrl(item.url) && activeUrl == item.url) {
      unawaited(RedirectEdgeCache.resolveEdge(
        client,
        item.url,
        headers: _headersFor(item, targetUrl: item.url, omitOrigin: omitOrigin),
      ).then((u) {
        if (u.isNotEmpty) activeUrl = u;
      }).catchError((_) {}));
    }

    var rustHttpEnabled = true;
    final watchdog = StallWatchdog(
      onEdgeStall: (stalls) {
        FastDns.rotateHostEdge(activeUrl);
        if (stalls >= 2 && activeUrl != item.url) {
          RedirectEdgeCache.invalidate(item.url);
          activeUrl = item.url;
        }
      },
    )..start();

    void onBytesWritten(int n) {
      if (n > 0 && item.statusNote != null) item.statusNote = null;
      item.downloadedBytes += n;
      final res = speed.record(n, item.downloadedBytes, item.totalBytes);
      if (res.ticked) {
        item.speedBytesPerSec = res.speedBps;
        item.etaSeconds = res.etaSec;
        tuner.onHealthyTick(res.speedBps.toDouble());
        _syncForegroundNotif();
        final now = DateTime.now().millisecondsSinceEpoch;
        if (now - lastCkptMs >= 4500) {
          lastCkptMs = now;
          unawaited(writer.flush().then((_) => ChunkScheduler.writeCheckpoint(
                finalPath: item.filePath,
                url: item.url,
                totalBytes: item.totalBytes,
                chunks: item.chunks,
                etag: item.etag,
                resolvedUrl: activeUrl,
              )));
        }
      }
      _notifyThrottled();
    }

    bool hasRemainingWork() {
      if (pendingQueue.isNotEmpty) return true;
      for (final c in item.chunks) {
        if (!c.completed && c.remaining >= ChunkScheduler.minSplitRemainingBytes) return true;
      }
      return false;
    }

    Future<void> runWorker(int workerId) async {
      if (workerId > 0) {
        await Future<void>.delayed(Duration(milliseconds: min(workerId * 8, 64)));
      }
      while (!tuner.canRunWorker(workerId) && item.status == DlStatus.running && fatalError == null) {
        if (!hasRemainingWork()) return;
        await Future<void>.delayed(const Duration(milliseconds: 220));
      }
      if (item.status != DlStatus.running || fatalError != null) return;

      activeWorkers++;
      item.activeWorkerCount = activeWorkers;
      var stealWaitRetries = 0;
      try {
        while (item.status == DlStatus.running && fatalError == null) {
          if (!tuner.canRunWorker(workerId)) {
            await Future<void>.delayed(const Duration(milliseconds: 300));
            if (!hasRemainingWork()) break;
            continue;
          }
          final isGv = _isGoogleVideoUrl(item.url);
          DlChunk? chunk;
          if (pendingQueue.isNotEmpty) {
            chunk = pendingQueue.removeAt(0);
            stealWaitRetries = 0;
          } else if (tuner.rateLimitHits < 3) {
            chunk = ChunkScheduler.stealFromLargest(
              item.chunks,
              activeSpeeds: chunkSpeedBps,
              minRemainingBytes: isGv ? 512 * 1024 : null,
              minHalfBytes: isGv ? 256 * 1024 : null,
            );
            if (chunk != null) {
              stealWaitRetries = 0;
              item.partCount = item.chunks.length;
              _notifyThrottled();
            }
          }
          if (chunk == null) {
            if (hasRemainingWork() && tuner.rateLimitHits < 3 && stealWaitRetries < 2) {
              stealWaitRetries++;
              await Future<void>.delayed(const Duration(milliseconds: 550));
              continue;
            }
            break;
          }
          if (chunk.completed) {
            chunk.state = DlChunkState.done;
            continue;
          }
          chunk.active = true;
          chunk.speedBps = 0;
          chunk.retryCount = 0;
          chunk.state = DlChunkState.connecting;
          _notifyThrottled();

          try {
            // Rust zero-Dart-heap parallel HTTP/1.1 + rustls -> kernel pwrite fast path:
            // streams 2 MB sub-windows straight from Rust socket to FD without touching Dart heap.
            final canUseRustRange = rustHttpEnabled &&
                writer.rustHandle > 0 &&
                AurexRustCoreFfi.instance.hasHttpAcceleration &&
                speedLimitKbps == 0 &&
                !_isGoogleVideoUrl(activeUrl);
            if (canUseRustRange) {
              while (rustHttpEnabled && item.status == DlStatus.running && !chunk.completed && fatalError == null && speedLimitKbps == 0) {
                final curSpd = chunkSpeedBps[chunk] ?? 0.0;
                final rustWindowBytes = ChunkScheduler.rustSubWindowBytes(curSpd);
                final wStart = chunk.currentOffset;
                final wEnd = min(chunk.end, wStart + rustWindowBytes - 1);
                final want = (wEnd - wStart) + 1;
                if (want <= 0) break;
                if (chunk.state != DlChunkState.downloading) {
                  chunk.state = DlChunkState.downloading;
                  _notifyThrottled();
                }
                final t0 = DateTime.now().millisecondsSinceEpoch;
                final rRes = await AurexRustCoreFfi.instance.dlHttpFetchToWriterAsync(
                  activeUrl,
                  writer.rustHandle,
                  wStart,
                  headers: _headersFor(item, range: 'bytes=$wStart-$wEnd', targetUrl: activeUrl, omitOrigin: omitOrigin),
                  maxBytes: want,
                  timeoutMs: ChunkScheduler.rustWindowTimeoutMs(want, curSpd),
                );
                if (rRes.statusCode != 206 || rRes.bytesWritten <= 0) {
                  // Circuit-break Rust fast-path for this download so remaining chunks don't double-fail.
                  rustHttpEnabled = false;
                  break;
                }
                final written = min(rRes.bytesWritten, chunk.remaining);
                chunk.done += written;
                chunk.flushedDone = chunk.done;
                chunk.state = chunk.completed ? DlChunkState.done : DlChunkState.downloading;
                final dt = max(1, DateTime.now().millisecondsSinceEpoch - t0);
                final inst = (written * 1000.0) / dt;
                final prev = chunkSpeedBps[chunk];
                final ewma = prev == null ? inst : (prev * 0.6 + inst * 0.4);
                chunkSpeedBps[chunk] = ewma;
                chunk.speedBps = chunk.completed ? 0 : ewma.round();
                onBytesWritten(written);
              }
            }
            final isGvUrl = _isGoogleVideoUrl(activeUrl);
            final ytMaxReqBytes = item.isAudioOnly ? 2 * 1024 * 1024 : 6 * 1024 * 1024;
            while (item.status == DlStatus.running && !chunk.completed && fatalError == null) {
              var windowProgressed = false;
              var expiredHits = 0;
              for (var attempt = 0; attempt < 6; attempt++) {
                if (item.status != DlStatus.running || chunk.completed || fatalError != null) break;
                chunk.state = attempt == 0 ? DlChunkState.connecting : DlChunkState.retrying;
                chunk.retryCount = attempt;
                _notifyThrottled();
                try {
                  final reqStart = chunk.currentOffset;
                  final reqEnd = isGvUrl ? min(chunk.end, reqStart + ytMaxReqBytes - 1) : chunk.end;
                  if (reqStart > reqEnd) break;
                  final built = _buildRangeRequest(
                    item,
                    activeUrl,
                    reqStart,
                    reqEnd,
                    forceHeaderRange: forceHdrRange,
                    omitOrigin: omitOrigin,
                  );
                  final sendTimeout = Duration(seconds: chunk.remaining <= 512 * 1024 ? 10 : 14);
                  final resp = await client.send(built.request).timeout(sendTimeout);

                  if (resp.statusCode == 403 && built.usedQueryRange && !forceHdrRange) {
                    await resp.stream.drain<void>();
                    forceHdrRange = true;
                    continue;
                  }
                  if (resp.statusCode == 403 && !omitOrigin && built.request.headers.containsKey('Origin')) {
                    await resp.stream.drain<void>();
                    omitOrigin = true;
                    continue;
                  }
                  if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
                    await resp.stream.drain<void>();
                    if (activeUrl != item.url) {
                      RedirectEdgeCache.invalidate(item.url);
                      activeUrl = item.url;
                      continue;
                    }
                    if (expiredHits < 2) {
                      expiredHits++;
                      FastDns.rotateHostEdge(activeUrl);
                      tuner.onRateLimited();
                      chunk.state = DlChunkState.retrying;
                      chunk.retryCount = attempt + 1;
                      _notifyThrottled();
                      await Future<void>.delayed(Duration(milliseconds: expiredHits == 1 ? 450 : 1100));
                      continue;
                    }
                    throw _UrlExpiredException(resp.statusCode);
                  }
                  if (resp.statusCode == 429 || resp.statusCode == 503) {
                    tuner.onRateLimited();
                    final ra = resp.headers['retry-after'];
                    await resp.stream.drain<void>();
                    if (attempt == 5) throw Exception('Server rate-limited (HTTP ${resp.statusCode})');
                    chunk.state = DlChunkState.retrying;
                    chunk.retryCount = attempt + 1;
                    _notifyThrottled();
                    await Future<void>.delayed(
                      ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
                    );
                    continue;
                  }
                  final okRange = resp.statusCode == 206 || (built.usedQueryRange && resp.statusCode == 200);
                  if (!okRange) {
                    await resp.stream.drain<void>();
                    if (resp.statusCode == 200 && item.downloadedBytes == 0) {
                      fatalError = const _RangeUnsupportedException();
                      throw const _RangeUnsupportedException();
                    }
                    throw Exception('Range rejected (HTTP ${resp.statusCode})');
                  }

                  final bytesBefore = chunk.done;
                  await _consumeChunkStream(
                    resp: resp,
                    item: item,
                    chunk: chunk,
                    writer: writer,
                    workerId: workerId,
                    bufCap: bufCap,
                    watchdog: watchdog,
                    chunkSpeedBps: chunkSpeedBps,
                    activeWorkersProvider: () => activeWorkers,
                    shouldStop: () => fatalError != null,
                    onBytes: onBytesWritten,
                  );
                  if (chunk.completed || item.status != DlStatus.running) break;
                  if (chunk.done > bytesBefore) {
                    windowProgressed = true;
                    break;
                  }
                  if (chunk.done == bytesBefore) {
                    if (built.usedQueryRange) forceHdrRange = true;
                    FastDns.rotateHostEdge(activeUrl);
                    throw const WorkerStallException('Empty range response (0 bytes)');
                  }
                } catch (e) {
                  if (e is _RangeUnsupportedException || e is _UrlExpiredException || item.urlExpired) {
                    fatalError = e;
                    rethrow;
                  }
                  chunk.speedBps = 0;
                  chunk.state = e is WorkerStallException ? DlChunkState.stalled : DlChunkState.retrying;
                  chunk.retryCount = attempt + 1;
                  _notifyThrottled();
                  if (item.status != DlStatus.running || attempt == 5) {
                    fatalError = e;
                    rethrow;
                  }
                  if (e is WorkerStallException) {
                    await Future<void>.delayed(const Duration(milliseconds: 180));
                  } else {
                    await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
                  }
                }
              }
              if (!windowProgressed) break;
            }
          } finally {
            chunk.active = false;
            chunk.speedBps = 0;
            chunk.state = chunk.completed ? DlChunkState.done : DlChunkState.queued;
            chunkSpeedBps.remove(chunk);
            _notifyThrottled();
          }
        }
      } finally {
        activeWorkers = max(0, activeWorkers - 1);
        item.activeWorkerCount = activeWorkers;
      }
    }

    final speedHb = _startSpeedHeartbeat(item, speed);
    try {
      await Future.wait(List.generate(maxWorkers, runWorker));
      await writer.flush();
    } finally {
      speedHb.cancel();
      watchdog.dispose();
      _clearLiveWorkerState(item);
      _unregisterWriter(item.id, writer);
      await writer.close();
      if (item.status != DlStatus.running) {
        await ChunkScheduler.writeCheckpoint(
          finalPath: item.filePath,
          url: item.url,
          totalBytes: item.totalBytes,
          chunks: item.chunks,
          etag: item.etag,
          resolvedUrl: activeUrl,
        );
      }
    }

    if (item.status != DlStatus.running) return;
    if (fatalError != null) throw fatalError!;
    if (item.chunks.any((c) => !c.completed)) {
      throw Exception('Incomplete download parts');
    }

    HostCdnProfiler.recordOutcome(
      item.url,
      bestWorkers: tuner.bestObservedWorkers,
      rateLimitCeiling: tuner.rateLimitHits > 0 ? tuner.ceiling : null,
      writer: _writeHostCdnPref,
    );
    final finalFile = File(item.filePath);
    if (await finalFile.exists()) await finalFile.delete();
    await File(axdlPath).rename(item.filePath);
    await ChunkScheduler.cleanupSidecars(item.filePath);
  }

  Future<void> _runSingleStream(DownloadItem item) async {
    final client = _clientFor(item.id, maxConnections: 2);
    final file = File(item.filePath);
    final speed = SpeedEstimator();
    final speedHb = _startSpeedHeartbeat(item, speed);
    try {
      var expiredHits = 0;
      for (var attempt = 0; attempt < 4; attempt++) {
        if (item.status != DlStatus.running) return;
        RandomAccessFile? raf;
        try {
          var existing = 0;
          if (await file.exists() && item.downloadedBytes > 0) existing = await file.length();
          var req = http.Request('GET', Uri.parse(item.url));
          req.headers.addAll(_headersFor(item, range: existing > 0 ? 'bytes=$existing-' : null));
          var resp = await client.send(req).timeout(const Duration(seconds: 15));
          if ((resp.statusCode == 400 || resp.statusCode == 416) && existing > 0) {
            await resp.stream.drain<void>();
            existing = 0;
            req = http.Request('GET', Uri.parse(item.url));
            req.headers.addAll(_headersFor(item));
            resp = await client.send(req).timeout(const Duration(seconds: 15));
          }
          if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
            await resp.stream.drain<void>();
            if (expiredHits < 2) {
              expiredHits++;
              FastDns.rotateHostEdge(item.url);
              await Future<void>.delayed(Duration(milliseconds: expiredHits == 1 ? 450 : 1100));
              continue;
            }
            throw _UrlExpiredException(resp.statusCode);
          }
          if (resp.statusCode == 429 || resp.statusCode == 503) {
            final ra = resp.headers['retry-after'];
            await resp.stream.drain<void>();
            if (attempt == 3) throw Exception('Server rate-limited (HTTP ${resp.statusCode})');
            await Future<void>.delayed(
              ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
            );
            continue;
          }
          if (resp.statusCode >= 400) {
            await resp.stream.drain<void>();
            throw Exception('HTTP ${resp.statusCode}');
          }
          final append = resp.statusCode == 206 && existing > 0;
          if (!append) {
            existing = 0;
            await _refineMetaFromResponse(
              item,
              resp.headers,
              resp.request?.url.toString(),
              allowRenameOnDisk: true,
            );
          }
          final contentLen = resp.contentLength ?? -1;
          if (contentLen > 0) item.totalBytes = existing + contentLen;
          item.downloadedBytes = existing;
          raf = await File(item.filePath).open(mode: append ? FileMode.append : FileMode.write);

          const bufLimit = 64 * 1024;
          final pending = BytesBuilder(copy: false);
          await for (final chunk in resp.stream.timeout(const Duration(seconds: 25))) {
            if (item.status != DlStatus.running) break;
            if (chunk.isNotEmpty && item.statusNote != null) item.statusNote = null;
            pending.add(chunk);
            if (pending.length >= bufLimit) await raf.writeFrom(pending.takeBytes());
            item.downloadedBytes += chunk.length;
            final res = speed.record(chunk.length, item.downloadedBytes, item.totalBytes);
            if (res.ticked) {
              item.speedBytesPerSec = res.speedBps;
              item.etaSeconds = res.etaSec;
              _notifyThrottled();
              _syncForegroundNotif();
            }
            await _throttleIfNeeded(chunk.length, 1);
          }
          if (pending.isNotEmpty) await raf.writeFrom(pending.takeBytes());
          return;
        } catch (e) {
          if (e is _UrlExpiredException || item.urlExpired || item.status != DlStatus.running || attempt == 3) rethrow;
          await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
        } finally {
          try { await raf?.close(); } catch (_) {}
        }
      }
    } finally {
      speedHb.cancel();
    }
  }



  Future<http.Response> _getManifestWithFallback(
    http.Client client,
    String url,
    DownloadItem item, {
    Duration timeout = const Duration(seconds: 12),
  }) async {
    final uri = Uri.parse(url);
    var hdrs = _headersFor(item, targetUrl: url);
    var r = await client.get(uri, headers: hdrs).timeout(timeout);
    if (r.statusCode == 403 && hdrs.containsKey('Origin')) {
      hdrs = _headersFor(item, targetUrl: url, omitOrigin: true);
      r = await client.get(uri, headers: hdrs).timeout(timeout);
      if (r.statusCode == 200) item.origin = '';
    }
    if (r.statusCode == 403 && hdrs.containsKey('Referer')) {
      hdrs = _headersFor(item, targetUrl: url, omitOrigin: true, omitReferer: true);
      r = await client.get(uri, headers: hdrs).timeout(timeout);
      if (r.statusCode == 200) {
        item.referer = '';
        item.origin = '';
      }
    }
    return r;
  }


  // ── Shared state fields accessed by part extensions ────────────────────────
  bool _schedulerFastMode = false;

  @override
  void dispose() {
    _disposed = true;
    NativeBridge.removeNetworkStateListener(_onNetworkStateChanged);
    NativeBridge.removeNetworkProfileListener(_onNetworkProfileChanged);
    NativeBridge.removePowerStateListener(_onPowerStateChanged);
    NativeBridge.removeBlobEventListener(_onBlobDownloadEvent);
    for (final s in _blobSessions.values) {
      s.closed = true;
      unawaited(s.sink.close().catchError((_) {}));
    }
    for (final id in _activeClients.keys.toList()) { _closeClients(id); }
    _blobSessions.clear();
    _schedulerTimer?.cancel();
    _schedulerTimer = null;
    _persistDebounce?.cancel();
    _persistDebounce = null;
    super.dispose();
  }

}
