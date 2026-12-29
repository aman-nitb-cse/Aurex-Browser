import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import '../aurex_prefs.dart';
import '../rust_core_ffi.dart';
import 'aurex_http.dart';
import 'host_policy.dart';
import 'json_isolate.dart';

class SubtitleCue {
  final int startMs;
  final int endMs;
  final String text;
  const SubtitleCue({required this.startMs, required this.endMs, required this.text});
}

class SubtitleOption {
  final String id;
  final String label;
  final String lang;
  final String url;
  final bool isAuto;
  final bool isLocal;

  const SubtitleOption({
    required this.id,
    required this.label,
    this.lang = '',
    this.url = '',
    this.isAuto = false,
    this.isLocal = false,
  });
}

class _YtTrackCacheEntry {
  final int atMs;
  final List<SubtitleOption> tracks;
  const _YtTrackCacheEntry(this.atMs, this.tracks);
}

/// Pure-Dart Subtitle / Caption Engine matching Kotlin `Subtitles.kt`:
///  - Local `.srt` / `.vtt` / `.ass` / `.ssa` sidecar discovery (`findLocalSidecars`) & parser (`parseFile`)
///  - YouTube InnerTube caption track & cue fetcher (`fetchYoutubeTracks`, `fetchYoutubeCues`) with 10m cache
///  - HLS subtitle media & segmented `.m3u8` subtitle playlist fetcher (`parseHlsSubtitles`, `fetchRemote`)
///  - WebVTT, SRT, YouTube `json3`, XML/TTML timedtext, and ASS/SSA parsers
///  - Active cue lookup with adjustable sync offset (`offsetMs`) & persistent style preferences
class SubtitleEngine {
  static final RegExp _subExtRe = RegExp(r'\.(?:vtt|webvtt|srt|ttml|dfxp|ass|ssa|sbv)(?:[?#]|$)', caseSensitive: false);
  static final RegExp _htmlTagRe = RegExp(r'<[^>]+>');
  static final RegExp _assTagRe = RegExp(r'\{\\[^}]*\}');
  static final RegExp _srtTimeRe = RegExp(
    r'(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})',
  );
  static final RegExp _vttShortTimeRe = RegExp(
    r'(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2})[.,](\d{1,3})',
  );
  static final RegExp _xmlTextRe = RegExp(
    r'<(?:text|p)\b([^>]*)>([\s\S]*?)</(?:text|p)>',
    caseSensitive: false,
  );
  static final RegExp _attrStartRe = RegExp(r'\b(?:start|begin)\s*=\s*"([^"]+)"', caseSensitive: false);
  static final RegExp _attrDurRe = RegExp(r'\bdur\s*=\s*"([^"]+)"', caseSensitive: false);
  static final RegExp _attrEndRe = RegExp(r'\bend\s*=\s*"([^"]+)"', caseSensitive: false);
  static final RegExp _hlsSubMediaRe = RegExp(r'^#EXT-X-MEDIA:.*TYPE=SUBTITLES.*$', caseSensitive: false, multiLine: true);
  static final RegExp _hlsAttrRe = RegExp(r'([A-Z0-9-]+)=("([^"]*)"|[^,]*)');

  static final Map<String, _YtTrackCacheEntry> _ytTrackCache = <String, _YtTrackCacheEntry>{};

  static const Map<String, String> _langNames = {
    'en': 'English', 'hi': 'Hindi', 'es': 'Spanish', 'fr': 'French', 'de': 'German',
    'ja': 'Japanese', 'ko': 'Korean', 'zh': 'Chinese', 'pt': 'Portuguese', 'ru': 'Russian',
    'ar': 'Arabic', 'it': 'Italian', 'tr': 'Turkish', 'ta': 'Tamil', 'te': 'Telugu',
    'bn': 'Bengali', 'mr': 'Marathi', 'ur': 'Urdu', 'id': 'Indonesian', 'vi': 'Vietnamese',
    'th': 'Thai', 'nl': 'Dutch', 'pl': 'Polish', 'uk': 'Ukrainian', 'sv': 'Swedish',
  };

