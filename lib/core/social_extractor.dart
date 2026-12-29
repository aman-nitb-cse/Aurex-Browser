import 'dart:async';
import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_prefs.dart';
import 'browser_models.dart';
import 'engines/host_policy.dart';
import 'engines/perf_tools.dart';
import 'engines/stream_downloader.dart';
import 'engines/video_page_engine.dart';
import 'extractors/universal_extractor.dart';
import 'extractors/youtube_extractor.dart';
import 'native_bridge.dart';

class SiteQualityPrefs {
  static const String _prefGlobal = 'defaultVideoQuality';
  static const String _prefSiteMap = 'siteVideoQualityMap_v1';
  static const List<int> presets = [0, 2160, 1440, 1080, 720, 480, 360];

  static final Map<String, int> _map = <String, int>{};
  static int defaultQuality = 0;
  static bool _loaded = false;

  static String hostKey(String? urlOrHost) => HostPolicy.extractHostFast(urlOrHost).replaceFirst('www.', '');

  static Future<void> load([SharedPreferences? sp]) async {
    if (_loaded) return;
    _loaded = true;
    final prefs = sp ?? await AurexPrefs.get();
    defaultQuality = prefs.getInt(_prefGlobal) ?? 0;
    final raw = prefs.getString(_prefSiteMap);
    if (raw != null && raw.isNotEmpty) {
      try {
        final decoded = jsonDecode(raw);
        if (decoded is Map) {
          decoded.forEach((k, v) {
            if (k is String && v is num && v >= 0) _map[k] = v.toInt();
          });
        }
      } catch (_) {}
    }
  }

  static int? getForSite(String? urlOrHost) {
    final k = hostKey(urlOrHost);
    return k.isEmpty ? null : _map[k];
  }

  static int effectiveHeight(String? urlOrHost) => getForSite(urlOrHost) ?? defaultQuality;

  static Future<void> setDefault(int height) async {
    defaultQuality = height < 0 ? 0 : height;
    final sp = await AurexPrefs.get();
    await sp.setInt(_prefGlobal, defaultQuality);
  }

  static Future<void> setForSite(String? urlOrHost, int? height) async {
    final k = hostKey(urlOrHost);
    if (k.isEmpty) return;
    if (height == null) {
      _map.remove(k);
    } else {
      _map[k] = height < 0 ? 0 : height;
    }
    final sp = await AurexPrefs.get();
    await sp.setString(_prefSiteMap, jsonEncode(_map));
  }

  static String labelFor(int height) {
    if (height >= 2160) return '4K (2160p)';
    if (height >= 1440) return '2K (1440p)';
    if (height > 0) return '${height}p';
    return 'Auto (Best)';
  }
}

class ExtractedPageMedia {
  final String platform;
  final String title;
  final String author;
  final String thumbnailUrl;
  final int durationSec;
  final bool isLive;
  final bool isYouTube;
  final List<MediaQualityChoice> choices;
  final List<String> imageUrls;

  const ExtractedPageMedia({
    this.platform = '',
    this.title = '',
    this.author = '',
    this.thumbnailUrl = '',
    this.durationSec = 0,
    this.isLive = false,
    this.isYouTube = false,
    this.choices = const [],
    this.imageUrls = const [],
  });

  bool get hasPlayable => choices.isNotEmpty || imageUrls.isNotEmpty;
  static const empty = ExtractedPageMedia();
}

class _MediaCacheEntry {
  final int atMs;
  final ExtractedPageMedia data;
  const _MediaCacheEntry(this.atMs, this.data);
}

class SocialMediaExtractor {
  static const int _cacheTtlMs = 4 * 60 * 1000;
  static const int _maxCacheEntries = 24;
  static final Map<String, _MediaCacheEntry> _cache = <String, _MediaCacheEntry>{};
  static final Map<String, Future<ExtractedPageMedia>> _inFlight = <String, Future<ExtractedPageMedia>>{};

  static bool isYouTubeVideoUrl(String url) => YoutubeExtractor.isYouTubeUrl(url);
  static bool isSupportedVideoPage(String url) =>
      YoutubeExtractor.isYouTubeUrl(url) ||
      UniversalExtractor.isSupportedVideoItemUrl(url) ||
      VideoPageEngine.isItemUrl(url);

  static String _cacheKey(String url) {
    final ytId = YoutubeExtractor.extractVideoId(url);
    if (ytId != null) return 'yt:$ytId';
    return url.trim().split('#').first;
  }

  static ExtractedPageMedia? peekCached(String pageUrl) {
    final u = pageUrl.trim();
    if (!u.startsWith('http://') && !u.startsWith('https://')) return null;
    final key = _cacheKey(u);
    final hit = _cache[key];
    if (hit == null) return null;
    final age = DateTime.now().millisecondsSinceEpoch - hit.atMs;
    if (age >= _cacheTtlMs || !hit.data.hasPlayable) {
      _cache.remove(key);
      return null;
    }
    return hit.data;
  }

