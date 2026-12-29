import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import '../browser_models.dart';
import '../rust_core_ffi.dart';
import 'chunk_scheduler.dart';
import 'fast_transport.dart';
import 'host_policy.dart';
import 'media_url_utils.dart';
import 'perf_tools.dart';

class StreamSegment {
  final String url;
  final int? byteStart;
  final int? byteEnd;
  final String? keyUri;
  final Uint8List? iv;
  final int sequence;

  const StreamSegment({
    required this.url,
    this.byteStart,
    this.byteEnd,
    this.keyUri,
    this.iv,
    this.sequence = 0,
  });

  String? get rangeHeader =>
      (byteStart != null && byteEnd != null && byteEnd! >= byteStart!)
          ? 'bytes=$byteStart-$byteEnd'
          : null;
}

class ParsedMediaTrack {
  final String? initUrl;
  final int? initByteStart;
  final int? initByteEnd;
  final List<StreamSegment> segments;
  final bool isLive;
  final bool isFmp4;
  final bool isWebm;
  final bool hasDiscontinuity;

  const ParsedMediaTrack({
    this.initUrl,
    this.initByteStart,
    this.initByteEnd,
    required this.segments,
    this.isLive = false,
    this.isFmp4 = false,
    this.isWebm = false,
    this.hasDiscontinuity = false,
  });

  String? get initRangeHeader =>
      (initByteStart != null && initByteEnd != null && initByteEnd! >= initByteStart!)
          ? 'bytes=$initByteStart-$initByteEnd'
          : null;
}

class _HlsAudioRendition {
  final String groupId;
  final String url;
  final String name;
  final String language;
  final bool isDefault;
  const _HlsAudioRendition({
    required this.groupId,
    required this.url,
    required this.name,
    this.language = '',
    required this.isDefault,
  });

  MediaTrackOption toOption() => MediaTrackOption(
        label: name.isNotEmpty ? name : (language.isNotEmpty ? language.toUpperCase() : 'Audio'),
        language: language,
        url: url,
        isDefault: isDefault,
      );
}

class HlsParser {
  static final RegExp _attrRe = RegExp(r'([A-Z0-9-]+)=("([^"]*)"|[^,]*)');

  static Map<String, String> _parseAttrs(String raw) {
    final map = <String, String>{};
    for (final m in _attrRe.allMatches(raw)) {
      final k = (m.group(1) ?? '').toUpperCase();
      final v = m.group(3) ?? m.group(2) ?? '';
      if (k.isNotEmpty) map[k] = v.trim();
    }
    return map;
  }

  static ({int len, int? offset})? _parseByteRange(String raw) {
    final clean = raw.replaceAll('"', '').trim();
    final parts = clean.split('@');
    final len = int.tryParse(parts[0].trim());
    if (len == null || len <= 0) return null;
    final off = parts.length > 1 ? int.tryParse(parts[1].trim()) : null;
    return (len: len, offset: off);
  }

  static Uint8List? _hexToBytes16(String hex) {
    final clean = hex.toLowerCase().replaceFirst('0x', '').padLeft(32, '0');
    if (clean.length < 32) return null;
    final out = Uint8List(16);
    for (var i = 0; i < 16; i++) {
      out[i] = int.tryParse(clean.substring(i * 2, i * 2 + 2), radix: 16) ?? 0;
    }
    return out;
  }

  static Uint8List seqToIv16(int seq) {
    final out = Uint8List(16);
    var v = seq;
    for (var i = 15; i >= 8; i--) {
      out[i] = v & 0xFF;
      v >>= 8;
    }
    return out;
  }

  static bool isMasterPlaylist(String body) => body.contains('#EXT-X-STREAM-INF');

  static double parseMediaDurationSec(String body) {
    if (!body.contains('#EXTINF:')) return 0;
    var total = 0.0;
    for (final m in RegExp(r'#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)').allMatches(body)) {
      total += double.tryParse(m.group(1) ?? '') ?? 0.0;
    }
    return total;
  }

  static String _codecLabel(String codecs) {
    final low = codecs.toLowerCase();
    if (low.contains('av01')) return 'AV1';
    if (low.contains('hev1') || low.contains('hvc1')) return 'HEVC';
    if (low.contains('vp09') || low.contains('vp9')) return 'VP9';
    if (low.contains('avc1') || low.contains('avc3')) return 'H.264';
    return '';
  }