  static bool isLikelySubtitleUrl(String? url) {
    final raw = (url ?? '').trim();
    if (raw.isEmpty) return false;
    final low = raw.toLowerCase();
    return _subExtRe.hasMatch(low) || low.contains('/api/timedtext') || low.contains('format=vtt') || low.contains('fmt=json3');
  }

  static String languageName(String? code, {String fallback = ''}) {
    final base = (code ?? '').trim().toLowerCase().replaceAll('_', '-').split('-').first;
    if (_langNames.containsKey(base)) return _langNames[base]!;
    if (fallback.trim().isNotEmpty) return fallback.trim();
    return base.isNotEmpty ? base.toUpperCase() : 'Captions';
  }

  static String labelFromUrl(String url, int index) {
    final uri = Uri.tryParse(url);
    final langParam = uri?.queryParameters['tlang'] ?? uri?.queryParameters['lang'];
    if (langParam != null && langParam.isNotEmpty) {
      final isAuto = uri?.queryParameters['kind'] == 'asr';
      final name = languageName(langParam);
      return isAuto ? '$name (Auto)' : name;
    }
    final seg = uri != null && uri.pathSegments.isNotEmpty ? uri.pathSegments.last : '';
    final clean = seg.replaceAll(RegExp(r'\.(?:vtt|srt|ttml|ass|ssa)$', caseSensitive: false), '').replaceAll('_', ' ');
    return clean.isNotEmpty && clean.length <= 28 ? clean : 'Subtitles ${index + 1}';
  }

  /// Auto-discovers `.srt`, `.vtt`, `.ass`, `.ssa` sidecar subtitle files next to a local video file.
  static Future<List<SubtitleOption>> findLocalSidecars(String videoPathOrUri) async {
    final raw = videoPathOrUri.trim();
    if (raw.isEmpty) return const [];
    String? path;
    if (raw.toLowerCase().startsWith('file://')) {
      path = Uri.tryParse(raw)?.toFilePath();
    } else if (raw.startsWith('/')) {
      path = raw;
    }
    if (path == null || path.isEmpty) return const [];
    final vidFile = File(path);
    final dir = vidFile.parent;
    if (!await dir.exists()) return const [];
    final fullName = vidFile.uri.pathSegments.isNotEmpty ? vidFile.uri.pathSegments.last : '';
    final dot = fullName.lastIndexOf('.');
    final base = dot > 0 ? fullName.substring(0, dot) : fullName;
    if (base.isEmpty) return const [];
    final baseLow = base.toLowerCase();
    const exts = {'srt', 'vtt', 'ass', 'ssa'};
    final matches = <File>[];
    try {
      await for (final ent in dir.list(followLinks: false)) {
        if (ent is! File) continue;
        final name = ent.uri.pathSegments.isNotEmpty ? ent.uri.pathSegments.last : '';
        final d = name.lastIndexOf('.');
        if (d <= 0 || d >= name.length - 1) continue;
        final ext = name.substring(d + 1).toLowerCase();
        if (!exts.contains(ext)) continue;
        final stem = name.substring(0, d).toLowerCase();
        if (stem == baseLow ||
            stem.startsWith('$baseLow.') ||
            stem.startsWith('${baseLow}_') ||
            stem.startsWith('$baseLow-')) {
          matches.add(ent);
        }
      }
    } catch (_) {
      return const [];
    }
    matches.sort((a, b) => a.path.toLowerCase().compareTo(b.path.toLowerCase()));
    final out = <SubtitleOption>[];
    for (var i = 0; i < matches.length; i++) {
      final f = matches[i];
      final name = f.uri.pathSegments.last;
      final d = name.lastIndexOf('.');
      final stem = name.substring(0, d);
      final ext = name.substring(d + 1).toUpperCase();
      final suffix = stem.length > base.length
          ? stem.substring(base.length).replaceFirst(RegExp(r'^[._-]+'), '')
          : '';
      final label = suffix.isEmpty ? 'Subtitles ($ext)' : languageName(suffix, fallback: suffix);
      out.add(SubtitleOption(
        id: 'local_sub_$i',
        label: label,
        lang: suffix.toLowerCase(),
        url: f.path,
        isLocal: true,
      ));
    }
    return out;
  }

