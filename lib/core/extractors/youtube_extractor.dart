import 'dart:async';
import 'dart:convert';
import 'package:http/http.dart' as http;
import '../browser_models.dart';
import '../engines/aurex_http.dart';
import '../engines/fast_transport.dart';
import '../engines/device_caps.dart';
import '../engines/json_isolate.dart';
import '../engines/stream_downloader.dart';
import '../native_bridge.dart';

class YoutubeExtractedVideo {
  final String videoId;
  final String title;
  final String author;
  final int durationSec;
  final String thumbnailUrl;
  final bool isLive;
  final List<MediaQualityChoice> choices;

  const YoutubeExtractedVideo({
    required this.videoId,
    required this.title,
    this.author = '',
    this.durationSec = 0,
    this.thumbnailUrl = '',
    this.isLive = false,
    this.choices = const [],
  });
}

class _YtCacheEntry {
  final int atMs;
  final YoutubeExtractedVideo data;
  const _YtCacheEntry(this.atMs, this.data);
}

enum _ProbeStatus { ok, hardReject, transient }

class _YtClientSpec {
  final String id;
  final String name;
  final String version;
  final String ua;
  final String? deviceMake;
  final String? deviceModel;
  final String? osName;
  final String? osVersion;
  final String? browserName;
  final String? browserVersion;
  final bool embed;
  final bool sendReferer;
  final bool attachCookies;

  const _YtClientSpec({
    required this.id,
    required this.name,
    required this.version,
    required this.ua,
    this.deviceMake,
    this.deviceModel,
    this.osName,
    this.osVersion,
    this.browserName,
    this.browserVersion,
    this.embed = false,
    this.sendReferer = false,
    this.attachCookies = false,
  });
}

class _YtAudioTrack {
  final String url;
  final String container;
  final String codecLabel;
  final int bitrate;
  final int bytes;
  final bool isDefault;
  final String displayName;
  final String language;
  final String ua;
  final String referer;
  final String cookie;
  final bool verified;

  const _YtAudioTrack({
    required this.url,
    required this.container,
    required this.codecLabel,
    required this.bitrate,
    required this.bytes,
    required this.isDefault,
    this.displayName = '',
    this.language = '',
    required this.ua,
    this.referer = '',
    this.cookie = '',
    this.verified = false,
  });

  _YtAudioTrack withVerified(bool v) => _YtAudioTrack(
        url: url,
        container: container,
        codecLabel: codecLabel,
        bitrate: bitrate,
        bytes: bytes,
        isDefault: isDefault,
        displayName: displayName,
        language: language,
        ua: ua,
        referer: referer,
        cookie: cookie,
        verified: v,
      );
}

class _YtVideoTrack {
  final String url;
  final String container;
  final String codecLabel;
  final int height;
  final int fps;
  final bool hdr;
  final int bitrate;
  final int bytes;
  final bool progressive;
  final String ua;
  final String referer;
  final String cookie;
  final bool verified;

  const _YtVideoTrack({
    required this.url,
    required this.container,
    required this.codecLabel,
    required this.height,
    required this.fps,
    required this.hdr,
    required this.bitrate,
    required this.bytes,
    required this.progressive,
    required this.ua,
    this.referer = '',
    this.cookie = '',
    this.verified = false,
  });

  _YtVideoTrack withVerified(bool v) => _YtVideoTrack(
        url: url,
        container: container,
        codecLabel: codecLabel,
        height: height,
        fps: fps,
        hdr: hdr,
        bitrate: bitrate,
        bytes: bytes,
        progressive: progressive,
        ua: ua,
        referer: referer,
        cookie: cookie,
        verified: v,
      );
}

class _ItagMeta {
  final int height;
  final int fps;
  final bool hdr;
  final String container;
  final String codec;
  final bool isAudio;
  final bool progressive;
  final int bitrate;

  const _ItagMeta({
    this.height = 0,
    this.fps = 30,
    this.hdr = false,
    required this.container,
    required this.codec,
    this.isAudio = false,
    this.progressive = false,
    this.bitrate = 0,
  });
}

class _ClientFetchResult {
  final List<_YtVideoTrack> videos;
  final List<_YtAudioTrack> audios;
  final List<MediaTrackOption> captions;
  final String hlsUrl;
  final String dashUrl;
  final String ua;
  final String referer;
  final String cookie;
  final String title;
  final String author;
  final int durationSec;
  final String thumb;
  final bool isLive;

  const _ClientFetchResult({
    this.videos = const [],
    this.audios = const [],
    this.captions = const [],
    this.hlsUrl = '',
    this.dashUrl = '',
    this.ua = '',
    this.referer = '',
    this.cookie = '',
    this.title = '',
    this.author = '',
    this.durationSec = 0,
    this.thumb = '',
    this.isLive = false,
  });

  bool get hasAnyMedia => videos.isNotEmpty || audios.isNotEmpty || hlsUrl.isNotEmpty || dashUrl.isNotEmpty;
}

class YoutubeExtractor {
  static final RegExp _vidRe = RegExp(r'^[A-Za-z0-9_-]{11}$');
  static final RegExp _wwwRe = RegExp(r'^(?:www\.|m\.|music\.)');
  static final Map<String, _YtCacheEntry> _cache = <String, _YtCacheEntry>{};
  static const int _cacheTtlMs = 4 * 60 * 1000;
  static const int _maxCacheEntries = 20;

  static String _cachedVisitorData = '';
  static int _visitorAtMs = 0;
  static const int _visitorTtlMs = 25 * 60 * 1000;

  // Adaptive InnerTube client health tracker & circuit-breaker:
  // prioritizes recently working clients and cools down repeatedly failing clients for 2 min.
  static final Map<String, ({int score, int cooldownUntilMs})> _clientHealth = {};
  static const int _clientCooldownMs = 2 * 60 * 1000;

  static List<_YtClientSpec> _prioritizeClients(List<_YtClientSpec> specs) {
    final now = DateTime.now().millisecondsSinceEpoch;
    final active = <_YtClientSpec>[];
    for (final s in specs) {
      final h = _clientHealth[s.id];
      if (h == null || h.cooldownUntilMs <= now) active.add(s);
    }
    final pool = active.isNotEmpty ? active : List<_YtClientSpec>.from(specs);
    pool.sort((a, b) {
      final sa = _clientHealth[a.id]?.score ?? 0;
      final sb = _clientHealth[b.id]?.score ?? 0;
      return sb.compareTo(sa);
    });
    return pool;
  }

  static void _recordClientOutcome(String clientId, {required bool ok}) {
    final now = DateTime.now().millisecondsSinceEpoch;
    final prev = _clientHealth[clientId];
    final prevScore = prev?.score ?? 0;
    if (ok) {
      _clientHealth[clientId] = (score: (prevScore + 2).clamp(-6, 10), cooldownUntilMs: 0);
    } else {
      final nextScore = (prevScore - 2).clamp(-6, 10);
      final cooldown = nextScore <= -4 ? now + _clientCooldownMs : 0;
      _clientHealth[clientId] = (score: nextScore, cooldownUntilMs: cooldown);
    }
  }