  static List<MediaQualityChoice> inspectMaster({
    required String masterUrl,
    required String body,
    String referer = '',
    String origin = '',
    String ua = '',
    String cookie = '',
    double durationSec = 0,
  }) {
    if (!isMasterPlaylist(body)) return const [];
    final baseUri = Uri.parse(masterUrl);
    final lines = body.split(RegExp(r'\r?\n'));
    final audioByGroup = <String, List<_HlsAudioRendition>>{};
    final allAudios = <_HlsAudioRendition>[];
    final subsByGroup = <String, List<MediaTrackOption>>{};
    final allSubs = <MediaTrackOption>[];

    for (final raw in lines) {
      final t = raw.trim();
      if (!t.startsWith('#EXT-X-MEDIA:')) continue;
      final attrs = _parseAttrs(t.substring('#EXT-X-MEDIA:'.length));
      final type = (attrs['TYPE'] ?? '').toUpperCase();
      final uriRaw = attrs['URI'] ?? '';
      if (uriRaw.isEmpty) continue;
      final url = baseUri.resolve(uriRaw).toString();
      final grp = attrs['GROUP-ID'] ?? '';
      final lang = attrs['LANGUAGE'] ?? '';
      final name = attrs['NAME'] ?? (lang.isNotEmpty ? lang.toUpperCase() : '');
      final isDef = (attrs['DEFAULT'] ?? '').toUpperCase() == 'YES' ||
          (attrs['AUTOSELECT'] ?? '').toUpperCase() == 'YES';

      if (type == 'AUDIO') {
        final rend = _HlsAudioRendition(
          groupId: grp,
          url: url,
          name: name.isNotEmpty ? name : 'Audio',
          language: lang,
          isDefault: isDef,
        );
        audioByGroup.putIfAbsent(grp, () => []).add(rend);
        allAudios.add(rend);
      } else if (type == 'SUBTITLES') {
        final subOpt = MediaTrackOption(
          label: name.isNotEmpty ? name : 'Subtitles',
          language: lang,
          url: url,
          isDefault: isDef,
        );
        subsByGroup.putIfAbsent(grp, () => []).add(subOpt);
        allSubs.add(subOpt);
      }
    }

    List<MediaTrackOption> audioOptionsForGroup(String? grp) {
      final list = (grp != null && grp.isNotEmpty) ? audioByGroup[grp] : null;
      final src = (list != null && list.isNotEmpty) ? list : allAudios;
      if (src.isEmpty) return const [];
      final seen = <String>{};
      final out = <MediaTrackOption>[];
      for (final r in src) {
        if (seen.add(r.url)) out.add(r.toOption());
      }
      return out;
    }

    List<MediaTrackOption> subOptionsForGroup(String? grp) {
      final list = (grp != null && grp.isNotEmpty) ? subsByGroup[grp] : null;
      final src = (list != null && list.isNotEmpty) ? list : allSubs;
      if (src.isEmpty) return const [];
      final seen = <String>{};
      final out = <MediaTrackOption>[];
      for (final s in src) {
        if (seen.add(s.url)) out.add(s);
      }
      return out;
    }

    String pickAudioForGroup(String? grp) {
      if (grp != null && grp.isNotEmpty) {
        final list = audioByGroup[grp];
        if (list != null && list.isNotEmpty) {
          final def = list.where((r) => r.isDefault).toList();
          return (def.isNotEmpty ? def.first : list.first).url;
        }
      }
      return '';
    }

    final byHeight = <int, ({int bw, bool preferH264, MediaQualityChoice choice})>{};
    for (var i = 0; i < lines.length; i++) {
      final l = lines[i].trim();
      if (!l.startsWith('#EXT-X-STREAM-INF:')) continue;
      final attrs = _parseAttrs(l.substring('#EXT-X-STREAM-INF:'.length));
      final avgBw = int.tryParse(attrs['AVERAGE-BANDWIDTH'] ?? '') ?? 0;
      final peakBw = int.tryParse(attrs['BANDWIDTH'] ?? '') ?? 0;
      final bw = avgBw > 0 ? avgBw : peakBw;

      final next = lines.skip(i + 1).firstWhere(
            (s) => s.trim().isNotEmpty && !s.trim().startsWith('#'),
            orElse: () => '',
          );
      if (next.isEmpty) continue;
      final variantUrl = baseUri.resolve(next.trim()).toString();

      final resStr = attrs['RESOLUTION'] ?? '';
      var h = 0;
      if (resStr.contains('x') || resStr.contains('X')) {
        final parts = resStr.toLowerCase().split('x');
        final w = int.tryParse(parts[0]) ?? 0;
        final rh = int.tryParse(parts[1]) ?? 0;
        h = (w > 0 && rh > 0) ? min(w, rh) : rh;
        if (h == 0 && w > 0) h = w;
      }
      if (h < 144) {
        final nameAttr = (attrs['NAME'] ?? '').toLowerCase();
        if (nameAttr.isNotEmpty) {
          final nm = RegExp(r'(2160|1440|1080|720|540|480|360|240|144)p?').firstMatch(nameAttr);
          if (nm != null) {
            h = int.tryParse(nm.group(1) ?? '') ?? 0;
          } else if (nameAttr.contains('4k') || nameAttr.contains('uhd')) {
            h = 2160;
          } else if (nameAttr.contains('2k') || nameAttr.contains('qhd')) {
            h = 1440;
          } else if (nameAttr.contains('fhd') || nameAttr.contains('full hd')) {
            h = 1080;
          } else if (RegExp(r'\bhd\b').hasMatch(nameAttr)) {
            h = 720;
          }
        }
      }
      if (h < 144) {
        h = inferHeightFromUrl(variantUrl);
      }
      if (h < 144 && bw > 0) {
        h = bw >= 12000000
            ? 2160
            : (bw >= 7500000
                ? 1440
                : (bw >= 3800000 ? 1080 : (bw >= 1800000 ? 720 : (bw >= 800000 ? 480 : 360))));
      }
      if (h < 144) continue;

      final sepAudio = pickAudioForGroup(attrs['AUDIO']);
      final audioOpts = sepAudio.isNotEmpty ? audioOptionsForGroup(attrs['AUDIO']) : const <MediaTrackOption>[];
      final subOpts = subOptionsForGroup(attrs['SUBTITLES']);
      final fps = double.tryParse(attrs['FRAME-RATE'] ?? '')?.round() ?? 30;
      final codec = _codecLabel(attrs['CODECS'] ?? '');
      final tierH = _normHeight(h);
      final baseLbl = tierH >= 2160 ? '4K' : (tierH >= 1440 ? '2K' : '${tierH}p');
      final lbl = fps >= 50 ? '$baseLbl ${fps}fps' : baseLbl;
      final effVidBw = avgBw > 0 ? avgBw : (bw > 0 ? (bw * 0.78).round() : 0);
      final effBw = effVidBw > 0 ? effVidBw + (sepAudio.isNotEmpty ? 128000 : 0) : 0;
      final estBytes = (effBw > 0 && durationSec > 0) ? ((effBw * durationSec) / 8.0).round() : -1;
      final detail = [
        if (estBytes > 0) '~${formatBytes(estBytes)}',
        if (codec.isNotEmpty) codec,
        if (bw > 0) '${(bw / 1000).round()} kbps',
        sepAudio.isNotEmpty ? 'HLS · Mux' : 'HLS',
      ].join(' · ');

      final isH264 = codec == 'H.264' || codec.isEmpty;
      final prev = byHeight[tierH];
      final shouldReplace = prev == null ||
          (isH264 && !prev.preferH264) ||
          (isH264 == prev.preferH264 && bw > prev.bw);
      if (shouldReplace) {
        byHeight[tierH] = (
          bw: bw,
          preferH264: isH264,
          choice: MediaQualityChoice(
            label: lbl,
            detail: detail,
            url: variantUrl,
            audioUrl: sepAudio,
            height: tierH,
            estBytes: estBytes,
            isHls: true,
            referer: referer,
            origin: origin,
            ua: ua,
            cookie: cookie,
            audioTracks: audioOpts,
            subtitleTracks: subOpts,
          ),
        );
      }
    }

    final sorted = byHeight.values.toList()..sort((a, b) => b.choice.height.compareTo(a.choice.height));
    final out = sorted.map((e) => e.choice).toList();

    if (allAudios.isNotEmpty) {
      final defA = allAudios.where((a) => a.isDefault).toList();
      final bestA = defA.isNotEmpty ? defA.first : allAudios.first;
      out.add(MediaQualityChoice(
        label: 'M4A',
        detail: '${bestA.name} · HLS Audio',
        url: bestA.url,
        isAudioOnly: true,
        isHls: true,
        referer: referer,
        origin: origin,
        ua: ua,
        cookie: cookie,
      ));
    } else if (out.isNotEmpty) {
      out.add(MediaQualityChoice(
        label: 'M4A',
        detail: 'Audio only · HLS',
        url: out.last.url,
        isAudioOnly: true,
        isHls: true,
        referer: referer,
        origin: origin,
        ua: ua,
        cookie: cookie,
      ));
    }
    return out;
  }

  static ({String videoUrl, String audioUrl}) pickBestVariant({
    required String masterUrl,
    required String body,
    required bool audioOnly,
  }) {
    final choices = inspectMaster(masterUrl: masterUrl, body: body);
    if (choices.isEmpty) return (videoUrl: masterUrl, audioUrl: '');
    if (audioOnly) {
      final aud = choices.where((c) => c.isAudioOnly).toList();
      if (aud.isNotEmpty) return (videoUrl: aud.first.url, audioUrl: '');
      return (videoUrl: choices.last.url, audioUrl: '');
    }
    final vids = choices.where((c) => !c.isAudioOnly).toList();
    if (vids.isNotEmpty) {
      return (videoUrl: vids.first.url, audioUrl: vids.first.audioUrl);
    }
    return (videoUrl: choices.first.url, audioUrl: '');
  }

  static ParsedMediaTrack parseMediaPlaylist({
    required String playlistUrl,
    required String body,
  }) {
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.hasHlsParserAcceleration) {
      final rawJson = ffi.hlsParseMediaJson(playlistUrl, body);
      if (rawJson != null && rawJson.isNotEmpty) {
        final decoded = jsonDecode(rawJson);
        if (decoded is Map<String, dynamic>) {
          final drm = decoded['drmMethod'] as String?;
          if (drm != null && drm.isNotEmpty) {
            throw Exception('DRM-protected HLS stream ($drm) cannot be downloaded');
          }
          final rawSegs = decoded['segments'];
          if (rawSegs is List) {
            final segs = <StreamSegment>[];
            for (final item in rawSegs) {
              if (item is List && item.length >= 6) {
                final ivHex = item[4] as String?;
                segs.add(StreamSegment(
                  url: item[0] as String,
                  byteStart: (item[1] as num?)?.toInt(),
                  byteEnd: (item[2] as num?)?.toInt(),
                  keyUri: item[3] as String?,
                  iv: (ivHex != null && ivHex.isNotEmpty) ? _hexToBytes16(ivHex) : null,
                  sequence: (item[5] as num?)?.toInt() ?? segs.length,
                ));
              }
            }
            return ParsedMediaTrack(
              initUrl: decoded['initUrl'] as String?,
              initByteStart: (decoded['initStart'] as num?)?.toInt(),
              initByteEnd: (decoded['initEnd'] as num?)?.toInt(),
              segments: segs,
              isLive: (decoded['isLive'] as bool?) ?? false,
              isFmp4: (decoded['isFmp4'] as bool?) ?? false,
              hasDiscontinuity: (decoded['hasDiscontinuity'] as bool?) ?? false,
            );
          }
        }
      }
    }
    final baseUri = Uri.parse(playlistUrl);
    final lines = body.split(RegExp(r'\r?\n'));

    String? initUrl;
    int? initStart;
    int? initEnd;
    String? curKeyUri;
    Uint8List? curIv;
    var mediaSeq = 0;
    var segIdx = 0;
    var nextByteOffset = 0;
    ({int len, int? offset})? pendingRange;
    var hasEndList = false;
    var hasDiscontinuity = false;
    final segs = <StreamSegment>[];