  static void invalidate(String pageUrl) {
    final key = _cacheKey(pageUrl);
    _cache.remove(key);
    _inFlight.remove(key);
  }

  static void trimCache({bool aggressive = false}) {
    if (aggressive) {
      _cache.clear();
      YoutubeExtractor.clearCache();
      UniversalExtractor.clearCache();
      return;
    }
    final now = DateTime.now().millisecondsSinceEpoch;
    _cache.removeWhere((_, v) => (now - v.atMs) >= _cacheTtlMs);
    while (_cache.length > 10) {
      _cache.remove(_cache.keys.first);
    }
  }

  static void prefetch(
    String pageUrl, {
    AurexWebViewController? webController,
    List<DetectedStream> sniffedStreams = const [],
    String ua = '',
  }) {
    if (AurexPerfTier.instance.low) return;
    final u = pageUrl.trim();
    if (!isSupportedVideoPage(u)) return;
    final key = _cacheKey(u);
    if (peekCached(u) != null || _inFlight.containsKey(key)) return;
    unawaited(
      extractRichForPage(
        u,
        webController: webController,
        sniffedStreams: sniffedStreams,
        ua: ua,
      ).catchError((_) => ExtractedPageMedia.empty),
    );
  }

  static Future<ExtractedPageMedia> extractRichForPage(
    String pageUrl, {
    AurexWebViewController? webController,
    List<DetectedStream> sniffedStreams = const [],
    String ua = '',
    bool forceRefresh = false,
  }) async {
    final u = pageUrl.trim();
    if (!u.startsWith('http://') && !u.startsWith('https://')) return ExtractedPageMedia.empty;

    final key = _cacheKey(u);
    if (!forceRefresh) {
      final hit = peekCached(u);
      if (hit != null) return hit;
      final running = _inFlight[key];
      if (running != null) return running;
    } else {
      _cache.remove(key);
    }

    final fut = _resolveUncached(
      u,
      webController: webController,
      sniffedStreams: sniffedStreams,
      ua: ua,
      forceRefresh: forceRefresh,
    );
    _inFlight[key] = fut;
    try {
      final result = await fut;
      final isDegradedYt = result.isYouTube &&
          !result.isLive &&
          !(result.choices.any((c) => !c.isAudioOnly && c.height >= 480) || result.choices.length > 1);
      if (result.hasPlayable && !isDegradedYt) {
        if (_cache.length >= _maxCacheEntries) _cache.remove(_cache.keys.first);
        _cache[key] = _MediaCacheEntry(DateTime.now().millisecondsSinceEpoch, result);
      }
      return result;
    } finally {
      if (identical(_inFlight[key], fut)) {
        _inFlight.remove(key);
      }
    }
  }