  // PO-token-free InnerTube clients first (mirrors legacy YtDlpEngine.kt).
  // ANDROID_VR & IOS enforce GVS PO tokens and return 403 mid-download.
  static const List<_YtClientSpec> _wave1Clients = [
    _YtClientSpec(
      id: '85',
      name: 'TVHTML5_SIMPLY_EMBEDDED_PLAYER',
      version: '2.0',
      embed: true,
      sendReferer: true,
      ua: 'Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version',
    ),
    _YtClientSpec(
      id: '56',
      name: 'WEB_EMBEDDED_PLAYER',
      version: '1.20261201.00.00',
      osName: 'Macintosh',
      osVersion: '10_15_7',
      browserName: 'Safari',
      browserVersion: '18.2',
      embed: true,
      sendReferer: true,
      attachCookies: true,
      ua: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15',
    ),
    _YtClientSpec(
      id: '7',
      name: 'TVHTML5',
      version: '7.20261021.16.00',
      deviceMake: 'Samsung',
      deviceModel: 'SMART-TV',
      osName: 'Tizen',
      osVersion: '7.0',
      sendReferer: true,
      ua: 'Mozilla/5.0 (SMART-TV; LINUX; Tizen 7.0) AppleWebKit/537.36 (KHTML, like Gecko) 94.0.4606.31/7.0 TV Safari/537.36',
    ),
    _YtClientSpec(
      id: '101',
      name: 'VISIONOS',
      version: '1.06',
      deviceMake: 'Apple',
      deviceModel: 'RealityDevice14,1',
      osName: 'visionOS',
      osVersion: '26.0',
      sendReferer: false,
      ua: 'com.google.ios.youtube/1.06 (RealityDevice14,1; U; CPU OS 26_0 like Mac OS X;)',
    ),
  ];

  static const List<_YtClientSpec> _wave2Clients = [
    _YtClientSpec(
      id: '1',
      name: 'WEB',
      version: '2.20261115.01.00',
      osName: 'iPadOS',
      osVersion: '18.2',
      browserName: 'Safari',
      browserVersion: '18.2',
      sendReferer: true,
      attachCookies: true,
      ua: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Safari/605.1.15',
    ),
    _YtClientSpec(
      id: '5',
      name: 'IOS',
      version: '20.10.4',
      deviceMake: 'Apple',
      deviceModel: 'iPhone16,2',
      osName: 'iPhone',
      osVersion: '18.3.2.22D82',
      sendReferer: false,
      ua: 'com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)',
    ),
  ];

  static const Map<int, _ItagMeta> _itagTable = <int, _ItagMeta>{
    18: _ItagMeta(height: 360, container: 'mp4', codec: 'H.264', progressive: true, bitrate: 500000),
    22: _ItagMeta(height: 720, container: 'mp4', codec: 'H.264', progressive: true, bitrate: 2000000),
    133: _ItagMeta(height: 240, container: 'mp4', codec: 'H.264', bitrate: 300000),
    134: _ItagMeta(height: 360, container: 'mp4', codec: 'H.264', bitrate: 600000),
    135: _ItagMeta(height: 480, container: 'mp4', codec: 'H.264', bitrate: 1100000),
    136: _ItagMeta(height: 720, container: 'mp4', codec: 'H.264', bitrate: 2200000),
    137: _ItagMeta(height: 1080, container: 'mp4', codec: 'H.264', bitrate: 4200000),
    298: _ItagMeta(height: 720, fps: 60, container: 'mp4', codec: 'H.264', bitrate: 3200000),
    299: _ItagMeta(height: 1080, fps: 60, container: 'mp4', codec: 'H.264', bitrate: 5800000),
    160: _ItagMeta(height: 144, container: 'mp4', codec: 'H.264', bitrate: 120000),
    242: _ItagMeta(height: 240, container: 'webm', codec: 'VP9', bitrate: 220000),
    243: _ItagMeta(height: 360, container: 'webm', codec: 'VP9', bitrate: 420000),
    244: _ItagMeta(height: 480, container: 'webm', codec: 'VP9', bitrate: 800000),
    247: _ItagMeta(height: 720, container: 'webm', codec: 'VP9', bitrate: 1600000),
    248: _ItagMeta(height: 1080, container: 'webm', codec: 'VP9', bitrate: 3000000),
    271: _ItagMeta(height: 1440, container: 'webm', codec: 'VP9', bitrate: 8000000),
    278: _ItagMeta(height: 144, container: 'webm', codec: 'VP9', bitrate: 100000),
    302: _ItagMeta(height: 720, fps: 60, container: 'webm', codec: 'VP9', bitrate: 2600000),
    303: _ItagMeta(height: 1080, fps: 60, container: 'webm', codec: 'VP9', bitrate: 4800000),
    308: _ItagMeta(height: 1440, fps: 60, container: 'webm', codec: 'VP9', bitrate: 11000000),
    313: _ItagMeta(height: 2160, container: 'webm', codec: 'VP9', bitrate: 16000000),
    315: _ItagMeta(height: 2160, fps: 60, container: 'webm', codec: 'VP9', bitrate: 22000000),
    334: _ItagMeta(height: 720, fps: 60, hdr: true, container: 'webm', codec: 'VP9', bitrate: 3500000),
    335: _ItagMeta(height: 1080, fps: 60, hdr: true, container: 'webm', codec: 'VP9', bitrate: 6200000),
    336: _ItagMeta(height: 1440, fps: 60, hdr: true, container: 'webm', codec: 'VP9', bitrate: 13000000),
    337: _ItagMeta(height: 2160, fps: 60, hdr: true, container: 'webm', codec: 'VP9', bitrate: 24000000),
    394: _ItagMeta(height: 144, container: 'mp4', codec: 'AV1', bitrate: 90000),
    395: _ItagMeta(height: 240, container: 'mp4', codec: 'AV1', bitrate: 180000),
    396: _ItagMeta(height: 360, container: 'mp4', codec: 'AV1', bitrate: 360000),
    397: _ItagMeta(height: 480, container: 'mp4', codec: 'AV1', bitrate: 700000),
    398: _ItagMeta(height: 720, fps: 60, container: 'mp4', codec: 'AV1', bitrate: 1800000),
    399: _ItagMeta(height: 1080, fps: 60, container: 'mp4', codec: 'AV1', bitrate: 3400000),
    400: _ItagMeta(height: 1440, fps: 60, container: 'mp4', codec: 'AV1', bitrate: 9000000),
    401: _ItagMeta(height: 2160, fps: 60, container: 'mp4', codec: 'AV1', bitrate: 18000000),
    402: _ItagMeta(height: 4320, fps: 60, container: 'mp4', codec: 'AV1', bitrate: 35000000),
    616: _ItagMeta(height: 1080, container: 'webm', codec: 'VP9', bitrate: 4500000),
    139: _ItagMeta(container: 'mp4', codec: 'AAC', isAudio: true, bitrate: 48000),
    140: _ItagMeta(container: 'mp4', codec: 'AAC', isAudio: true, bitrate: 128000),
    141: _ItagMeta(container: 'mp4', codec: 'AAC', isAudio: true, bitrate: 256000),
    249: _ItagMeta(container: 'webm', codec: 'Opus', isAudio: true, bitrate: 50000),
    250: _ItagMeta(container: 'webm', codec: 'Opus', isAudio: true, bitrate: 70000),
    251: _ItagMeta(container: 'webm', codec: 'Opus', isAudio: true, bitrate: 160000),
  };

  static void clearCache() => _cache.clear();

  static String? extractVideoId(String url) {
    final u = Uri.tryParse(url.trim());
    if (u == null) return null;
    final host = u.host.toLowerCase().replaceFirst(_wwwRe, '');
    if (host == 'youtu.be') {
      final seg = u.pathSegments.isNotEmpty ? u.pathSegments.first : '';
      return _vidRe.hasMatch(seg) ? seg : null;
    }
    if (!host.endsWith('youtube.com') && !host.endsWith('youtube-nocookie.com')) return null;
    final v = u.queryParameters['v'];
    if (v != null && _vidRe.hasMatch(v)) return v;
    if (u.pathSegments.length >= 2) {
      final first = u.pathSegments.first;
      if (first == 'shorts' || first == 'embed' || first == 'live' || first == 'v') {
        final cand = u.pathSegments[1];
        if (_vidRe.hasMatch(cand)) return cand;
      }
    }
    return null;
  }

  static bool isYouTubeUrl(String url) => extractVideoId(url) != null;