    for (final raw in lines) {
      final l = raw.trim();
      if (l.isEmpty) continue;
      if (l == '#EXT-X-ENDLIST') {
        hasEndList = true;
        continue;
      }
      if (l.startsWith('#EXT-X-MEDIA-SEQUENCE:')) {
        mediaSeq = int.tryParse(l.substring('#EXT-X-MEDIA-SEQUENCE:'.length).trim()) ?? 0;
        continue;
      }
      if (l.startsWith('#EXT-X-KEY:')) {
        final attrs = _parseAttrs(l.substring('#EXT-X-KEY:'.length));
        final method = (attrs['METHOD'] ?? 'NONE').toUpperCase();
        if (method == 'NONE') {
          curKeyUri = null;
          curIv = null;
        } else if (method == 'AES-128') {
          final uriRaw = attrs['URI'] ?? '';
          curKeyUri = uriRaw.isNotEmpty ? baseUri.resolve(uriRaw).toString() : null;
          final ivRaw = attrs['IV'] ?? '';
          curIv = ivRaw.isNotEmpty ? _hexToBytes16(ivRaw) : null;
        } else {
          throw Exception('DRM-protected HLS stream ($method) cannot be downloaded');
        }
        continue;
      }
      if (l.startsWith('#EXT-X-MAP:')) {
        final attrs = _parseAttrs(l.substring('#EXT-X-MAP:'.length));
        final uriRaw = attrs['URI'] ?? '';
        if (uriRaw.isNotEmpty) {
          initUrl = baseUri.resolve(uriRaw).toString();
          final brRaw = attrs['BYTERANGE'];
          if (brRaw != null && brRaw.isNotEmpty) {
            final br = _parseByteRange(brRaw);
            if (br != null) {
              initStart = br.offset ?? 0;
              initEnd = initStart + br.len - 1;
            }
          }
        }
        continue;
      }
      if (l.startsWith('#EXT-X-BYTERANGE:')) {
        pendingRange = _parseByteRange(l.substring('#EXT-X-BYTERANGE:'.length));
        continue;
      }
      if (l.startsWith('#')) continue;

      final url = baseUri.resolve(l).toString();
      int? bStart;
      int? bEnd;
      if (pendingRange != null) {
        final start = pendingRange.offset ?? nextByteOffset;
        bStart = start;
        bEnd = start + pendingRange.len - 1;
        nextByteOffset = bEnd + 1;
        pendingRange = null;
      }
      segs.add(StreamSegment(
        url: url,
        byteStart: bStart,
        byteEnd: bEnd,
        keyUri: curKeyUri,
        iv: curIv,
        sequence: mediaSeq + segIdx,
      ));
      segIdx++;
    }

    final isFmp4 = initUrl != null ||
        (segs.isNotEmpty && RegExp(r'\.(?:m4s|mp4|cmfv|cmfa)(?:\?|$)', caseSensitive: false).hasMatch(segs.first.url));
    return ParsedMediaTrack(
      initUrl: initUrl,
      initByteStart: initStart,
      initByteEnd: initEnd,
      segments: segs,
      isLive: !hasEndList && segs.isNotEmpty,
      isFmp4: isFmp4,
      hasDiscontinuity: hasDiscontinuity,
    );
  }

  static int _normHeight(int h) {
    if (h >= 2000) return 2160;
    if (h >= 1350) return 1440;
    if (h >= 1000) return 1080;
    if (h >= 680) return 720;
    if (h >= 450) return 480;
    if (h >= 320) return 360;
    if (h >= 220) return 240;
    return 144;
  }
}

class DashRepresentation {
  final String id;
  final bool isVideo;
  final bool isAudio;
  final String mimeType;
  final String codecs;
  final int width;
  final int height;
  final int bandwidth;
  final ParsedMediaTrack track;

  const DashRepresentation({
    required this.id,
    required this.isVideo,
    required this.isAudio,
    required this.mimeType,
    required this.codecs,
    required this.width,
    required this.height,
    required this.bandwidth,
    required this.track,
  });

  bool get isWebm => mimeType.toLowerCase().contains('webm') || codecs.toLowerCase().contains('vp9') || codecs.toLowerCase().contains('opus');
}

class ParsedDashManifest {
  final double durationSec;
  final bool hasDrm;
  final List<DashRepresentation> videos;
  final List<DashRepresentation> audios;

  const ParsedDashManifest({
    required this.durationSec,
    required this.hasDrm,
    required this.videos,
    required this.audios,
  });
}

class DashParser {
  static final RegExp _attrRe = RegExp(r'''([A-Za-z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')''');
  static final RegExp _numFmtRe = RegExp(r'\$Number(?:%0?(\d+)d)?\$');
  static final RegExp _timeFmtRe = RegExp(r'\$Time(?:%0?(\d+)d)?\$');

  static Map<String, String> _attrs(String tag) {
    final out = <String, String>{};
    for (final m in _attrRe.allMatches(tag)) {
      out[m.group(1)!] = _unescapeXml(m.group(2) ?? m.group(3) ?? '');
    }
    return out;
  }

  static String _unescapeXml(String s) => s
      .replaceAll('&amp;', '&')
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&apos;', "'");

  static double parseIsoDuration(String? raw) {
    if (raw == null || raw.isEmpty) return 0;
    final m = RegExp(r'PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?', caseSensitive: false).firstMatch(raw);
    if (m == null) return 0;
    final h = double.tryParse(m.group(1) ?? '0') ?? 0;
    final min = double.tryParse(m.group(2) ?? '0') ?? 0;
    final s = double.tryParse(m.group(3) ?? '0') ?? 0;
    return h * 3600 + min * 60 + s;
  }

  static String _firstTagBody(String xml, String tag) {
    final m = RegExp('<$tag\\b[^>]*>([\\s\\S]*?)</$tag>', caseSensitive: false).firstMatch(xml);
    return m != null ? _unescapeXml((m.group(1) ?? '').trim()) : '';
  }

  static String _resolveBase(String currentBase, String xmlBlock) {
    final b = _firstTagBody(xmlBlock, 'BaseURL');
    if (b.isEmpty) return currentBase;
    return Uri.parse(currentBase).resolve(b).toString();
  }

  static String _expandTemplate(
    String tmpl, {
    required String repId,
    required int bandwidth,
    int? number,
    int? time,
  }) {
    var out = tmpl
        .replaceAll(r'$RepresentationID$', repId)
        .replaceAll(r'$Bandwidth$', '$bandwidth');
    if (number != null) {
      out = out.replaceAllMapped(_numFmtRe, (m) {
        final pad = int.tryParse(m.group(1) ?? '') ?? 0;
        return pad > 0 ? number.toString().padLeft(pad, '0') : '$number';
      });
    }
    if (time != null) {
      out = out.replaceAllMapped(_timeFmtRe, (m) {
        final pad = int.tryParse(m.group(1) ?? '') ?? 0;
        return pad > 0 ? time.toString().padLeft(pad, '0') : '$time';
      });
    }
    return out.replaceAll(r'$$', r'$');
  }