  static Future<List<SubtitleCue>> parseFile(String filePath) async {
    try {
      final f = File(filePath);
      if (!await f.exists() || await f.length() > 4 * 1024 * 1024) return const [];
      final bytes = await f.readAsBytes();
      final text = utf8.decode(bytes, allowMalformed: true);
      final ffi = AurexRustCoreFfi.instance;
      if (ffi.hasSubtitleAcceleration) {
        final decoded = _decodeRustCues(await ffi.parseSubtitlesJsonAsync(text));
        if (decoded != null) return decoded;
      }
      return parse(text);
    } catch (_) {
      return const [];
    }
  }

  /// Fetches available YouTube caption tracks via InnerTube (10-minute LRU cache).
  static Future<List<SubtitleOption>> fetchYoutubeTracks(
    String? videoId, {
    bool forceRefresh = false,
  }) async {
    final vid = (videoId ?? '').trim();
    if (vid.length != 11) return const [];
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!forceRefresh) {
      final cached = _ytTrackCache[vid];
      if (cached != null && (now - cached.atMs) < 600000) return cached.tracks;
    }
    const clients = [
      ('ANDROID_VR', '1.60.19', 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip'),
      ('IOS', '20.10.4', 'com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)'),
      ('ANDROID', '20.10.38', 'com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip'),
      ('WEB', '2.20250301.00.00', 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36'),
    ];
    final endpoint = Uri.parse('https://www.youtube.com/youtubei/v1/player?prettyPrint=false');
    for (final c in clients) {
      try {
        final clientObj = <String, dynamic>{
          'clientName': c.$1,
          'clientVersion': c.$2,
          'hl': 'en',
          'gl': 'US',
          if (c.$1 == 'ANDROID' || c.$1 == 'ANDROID_VR') 'androidSdkVersion': 35,
        };
        final res = await AurexHttp.shared
            .post(
              endpoint,
              headers: {
                'User-Agent': c.$3,
                'Content-Type': 'application/json',
                'Origin': 'https://www.youtube.com',
                'Referer': 'https://www.youtube.com/watch?v=$vid',
              },
              body: jsonEncode({'videoId': vid, 'context': {'client': clientObj}}),
            )
            .timeout(const Duration(seconds: 6));
        if (res.statusCode != 200 || res.body.isEmpty) continue;
        final decoded = await decodeJsonAsync(res.body);
        if (decoded is! Map) continue;
        final caps = decoded['captions'];
        final renderer = caps is Map ? caps['playerCaptionsTracklistRenderer'] : null;
        final rawTracks = renderer is Map ? renderer['captionTracks'] : null;
        if (rawTracks is! List || rawTracks.isEmpty) continue;

        final out = <SubtitleOption>[];
        final seen = <String>{};
        for (var i = 0; i < rawTracks.length; i++) {
          final t = rawTracks[i];
          if (t is! Map) continue;
          final baseUrl = (t['baseUrl'] as String?)?.trim() ?? '';
          if (baseUrl.isEmpty) continue;
          final lang = (t['languageCode'] as String?)?.trim() ?? '';
          final vss = (t['vssId'] as String?) ?? '';
          final isAuto = (t['kind'] as String?) == 'asr' || vss.startsWith('a.');
          final key = '${lang.toLowerCase()}|${isAuto ? 1 : 0}';
          if (!seen.add(key)) continue;
          String name = '';
          final nameObj = t['name'];
          if (nameObj is Map) {
            if (nameObj['simpleText'] is String) {
              name = (nameObj['simpleText'] as String).trim();
            } else if (nameObj['runs'] is List && (nameObj['runs'] as List).isNotEmpty) {
              final first = (nameObj['runs'] as List).first;
              if (first is Map && first['text'] is String) name = (first['text'] as String).trim();
            }
          }
          if (name.isEmpty) name = languageName(lang);
          if (isAuto && !name.toLowerCase().contains('auto')) name = '$name (Auto)';
          final url = baseUrl.contains('fmt=')
              ? baseUrl
              : '$baseUrl${baseUrl.contains('?') ? '&' : '?'}fmt=json3';
          out.add(SubtitleOption(id: 'yt_$i', label: name, lang: lang, url: url, isAuto: isAuto));
        }
        if (out.isNotEmpty) {
          if (_ytTrackCache.length >= 32) _ytTrackCache.remove(_ytTrackCache.keys.first);
          _ytTrackCache[vid] = _YtTrackCacheEntry(now, out);
          return out;
        }
      } catch (_) {}
    }
    return const [];
  }

  static Future<List<SubtitleCue>> fetchYoutubeCues(
    String? videoId, {
    required String lang,
    bool isAuto = false,
  }) async {
    final tracks = await fetchYoutubeTracks(videoId);
    if (tracks.isEmpty) return const [];
    final wantBase = lang.toLowerCase().replaceAll('_', '-').split('-').first;
    SubtitleOption? pick;
    for (final t in tracks) {
      final tb = t.lang.toLowerCase().replaceAll('_', '-').split('-').first;
      if (tb == wantBase && t.isAuto == isAuto) {
        pick = t;
        break;
      }
    }
    pick ??= tracks.cast<SubtitleOption?>().firstWhere(
          (t) => t!.lang.toLowerCase().replaceAll('_', '-').split('-').first == wantBase,
          orElse: () => tracks.first,
        );
    if (pick == null || pick.url.isEmpty) return const [];
    return fetchRemote(pick.url, referer: 'https://www.youtube.com/watch?v=${videoId ?? ""}');
  }

  static Future<List<SubtitleOption>> parseHlsSubtitles(
    String masterUrl, {
    String ua = '',
    String referer = '',
    String cookie = '',
  }) async {
    final text = await _fetchText(masterUrl, ua: ua, referer: referer, cookie: cookie, maxBytes: 512 * 1024);
    if (text == null || !text.contains('#EXT-X-MEDIA:')) return const [];
    final base = Uri.tryParse(masterUrl);
    final out = <SubtitleOption>[];
    var idx = 0;
    for (final m in _hlsSubMediaRe.allMatches(text)) {
      final line = m.group(0) ?? '';
      final attrs = <String, String>{};
      for (final am in _hlsAttrRe.allMatches(line)) {
        attrs[am.group(1)!.toUpperCase()] = (am.group(3) ?? am.group(2) ?? '').trim();
      }
      final rawUri = attrs['URI'] ?? '';
      if (rawUri.isEmpty) continue;
      final absUrl = base != null ? base.resolve(rawUri).toString() : rawUri;
      final lang = attrs['LANGUAGE'] ?? '';
      final name = attrs['NAME'] ?? languageName(lang);
      out.add(SubtitleOption(id: 'hls_sub_${idx++}', label: name, lang: lang, url: absUrl));
    }
    return out;
  }

  static Future<List<SubtitleCue>> fetchRemote(
    String url, {
    String ua = '',
    String referer = '',
    String cookie = '',
  }) async {
    if (url.startsWith('/')) return parseFile(url);
    final text = await _fetchText(url, ua: ua, referer: referer, cookie: cookie);
    if (text == null || text.trim().isEmpty) return const [];
    if (text.trimLeft().startsWith('#EXTM3U')) {
      return _fetchHlsSubtitlePlaylist(url, text, ua: ua, referer: referer, cookie: cookie);
    }
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.hasSubtitleAcceleration) {
      final decoded = _decodeRustCues(await ffi.parseSubtitlesJsonAsync(text));
      if (decoded != null) return decoded;
    }
    return parse(text);
  }