  static Future<String> _ensureVisitorData({String fromDom = ''}) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (fromDom.isNotEmpty) {
      _cachedVisitorData = fromDom;
      _visitorAtMs = now;
      return fromDom;
    }
    if (_cachedVisitorData.isNotEmpty && (now - _visitorAtMs) < _visitorTtlMs) {
      return _cachedVisitorData;
    }
    try {
      final res = await AurexHttp.shared
          .get(
            Uri.parse('https://www.youtube.com/sw.js_data'),
            headers: {
              'User-Agent': 'Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36',
              'Accept': '*/*',
            },
          )
          .timeout(const Duration(milliseconds: 1500));
      if (res.statusCode == 200 && res.body.isNotEmpty) {
        final m = RegExp(r'"(Cg[A-Za-z0-9%_\-]{12,80})"').firstMatch(res.body);
        if (m != null) {
          final vd = Uri.decodeComponent(m.group(1)!);
          _cachedVisitorData = vd;
          _visitorAtMs = now;
          return vd;
        }
      }
    } catch (_) {}
    return _cachedVisitorData;
  }

  static Future<_ProbeStatus> _probeStreamHead(
    String url, {
    required String ua,
    String referer = '',
    String cookie = '',
    int exactBytes = -1,
  }) async {
    if (!url.startsWith('http')) return _ProbeStatus.hardReject;
    try {
      final hasClen = url.contains('clen=') && !url.contains('range=');
      // Deep mid-stream probe (mirrors legacy YtDlpEngine.kt): PO-token 403s pass
      // byte 0-1023 and then fail mid-download (~1.5 MB). Probing at midStart catches
      // 403-broken URLs upfront so we immediately pick a clean client or HLS stream.
      final int probeStart = exactBytes > 2097152
          ? (exactBytes ~/ 2).clamp(0, 1572864)
          : (exactBytes > 262144 ? exactBytes ~/ 2 : 0);
      final int probeEnd = probeStart + 1023;
      final isGv = url.toLowerCase().contains('googlevideo.com');
      final isNativeUa = ua.startsWith('com.google.android.') || ua.startsWith('com.google.ios.');
      Future<http.StreamedResponse> sendProbe({required bool useQueryRange}) {
        final targetUrl = useQueryRange
            ? '$url${url.contains('?') ? '&' : '?'}range=$probeStart-$probeEnd&rn=0'
            : url;
        final req = http.Request('GET', Uri.parse(targetUrl));
        if (ua.isNotEmpty) req.headers['User-Agent'] = ua;
        if (referer.isNotEmpty && !(isGv && isNativeUa)) req.headers['Referer'] = referer;
        if (cookie.isNotEmpty && !isGv) req.headers['Cookie'] = cookie;
        req.headers['Accept'] = '*/*';
        req.headers['Accept-Encoding'] = 'identity';
        if (!useQueryRange) req.headers['Range'] = 'bytes=$probeStart-$probeEnd';
        return AurexHttp.shared.send(req).timeout(const Duration(milliseconds: 1600));
      }

      var resp = await sendProbe(useQueryRange: hasClen);
      await resp.stream.drain<void>();
      // Mirror download_manager.dart fallback: if query ?range= gets 403, retry with HTTP Range header.
      if (resp.statusCode == 403 && hasClen) {
        resp = await sendProbe(useQueryRange: false);
        await resp.stream.drain<void>();
      }
      final ctype = (resp.headers['content-type'] ?? '').toLowerCase();
      if ((resp.statusCode == 200 || resp.statusCode == 206) && !ctype.startsWith('text/html')) {
        return _ProbeStatus.ok;
      }
      if (resp.statusCode == 403 || resp.statusCode == 404 || resp.statusCode == 410 || resp.statusCode == 401) {
        return _ProbeStatus.hardReject;
      }
      return _ProbeStatus.transient;
    } catch (_) {
      return _ProbeStatus.transient;
    }
  }

  static Future<_ClientFetchResult?> _fetchInnerTubeClient({
    required _YtClientSpec spec,
    required String vid,
    required String pageUrl,
    required String visitorData,
    required String cookies,
  }) async {
    try {
      final clientObj = <String, dynamic>{
        'clientName': spec.name,
        'clientVersion': spec.version,
        'userAgent': spec.ua,
        'hl': 'en',
        'gl': 'US',
        'utcOffsetMinutes': 0,
        if (visitorData.isNotEmpty) 'visitorData': visitorData,
        if (spec.deviceMake != null) 'deviceMake': spec.deviceMake,
        if (spec.deviceModel != null) 'deviceModel': spec.deviceModel,
        if (spec.osName != null) 'osName': spec.osName,
        if (spec.osVersion != null) 'osVersion': spec.osVersion,
        if (spec.browserName != null) 'browserName': spec.browserName,
        if (spec.browserVersion != null) 'browserVersion': spec.browserVersion,
      };
      final ctx = <String, dynamic>{
        'client': clientObj,
        if (spec.embed) 'thirdParty': {'embedUrl': 'https://www.youtube.com/'},
      };
      final payload = <String, dynamic>{
        'videoId': vid,
        'contentCheckOk': true,
        'racyCheckOk': true,
        'context': ctx,
      };
      final useCk = spec.attachCookies && cookies.isNotEmpty;
      final hdrs = <String, String>{
        'Content-Type': 'application/json',
        'User-Agent': spec.ua,
        'X-YouTube-Client-Name': spec.id,
        'X-YouTube-Client-Version': spec.version,
        if (visitorData.isNotEmpty) 'X-Goog-Visitor-Id': visitorData,
        if (spec.sendReferer) 'Origin': 'https://www.youtube.com',
        if (spec.sendReferer) 'Referer': 'https://www.youtube.com/watch?v=$vid',
        if (useCk) 'Cookie': cookies,
      };
      final res = await AurexHttp.shared
          .post(
            Uri.parse('https://www.youtube.com/youtubei/v1/player?prettyPrint=false'),
            headers: hdrs,
            body: jsonEncode(payload),
          )
          .timeout(const Duration(milliseconds: 3800));
      if (res.statusCode != 200 || res.body.isEmpty) return null;
      final decoded = await decodeJsonAsync(res.body);
      if (decoded is! Map) return null;
      final map = Map<String, dynamic>.from(decoded);
      final ps = map['playabilityStatus'];
      if (ps is Map) {
        final st = ((ps['status'] as String?) ?? '').toUpperCase();
        if (st != 'OK' && st != 'LIVE_STREAM_OFFLINE') return null;
      }
      return _parsePlayerMap(
        map,
        clientUa: spec.ua,
        referer: spec.sendReferer ? pageUrl : '',
        cookie: useCk ? cookies : '',
      );
    } catch (_) {
      return null;
    }
  }

  static _ClientFetchResult _parsePlayerMap(
    Map<String, dynamic> root, {
    required String clientUa,
    required String referer,
    String cookie = '',
  }) {
    String title = '';
    String author = '';
    int durationSec = 0;
    String thumb = '';
    bool isLive = false;

    final vd = root['videoDetails'];
    if (vd is Map) {
      title = ((vd['title'] as String?) ?? '').trim();
      author = ((vd['author'] as String?) ?? '').trim();
      durationSec = int.tryParse((vd['lengthSeconds'] ?? '').toString()) ?? 0;
      if ((vd['isLiveContent'] == true || vd['isLive'] == true) && durationSec <= 0) {
        isLive = true;
      }
      final thMap = vd['thumbnail'];
      if (thMap is Map) {
        final thList = (thMap['thumbnails'] as List?)?.whereType<Map>().toList() ?? const [];
        if (thList.isNotEmpty) {
          final bestTh = (thList.last['url'] as String?) ?? '';
          if (bestTh.startsWith('http')) thumb = bestTh;
        }
      }
    }

    final vids = <_YtVideoTrack>[];
    final auds = <_YtAudioTrack>[];
    String hls = '';
    String dash = '';
    final sd = root['streamingData'];
    if (sd is Map) {
      final rawHls = ((sd['hlsManifestUrl'] as String?) ?? '').trim();
      if (rawHls.startsWith('http')) hls = rawHls;
      final rawDash = ((sd['dashManifestUrl'] as String?) ?? '').trim();
      if (rawDash.startsWith('http')) dash = rawDash;

      for (final raw in ((sd['formats'] as List?) ?? const []).whereType<Map>()) {
        final p = _parseVideoFormat(raw, progressive: true, ua: clientUa, referer: referer, cookie: cookie);
        if (p != null) vids.add(p);
      }
      for (final raw in ((sd['adaptiveFormats'] as List?) ?? const []).whereType<Map>()) {
        final mime = ((raw['mimeType'] as String?) ?? '').toLowerCase();
        if (mime.startsWith('audio/')) {
          final a = _parseAudioFormat(raw, ua: clientUa, referer: referer, cookie: cookie);
          if (a != null) auds.add(a);
        } else if (mime.startsWith('video/')) {
          final v = _parseVideoFormat(raw, progressive: false, ua: clientUa, referer: referer, cookie: cookie);
          if (v != null) vids.add(v);
        }
      }
    }

    final captions = <MediaTrackOption>[];
    final capsObj = root['captions'];
    final capRenderer = capsObj is Map ? capsObj['playerCaptionsTracklistRenderer'] : null;
    final rawCaps = capRenderer is Map ? capRenderer['captionTracks'] : null;
    if (rawCaps is List) {
      final seenCap = <String>{};
      for (final rawCap in rawCaps.whereType<Map>()) {
        final baseUrl = ((rawCap['baseUrl'] as String?) ?? '').trim();
        if (!baseUrl.startsWith('http')) continue;
        final lang = ((rawCap['languageCode'] as String?) ?? '').trim();
        final vss = ((rawCap['vssId'] as String?) ?? '').trim();
        final isAuto = ((rawCap['kind'] as String?) ?? '') == 'asr' || vss.startsWith('a.');
        final key = '${lang.toLowerCase()}|${isAuto ? 1 : 0}';
        if (!seenCap.add(key)) continue;
        var name = '';
        final nameObj = rawCap['name'];
        if (nameObj is Map) {
          if (nameObj['simpleText'] is String) {
            name = (nameObj['simpleText'] as String).trim();
          } else if (nameObj['runs'] is List && (nameObj['runs'] as List).isNotEmpty) {
            final first = (nameObj['runs'] as List).first;
            if (first is Map && first['text'] is String) name = (first['text'] as String).trim();
          }
        }
        if (name.isEmpty) name = lang.isNotEmpty ? lang.toUpperCase() : 'Captions';
        if (isAuto && !name.toLowerCase().contains('auto')) name = '$name (Auto)';
        final url = baseUrl.contains('fmt=')
            ? baseUrl
            : '$baseUrl${baseUrl.contains('?') ? '&' : '?'}fmt=json3';
        captions.add(MediaTrackOption(
          label: name,
          language: lang,
          url: url,
          isDefault: !isAuto,
        ));
      }
    }

    return _ClientFetchResult(
      videos: vids,
      audios: auds,
      captions: captions,
      hlsUrl: hls,
      dashUrl: dash,
      ua: clientUa,
      referer: referer,
      cookie: cookie,
      title: title,
      author: author,
      durationSec: durationSec,
      thumb: thumb,
      isLive: isLive,
    );
  }

  static Future<YoutubeExtractedVideo?> extract(
    String pageUrl, {
    AurexWebViewController? webController,
    List<DetectedStream> sniffedStreams = const [],
    bool forceRefresh = false,
    bool allowRescue = true,
  }) async {
    final vid = extractVideoId(pageUrl);
    if (vid == null) return null;
    FastDns.prewarm('www.youtube.com');
    await DeviceCaps.warmUp();

    final now = DateTime.now().millisecondsSinceEpoch;
    if (!forceRefresh) {
      final hit = _cache[vid];
      if (hit != null && (now - hit.atMs) < _cacheTtlMs && hit.data.choices.isNotEmpty) {
        return hit.data;
      }
    }

    String title = '';
    String author = '';
    int durationSec = 0;
    String thumb = 'https://i.ytimg.com/vi/$vid/hqdefault.jpg';
    bool isLive = false;

    final hlsCandidates = <({String url, String ua, String referer, String cookie})>[];
    final dashCandidates = <({String url, String ua, String referer, String cookie})>[];
    final verifiedVideos = <_YtVideoTrack>[];
    final verifiedAudios = <_YtAudioTrack>[];
    final fallbackVideos = <_YtVideoTrack>[];
    final fallbackAudios = <_YtAudioTrack>[];
    final allCaptions = <MediaTrackOption>[];
    final seenCaptions = <String>{};

    void absorbMeta(_ClientFetchResult r) {
      if (r.title.isNotEmpty && title.isEmpty) title = r.title;
      if (r.author.isNotEmpty && author.isEmpty) author = r.author;
      if (r.durationSec > 0 && durationSec == 0) durationSec = r.durationSec;
      if (r.thumb.startsWith('http') && thumb.contains('hqdefault.jpg')) thumb = r.thumb;
      if (r.isLive) isLive = true;
      for (final cap in r.captions) {
        final ck = '${cap.language.toLowerCase()}|${cap.label.toLowerCase()}';
        if (seenCaptions.add(ck)) allCaptions.add(cap);
      }
      if (r.hlsUrl.isNotEmpty && !hlsCandidates.any((h) => h.url == r.hlsUrl)) {
        hlsCandidates.add((url: r.hlsUrl, ua: r.ua, referer: r.referer, cookie: r.cookie));
      }
      if (r.dashUrl.isNotEmpty && !dashCandidates.any((d) => d.url == r.dashUrl)) {
        dashCandidates.add((url: r.dashUrl, ua: r.ua, referer: r.referer, cookie: r.cookie));
      }
    }

    Future<void> absorbAndVerify(_ClientFetchResult r) async {
      absorbMeta(r);
      final adaptiveVids = r.videos.where((v) => !v.progressive).toList();
      final progVids = r.videos.where((v) => v.progressive).toList();

      if (adaptiveVids.isNotEmpty && r.audios.isNotEmpty) {
        // Stage adaptive qualities immediately so slow-network wave timeouts never drop HD/2K/4K.
        fallbackVideos.addAll(adaptiveVids);
        fallbackAudios.addAll(r.audios);
        final testVid = adaptiveVids.firstWhere(
          (v) => v.height >= 480 && v.height <= 1080,
          orElse: () => adaptiveVids.first,
        );
        final testAud = r.audios.firstWhere(
          (a) => a.container == testVid.container,
          orElse: () => r.audios.first,
        );
        final probes = await Future.wait<_ProbeStatus>([
          _probeStreamHead(testVid.url, ua: testVid.ua, referer: testVid.referer, cookie: testVid.cookie, exactBytes: testVid.bytes),
          _probeStreamHead(testAud.url, ua: testAud.ua, referer: testAud.referer, cookie: testAud.cookie, exactBytes: testAud.bytes),
        ]);
        if (probes[0] == _ProbeStatus.ok && probes[1] == _ProbeStatus.ok) {
          verifiedVideos.addAll(adaptiveVids.map((v) => v.withVerified(true)));
          verifiedAudios.addAll(r.audios.map((a) => a.withVerified(true)));
        } else if (probes[0] == _ProbeStatus.hardReject || probes[1] == _ProbeStatus.hardReject) {
          final badVidUrls = adaptiveVids.map((v) => v.url).toSet();
          final badAudUrls = r.audios.map((a) => a.url).toSet();
          fallbackVideos.removeWhere((v) => badVidUrls.contains(v.url));
          fallbackAudios.removeWhere((a) => badAudUrls.contains(a.url));
        }
      } else if (r.audios.isNotEmpty) {
        final st = await _probeStreamHead(
          r.audios.first.url,
          ua: r.audios.first.ua,
          referer: r.audios.first.referer,
          cookie: r.audios.first.cookie,
        );
        if (st == _ProbeStatus.ok) {
          verifiedAudios.addAll(r.audios.map((a) => a.withVerified(true)));
        } else if (st == _ProbeStatus.transient) {
          fallbackAudios.addAll(r.audios);
        }
      }

      if (progVids.isNotEmpty) {
        final st = await _probeStreamHead(
          progVids.first.url,
          ua: progVids.first.ua,
          referer: progVids.first.referer,
          cookie: progVids.first.cookie,
        );
        if (st == _ProbeStatus.ok) {
          verifiedVideos.addAll(progVids.map((v) => v.withVerified(true)));
        } else if (st == _ProbeStatus.transient) {
          fallbackVideos.addAll(progVids);
        }
      }
    }

    for (final st in sniffedStreams) {
      if (st.kind != 'YT_VID' && st.kind != 'YT_AUD') continue;
      final parsed = _parseSniffedStream(st);
      if (parsed.$1 != null) verifiedVideos.add(parsed.$1!);
      if (parsed.$2 != null) verifiedAudios.add(parsed.$2!);
    }

    String domVisitor = '';
    final cookiesFuture = NativeBridge.getCookies('https://www.youtube.com/');
    final bgVisitorFuture = _ensureVisitorData();
    if (webController != null) {
      final dom = await _probeWebViewPlayerResponse(webController, vid);
      if (dom != null) {
        domVisitor = dom.visitorData;
        final parsed = _parsePlayerMap(dom.root, clientUa: dom.ua, referer: pageUrl);
        if (parsed.hasAnyMedia || parsed.title.isNotEmpty) {
          await absorbAndVerify(parsed);
        }
      }
    }

    bool hasVerifiedAdaptiveHd() =>
        verifiedAudios.isNotEmpty && verifiedVideos.any((v) => !v.progressive && v.height >= 720);

    final visitorData = domVisitor.isNotEmpty
        ? await _ensureVisitorData(fromDom: domVisitor)
        : await bgVisitorFuture;
    final cookies = await cookiesFuture;

    Future<void> raceWave(List<_YtClientSpec> clients, Duration cap) async {
      if (clients.isEmpty || hasVerifiedAdaptiveHd()) return;
      final done = Completer<void>();
      var remaining = clients.length;
      for (final c in clients) {
        unawaited(() async {
          try {
            final res = await _fetchInnerTubeClient(
              spec: c,
              vid: vid,
              pageUrl: pageUrl,
              visitorData: visitorData,
              cookies: cookies,
            );
            _recordClientOutcome(c.id, ok: res != null && res.hasAnyMedia);
            if (res != null && !done.isCompleted) {
              if (hasVerifiedAdaptiveHd()) {
                absorbMeta(res);
              } else {
                await absorbAndVerify(res);
              }
              if (hasVerifiedAdaptiveHd() && !done.isCompleted) {
                done.complete();
              }
            }
          } catch (_) {
          } finally {
            remaining--;
            if (remaining <= 0 && !done.isCompleted) done.complete();
          }
        }());
      }
      await done.future.timeout(cap, onTimeout: () {});
    }

    // Launch headless WebView rescue in parallel after a 1s head-start so fast
    // InnerTube waves never pay for a WebView, while slow/throttled InnerTube
    // waves never stall rescue into the outer timeout.
    Future<Map<String, dynamic>>? parallelRescueFuture;
    bool rescueCanceled = false;
    Timer? rescueDelayTimer;
    void startParallelRescueIfNeeded() {
      if (!allowRescue || rescueCanceled || parallelRescueFuture != null) return;
      if (hasVerifiedAdaptiveHd() || verifiedVideos.isNotEmpty) return;
      final rescueUrl = 'https://m.youtube.com/watch?v=$vid';
      parallelRescueFuture = NativeBridge.rescuePageStreams(
        rescueUrl,
        timeoutMs: 4800,
        isYouTube: true,
      ).catchError((_) => const <String, dynamic>{});
    }

    if (allowRescue && !hasVerifiedAdaptiveHd()) {
      rescueDelayTimer = Timer(
        const Duration(milliseconds: 1000),
        startParallelRescueIfNeeded,
      );
    }

    final hlsChoices = <MediaQualityChoice>[];
    String primaryHlsUrl = '';
    String primaryHlsUa = '';
    String primaryHlsRef = '';
    final dashChoices = <MediaQualityChoice>[];

    try {
      if (!hasVerifiedAdaptiveHd()) {
        await raceWave(_prioritizeClients(_wave1Clients), const Duration(milliseconds: 2600));
      }

      Future<void> parseHlsCandidates() async {
        if (hlsChoices.isNotEmpty || hlsCandidates.isEmpty) return;
        for (final hc in hlsCandidates) {
          if (hlsChoices.isNotEmpty) break;
          try {
            final isGv = hc.url.toLowerCase().contains('googlevideo.com');
            final isNativeUa = hc.ua.startsWith('com.google.android.') || hc.ua.startsWith('com.google.ios.');
            final hr = await AurexHttp.shared
                .get(
                  Uri.parse(hc.url),
                  headers: {
                    if (hc.ua.isNotEmpty) 'User-Agent': hc.ua,
                    if (hc.referer.isNotEmpty && !(isGv && isNativeUa)) 'Referer': hc.referer,
                    if (hc.cookie.isNotEmpty && !isGv) 'Cookie': hc.cookie,
                  },
                )
                .timeout(const Duration(milliseconds: 2200));
            if (hr.statusCode == 200 && hr.body.contains('#EXTM3U')) {
              primaryHlsUrl = hc.url;
              primaryHlsUa = hc.ua;
              primaryHlsRef = (isGv && isNativeUa) ? '' : hc.referer;
              hlsChoices.addAll(
                HlsParser.inspectMaster(
                  masterUrl: hc.url,
                  body: hr.body,
                  referer: primaryHlsRef,
                  ua: hc.ua,
                  cookie: isGv ? '' : hc.cookie,
                ),
              );
            }
          } catch (_) {}
        }
      }

      if (hlsCandidates.isNotEmpty && (isLive || !hasVerifiedAdaptiveHd())) {
        await parseHlsCandidates();
      }

      if (!hasVerifiedAdaptiveHd() && hlsChoices.isEmpty) {
        await raceWave(_prioritizeClients(_wave2Clients), const Duration(milliseconds: 2000));
        if (hlsCandidates.isNotEmpty && (isLive || !hasVerifiedAdaptiveHd())) {
          await parseHlsCandidates();
        }
      }

      if (dashCandidates.isNotEmpty && !hasVerifiedAdaptiveHd() && hlsChoices.isEmpty) {
        for (final dc in dashCandidates) {
          if (dashChoices.isNotEmpty) break;
          try {
            final dr = await AurexHttp.shared
                .get(
                  Uri.parse(dc.url),
                  headers: {
                    if (dc.ua.isNotEmpty) 'User-Agent': dc.ua,
                    if (dc.referer.isNotEmpty) 'Referer': dc.referer,
                    if (dc.cookie.isNotEmpty) 'Cookie': dc.cookie,
                  },
                )
                .timeout(const Duration(milliseconds: 2400));
            if (dr.statusCode == 200 && dr.body.contains('<MPD')) {
              dashChoices.addAll(
                DashParser.inspectMpd(
                  mpdUrl: dc.url,
                  xml: dr.body,
                  inlineXml: dr.body.length <= 260000 ? dr.body : '',
                  referer: dc.referer,
                  ua: dc.ua,
                  cookie: dc.cookie,
                ),
              );
            }
          } catch (_) {}
        }
      }

      if (allowRescue &&
          !hasVerifiedAdaptiveHd() &&
          verifiedVideos.isEmpty &&
          hlsChoices.isEmpty &&
          dashChoices.isEmpty) {
        try {
          startParallelRescueIfNeeded();
          final rescueUrl = 'https://m.youtube.com/watch?v=$vid';
          final res = await (parallelRescueFuture ??
              NativeBridge.rescuePageStreams(rescueUrl, timeoutMs: 4800, isYouTube: true));
          final rTitle = ((res['title'] as String?) ?? '').trim().replaceAll(RegExp(r'\s*-\s*YouTube$', caseSensitive: false), '');
          if (rTitle.isNotEmpty && title.isEmpty) title = rTitle;
          final rawList = (res['streams'] as List?)?.whereType<Map>().toList() ?? const [];
          for (final rm in rawList) {
            final st = DetectedStream(
              url: (rm['url'] as String?) ?? '',
              kind: (rm['kind'] as String?) ?? 'MP4',
              sizeBytes: (rm['sizeBytes'] as num?)?.toInt() ?? -1,
              referer: (rm['referer'] as String?) ?? rescueUrl,
              origin: (rm['origin'] as String?) ?? '',
              ua: (rm['ua'] as String?) ?? '',
              cookie: (rm['cookie'] as String?) ?? '',
              inlinePlaylist: (rm['inlinePlaylist'] as String?) ?? '',
            );
            if (st.kind == 'YT_VID' || st.kind == 'YT_AUD' || st.kind == 'MP4' || st.kind == 'WEBM') {
              final parsed = _parseSniffedStream(st);
              if (parsed.$1 != null) verifiedVideos.add(parsed.$1!);
              if (parsed.$2 != null) verifiedAudios.add(parsed.$2!);
            } else if (st.kind == 'HLS' && primaryHlsUrl.isEmpty) {
              primaryHlsUrl = st.url;
              primaryHlsUa = st.ua;
              primaryHlsRef = st.referer;
            } else if (st.kind == 'DASH' && !dashCandidates.any((d) => d.url == st.url)) {
              dashCandidates.add((url: st.url, ua: st.ua, referer: st.referer, cookie: st.cookie));
            }
          }
        } catch (_) {}
      }
    } finally {
      rescueCanceled = true;
      rescueDelayTimer?.cancel();
    }

    if (title.isEmpty) {
      try {
        final oe = await AurexHttp.shared
            .get(Uri.parse('https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$vid&format=json'))
            .timeout(const Duration(milliseconds: 1500));
        if (oe.statusCode == 200 && oe.body.isNotEmpty) {
          final om = jsonDecode(oe.body);
          if (om is Map) {
            final ot = ((om['title'] as String?) ?? '').trim();
            final oa = ((om['author_name'] as String?) ?? '').trim();
            if (ot.isNotEmpty) title = ot;
            if (oa.isNotEmpty && author.isEmpty) author = oa;
          }
        }
      } catch (_) {}
    }

    final allVideos = <_YtVideoTrack>[...verifiedVideos, ...fallbackVideos];
    final allAudios = <_YtAudioTrack>[...verifiedAudios, ...fallbackAudios];

    final choices = _buildChoices(
      pageUrl: pageUrl,
      videoTracks: allVideos,
      audioTracks: allAudios,
      captionTracks: allCaptions,
      hlsUrl: primaryHlsUrl,
      hlsUa: primaryHlsUa,
      hlsReferer: primaryHlsRef,
      hlsChoices: hlsChoices,
      isLive: isLive,
    );

    if (choices.isEmpty && dashChoices.isNotEmpty) {
      choices.addAll(dashChoices);
    }
    if (choices.isEmpty) return null;

    final result = YoutubeExtractedVideo(
      videoId: vid,
      title: title,
      author: author,
      durationSec: durationSec,
      thumbnailUrl: thumb,
      isLive: isLive,
      choices: choices,
    );

    final hasRichQualities = choices.any((c) => !c.isAudioOnly && c.height >= 480) || choices.length > 1;
    if (hasRichQualities) {
      if (_cache.length >= _maxCacheEntries) {
        _cache.remove(_cache.keys.first);
      }
      _cache[vid] = _YtCacheEntry(now, result);
    }
    return result;
  }

  static (_YtVideoTrack?, _YtAudioTrack?) _parseSniffedStream(DetectedStream st) {
    final uri = Uri.tryParse(st.url);
    if (uri == null) return (null, null);
    final itag = int.tryParse(uri.queryParameters['itag'] ?? '') ?? 0;
    final meta = _itagTable[itag];
    final mime = (uri.queryParameters['mime'] ?? '').toLowerCase();
    final clen = int.tryParse(uri.queryParameters['clen'] ?? '') ?? (st.sizeBytes > 0 ? st.sizeBytes : -1);

    if (st.kind == 'YT_AUD' || (meta != null && meta.isAudio) || mime.startsWith('audio/')) {
      final container = meta?.container ?? (mime.contains('webm') ? 'webm' : 'mp4');
      final codec = meta?.codec ?? (container == 'webm' ? 'Opus' : 'AAC');
      return (
        null,
        _YtAudioTrack(
          url: st.url,
          container: container,
          codecLabel: codec,
          bitrate: meta?.bitrate ?? 128000,
          bytes: clen,
          isDefault: true,
          ua: st.ua,
          referer: st.referer,
          cookie: st.cookie,
          verified: true,
        ),
      );
    }

    if (st.kind == 'YT_VID' || mime.startsWith('video/')) {
      final h = meta?.height ?? 720;
      final container = meta?.container ?? (mime.contains('webm') ? 'webm' : 'mp4');
      final codec = meta?.codec ?? (container == 'webm' ? 'VP9' : 'H.264');
      return (
        _YtVideoTrack(
          url: st.url,
          container: container,
          codecLabel: codec,
          height: h,
          fps: meta?.fps ?? 30,
          hdr: meta?.hdr ?? false,
          bitrate: meta?.bitrate ?? 2000000,
          bytes: clen,
          progressive: meta?.progressive ?? false,
          ua: st.ua,
          referer: st.referer,
          cookie: st.cookie,
          verified: true,
        ),
        null,
      );
    }
    return (null, null);
  }

  static Future<({Map<String, dynamic> root, String ua, String visitorData})?> _probeWebViewPlayerResponse(
    AurexWebViewController web,
    String expectedVid,
  ) async {
    try {
      final js = '''(function(expectedVid){
try{
 var vdStr='';
 try{
  if(window.ytcfg&&typeof window.ytcfg.get==='function')vdStr=String(window.ytcfg.get('VISITOR_DATA')||'');
  else if(window.ytcfg&&window.ytcfg.data_)vdStr=String(window.ytcfg.data_.VISITOR_DATA||'');
 }catch(e){}
 var cands=[];
 try{var mp=document.getElementById('movie_player');if(mp&&typeof mp.getPlayerResponse==='function')cands.push(mp.getPlayerResponse());}catch(e){}
 if(window.__axYtPlayerResp)cands.push(window.__axYtPlayerResp);
 if(window.ytInitialPlayerResponse)cands.push(window.ytInitialPlayerResponse);
 var r=null;
 for(var i=0;i<cands.length;i++){
  var c=cands[i];
  if(c&&c.videoDetails&&c.videoDetails.videoId===expectedVid){r=c;if(c.streamingData)break;}
 }
 if(!r){
  for(var j=0;j<cands.length;j++){
   var c2=cands[j];
   if(c2&&c2.videoDetails&&c2.videoDetails.videoId){r=c2;if(c2.streamingData)break;}
  }
 }
 if(!r)return JSON.stringify({ua:navigator.userAgent||'',visitorData:vdStr});
 var vd=r.videoDetails||{};
 var sd=r.streamingData||{};
 return JSON.stringify({
  ua:navigator.userAgent||'',
  visitorData:vdStr,
  videoDetails:{
   videoId:vd.videoId||'',
   title:vd.title||'',
   author:vd.author||'',
   lengthSeconds:vd.lengthSeconds||'0',
   isLiveContent:!!vd.isLiveContent,
   thumbnail:vd.thumbnail||null
  },
  streamingData:{
   hlsManifestUrl:sd.hlsManifestUrl||'',
   dashManifestUrl:sd.dashManifestUrl||'',
   formats:(sd.formats||[]).filter(function(f){return f&&typeof f.url==='string'&&f.url.indexOf('http')===0;}),
   adaptiveFormats:(sd.adaptiveFormats||[]).filter(function(f){return f&&typeof f.url==='string'&&f.url.indexOf('http')===0;})
  }
 });
}catch(e){return '';}
})(${jsonEncode(expectedVid)})''';
      final raw = await web.evaluateJs(js).timeout(const Duration(seconds: 2));
      if (raw.isEmpty || raw == 'null' || raw == '""') return null;
      dynamic decoded = await decodeJsonAsync(raw);
      if (decoded is String) {
        if (decoded.isEmpty) return null;
        decoded = await decodeJsonAsync(decoded);
      }
      if (decoded is! Map) return null;
      final map = Map<String, dynamic>.from(decoded);
      final ua = ((map['ua'] as String?) ?? '').trim();
      final visitor = ((map['visitorData'] as String?) ?? '').trim();
      final vd = map['videoDetails'];
      final gotVid = vd is Map ? ((vd['videoId'] as String?) ?? '') : '';
      if (gotVid.isNotEmpty && gotVid != expectedVid) {
        return (root: <String, dynamic>{}, ua: ua, visitorData: visitor);
      }
      return (root: map, ua: ua, visitorData: visitor);
    } catch (_) {
      return null;
    }
  }

  static _YtVideoTrack? _parseVideoFormat(
    Map raw, {
    required bool progressive,
    required String ua,
    required String referer,
    String cookie = '',
  }) {
    final url = ((raw['url'] as String?) ?? '').trim();
    if (!url.startsWith('http')) return null;
    final mime = ((raw['mimeType'] as String?) ?? '').toLowerCase();
    if (!mime.startsWith('video/')) return null;

    final container = mime.contains('webm') ? 'webm' : (mime.contains('mp4') ? 'mp4' : '');
    if (container.isEmpty) return null;

    final w = (raw['width'] as num?)?.toInt() ?? 0;
    final h = (raw['height'] as num?)?.toInt() ?? 0;
    final effH = h > 0 ? h : _heightFromQualityLabel((raw['qualityLabel'] as String?) ?? '');
    if (effH < 144) return null;

    final normH = _normalizeTier(w, effH);
    final fps = (raw['fps'] as num?)?.toInt() ?? 30;
    final avgBr = (raw['averageBitrate'] as num?)?.toInt() ?? 0;
    final peakBr = (raw['bitrate'] as num?)?.toInt() ?? 0;
    final bitrate = avgBr > 0 ? avgBr : peakBr;
    final approxMs = int.tryParse((raw['approxDurationMs'] ?? '').toString()) ?? 0;
    var cl = int.tryParse((raw['contentLength'] ?? '').toString()) ?? -1;
    if (cl <= 0 && approxMs > 0 && bitrate > 0) {
      final effBr = avgBr > 0 ? avgBr : (peakBr * 0.72).round();
      cl = ((effBr * (approxMs / 1000.0)) / 8.0).round();
    }
    final ql = ((raw['qualityLabel'] as String?) ?? '').toUpperCase();
    final colorInfo = raw['colorInfo'];
    final tc = colorInfo is Map ? ((colorInfo['transferCharacteristics'] as String?) ?? '').toUpperCase() : '';
    final hdr = ql.contains('HDR') || tc.contains('SMPTEST2084') || tc.contains('ARIB_STD_B67');

    return _YtVideoTrack(
      url: url,
      container: container,
      codecLabel: _videoCodecLabel(mime),
      height: normH,
      fps: fps,
      hdr: hdr,
      bitrate: bitrate,
      bytes: cl,
      progressive: progressive,
      ua: ua,
      referer: referer,
      cookie: cookie,
    );
  }

  static _YtAudioTrack? _parseAudioFormat(
    Map raw, {
    required String ua,
    required String referer,
    String cookie = '',
  }) {
    final url = ((raw['url'] as String?) ?? '').trim();
    if (!url.startsWith('http')) return null;
    final mime = ((raw['mimeType'] as String?) ?? '').toLowerCase();
    if (!mime.startsWith('audio/')) return null;
    final container = mime.contains('mp4') ? 'mp4' : (mime.contains('webm') ? 'webm' : '');
    if (container.isEmpty) return null;

    final avgBr = (raw['averageBitrate'] as num?)?.toInt() ?? 0;
    final peakBr = (raw['bitrate'] as num?)?.toInt() ?? 0;
    final bitrate = avgBr > 0 ? avgBr : peakBr;
    final approxMs = int.tryParse((raw['approxDurationMs'] ?? '').toString()) ?? 0;
    var cl = int.tryParse((raw['contentLength'] ?? '').toString()) ?? -1;
    if (cl <= 0 && approxMs > 0 && bitrate > 0) {
      cl = ((bitrate * (approxMs / 1000.0)) / 8.0).round();
    }
    final track = raw['audioTrack'];
    var isDef = true;
    var displayName = '';
    var language = '';
    if (track is Map) {
      if (track['audioIsDefault'] == false) isDef = false;
      displayName = ((track['displayName'] as String?) ?? '').trim();
      final rawId = ((track['id'] as String?) ?? '').trim();
      if (rawId.isNotEmpty) {
        language = rawId.split('.').first.trim();
      }
      final dNameLow = displayName.toLowerCase();
      if (dNameLow.contains('descriptive') || dNameLow.contains('dubbed')) isDef = false;
    }

    return _YtAudioTrack(
      url: url,
      container: container,
      codecLabel: container == 'mp4' ? 'AAC' : 'Opus',
      bitrate: bitrate,
      bytes: cl,
      isDefault: isDef,
      displayName: displayName,
      language: language,
      ua: ua,
      referer: referer,
      cookie: cookie,
    );
  }

  static List<MediaQualityChoice> _buildChoices({
    required String pageUrl,
    required List<_YtVideoTrack> videoTracks,
    required List<_YtAudioTrack> audioTracks,
    List<MediaTrackOption> captionTracks = const [],
    required String hlsUrl,
    required String hlsUa,
    required String hlsReferer,
    required List<MediaQualityChoice> hlsChoices,
    required bool isLive,
  }) {
    final out = <MediaQualityChoice>[];

    List<MediaTrackOption> buildAudioOptions(String container) {
      final list = audioTracks.where((a) => a.container == container).toList();
      if (list.isEmpty) return const [];
      list.sort((a, b) {
        if (a.verified != b.verified) return a.verified ? -1 : 1;
        if (a.isDefault != b.isDefault) return a.isDefault ? -1 : 1;
        return b.bitrate.compareTo(a.bitrate);
      });
      final byKey = <String, _YtAudioTrack>{};
      for (final a in list) {
        final key = (a.displayName.isNotEmpty ? a.displayName : (a.language.isNotEmpty ? a.language : 'default')).toLowerCase();
        byKey.putIfAbsent(key, () => a);
      }
      final opts = <MediaTrackOption>[];
      for (final a in byKey.values) {
        final lbl = a.displayName.isNotEmpty
            ? a.displayName
            : (a.language.isNotEmpty ? a.language.toUpperCase() : 'Original');
        opts.add(MediaTrackOption(
          label: lbl,
          language: a.language,
          url: a.url,
          isDefault: a.isDefault,
        ));
      }
      return opts;
    }

    _YtAudioTrack? pickBestAudio(String container) {
      final list = audioTracks.where((a) => a.container == container).toList();
      if (list.isEmpty) return null;
      list.sort((a, b) {
        if (a.verified != b.verified) return a.verified ? -1 : 1;
        if (a.isDefault != b.isDefault) return a.isDefault ? -1 : 1;
        return b.bitrate.compareTo(a.bitrate);
      });
      return list.first;
    }

    final bestMp4Audio = pickBestAudio('mp4');
    final bestWebmAudio = pickBestAudio('webm');
    final mp4AudioOpts = buildAudioOptions('mp4');
    final webmAudioOpts = buildAudioOptions('webm');

    final byTier = <int, _YtVideoTrack>{};

    int scoreTrack(_YtVideoTrack t) {
      final canPair = t.progressive ||
          (t.container == 'mp4' && bestMp4Audio != null) ||
          (t.container == 'webm' && bestWebmAudio != null);
      if (!canPair) return -10000;
      var sc = 0;
      if (t.verified) sc += 500;
      if (t.container == 'mp4') sc += 300;
      if (t.codecLabel == 'H.264' && t.height <= 1080) sc += 250;
      if (t.codecLabel == 'AV1' && t.height >= 1440) sc += 180;
      if (t.codecLabel == 'VP9' && t.height >= 1440) sc += 160;
      if (!t.progressive && t.height >= 720) sc += 120;
      if (t.progressive && t.height <= 480) sc += 150;
      if (t.fps >= 50) sc += 45;
      if (t.hdr) sc += 20;
      sc += (t.bitrate ~/ 100000).clamp(0, 60);
      return sc;
    }

    for (final t in videoTracks) {
      final sc = scoreTrack(t);
      if (sc < 0) continue;
      final existing = byTier[t.height];
      if (existing == null || sc > scoreTrack(existing)) {
        byTier[t.height] = t;
      }
    }

    final sortedTiers = byTier.keys.toList()
      ..sort((a, b) {
        final aOk = DeviceCaps.supportsHeight(a);
        final bOk = DeviceCaps.supportsHeight(b);
        if (aOk != bOk) return aOk ? -1 : 1;
        return b.compareTo(a);
      });
    for (final tier in sortedTiers) {
      final v = byTier[tier]!;
      final pairedAud = v.progressive
          ? null
          : (v.container == 'webm' ? bestWebmAudio : bestMp4Audio);
      if (!v.progressive && pairedAud == null) continue;

      final hwSupported = DeviceCaps.supportsHeight(v.height);
      final baseRes = _tierLabel(v.height);
      final lblParts = <String>[
        baseRes,
        if (v.fps >= 50) '${v.fps}fps',
        if (v.hdr) 'HDR',
      ];
      final combinedBytes = (v.bytes > 0 && (pairedAud == null || pairedAud.bytes > 0))
          ? v.bytes + (pairedAud?.bytes ?? 0)
          : v.bytes;
      final containerTag = v.container == 'webm' ? 'WebM' : 'MP4';
      final detailParts = <String>[
        containerTag,
        if (v.codecLabel.isNotEmpty) v.codecLabel,
        if (combinedBytes > 0) formatBytes(combinedBytes),
        if (!hwSupported) 'Beyond device HW',
      ];

      out.add(MediaQualityChoice(
        label: lblParts.join(' '),
        detail: detailParts.join(' · '),
        url: v.url,
        audioUrl: pairedAud?.url ?? '',
        height: v.height,
        estBytes: combinedBytes,
        referer: v.referer,
        ua: v.ua,
        cookie: v.cookie,
        audioTracks: v.progressive ? const [] : (v.container == 'webm' ? webmAudioOpts : mp4AudioOpts),
        subtitleTracks: captionTracks,
      ));
    }

    if (hlsChoices.isNotEmpty && (isLive || out.isEmpty || !out.any((c) => c.height >= 720))) {
      final existingHeights = out.where((c) => !c.isAudioOnly).map((c) => c.height).toSet();
      for (final hc in hlsChoices) {
        if (hc.isAudioOnly || hc.height <= 0 || !existingHeights.contains(hc.height)) {
          out.add(hc);
        }
      }
      out.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
    } else if (hlsUrl.isNotEmpty && (isLive || out.isEmpty || !out.any((c) => c.height >= 720))) {
      out.insert(
        isLive ? 0 : out.length,
        MediaQualityChoice(
          label: isLive ? 'Live · HLS' : 'HD · HLS',
          detail: isLive ? 'YouTube Live stream (MP4)' : 'YouTube HLS (Auto MP4)',
          url: hlsUrl,
          height: 1080,
          isHls: true,
          referer: hlsReferer,
          ua: hlsUa,
        ),
      );
    }

    final mp4Audios = audioTracks.where((a) => a.container == 'mp4' && a.isDefault).toList()
      ..sort((a, b) {
        if (a.verified != b.verified) return a.verified ? -1 : 1;
        return b.bitrate.compareTo(a.bitrate);
      });
    final effMp4Audios = mp4Audios.isNotEmpty
        ? mp4Audios
        : (audioTracks.where((a) => a.container == 'mp4').toList()
          ..sort((a, b) {
            if (a.verified != b.verified) return a.verified ? -1 : 1;
            return b.bitrate.compareTo(a.bitrate);
          }));

    if (effMp4Audios.isNotEmpty) {
      final hi = effMp4Audios.first;
      out.add(MediaQualityChoice(
        label: 'M4A High',
        detail: [if (hi.bitrate > 0) '${(hi.bitrate / 1000).round()} kbps', if (hi.bytes > 0) formatBytes(hi.bytes)].join(' · '),
        url: hi.url,
        estBytes: hi.bytes,
        isAudioOnly: true,
        referer: hi.referer,
        ua: hi.ua,
        cookie: hi.cookie,
      ));
      if (effMp4Audios.length >= 2) {
        final lo = effMp4Audios.last;
        if (hi.bitrate - lo.bitrate >= 32000 && lo.url != hi.url) {
          out.add(MediaQualityChoice(
            label: 'M4A Saver',
            detail: [if (lo.bitrate > 0) '${(lo.bitrate / 1000).round()} kbps', if (lo.bytes > 0) formatBytes(lo.bytes)].join(' · '),
            url: lo.url,
            estBytes: lo.bytes,
            isAudioOnly: true,
            referer: lo.referer,
            ua: lo.ua,
            cookie: lo.cookie,
          ));
        }
      }
    } else if (bestWebmAudio != null) {
      out.add(MediaQualityChoice(
        label: 'Opus Audio',
        detail: [if (bestWebmAudio.bitrate > 0) '${(bestWebmAudio.bitrate / 1000).round()} kbps', if (bestWebmAudio.bytes > 0) formatBytes(bestWebmAudio.bytes)].join(' · '),
        url: bestWebmAudio.url,
        estBytes: bestWebmAudio.bytes,
        isAudioOnly: true,
        referer: bestWebmAudio.referer,
        ua: bestWebmAudio.ua,
        cookie: bestWebmAudio.cookie,
      ));
    }

    return out;
  }

  static int _heightFromQualityLabel(String q) {
    final m = RegExp(r'(\d{3,4})p', caseSensitive: false).firstMatch(q);
    return int.tryParse(m?.group(1) ?? '') ?? 0;
  }

  static int _normalizeTier(int width, int height) {
    final s = width > 0 ? (width < height ? width : height) : height;
    if (s >= 4000) return 4320;
    if (s >= 2000) return 2160;
    if (s >= 1380) return 1440;
    if (s >= 1000) return 1080;
    if (s >= 680) return 720;
    if (s >= 440) return 480;
    if (s >= 320) return 360;
    if (s >= 200) return 240;
    return 144;
  }

  static String _tierLabel(int h) {
    if (h >= 4320) return '8K';
    if (h >= 2160) return '4K';
    if (h >= 1440) return '2K';
    return '${h}p';
  }

  static String _videoCodecLabel(String mimeLower) {
    if (mimeLower.contains('av01')) return 'AV1';
    if (mimeLower.contains('vp09') || mimeLower.contains('vp9')) return 'VP9';
    if (mimeLower.contains('avc1') || mimeLower.contains('h264')) return 'H.264';
    if (mimeLower.contains('hev1') || mimeLower.contains('hvc1')) return 'HEVC';
    return '';
  }
}