  static ParsedDashManifest parseMpd({
    required String mpdUrl,
    required String xml,
  }) {
    final mpdOpen = RegExp(r'<MPD\b[^>]*>', caseSensitive: false).firstMatch(xml)?.group(0) ?? '';
    final mpdAttrs = _attrs(mpdOpen);
    var durSec = parseIsoDuration(mpdAttrs['mediaPresentationDuration']);
    final drmRe = RegExp(
      r'<ContentProtection\b[^>]*(?:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed|9a04f079-9840-4286-ab92-e65be0885f95|94ce86fb-07ff-4f43-adb8-93d2fa968ca2|cenc|cbcs|playready|widevine|fairplay)',
      caseSensitive: false,
    );
    final mpdHasDrm = drmRe.hasMatch(xml);

    var rootBase = mpdUrl;
    final prePeriod = xml.contains('<Period') ? xml.substring(0, xml.indexOf('<Period')) : xml;
    rootBase = _resolveBase(rootBase, prePeriod);

    final periodMatches = RegExp(r'<Period\b([^>]*)>([\s\S]*?)</Period>', caseSensitive: false).allMatches(xml).toList();
    final periods = periodMatches.isNotEmpty
        ? periodMatches.map((m) => (attrs: _attrs(m.group(1) ?? ''), body: m.group(2) ?? '')).toList()
        : [(attrs: <String, String>{}, body: xml)];

    final videos = <DashRepresentation>[];
    final audios = <DashRepresentation>[];
    final segTmplRe = RegExp(r'<SegmentTemplate\b([^>]*)(?:/>|>([\s\S]*?)</SegmentTemplate>)', caseSensitive: false);
    final segBaseRe = RegExp(r'<SegmentBase\b([^>]*)(?:/>|>([\s\S]*?)</SegmentBase>)', caseSensitive: false);

    Map<String, String> mergeAttrs(Map<String, String>? parent, Map<String, String>? child) {
      final merged = <String, String>{};
      if (parent != null) merged.addAll(parent);
      if (child != null) merged.addAll(child);
      return merged;
    }

    for (final period in periods) {
      final pDur = parseIsoDuration(period.attrs['duration']);
      final effDurSec = durSec > 0 ? durSec : pDur;
      if (durSec <= 0 && pDur > 0) durSec = pDur;
      final periodBody = period.body;
      final preAdapt = periodBody.contains('<AdaptationSet')
          ? periodBody.substring(0, periodBody.indexOf('<AdaptationSet'))
          : periodBody;
      final periodBase = _resolveBase(rootBase, preAdapt);
      final pSegTmpl = segTmplRe.firstMatch(preAdapt);

      final adaptRe = RegExp(r'<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>', caseSensitive: false);
      for (final am in adaptRe.allMatches(periodBody)) {
        final aAttrs = _attrs(am.group(1) ?? '');
        final aBody = am.group(2) ?? '';
        if (drmRe.hasMatch(aBody)) continue;

        final aMime = (aAttrs['mimeType'] ?? '').toLowerCase();
        final aType = (aAttrs['contentType'] ?? '').toLowerCase();
        final aPreRep = aBody.contains('<Representation')
            ? aBody.substring(0, aBody.indexOf('<Representation'))
            : aBody;
        final aBase = _resolveBase(periodBase, aPreRep);
        final aSegTmpl = segTmplRe.firstMatch(aPreRep);
        final aSegBase = segBaseRe.firstMatch(aPreRep);

        final repRe = RegExp(r'<Representation\b([^>]*)(?:/>|>([\s\S]*?)</Representation>)', caseSensitive: false);
        for (final rm in repRe.allMatches(aBody)) {
          final rAttrs = _attrs(rm.group(1) ?? '');
          final rBody = rm.group(2) ?? '';
          if (drmRe.hasMatch(rBody)) continue;

          final id = rAttrs['id'] ?? '${videos.length + audios.length}';
          final mime = (rAttrs['mimeType'] ?? aMime).toLowerCase();
          final codecs = rAttrs['codecs'] ?? aAttrs['codecs'] ?? '';
          final w = int.tryParse(rAttrs['width'] ?? aAttrs['width'] ?? '') ?? 0;
          var h = int.tryParse(rAttrs['height'] ?? aAttrs['height'] ?? '') ?? 0;
          final bw = int.tryParse(rAttrs['bandwidth'] ?? '') ?? 0;
          final isVideo = mime.startsWith('video/') ||
              aType == 'video' ||
              h >= 144 ||
              (mime.isEmpty && aType.isEmpty && RegExp(r'avc|hev|hvc|vp0?9|av01', caseSensitive: false).hasMatch(codecs));
          final isAudio = !isVideo &&
              (mime.startsWith('audio/') ||
                  aType == 'audio' ||
                  (mime.isEmpty && aType.isEmpty && RegExp(r'mp4a|opus|vorbis|ac-3|ec-3|flac', caseSensitive: false).hasMatch(codecs)));
          if (!isVideo && !isAudio) continue;

          final rBase = _resolveBase(aBase, rBody);
          final rSegTmpl = segTmplRe.firstMatch(rBody);
          final rSegList = RegExp(r'<SegmentList\b([^>]*)>([\s\S]*?)</SegmentList>', caseSensitive: false).firstMatch(rBody);
          final rSegBase = segBaseRe.firstMatch(rBody) ?? aSegBase;

          ParsedMediaTrack? track;
          final isWebm = mime.contains('webm') ||
              codecs.toLowerCase().contains('vp9') ||
              codecs.toLowerCase().contains('vp09') ||
              codecs.toLowerCase().contains('opus');

          final effTmpl = rSegTmpl ?? aSegTmpl ?? pSegTmpl;
          if (effTmpl != null) {
            final pAttrs = pSegTmpl != null ? _attrs(pSegTmpl.group(1) ?? '') : null;
            final aaAttrs = aSegTmpl != null ? _attrs(aSegTmpl.group(1) ?? '') : null;
            final rrAttrs = rSegTmpl != null ? _attrs(rSegTmpl.group(1) ?? '') : null;
            final tAttrs = mergeAttrs(mergeAttrs(pAttrs, aaAttrs), rrAttrs);
            final tBody = (rSegTmpl?.group(2) ?? '').isNotEmpty
                ? rSegTmpl!.group(2)!
                : ((aSegTmpl?.group(2) ?? '').isNotEmpty ? aSegTmpl!.group(2)! : (pSegTmpl?.group(2) ?? ''));
            final initTmpl = tAttrs['initialization'] ?? '';
            final mediaTmpl = tAttrs['media'] ?? '';
            final timescale = int.tryParse(tAttrs['timescale'] ?? '1') ?? 1;
            final segDur = int.tryParse(tAttrs['duration'] ?? '0') ?? 0;
            final startNum = int.tryParse(tAttrs['startNumber'] ?? '1') ?? 1;

            final initUrl = initTmpl.isNotEmpty
                ? Uri.parse(rBase).resolve(_expandTemplate(initTmpl, repId: id, bandwidth: bw)).toString()
                : null;

            final segs = <StreamSegment>[];
            final timelineMatch = RegExp(r'<SegmentTimeline\b[^>]*>([\s\S]*?)</SegmentTimeline>', caseSensitive: false).firstMatch(tBody);

            if (timelineMatch != null && mediaTmpl.isNotEmpty) {
              var curT = 0;
              var curN = startNum;
              for (final sm in RegExp(r'<S\b([^>]*)/?>', caseSensitive: false).allMatches(timelineMatch.group(1) ?? '')) {
                final sa = _attrs(sm.group(1) ?? '');
                if (sa.containsKey('t')) curT = int.tryParse(sa['t']!) ?? curT;
                final d = int.tryParse(sa['d'] ?? '0') ?? 0;
                if (d <= 0) continue;
                var r = int.tryParse(sa['r'] ?? '0') ?? 0;
                if (r < 0 && effDurSec > 0 && timescale > 0) {
                  final totalTicks = (effDurSec * timescale).round();
                  r = max(0, ((totalTicks - curT) ~/ d) - 1);
                }
                final repeatCount = r.clamp(0, 4000);
                for (var k = 0; k <= repeatCount; k++) {
                  final u = Uri.parse(rBase)
                      .resolve(_expandTemplate(mediaTmpl, repId: id, bandwidth: bw, number: curN, time: curT))
                      .toString();
                  segs.add(StreamSegment(url: u, sequence: curN));
                  curT += d;
                  curN++;
                  if (segs.length >= 4000) break;
                }
                if (segs.length >= 4000) break;
              }
            } else if (mediaTmpl.isNotEmpty && segDur > 0 && timescale > 0 && effDurSec > 0) {
              final totalSegs = ((effDurSec * timescale) / segDur).ceil().clamp(1, 4000);
              for (var k = 0; k < totalSegs; k++) {
                final num = startNum + k;
                final u = Uri.parse(rBase)
                    .resolve(_expandTemplate(mediaTmpl, repId: id, bandwidth: bw, number: num, time: k * segDur))
                    .toString();
                segs.add(StreamSegment(url: u, sequence: num));
              }
            }

            if (segs.isNotEmpty) {
              track = ParsedMediaTrack(initUrl: initUrl, segments: segs, isFmp4: !isWebm, isWebm: isWebm);
            }
          } else if (rSegList != null) {
            final slBody = rSegList.group(2) ?? '';
            final initTag = RegExp(r'<Initialization\b([^>]*)/?>', caseSensitive: false).firstMatch(slBody);
            final initSrc = initTag != null ? (_attrs(initTag.group(1) ?? '')['sourceURL'] ?? '') : '';
            final initUrl = initSrc.isNotEmpty ? Uri.parse(rBase).resolve(initSrc).toString() : null;
            final segs = <StreamSegment>[];
            var idx = 0;
            for (final sm in RegExp(r'<SegmentURL\b([^>]*)/?>', caseSensitive: false).allMatches(slBody)) {
              final ma = _attrs(sm.group(1) ?? '');
              final mediaSrc = ma['media'] ?? '';
              if (mediaSrc.isEmpty) continue;
              int? bStart;
              int? bEnd;
              final mr = ma['mediaRange'] ?? '';
              if (mr.contains('-')) {
                final p = mr.split('-');
                bStart = int.tryParse(p[0]);
                bEnd = int.tryParse(p[1]);
              }
              segs.add(StreamSegment(
                url: Uri.parse(rBase).resolve(mediaSrc).toString(),
                byteStart: bStart,
                byteEnd: bEnd,
                sequence: idx++,
              ));
            }
            if (segs.isNotEmpty) {
              track = ParsedMediaTrack(initUrl: initUrl, segments: segs, isFmp4: !isWebm, isWebm: isWebm);
            }
          } else if ((rSegBase != null || rBase != mpdUrl) && rBase != mpdUrl && rBase.startsWith('http')) {
            track = ParsedMediaTrack(
              segments: [StreamSegment(url: rBase, sequence: 0)],
              isFmp4: !isWebm,
              isWebm: isWebm,
            );
          }

          if (track != null) {
            if (isVideo && h < 144) {
              h = inferHeightFromUrl(rBase);
              if (h < 144 && bw > 0) {
                h = bw >= 12000000
                    ? 2160
                    : (bw >= 7500000
                        ? 1440
                        : (bw >= 3800000 ? 1080 : (bw >= 1800000 ? 720 : (bw >= 800000 ? 480 : 360))));
              }
            }
            final rep = DashRepresentation(
              id: id,
              isVideo: isVideo,
              isAudio: isAudio,
              mimeType: mime,
              codecs: codecs,
              width: w,
              height: h,
              bandwidth: bw,
              track: track,
            );
            if (isVideo) {
              videos.add(rep);
            } else {
              audios.add(rep);
            }
          }
        }
      }
      if (videos.isNotEmpty || audios.isNotEmpty) break;
    }

    videos.sort((a, b) => b.height != a.height ? b.height.compareTo(a.height) : b.bandwidth.compareTo(a.bandwidth));
    audios.sort((a, b) => b.bandwidth.compareTo(a.bandwidth));
    return ParsedDashManifest(durationSec: durSec, hasDrm: mpdHasDrm && videos.isEmpty && audios.isEmpty, videos: videos, audios: audios);
  }