  static Future<ExtractedPageMedia> _resolveUncached(
    String u, {
    AurexWebViewController? webController,
    List<DetectedStream> sniffedStreams = const [],
    String ua = '',
    bool forceRefresh = false,
  }) async {
    if (YoutubeExtractor.isYouTubeUrl(u)) {
      final yt = await YoutubeExtractor.extract(
        u,
        webController: webController,
        sniffedStreams: sniffedStreams,
        forceRefresh: forceRefresh,
      );
      if (yt != null && yt.choices.isNotEmpty) {
        return ExtractedPageMedia(
          platform: 'YouTube',
          title: yt.title,
          author: yt.author,
          thumbnailUrl: yt.thumbnailUrl,
          durationSec: yt.durationSec,
          isLive: yt.isLive,
          isYouTube: true,
          choices: yt.choices,
        );
      }
      await CobaltPrefs.load();
      if (CobaltPrefs.endpoint.isNotEmpty) {
        final cob = await UniversalExtractor.extractViaCobalt(
          u,
          platform: 'YouTube',
          ua: ua.isNotEmpty ? ua : 'Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36',
        );
        if (!cob.isEmpty) {
          return ExtractedPageMedia(
            platform: 'YouTube',
            title: cob.title,
            author: cob.author,
            thumbnailUrl: cob.thumbnailUrl,
            durationSec: cob.durationSec,
            isYouTube: true,
            choices: cob.choices,
          );
        }
      }
      return const ExtractedPageMedia(platform: 'YouTube', isYouTube: true);
    }

    final canRescue = sniffedStreams.isEmpty &&
        webController == null &&
        !HostPolicy.isHandsOffHost(u);

    List<MediaQualityChoice> parseRescueStreams(
      Map<String, dynamic> res, {
      String platformLabel = '',
    }) {
      final out = <MediaQualityChoice>[];
      final rawList = (res['streams'] as List?)?.whereType<Map>().toList() ?? const [];
      final seen = <String>{};
      for (final rm in rawList) {
        final su = ((rm['url'] as String?) ?? '').trim();
        final kind = ((rm['kind'] as String?) ?? 'MP4').toUpperCase();
        if (!su.startsWith('http') || !seen.add('$kind|$su')) continue;
        final ref = ((rm['referer'] as String?) ?? u).trim();
        final org = ((rm['origin'] as String?) ?? '').trim();
        final sua = ((rm['ua'] as String?) ?? ua).trim();
        final ck = ((rm['cookie'] as String?) ?? '').trim();
        final inline = ((rm['inlinePlaylist'] as String?) ?? '').trim();
        final sz = (rm['sizeBytes'] as num?)?.toInt() ?? -1;
        if (kind == 'HLS' && inline.contains('#EXT-X-STREAM-INF')) {
          final parsed = HlsParser.inspectMaster(
            masterUrl: su,
            body: inline,
            referer: ref,
            origin: org,
            ua: sua,
            cookie: ck,
          );
          if (parsed.isNotEmpty) {
            out.addAll(parsed);
            continue;
          }
        }
        out.add(MediaQualityChoice(
          label: kind == 'AUDIO' ? 'M4A' : kind,
          detail: [if (platformLabel.isNotEmpty) platformLabel, '$kind stream'].join(' · '),
          url: su,
          estBytes: sz,
          isAudioOnly: kind == 'AUDIO',
          isHls: kind == 'HLS',
          isDash: kind == 'DASH',
          referer: ref,
          origin: org,
          ua: sua,
          cookie: ck,
          inlinePlaylist: inline,
        ));
      }
      return out;
    }

    // For generic streaming sites (not dedicated social APIs), race UniversalExtractor
    // and the hidden headless WebView rescue in parallel so whichever finds a playable
    // stream first wins immediately instead of waiting sequentially.
    if (canRescue && !UniversalExtractor.isSupportedVideoItemUrl(u)) {
      final winner = Completer<ExtractedPageMedia>();
      var pending = 2;
      ExtractedPageMedia? fallbackResult;

      void maybeCompleteEmpty() {
        pending--;
        if (pending <= 0 && !winner.isCompleted) {
          winner.complete(fallbackResult ?? ExtractedPageMedia.empty);
        }
      }

      unawaited(UniversalExtractor.extract(
        u,
        webController: webController,
        ua: ua,
        forceRefresh: forceRefresh,
      ).then((uni) {
        final mapped = ExtractedPageMedia(
          platform: uni.platform,
          title: uni.title,
          author: uni.author,
          thumbnailUrl: uni.thumbnailUrl,
          durationSec: uni.durationSec,
          choices: List<MediaQualityChoice>.from(uni.choices),
          imageUrls: uni.imageUrls,
        );
        if (mapped.choices.any((c) => !c.isAudioOnly)) {
          if (!winner.isCompleted) winner.complete(mapped);
        } else {
          if (fallbackResult == null || mapped.hasPlayable) fallbackResult = mapped;
          maybeCompleteEmpty();
        }
      }).catchError((_) => maybeCompleteEmpty()));

      unawaited(NativeBridge.rescuePageStreams(u, timeoutMs: 6500, isYouTube: false).then((res) {
        final choices = parseRescueStreams(res);
        final rTitle = ((res['title'] as String?) ?? '').trim();
        final mapped = ExtractedPageMedia(
          title: rTitle,
          choices: choices,
        );
        if (choices.any((c) => !c.isAudioOnly)) {
          if (!winner.isCompleted) winner.complete(mapped);
        } else {
          if (fallbackResult == null && choices.isNotEmpty) fallbackResult = mapped;
          maybeCompleteEmpty();
        }
      }).catchError((_) => maybeCompleteEmpty()));

      return winner.future;
    }

    final uni = await UniversalExtractor.extract(u, webController: webController, ua: ua, forceRefresh: forceRefresh);
    var finalChoices = List<MediaQualityChoice>.from(uni.choices);
    var finalTitle = uni.title;

    if (finalChoices.isEmpty && canRescue) {
      try {
        final res = await NativeBridge.rescuePageStreams(u, timeoutMs: 6500, isYouTube: false);
        final rTitle = ((res['title'] as String?) ?? '').trim();
        if (rTitle.isNotEmpty && finalTitle.isEmpty) finalTitle = rTitle;
        finalChoices.addAll(parseRescueStreams(res, platformLabel: uni.platform));
      } catch (_) {}
    }

    return ExtractedPageMedia(
      platform: uni.platform,
      title: finalTitle,
      author: uni.author,
      thumbnailUrl: uni.thumbnailUrl,
      durationSec: uni.durationSec,
      choices: finalChoices,
      imageUrls: uni.imageUrls,
    );
  }

  static Future<List<MediaQualityChoice>> extractForPage(
    String pageUrl, {
    AurexWebViewController? webController,
    String ua = '',
    bool forceRefresh = false,
  }) async {
    final res = await extractRichForPage(pageUrl, webController: webController, ua: ua, forceRefresh: forceRefresh);
    return res.choices;
  }
}