  static Future<List<SubtitleCue>> _fetchHlsSubtitlePlaylist(
    String playlistUrl,
    String m3u8, {
    String ua = '',
    String referer = '',
    String cookie = '',
  }) async {
    final base = Uri.tryParse(playlistUrl);
    final segUrls = <String>[];
    for (final raw in const LineSplitter().convert(m3u8)) {
      final line = raw.trim();
      if (line.isEmpty || line.startsWith('#')) continue;
      segUrls.add(base != null ? base.resolve(line).toString() : line);
      if (segUrls.length >= 60) break;
    }
    final all = <SubtitleCue>[];
    for (final su in segUrls) {
      final segText = await _fetchText(su, ua: ua, referer: referer, cookie: cookie, maxBytes: 512 * 1024);
      if (segText != null && segText.isNotEmpty) {
        all.addAll(parse(segText));
      }
    }
    return _normalizeCues(all);
  }

  static Future<String?> _fetchText(
    String url, {
    String ua = '',
    String referer = '',
    String cookie = '',
    int maxBytes = 4 * 1024 * 1024,
  }) async {
    try {
      final allowCookie = cookie.isNotEmpty && !HostPolicy.isNoCookieReplayHost(url);
      final res = await AurexHttp.shared.get(
        Uri.parse(url),
        headers: {
          if (ua.isNotEmpty) 'User-Agent': ua,
          if (referer.isNotEmpty) 'Referer': referer,
          if (allowCookie) 'Cookie': cookie,
          'Accept': '*/*',
        },
      ).timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.bodyBytes.length > maxBytes) return null;
      return utf8.decode(res.bodyBytes, allowMalformed: true);
    } catch (_) {
      return null;
    }
  }

  static List<SubtitleCue>? _decodeRustCues(String? jsonStr) {
    if (jsonStr == null || jsonStr.isEmpty) return null;
    try {
      final decoded = jsonDecode(jsonStr);
      if (decoded is! List) return null;
      final out = <SubtitleCue>[];
      for (final item in decoded) {
        if (item is List && item.length >= 3) {
          final s = (item[0] as num?)?.toInt();
          final e = (item[1] as num?)?.toInt();
          final txt = item[2] as String?;
          if (s != null && e != null && txt != null && txt.isNotEmpty) {
            out.add(SubtitleCue(startMs: s, endMs: e, text: txt));
          }
        }
      }
      return out;
    } catch (_) {
      return null;
    }
  }

  static List<SubtitleCue> parse(String raw) {
    if (raw.trim().isEmpty) return const [];
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.hasSubtitleAcceleration) {
      final decoded = _decodeRustCues(ffi.parseSubtitlesJson(raw));
      if (decoded != null) return decoded;
    }
    final text = raw.replaceFirst('\uFEFF', '').replaceAll('\r\n', '\n').replaceAll('\r', '\n').trim();
    if (text.isEmpty) return const [];
    if (text.startsWith('{') && text.contains('"events"')) return _parseJson3(text);
    if (text.contains('<transcript') || text.contains('<timedtext') || text.contains('<tt ')) {
      return _parseXmlTimedText(text);
    }
    if (text.contains('[Events]') && text.contains('Dialogue:')) return _parseAss(text);

    final out = <SubtitleCue>[];
    final blocks = text.split(RegExp(r'\n{2,}'));
    for (final block in blocks) {
      final lines = block.split('\n').map((l) => l.trim()).where((l) => l.isNotEmpty).toList();
      if (lines.isEmpty) continue;
      if (lines.first.startsWith('WEBVTT') || lines.first.startsWith('NOTE') || lines.first.startsWith('STYLE')) {
        continue;
      }
      var timeIdx = -1;
      int? sMs;
      int? eMs;
      for (var i = 0; i < lines.length && i < 3; i++) {
        final l = lines[i];
        final m1 = _srtTimeRe.firstMatch(l);
        if (m1 != null) {
          sMs = _toMs(m1.group(1)!, m1.group(2)!, m1.group(3)!, m1.group(4)!);
          eMs = _toMs(m1.group(5)!, m1.group(6)!, m1.group(7)!, m1.group(8)!);
          timeIdx = i;
          break;
        }
        final m2 = _vttShortTimeRe.firstMatch(l);
        if (m2 != null) {
          sMs = _toMs('0', m2.group(1)!, m2.group(2)!, m2.group(3)!);
          eMs = _toMs('0', m2.group(4)!, m2.group(5)!, m2.group(6)!);
          timeIdx = i;
          break;
        }
      }
      if (timeIdx < 0 || sMs == null || eMs == null || eMs <= sMs) continue;
      final body = lines.sublist(timeIdx + 1).map(_cleanLine).where((s) => s.isNotEmpty).join('\n');
      if (body.isNotEmpty) out.add(SubtitleCue(startMs: sMs, endMs: eMs, text: body));
    }
    return _normalizeCues(out);
  }

  static List<SubtitleCue> _parseJson3(String jsonStr) {
    try {
      final decoded = jsonDecode(jsonStr);
      if (decoded is! Map) return const [];
      final events = decoded['events'];
      if (events is! List) return const [];
      final out = <SubtitleCue>[];
      for (final ev in events.whereType<Map>()) {
        final start = (ev['tStartMs'] as num?)?.toInt();
        final dur = (ev['dDurationMs'] as num?)?.toInt() ?? 2500;
        if (start == null || dur <= 0) continue;
        final segs = ev['segs'];
        if (segs is! List) continue;
        final rawText = segs.whereType<Map>().map((s) => (s['utf8'] as String?) ?? '').join();
        final clean = _cleanLine(rawText);
        if (clean.isNotEmpty) out.add(SubtitleCue(startMs: start, endMs: start + dur, text: clean));
      }
      return _normalizeCues(out);
    } catch (_) {
      return const [];
    }
  }

  static List<SubtitleCue> _parseXmlTimedText(String xml) {
    final out = <SubtitleCue>[];
    for (final m in _xmlTextRe.allMatches(xml)) {
      final attrs = m.group(1) ?? '';
      final inner = m.group(2) ?? '';
      final sm = _attrStartRe.firstMatch(attrs);
      if (sm == null) continue;
      final startMs = _parseTtmlClock(sm.group(1));
      if (startMs == null) continue;
      int? endMs;
      final em = _attrEndRe.firstMatch(attrs);
      if (em != null) {
        endMs = _parseTtmlClock(em.group(1));
      } else {
        final dm = _attrDurRe.firstMatch(attrs);
        final durMs = dm != null ? _parseTtmlClock(dm.group(1)) : null;
        if (durMs != null) endMs = startMs + durMs;
      }
      if (endMs == null || endMs <= startMs) endMs = startMs + 2500;
      final clean = _cleanLine(inner.replaceAll(RegExp(r'<br\s*/?>', caseSensitive: false), '\n'));
      if (clean.isNotEmpty) out.add(SubtitleCue(startMs: startMs, endMs: endMs, text: clean));
    }
    return _normalizeCues(out);
  }

  static int? _parseTtmlClock(String? raw) {
    if (raw == null || raw.isEmpty) return null;
    final s = raw.trim().replaceFirst('s', '');
    final sec = double.tryParse(s);
    if (sec != null) return (sec * 1000).round();
    final parts = s.split(':');
    if (parts.length == 3) {
      final h = int.tryParse(parts[0]) ?? 0;
      final m = int.tryParse(parts[1]) ?? 0;
      final secF = double.tryParse(parts[2]) ?? 0.0;
      return ((h * 3600 + m * 60) * 1000 + (secF * 1000).round());
    }
    return null;
  }

  static List<SubtitleCue> _parseAss(String raw) {
    final out = <SubtitleCue>[];
    for (final line in const LineSplitter().convert(raw)) {
      if (!line.startsWith('Dialogue:')) continue;
      final parts = line.substring(9).split(',');
      if (parts.length < 10) continue;
      final sMs = _parseTtmlClock(parts[1].trim());
      final eMs = _parseTtmlClock(parts[2].trim());
      if (sMs == null || eMs == null || eMs <= sMs) continue;
      final text = parts.sublist(9).join(',').replaceAll(r'\N', '\n').replaceAll(r'\n', '\n');
      final clean = _cleanLine(text);
      if (clean.isNotEmpty) out.add(SubtitleCue(startMs: sMs, endMs: eMs, text: clean));
    }
    return _normalizeCues(out);
  }

  static int _toMs(String h, String m, String s, String ms) {
    final hh = int.tryParse(h) ?? 0;
    final mm = int.tryParse(m) ?? 0;
    final ss = int.tryParse(s) ?? 0;
    final paddedMs = ms.padRight(3, '0').substring(0, 3);
    return (hh * 3600 + mm * 60 + ss) * 1000 + (int.tryParse(paddedMs) ?? 0);
  }

  static String _cleanLine(String line) => line
      .replaceAll(_assTagRe, '')
      .replaceAll(_htmlTagRe, '')
      .replaceAll('&amp;', '&')
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&#39;', "'")
      .replaceAll('&nbsp;', ' ')
      .trim();

  static List<SubtitleCue> _normalizeCues(List<SubtitleCue> input) {
    if (input.isEmpty) return const [];
    final list = List<SubtitleCue>.from(input)..sort((a, b) => a.startMs.compareTo(b.startMs));
    return list;
  }

  static List<String> activeLinesAt(List<SubtitleCue> cues, int positionMs, {int offsetMs = 0}) {
    if (cues.isEmpty) return const [];
    final t = positionMs - offsetMs;
    // O(log N) upper-bound binary search for first cue with startMs > t
    var lo = 0;
    var hi = cues.length;
    while (lo < hi) {
      final mid = (lo + hi) >> 1;
      if (cues[mid].startMs <= t) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    if (lo == 0) return const [];
    final startIdx = lo > 32 ? lo - 32 : 0;
    final lines = <String>[];
    for (var i = startIdx; i < lo; i++) {
      final c = cues[i];
      if (t >= c.startMs && t <= c.endMs) {
        for (final l in c.text.split('\n')) {
          if (l.trim().isNotEmpty) {
            lines.add(l);
            if (lines.length >= 3) return lines;
          }
        }
      }
    }
    return lines;
  }

  static String formatOffset(int ms) {
    if (ms == 0) return '0.00s';
    final sign = ms > 0 ? '+' : '';
    final sec = ms / 1000.0;
    final s = sec.toStringAsFixed(2);
    final trimmed = s.endsWith('0') && !s.endsWith('.00') ? s.substring(0, s.length - 1) : s;
    return '$sign${trimmed}s';
  }

  static double fontSizeSp(int idx) => switch (idx.clamp(0, 3)) {
        0 => 13.5,
        2 => 18.5,
        3 => 22.0,
        _ => 16.0,
      };

  static Color textColor(int idx) => switch (idx.clamp(0, 3)) {
        1 => const Color(0xFFFFE042),
        2 => const Color(0xFF7CE8FF),
        3 => const Color(0xFF5BF58B),
        _ => Colors.white,
      };

  static double bgAlpha(int idx) => switch (idx.clamp(0, 2)) {
        1 => 0.36,
        2 => 0.0,
        _ => 0.72,
      };

  static double bottomOffset(int posIdx, {required bool controlsVisible, required bool landscape}) {
    return switch (posIdx.clamp(0, 2)) {
      0 => controlsVisible ? 56.0 : 12.0,
      2 => controlsVisible ? (landscape ? 96.0 : 104.0) : (landscape ? 54.0 : 62.0),
      _ => controlsVisible ? 70.0 : 24.0,
    };
  }

  static Future<({int sizeIdx, int colorIdx, int bgIdx, int posIdx, bool bold})> loadStylePrefs() async {
    final sp = await AurexPrefs.get();
    return (
      sizeIdx: (sp.getInt('subSize') ?? 1).clamp(0, 3),
      colorIdx: (sp.getInt('subColor') ?? 0).clamp(0, 3),
      bgIdx: (sp.getInt('subBg') ?? 0).clamp(0, 2),
      posIdx: (sp.getInt('subPos') ?? 1).clamp(0, 2),
      bold: sp.getBool('subBold') ?? true,
    );
  }

  static Future<void> saveStylePrefs({
    int? sizeIdx,
    int? colorIdx,
    int? bgIdx,
    int? posIdx,
    bool? bold,
  }) async {
    final sp = await AurexPrefs.get();
    if (sizeIdx != null) await sp.setInt('subSize', sizeIdx.clamp(0, 3));
    if (colorIdx != null) await sp.setInt('subColor', colorIdx.clamp(0, 3));
    if (bgIdx != null) await sp.setInt('subBg', bgIdx.clamp(0, 2));
    if (posIdx != null) await sp.setInt('subPos', posIdx.clamp(0, 2));
    if (bold != null) await sp.setBool('subBold', bold);
  }
}