  static List<MediaQualityChoice> inspectMpd({
    required String mpdUrl,
    required String xml,
    String inlineXml = '',
    String referer = '',
    String origin = '',
    String ua = '',
    String cookie = '',
  }) {
    final parsed = parseMpd(mpdUrl: mpdUrl, xml: xml);
    if (parsed.hasDrm || (parsed.videos.isEmpty && parsed.audios.isEmpty)) return const [];

    DashRepresentation? pickAudioFor(bool wantWebm) {
      final matched = parsed.audios.where((a) => a.isWebm == wantWebm).toList();
      if (matched.isNotEmpty) return matched.first;
      return parsed.audios.isNotEmpty ? parsed.audios.first : null;
    }

    final byH = <int, DashRepresentation>{};
    for (final v in parsed.videos) {
      final h = HlsParser._normHeight(v.height > 0 ? v.height : 720);
      final prev = byH[h];
      if (prev == null || (h <= 1080 && prev.isWebm && !v.isWebm) || (prev.isWebm == v.isWebm && v.bandwidth > prev.bandwidth)) {
        byH[h] = v;
      }
    }

    final out = <MediaQualityChoice>[];
    final sortedH = byH.keys.toList()..sort((a, b) => b.compareTo(a));
    for (final h in sortedH) {
      final v = byH[h]!;
      final aud = pickAudioFor(v.isWebm);
      final totalBw = v.bandwidth + (aud?.bandwidth ?? 0);
      final est = (parsed.durationSec > 0 && totalBw > 0) ? ((totalBw / 8.0) * parsed.durationSec).round() : -1;
      final lbl = h >= 2160 ? '4K' : (h >= 1440 ? '2K' : '${h}p');
      final codec = HlsParser._codecLabel(v.codecs);
      final det = [
        if (est > 0) '~${formatBytes(est)}',
        if (codec.isNotEmpty) codec,
        if (v.bandwidth > 0) '${(v.bandwidth / 1000).round()} kbps',
        v.isWebm ? 'WebM DASH' : 'DASH',
      ].join(' · ');
      out.add(MediaQualityChoice(
        label: lbl,
        detail: det,
        url: mpdUrl,
        height: h,
        estBytes: est,
        isDash: true,
        dashVideoRepId: v.id,
        dashAudioRepId: aud?.id ?? '',
        inlinePlaylist: inlineXml,
        referer: referer,
        origin: origin,
        ua: ua,
        cookie: cookie,
      ));
    }

    if (parsed.audios.isNotEmpty) {
      final bestA = pickAudioFor(false) ?? parsed.audios.first;
      final estA = (parsed.durationSec > 0 && bestA.bandwidth > 0)
          ? ((bestA.bandwidth / 8.0) * parsed.durationSec).round()
          : -1;
      out.add(MediaQualityChoice(
        label: bestA.isWebm ? 'Opus' : 'M4A',
        detail: [
          if (estA > 0) '~${formatBytes(estA)}',
          if (bestA.bandwidth > 0) '${(bestA.bandwidth / 1000).round()} kbps',
          'DASH Audio',
        ].join(' · '),
        url: mpdUrl,
        estBytes: estA,
        isAudioOnly: true,
        isDash: true,
        dashAudioRepId: bestA.id,
        inlinePlaylist: inlineXml,
        referer: referer,
        origin: origin,
        ua: ua,
        cookie: cookie,
      ));
    }
    return out;
  }
}

class _SegCancelledException implements Exception {
  const _SegCancelledException();
}

class _InFlightSeg {
  final int index;
  final int startedAtMs;
  final void Function() abort;
  bool hedged = false;
  void Function()? hedgeAbort;

  _InFlightSeg({
    required this.index,
    required this.startedAtMs,
    required this.abort,
  });
}

class StreamSegmentRunner {
  static const int _disguisedScanBytes = 16384;

  static bool _isFmp4FourCc(Uint8List b, int off) {
    if (off < 0 || off + 8 > b.length) return false;
    final t0 = b[off + 4], t1 = b[off + 5], t2 = b[off + 6], t3 = b[off + 7];
    final isBox = (t0 == 0x66 && t1 == 0x74 && t2 == 0x79 && t3 == 0x70) ||
        (t0 == 0x73 && t1 == 0x74 && t2 == 0x79 && t3 == 0x70) ||
        (t0 == 0x6D && t1 == 0x6F && t2 == 0x6F && t3 == 0x66) ||
        (t0 == 0x73 && t1 == 0x69 && t2 == 0x64 && t3 == 0x78) ||
        (t0 == 0x6D && t1 == 0x6F && t2 == 0x6F && t3 == 0x76);
    if (!isBox) return false;
    final boxSize = (b[off] << 24) | (b[off + 1] << 16) | (b[off + 2] << 8) | b[off + 3];
    return boxSize >= 8 && boxSize <= (b.length - off);
  }

  static bool _looksLikeHtmlError(Uint8List b) {
    if (b.length < 15 || b.length > 65536) return false;
    var i = 0;
    while (i < b.length && i < 64 && (b[i] == 0x20 || b[i] == 0x09 || b[i] == 0x0A || b[i] == 0x0D)) {
      i++;
    }
    if (i + 6 >= b.length || b[i] != 0x3C) return false;
    final head = String.fromCharCodes(b.sublist(i, min(b.length, i + 20))).toLowerCase();
    return head.startsWith('<!doctype html') || head.startsWith('<html') || head.startsWith('<head') || head.startsWith('<error');
  }

  static Uint8List stripDisguisedHeader(Uint8List data, {required bool isFmp4}) =>
      _stripDisguisedHeader(data, isFmp4: isFmp4);

  static Uint8List _stripDisguisedHeader(Uint8List data, {required bool isFmp4}) {
    if (data.length < 16) return data;
    final rustOff = AurexRustCoreFfi.instance.dlStripMediaPrefixOffset(data, isFmp4: isFmp4);
    if (rustOff != null) {
      return (rustOff > 0 && rustOff < data.length) ? Uint8List.sublistView(data, rustOff) : data;
    }
    if (_isFmp4FourCc(data, 0)) return data;

    if (isFmp4) {
      final limit = min(data.length - 8, _disguisedScanBytes);
      for (var off = 1; off <= limit; off++) {
        if (_isFmp4FourCc(data, off)) {
          return Uint8List.sublistView(data, off);
        }
      }
      return data;
    }

    if (data.length < 188) return data;
    if (data[0] == 0x47 && (data.length < 189 || data[188] == 0x47)) return data;

    final lim3 = min(data.length - 377, _disguisedScanBytes);
    if (lim3 >= 1) {
      for (var off = 1; off <= lim3; off++) {
        if (data[off] == 0x47 && data[off + 188] == 0x47 && data[off + 376] == 0x47) {
          return Uint8List.sublistView(data, off);
        }
      }
    }
    final lim2 = min(data.length - 189, _disguisedScanBytes);
    if (lim2 >= 1) {
      for (var off = 1; off <= lim2; off++) {
        if (data[off] == 0x47 && data[off + 188] == 0x47) {
          return Uint8List.sublistView(data, off);
        }
      }
    }
    final fmp4Lim = min(data.length - 8, _disguisedScanBytes);
    for (var off = 1; off <= fmp4Lim; off++) {
      if (_isFmp4FourCc(data, off)) {
        return Uint8List.sublistView(data, off);
      }
    }
    return data;
  }

  static Future<void> downloadTrackToFile({
    required ParsedMediaTrack track,
    required Directory segDir,
    required String prefix,
    required String outFilePath,
    required http.Client Function() clientFactory,
    required Map<String, String> Function({String? range}) headersBuilder,
    required bool Function() isRunning,
    required void Function(int bytesJustRead) onBytes,
    required void Function() onSegmentDone,
    void Function(int index, int state)? onSegmentState,
    void Function(int delta)? onWorkerDelta,
    required Future<void> Function(int bytes, int workers) throttle,
    VoidCallback? onUrlExpired,
    int workerCount = 8,
  }) async {
    if (!await segDir.exists()) await segDir.create(recursive: true);
    final segs = track.segments;
    if (segs.isEmpty) return;

    if (track.initUrl != null && track.initUrl!.startsWith('http')) {
      FastDns.prewarm(track.initUrl!);
    }
    FastDns.prewarm(segs.first.url);

    final client = clientFactory();
    final rawKeyCache = <String, Uint8List>{};
    final keyInFlight = <String, Future<Uint8List>>{};

    Future<Uint8List> fetchKey(String uri) {
      final hit = rawKeyCache[uri];
      if (hit != null) return Future<Uint8List>.value(hit);
      final existing = keyInFlight[uri];
      if (existing != null) return existing;
      FastDns.prewarm(uri);
      final fut = () async {
        try {
          for (var attempt = 0; attempt < 3; attempt++) {
            if (!isRunning()) throw const _SegCancelledException();
            try {
              final r = await client
                  .get(Uri.parse(uri), headers: headersBuilder())
                  .timeout(const Duration(seconds: 15));
              if (ChunkScheduler.isLikelyExpiredUrlStatus(r.statusCode)) {
                onUrlExpired?.call();
                throw Exception('Stream key expired (HTTP ${r.statusCode})');
              }
              if (r.statusCode == 200 && r.bodyBytes.length == 16) {
                final raw = Uint8List.fromList(r.bodyBytes);
                rawKeyCache[uri] = raw;
                return raw;
              }
              if (attempt == 2) {
                throw Exception('Could not fetch stream decryption key (HTTP ${r.statusCode})');
              }
            } catch (e) {
              if (attempt == 2 || !isRunning()) rethrow;
            }
            if (!isRunning()) throw const _SegCancelledException();
            await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
          }
          throw Exception('Could not fetch stream decryption key');
        } finally {
          keyInFlight.remove(uri);
        }
      }();
      keyInFlight[uri] = fut;
      return fut;
    }

    Future<Uint8List> readBoundedInterruptible(
      http.StreamedResponse resp, {
      required void Function(void Function() cancelFn) registerCancel,
      void Function(int n)? onChunkBytes,
      int stallTimeoutMs = 9500,
    }) async {
      final cl = resp.contentLength ?? -1;
      if (cl > ChunkScheduler.maxSegmentBytes) {
        await resp.stream.drain<void>();
        throw Exception('Segment exceeds safety size limit');
      }
      final bb = BytesBuilder(copy: false);
      final done = Completer<Uint8List>();
      var finished = false;
      StreamSubscription<List<int>>? sub;
      Timer? stallTimer;

      void stopTimers() {
        stallTimer?.cancel();
        stallTimer = null;
      }

      void finishErr(Object err) {
        if (finished) return;
        finished = true;
        stopTimers();
        final s = sub;
        sub = null;
        if (s != null) unawaited(s.cancel().catchError((_) {}));
        if (!done.isCompleted) done.completeError(err);
      }

      void finishOk() {
        if (finished) return;
        finished = true;
        stopTimers();
        final s = sub;
        sub = null;
        if (s != null) unawaited(s.cancel().catchError((_) {}));
        if (!done.isCompleted) done.complete(bb.takeBytes());
      }

      void armStall() {
        stallTimer?.cancel();
        stallTimer = Timer(Duration(milliseconds: stallTimeoutMs), () {
          finishErr(TimeoutException('Segment read stalled', Duration(milliseconds: stallTimeoutMs)));
        });
      }

      registerCancel(() => finishErr(const _SegCancelledException()));
      armStall();

      sub = resp.stream.listen(
        (chunk) {
          if (finished) return;
          if (!isRunning()) {
            finishErr(const _SegCancelledException());
            return;
          }
          if (bb.length + chunk.length > ChunkScheduler.maxSegmentBytes) {
            finishErr(Exception('Segment exceeds safety size limit'));
            return;
          }
          armStall();
          bb.add(chunk);
          onChunkBytes?.call(chunk.length);
        },
        onDone: finishOk,
        onError: (Object e, StackTrace _) => finishErr(e),
        cancelOnError: true,
      );

      return done.future;
    }

    final firstKeyUri = segs.cast<StreamSegment?>().firstWhere((s) => s?.keyUri != null, orElse: () => null)?.keyUri;
    final Future<void> keyPrewarm = (firstKeyUri != null && firstKeyUri.startsWith('http'))
        ? fetchKey(firstKeyUri).then<void>((_) {}).catchError((_) {})
        : Future<void>.value();

    File? initFile;
    if (track.initUrl != null && track.initUrl!.startsWith('http')) {
      final candidate = File('${segDir.path}/${prefix}_init.part');
      if (await candidate.exists() && await candidate.length() > 0) {
        initFile = candidate;
      } else {
        for (var attempt = 0; attempt < 4; attempt++) {
          if (!isRunning()) return;
          try {
            final req = http.Request('GET', Uri.parse(track.initUrl!));
            req.headers.addAll(headersBuilder(range: track.initRangeHeader));
            final resp = await client.send(req).timeout(const Duration(seconds: 22));
            if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
              await resp.stream.drain<void>();
              onUrlExpired?.call();
              throw Exception('Link expired (HTTP ${resp.statusCode}) · tap Refresh link to resume');
            }
            if (resp.statusCode == 429 || resp.statusCode == 503) {
              final ra = resp.headers['retry-after'];
              await resp.stream.drain<void>();
              if (!isRunning()) return;
              await Future<void>.delayed(
                ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
              );
              continue;
            }
            if (resp.statusCode >= 200 && resp.statusCode < 300) {
              final rawBytes = await readBoundedInterruptible(
                resp,
                registerCancel: (_) {},
                stallTimeoutMs: 10000,
              );
              if (rawBytes.isNotEmpty && !_looksLikeHtmlError(rawBytes)) {
                final cleanInit = _stripDisguisedHeader(rawBytes, isFmp4: true);
                await candidate.writeAsBytes(cleanInit, flush: false);
                initFile = candidate;
                onBytes(cleanInit.length);
                break;
              }
            } else {
              await resp.stream.drain<void>();
            }
          } catch (e) {
            if (e is _SegCancelledException || !isRunning()) return;
            if (attempt == 3) rethrow;
          }
          if (!isRunning()) return;
          await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
        }
      }
    }

    await keyPrewarm;
    if (!isRunning()) return;

    final isHandsOff = HostPolicy.isHandsOffHost(segs.first.url);
    final isGoogleVideo = segs.first.url.toLowerCase().contains('googlevideo.com');
    final tier = ChunkScheduler.currentSpeedTier;
    var maxCap = isHandsOff
        ? 2
        : (isGoogleVideo
            ? (tier == NetSpeedTier.ultraSlow ? 4 : 6)
            : (AurexPerfTier.instance.low
                ? 8
                : (AurexPerfTier.instance.tier == AurexPerfTier.tierHigh ? 24 : 16)));
    if (!isHandsOff) {
      if (tier == NetSpeedTier.ultraSlow) {
        maxCap = min(maxCap, 4);
      } else if (tier == NetSpeedTier.slow) {
        maxCap = min(maxCap, 8);
      }
      if (ChunkScheduler.isDataSaverActive) {
        maxCap = min(maxCap, 3);
      }
      if (ChunkScheduler.isThermalOrPowerConstrained) {
        maxCap = max(2, (maxCap * 0.6).round());
      }
      maxCap = HostCdnProfiler.recommendedMaxWorkers(segs.first.url, maxCap);
    }
    final workers = min(workerCount.clamp(1, maxCap), max(1, segs.length));
    final defaultInit = isHandsOff
        ? min(workers, 2)
        : (isGoogleVideo
            ? min(workers, 4)
            : min(workers, tier == NetSpeedTier.ultraSlow ? 3 : (workers >= 16 ? 10 : 8)));
    final initWorkers = isHandsOff
        ? defaultInit
        : HostCdnProfiler.recommendedInitWorkers(segs.first.url, defaultInit, workers);
    final segTuner = AimdWorkerTuner(hardMax: workers, initial: initWorkers);
    var cursor = 0;
    var dropOrigin = false;
    var rateLimitHits = 0;
    Object? fatalErr;

    final completedSegs = <int>{};
    final failedIndices = <int>[];
    final inFlight = <int, _InFlightSeg>{};
    var rustSegFailures = 0;

    Future<Uint8List?> fetchSegmentBytes(
      StreamSegment seg,
      int idx, {
      required bool isHedge,
      bool skipRust = false,
      required bool Function() isAborted,
      required void Function(void Function() cancelFn) bindCancel,
    }) async {
      final maxAttempts = isHedge ? 2 : (isGoogleVideo ? 6 : 4);
      final canTryRustH2 = !skipRust &&
          !isHedge &&
          !isGoogleVideo &&
          rustSegFailures < 2 &&
          AurexRustCoreFfi.instance.hasHttpAcceleration;
      for (var attempt = 0; attempt < maxAttempts; attempt++) {
        if (!isRunning() || fatalErr != null || isAborted() || completedSegs.contains(idx)) return null;
        var reported = 0;
        try {
          final hdrs = Map<String, String>.from(headersBuilder(range: seg.rangeHeader));
          if (dropOrigin) hdrs.remove('Origin');
          final baseStallMs = ChunkScheduler.stallCutoffMs();
          if (canTryRustH2 && rustSegFailures < 2 && attempt == 0) {
            final rustRes = await AurexRustCoreFfi.instance.dlHttpFetchBytesAsync(
              seg.url,
              headers: hdrs,
              timeoutMs: baseStallMs.clamp(10000, 32000),
              maxBytes: ChunkScheduler.maxSegmentBytes,
            );
            if (isAborted() || completedSegs.contains(idx)) return null;
            final rBytes = rustRes.bytes;
            if (rustRes.statusCode >= 200 &&
                rustRes.statusCode < 300 &&
                rBytes != null &&
                rBytes.isNotEmpty &&
                !_looksLikeHtmlError(rBytes)) {
              rustSegFailures = 0;
              onBytes(rBytes.length);
              return rBytes;
            }
            rustSegFailures++;
          }
          final req = http.Request('GET', Uri.parse(seg.url));
          req.headers.addAll(hdrs);
          final resp = await client.send(req).timeout(
            Duration(milliseconds: isHedge ? min(baseStallMs, 9000) : (isGoogleVideo ? max(baseStallMs, 18000) : max(baseStallMs, 11000))),
          );
          if (isAborted() || completedSegs.contains(idx)) {
            unawaited(resp.stream.drain<void>().catchError((_) {}));
            return null;
          }
          if (resp.statusCode == 403 && !dropOrigin && hdrs.containsKey('Origin')) {
            await resp.stream.drain<void>();
            dropOrigin = true;
            continue;
          }
          if (ChunkScheduler.isLikelyExpiredUrlStatus(resp.statusCode)) {
            await resp.stream.drain<void>();
            if (!isHedge) {
              onUrlExpired?.call();
              fatalErr = Exception('Link expired (HTTP ${resp.statusCode}) · tap Refresh link to resume');
            }
            return null;
          }
          if (resp.statusCode == 429 || resp.statusCode == 503) {
            rateLimitHits++;
            segTuner.onRateLimited();
            final ra = resp.headers['retry-after'];
            await resp.stream.drain<void>();
            if (isHedge || !isRunning() || fatalErr != null || completedSegs.contains(idx)) return null;
            await Future<void>.delayed(
              ChunkScheduler.computeRetryDelay(attempt: attempt, statusCode: resp.statusCode, retryAfterHeader: ra),
            );
            continue;
          }
          if (resp.statusCode >= 200 && resp.statusCode < 300) {
            final data = await readBoundedInterruptible(
              resp,
              registerCancel: bindCancel,
              stallTimeoutMs: isHedge ? min(baseStallMs, 8500) : (isGoogleVideo ? max(baseStallMs, 20000) : baseStallMs),
              onChunkBytes: (n) {
                if (!isHedge) {
                  reported += n;
                  onBytes(n);
                }
              },
            );
            if (isAborted() || completedSegs.contains(idx)) {
              if (reported > 0) onBytes(-reported);
              return null;
            }
            if (data.isNotEmpty && !_looksLikeHtmlError(data)) {
              if (isHedge) onBytes(data.length);
              return data;
            }
            if (reported > 0) onBytes(-reported);
          } else {
            await resp.stream.drain<void>();
          }
        } catch (e) {
          if (reported > 0) onBytes(-reported);
          if (e is _SegCancelledException || isAborted() || completedSegs.contains(idx)) return null;
          if (!isHedge && attempt >= 1) {
            FastDns.rotateHostEdge(seg.url);
          }
        }
        if (attempt < maxAttempts - 1 && isRunning() && fatalErr == null && !isAborted() && !completedSegs.contains(idx)) {
          await Future<void>.delayed(ChunkScheduler.computeRetryDelay(attempt: attempt));
        }
      }
      return null;
    }

    Future<bool> finalizeSegment(StreamSegment seg, int idx, Uint8List rawBytes) async {
      Uint8List bytes = rawBytes;
      if (seg.keyUri != null && bytes.length >= 16 && bytes.length % 16 == 0) {
        try {
          final rawKey = await fetchKey(seg.keyUri!);
          final iv = seg.iv ?? HlsParser.seqToIv16(seg.sequence);
          final ffi = AurexRustCoreFfi.instance;
          if (!ffi.isAvailable) ffi.init();
          final rustDec = ffi.dlAes128CbcDecrypt(bytes, rawKey, iv);
          if (rustDec == null) {
            throw StateError('Native Rust AES-128-CBC decrypt failed');
          }
          bytes = rustDec;
        } catch (e) {
          if (!completedSegs.contains(idx)) fatalErr = e;
          return false;
        }
      }
      if (!completedSegs.add(idx)) return false;
      final partner = inFlight.remove(idx);
      partner?.abort();
      partner?.hedgeAbort?.call();

      bytes = _stripDisguisedHeader(bytes, isFmp4: track.isFmp4);
      final sf = File('${segDir.path}/${prefix}_${idx.toString().padLeft(5, '0')}.part');
      await sf.writeAsBytes(bytes, flush: false);
      segTuner.onHealthyTick();
      onSegmentState?.call(idx, 2);
      onSegmentDone();
      await throttle(bytes.length, workers);
      return true;
    }

    _InFlightSeg? pickHedgeCandidate() {
      final triggerMs = ChunkScheduler.streamHedgeTriggerMs();
      if (triggerMs == null || isHandsOff || isGoogleVideo || rateLimitHits >= 2 || inFlight.isEmpty) return null;
      final now = DateTime.now().millisecondsSinceEpoch;
      _InFlightSeg? oldest;
      for (final entry in inFlight.values) {
        if (entry.hedged || completedSegs.contains(entry.index)) continue;
        if ((now - entry.startedAtMs) >= triggerMs) {
          if (oldest == null || entry.startedAtMs < oldest.startedAtMs) {
            oldest = entry;
          }
        }
      }
      if (oldest != null) oldest.hedged = true;
      return oldest;
    }

    await Future.wait(List.generate(workers, (wId) async {
      if (wId > 0) {
        await Future<void>.delayed(Duration(milliseconds: min(wId * 14, 120)));
      }
      while (!segTuner.canRunWorker(wId) && isRunning() && fatalErr == null && cursor < segs.length) {
        await Future<void>.delayed(const Duration(milliseconds: 220));
      }
      if (!isRunning() || fatalErr != null) return;
      onWorkerDelta?.call(1);
      try {
        while (isRunning() && fatalErr == null) {
          if (!segTuner.canRunWorker(wId) && cursor < segs.length) {
            await Future<void>.delayed(const Duration(milliseconds: 280));
            continue;
          }
          if (cursor < segs.length) {
            final idx = cursor++;
            if (completedSegs.contains(idx)) continue;
            final seg = segs[idx];
            final sf = File('${segDir.path}/${prefix}_${idx.toString().padLeft(5, '0')}.part');
            if (await sf.exists() && await sf.length() > 0) {
              if (completedSegs.add(idx)) {
                final existingLen = await sf.length();
                if (existingLen > 0) onBytes(existingLen);
                onSegmentState?.call(idx, 2);
                onSegmentDone();
              }
              continue;
            }

            onSegmentState?.call(idx, 1);
            var primaryAborted = false;
            void Function()? cancelPrimary;
            final tracker = _InFlightSeg(
              index: idx,
              startedAtMs: DateTime.now().millisecondsSinceEpoch,
              abort: () {
                primaryAborted = true;
                cancelPrimary?.call();
              },
            );
            inFlight[idx] = tracker;
            try {
              // Single-shot Rust fast path: HTTP/2 fetch + AES-128 decrypt + SIMD strip + direct disk write
              // (zero Dart heap copies, zero UI isolate work).
              var triedRustSeg = false;
              if (!isGoogleVideo && rustSegFailures < 2 && AurexRustCoreFfi.instance.hasSegmentFileAcceleration) {
                Uint8List? rawKey;
                Uint8List? iv;
                if (seg.keyUri != null) {
                  try {
                    await fetchKey(seg.keyUri!);
                    rawKey = rawKeyCache[seg.keyUri!];
                    iv = seg.iv ?? HlsParser.seqToIv16(seg.sequence);
                  } catch (_) {}
                }
                if (seg.keyUri == null || (rawKey != null && iv != null)) {
                  triedRustSeg = true;
                  final hdrs = Map<String, String>.from(headersBuilder(range: seg.rangeHeader));
                  if (dropOrigin) hdrs.remove('Origin');
                  final fastRes = await AurexRustCoreFfi.instance.dlHttpFetchSegmentToFileAsync(
                    seg.url,
                    sf.path,
                    headers: hdrs,
                    key: rawKey,
                    iv: iv,
                    isFmp4: track.isFmp4,
                    timeoutMs: ChunkScheduler.stallCutoffMs().clamp(10000, 32000),
                    maxBytes: ChunkScheduler.maxSegmentBytes,
                  );
                  if (completedSegs.contains(idx)) continue;
                  if (!isRunning() || fatalErr != null) {
                    onSegmentState?.call(idx, 0);
                    return;
                  }
                  if (fastRes.statusCode >= 200 &&
                      fastRes.statusCode < 300 &&
                      fastRes.bytesWritten > 0) {
                    rustSegFailures = 0;
                    if (completedSegs.add(idx)) {
                      final partner = inFlight.remove(idx);
                      partner?.abort();
                      partner?.hedgeAbort?.call();
                      onBytes(fastRes.bytesWritten);
                      segTuner.onHealthyTick();
                      onSegmentState?.call(idx, 2);
                      onSegmentDone();
                      await throttle(fastRes.bytesWritten, workers);
                    }
                    continue;
                  }
                  rustSegFailures++;
                }
              }

              final data = await fetchSegmentBytes(
                seg,
                idx,
                isHedge: false,
                skipRust: triedRustSeg,
                isAborted: () => primaryAborted,
                bindCancel: (fn) {
                  cancelPrimary = fn;
                  if (primaryAborted) fn();
                },
              );
              if (completedSegs.contains(idx)) continue;
              if (!isRunning() || fatalErr != null) {
                onSegmentState?.call(idx, 0);
                return;
              }
              if (data == null) {
                onSegmentState?.call(idx, 0);
                if (!failedIndices.contains(idx)) failedIndices.add(idx);
                continue;
              }
              await finalizeSegment(seg, idx, data);
            } finally {
              if (identical(inFlight[idx], tracker)) {
                inFlight.remove(idx);
              }
            }
          } else {
            final cand = pickHedgeCandidate();
            if (cand != null) {
              final hIdx = cand.index;
              final seg = segs[hIdx];
              FastDns.rotateHostEdge(seg.url);
              var hedgeAborted = false;
              void Function()? cancelHedge;
              cand.hedgeAbort = () {
                hedgeAborted = true;
                cancelHedge?.call();
              };
              final data = await fetchSegmentBytes(
                seg,
                hIdx,
                isHedge: true,
                isAborted: () => hedgeAborted,
                bindCancel: (fn) {
                  cancelHedge = fn;
                  if (hedgeAborted) fn();
                },
              );
              if (data != null && !completedSegs.contains(hIdx) && isRunning() && fatalErr == null) {
                await finalizeSegment(seg, hIdx, data);
              }
            } else if (inFlight.isNotEmpty && workers > 1 && !isHandsOff && rateLimitHits < 2) {
              await Future<void>.delayed(const Duration(milliseconds: 220));
            } else {
              break;
            }
          }
        }
      } finally {
        onWorkerDelta?.call(-1);
      }
    }));

    for (final inf in inFlight.values) {
      inf.abort();
      inf.hedgeAbort?.call();
    }
    inFlight.clear();
    rawKeyCache.clear();
    keyInFlight.clear();

    if (!isRunning()) return;
    if (fatalErr == null && failedIndices.isNotEmpty) {
      final retryQueue = failedIndices.where((i) => !completedSegs.contains(i)).toList();
      if (retryQueue.isNotEmpty) {
        await Future<void>.delayed(Duration(milliseconds: isGoogleVideo ? 600 : 350));
        var rCursor = 0;
        final rWorkers = min(2, retryQueue.length);
        await Future.wait(List.generate(rWorkers, (_) async {
          while (isRunning() && fatalErr == null) {
            if (rCursor >= retryQueue.length) break;
            final idx = retryQueue[rCursor++];
            if (completedSegs.contains(idx)) continue;
            final seg = segs[idx];
            onSegmentState?.call(idx, 1);
            final data = await fetchSegmentBytes(
              seg,
              idx,
              isHedge: false,
              isAborted: () => false,
              bindCancel: (_) {},
            );
            if (!isRunning() || fatalErr != null) return;
            if (data == null) {
              onSegmentState?.call(idx, 0);
              fatalErr = Exception('Failed segment ${idx + 1}/${segs.length}');
              return;
            }
            await finalizeSegment(seg, idx, data);
          }
        }));
      }
    }
    if (!isRunning()) return;
    if (fatalErr != null) throw fatalErr!;
    HostCdnProfiler.recordOutcome(
      segs.first.url,
      bestWorkers: segTuner.bestObservedWorkers,
      rateLimitCeiling: rateLimitHits > 0 ? segTuner.ceiling : null,
    );

    final tmpOut = File('$outFilePath.merging');
    final partPaths = <String>[
      if (initFile != null) initFile.path,
      for (var i = 0; i < segs.length; i++) '${segDir.path}/${prefix}_${i.toString().padLeft(5, '0')}.part',
    ];
    final rustMergedBytes = await AurexRustCoreFfi.instance.dlConcatFilesAsync(
      partPaths,
      tmpOut.path,
      deleteParts: true,
    );
    if (rustMergedBytes <= 0) {
      final sink = tmpOut.openWrite(mode: FileMode.write);
      try {
        if (initFile != null && await initFile.exists()) {
          await sink.addStream(initFile.openRead());
          try {
            await initFile.delete();
          } catch (_) {}
        }
        for (var i = 0; i < segs.length; i++) {
          final sf = File('${segDir.path}/${prefix}_${i.toString().padLeft(5, '0')}.part');
          if (await sf.exists()) {
            await sink.addStream(sf.openRead());
            try {
              await sf.delete();
            } catch (_) {}
          }
        }
        await sink.flush();
      } catch (_) {
        await sink.close();
        try {
          if (await tmpOut.exists()) await tmpOut.delete();
        } catch (_) {}
        rethrow;
      }
      await sink.close();
    }
    if (!await tmpOut.exists() || await tmpOut.length() <= 0) {
      try {
        if (await tmpOut.exists()) await tmpOut.delete();
      } catch (_) {}
      throw Exception('Empty merged stream file');
    }
    final dst = File(outFilePath);
    if (await dst.exists()) await dst.delete();
    await tmpOut.rename(outFilePath);
  }
}
