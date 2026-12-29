import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';
import '../browser_models.dart';
import '../engines/aurex_http.dart';
import '../engines/host_policy.dart';
import '../engines/json_isolate.dart';
import '../engines/media_url_utils.dart';
import '../engines/smart_media_filter.dart';
import '../engines/stream_downloader.dart';
import '../native_bridge.dart';
import 'js_unpacker.dart';
import 'youtube_extractor.dart';

class UniversalExtractedMedia {
  final String platform;
  final String title;
  final String author;
  final String thumbnailUrl;
  final int durationSec;
  final List<MediaQualityChoice> choices;
  final List<String> imageUrls;

  const UniversalExtractedMedia({
    this.platform = '',
    this.title = '',
    this.author = '',
    this.thumbnailUrl = '',
    this.durationSec = 0,
    this.choices = const [],
    this.imageUrls = const [],
  });

  bool get isEmpty => choices.isEmpty && imageUrls.isEmpty;
  static const empty = UniversalExtractedMedia();
}

class CobaltPrefs {
  static const String _kEndpoint = 'cobalt_custom_endpoint_v1';
  static const String _kApiKey = 'cobalt_custom_apikey_v1';
  static String endpoint = '';
  static String apiKey = '';
  static bool _loaded = false;

  static Future<void> load([SharedPreferences? sp]) async {
    if (_loaded) return;
    _loaded = true;
    final prefs = sp ?? await AurexPrefs.get();
    endpoint = (prefs.getString(_kEndpoint) ?? '').trim();
    apiKey = (prefs.getString(_kApiKey) ?? '').trim();
  }

  static Future<void> save({required String url, String key = ''}) async {
    endpoint = url.trim().replaceFirst(RegExp(r'/+$'), '');
    apiKey = key.trim();
    _loaded = true;
    final sp = await AurexPrefs.get();
    await sp.setString(_kEndpoint, endpoint);
    await sp.setString(_kApiKey, apiKey);
  }
}

class _UniCacheEntry {
  final int atMs;
  final UniversalExtractedMedia data;
  const _UniCacheEntry(this.atMs, this.data);
}

class UniversalExtractor {
  static const String _defaultUa =
      'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36';
  static const int _cacheTtlMs = 3 * 60 * 1000;
  static const int _maxCacheEntries = 24;
  static final Map<String, _UniCacheEntry> _cache = <String, _UniCacheEntry>{};

  static final RegExp _metaVideoRe = RegExp(
    '<meta[^>]+(?:property|name)\\s*=\\s*["\'](?:og:video(?::secure_url|:url)?|twitter:player:stream|og:audio(?::secure_url|:url)?)["\'][^>]+content\\s*=\\s*["\']([^"\']+)["\']',
    caseSensitive: false,
  );
  static final RegExp _metaImageRe = RegExp(
    r'''<meta[^>]+(?:property|name)=["'](?:og:image(?::secure_url)?|twitter:image)["'][^>]+content=["']([^"']+)["']''',
    caseSensitive: false,
  );
  static final RegExp _metaTitleRe = RegExp(
    '<meta[^>]+(?:property|name)\\s*=\\s*["\'](?:og:title|twitter:title)["\'][^>]+content\\s*=\\s*["\']([^"\']+)["\']',
    caseSensitive: false,
  );
  static final RegExp _ldContentUrlRe = RegExp(
    r'"contentUrl"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
    caseSensitive: false,
  );
  static final RegExp _jsonMediaRe = RegExp(
    r'"(?:video_url|progressive_url|playable_url_quality_hd|playable_url|browser_native_hd_url|browser_native_sd_url|hls_url|manifest_url|stream_url|audio_url|file)"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
    caseSensitive: false,
  );
  static final RegExp _tagSrcRe = RegExp(
    r'''<(?:video|audio|source)[^>]+src\s*=\s*["']([^"']+)["']''',
    caseSensitive: false,
  );
  static final RegExp _directStreamRe = RegExp(
    r'''https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|webm|m4a|mp3|ogg|opus)(?:\?[^\s"'<>\\]*)?''',
    caseSensitive: false,
  );

  static void clearCache() => _cache.clear();

  static String detectPlatform(String url) {
    final h = HostPolicy.extractHostFast(url).replaceFirst(RegExp(r'^(?:www\.|m\.|old\.|mobile\.)'), '');
    if (h == 'reddit.com' || h.endsWith('.reddit.com') || h == 'redd.it' || h == 'v.redd.it') return 'Reddit';
    if (h == 'x.com' || h == 'twitter.com' || h.endsWith('.twitter.com') || h == 'fxtwitter.com' || h == 'vxtwitter.com') return 'X';
    if (h == 'instagram.com' || h == 'instagr.am') return 'Instagram';
    if (h == 'tiktok.com' || h.endsWith('.tiktok.com')) return 'TikTok';
    if (h == 'facebook.com' || h.endsWith('.facebook.com') || h == 'fb.watch' || h == 'fb.com') return 'Facebook';
    if (h == 'vimeo.com' || h.endsWith('.vimeo.com')) return 'Vimeo';
    if (h == 'dailymotion.com' || h.endsWith('.dailymotion.com') || h == 'dai.ly') return 'Dailymotion';
    if (h == 'pinterest.com' || h.endsWith('.pinterest.com') || h == 'pin.it') return 'Pinterest';
    if (h == 'bilibili.com' || h.endsWith('.bilibili.com') || h == 'b23.tv') return 'Bilibili';
    if (h == 'soundcloud.com' || h.endsWith('.soundcloud.com')) return 'SoundCloud';
    if (h == 'twitch.tv' || h.endsWith('.twitch.tv')) return 'Twitch';
    if (h == 'ok.ru' || h == 'odnoklassniki.ru') return 'OK.ru';
    if (h == 'streamable.com') return 'Streamable';
    if (h == 'rumble.com') return 'Rumble';
    if (h == 'odysee.com') return 'Odysee';
    if (h == 'kick.com') return 'Kick';
    if (h == 'threads.net' || h == 'threads.com') return 'Threads';
    if (h == 'bsky.app') return 'Bluesky';
    if (h == 'vk.com' || h == 'vkvideo.ru') return 'VK';
    if (h == 'wistia.com' || h.endsWith('.wistia.com') || h == 'wistia.net' || h.endsWith('.wistia.net')) return 'Wistia';
    if (h == 'loom.com' || h.endsWith('.loom.com')) return 'Loom';
    if (RegExp(r'/(?:videos/watch|w)/[A-Za-z0-9_-]{8,}').hasMatch(url)) return 'PeerTube';
    if (h == 'pornhub.com' || h.endsWith('.pornhub.com') || h == 'pornhub.org') return 'Tube';
    if (h == 'xvideos.com' || h.endsWith('.xvideos.com') || h == 'xnxx.com' || h.endsWith('.xnxx.com')) return 'Tube';
    if (h == 'xhamster.com' || h.endsWith('.xhamster.com') || h.startsWith('xhamster')) return 'Tube';
    if (h == 'spankbang.com' || h.endsWith('.spankbang.com') || h == 'eporner.com' || h == 'redtube.com' || h == 'youporn.com' || h == 'tube8.com' || h == 'hqporner.com' || h == 'txxx.com' || h == 'beeg.com' || h == 'youjizz.com' || h == 'tnaflix.com' || h == 'drtuber.com' || h == 'motherless.com') return 'Tube';
    if (h.contains('filemoon') || h.contains('streamwish') || h.contains('vidhide') || h.contains('lulustream') || h.contains('vidsrc') || h.contains('mixdrop') || h.contains('streamtape') || h.contains('dood') || h == 'voe.sx' || h.endsWith('.voe.sx')) return 'Embed';
    return '';
  }

  static bool isKnownMediaSite(String url) => detectPlatform(url).isNotEmpty;

  /// True only when [url] points to a specific video/post/media item page
  /// (never a bare homepage, feed, search, or browse landing page).
  static bool isSupportedVideoItemUrl(String url) {
    final platform = detectPlatform(url);
    if (platform.isEmpty) return false;
    final u = url.trim();
    final low = u.toLowerCase();
    switch (platform) {
      case 'Vimeo':
        return RegExp(r'vimeo\.com/(?:video/|channels/[^/]+/|groups/[^/]+/videos/)?\d{6,}', caseSensitive: false).hasMatch(u);
      case 'Dailymotion':
        return RegExp(r'(?:dailymotion\.com/video/|dai\.ly/)[A-Za-z0-9]+', caseSensitive: false).hasMatch(u);
      case 'Reddit':
        return low.contains('/comments/') ||
            RegExp(r'redd\.it/[a-z0-9]{5,}', caseSensitive: false).hasMatch(u) ||
            low.contains('v.redd.it/');
      case 'X':
        return RegExp(r'/status(?:es)?/\d{6,}', caseSensitive: false).hasMatch(u);
      case 'Instagram':
        return RegExp(r'/(?:reel|reels|p|tv)/[A-Za-z0-9_-]+', caseSensitive: false).hasMatch(u);
      case 'TikTok':
        return RegExp(r'/(?:video|photo)/\d+', caseSensitive: false).hasMatch(u) ||
            low.contains('vm.tiktok.com/') ||
            low.contains('vt.tiktok.com/');
      case 'Facebook':
        return low.contains('fb.watch/') ||
            RegExp(r'/(?:watch|reel|videos|share/v|share/r)/', caseSensitive: false).hasMatch(u) ||
            RegExp(r'/watch/?\?v=', caseSensitive: false).hasMatch(u);
      case 'Twitch':
        return RegExp(r'(?:clips\.twitch\.tv/|twitch\.tv/(?:videos/\d+|[^/]+/clip/))', caseSensitive: false).hasMatch(u);
      case 'Streamable':
        final m = RegExp(r'streamable\.com/(?:e/|o/|s/)?([A-Za-z0-9]{4,12})(?:$|[/?#])', caseSensitive: false).firstMatch(u);
        if (m == null) return false;
        const excluded = {'login', 'signup', 'pricing', 'about', 'terms', 'privacy', 'blog', 'contact', 'careers', 'features', 'tools'};
        return !excluded.contains(m.group(1)!.toLowerCase());
      case 'Rumble':
        return RegExp(r'rumble\.com/(?:v[a-z0-9]{4,}|embed/[a-z0-9]{4,})', caseSensitive: false).hasMatch(u);
      case 'Bilibili':
        return RegExp(r'(?:BV[0-9A-Za-z]{10}|/video/av\d+|b23\.tv/[A-Za-z0-9]+)').hasMatch(u);
      case 'Loom':
        return RegExp(r'loom\.com/(?:share|embed)/[a-f0-9]{16,}', caseSensitive: false).hasMatch(u);
      case 'Wistia':
        return RegExp(r'(?:wistia\.com/medias/|wistia\.net/embed/|wvideo=)[A-Za-z0-9]{6,}', caseSensitive: false).hasMatch(u);
      case 'Bluesky':
        return RegExp(r'bsky\.app/profile/[^/?#]+/post/[A-Za-z0-9]+', caseSensitive: false).hasMatch(u);
      case 'Kick':
        return RegExp(r'kick\.com/(?:video/[0-9a-f-]{16,}|[^/?#]+/clips/[A-Za-z0-9_-]+)|clip=[A-Za-z0-9_-]+', caseSensitive: false).hasMatch(u);
      case 'Pinterest':
        return RegExp(r'(?:pinterest\.[^/]+/pin/\d+|pin\.it/[A-Za-z0-9]+)', caseSensitive: false).hasMatch(u);
      case 'SoundCloud':
        final m = RegExp(r'soundcloud\.com/([^/?#]+)/([^/?#]+)', caseSensitive: false).firstMatch(u);
        if (m == null) return false;
        const excluded = {'discover', 'stream', 'search', 'you', 'stations', 'charts', 'upload', 'settings', 'people', 'pages', 'terms-of-use', 'mobile'};
        return !excluded.contains(m.group(1)!.toLowerCase());
      case 'OK.ru':
        return RegExp(r'/(?:video|videoembed)/\d+', caseSensitive: false).hasMatch(u);
      case 'VK':
        return RegExp(r'/(?:video|clip)-?\d+_\d+', caseSensitive: false).hasMatch(u);
      case 'Odysee':
        return RegExp(r'odysee\.com/@[^/?#]+/[^/?#]+', caseSensitive: false).hasMatch(u);
      case 'Threads':
        return RegExp(r'/post/[A-Za-z0-9_-]+', caseSensitive: false).hasMatch(u);
      case 'PeerTube':
        return RegExp(r'/(?:videos/watch|w)/[A-Za-z0-9_-]{8,}').hasMatch(u);
      case 'Embed':
        return RegExp(r'/(?:e|embed|v|d|f)/[A-Za-z0-9_-]{4,}', caseSensitive: false).hasMatch(u);
      case 'Tube':
        return false; // Handled specifically by VideoPageEngine.isItemUrl
      default:
        return false;
    }
  }

  static Future<UniversalExtractedMedia> extract(
    String pageUrl, {
    AurexWebViewController? webController,
    String ua = '',
    bool forceRefresh = false,
  }) async {
    final u = pageUrl.trim();
    if (!u.startsWith('http://') && !u.startsWith('https://')) return UniversalExtractedMedia.empty;

    final now = DateTime.now().millisecondsSinceEpoch;
    final cacheKey = u.split('#').first;
    if (!forceRefresh) {
      final hit = _cache[cacheKey];
      if (hit != null && (now - hit.atMs) < _cacheTtlMs && !hit.data.isEmpty) {
        return hit.data;
      }
    }

    final effUa = ua.isNotEmpty ? ua : _defaultUa;
    final platform = detectPlatform(u);
    UniversalExtractedMedia res = UniversalExtractedMedia.empty;

    switch (platform) {
      case 'Reddit':
        res = await _extractReddit(u, ua: effUa);
        break;
      case 'X':
        res = await _extractX(u, ua: effUa);
        break;
      case 'Vimeo':
        res = await _extractVimeo(u, ua: effUa);
        break;
      case 'Dailymotion':
        res = await _extractDailymotion(u, ua: effUa);
        break;
      case 'Wistia':
        res = await _extractWistia(u, ua: effUa);
        break;
      case 'Loom':
        res = await _extractLoom(u, ua: effUa);
        break;
      case 'PeerTube':
        res = await _extractPeerTube(u, ua: effUa);
        break;
      case 'TikTok':
        res = await _extractTikTok(u, webController: webController, ua: effUa);
        break;
      case 'Bilibili':
        res = await _extractBilibili(u, webController: webController, ua: effUa);
        break;
      case 'Instagram':
        if (webController != null) {
          res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
        }
        if (res.isEmpty) {
          res = await _extractInstagram(u, ua: effUa);
        }
        break;
      case 'Facebook':
        if (webController != null) {
          res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
        }
        if (res.isEmpty) {
          res = await _extractFacebook(u, ua: effUa);
        }
        break;
      case 'Streamable':
        res = await _extractStreamable(u, ua: effUa);
        break;
      case 'Twitch':
        res = await _extractTwitchClip(u, ua: effUa);
        if (res.isEmpty && webController != null) {
          res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
        }
        break;
      case 'Bluesky':
        res = await _extractBluesky(u, ua: effUa);
        break;
      case 'Rumble':
        res = await _extractRumble(u, ua: effUa);
        break;
      case 'Kick':
        res = await _extractKick(u, ua: effUa);
        break;
      case 'Pinterest':
        res = await _extractPinterest(u, ua: effUa);
        if (res.isEmpty && webController != null) {
          res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
        }
        break;
      case 'SoundCloud':
      case 'OK.ru':
      case 'Odysee':
      case 'Threads':
      case 'VK':
        if (webController != null) {
          res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
        }
        if (res.isEmpty && !HostPolicy.isNoCookieReplayHost(u)) {
          res = await _extractGenericHtml(u, platform: platform, ua: effUa);
        }
        break;
      default:
        break;
    }

    if (res.isEmpty && webController != null) {
      res = await _extractFromLiveWebView(u, webController, platform: platform, ua: effUa);
    }

    if (res.isEmpty && !HostPolicy.isNoCookieReplayHost(u)) {
      res = await _extractGenericHtml(u, platform: platform, ua: effUa);
    }

    if (res.isEmpty) {
      await CobaltPrefs.load();
      if (CobaltPrefs.endpoint.isNotEmpty) {
        res = await extractViaCobalt(u, platform: platform, ua: effUa);
      }
    }

    if (!res.isEmpty) {
      final filtered = res.choices
          .where((c) => !SmartMediaFilterEngine.isDecorativeOrIrrelevantUrl(c.url))
          .toList();
      if (filtered.length != res.choices.length) {
        res = UniversalExtractedMedia(
          platform: res.platform,
          title: res.title,
          author: res.author,
          thumbnailUrl: res.thumbnailUrl,
          durationSec: res.durationSec,
          choices: filtered,
        );
      }
    }
    if (!res.isEmpty) {
      if (_cache.length >= _maxCacheEntries) _cache.remove(_cache.keys.first);
      _cache[cacheKey] = _UniCacheEntry(now, res);
    }
    return res;
  }

  static Future<UniversalExtractedMedia> _extractReddit(String pageUrl, {required String ua}) async {
    try {
      var target = pageUrl.split('?').first.replaceFirst(RegExp(r'/+$'), '');
      if (target.contains('redd.it/') && !target.contains('/comments/')) {
        final headRes = await AurexHttp.shared.get(Uri.parse(pageUrl), headers: {'User-Agent': ua}).timeout(const Duration(seconds: 6));
        final redir = headRes.request?.url.toString() ?? '';
        if (redir.contains('/comments/')) {
          target = redir.split('?').first.replaceFirst(RegExp(r'/+$'), '');
        }
      }
      if (!target.contains('/comments/')) return UniversalExtractedMedia.empty;
      final jsonUrl = '$target.json?raw_json=1';
      final res = await AurexHttp.shared
          .get(Uri.parse(jsonUrl), headers: {'User-Agent': 'AurexBrowser/5.0 (Android)', 'Accept': 'application/json'})
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final decoded = await decodeJsonAsync(res.body);
      if (decoded is! List || decoded.isEmpty) return UniversalExtractedMedia.empty;
      final first = decoded.first;
      if (first is! Map) return UniversalExtractedMedia.empty;
      final children = ((first['data'] as Map?)?['children'] as List?) ?? const [];
      if (children.isEmpty || children.first is! Map) return UniversalExtractedMedia.empty;
      var post = Map<String, dynamic>.from(((children.first as Map)['data'] as Map?) ?? const {});
      final xposts = post['crosspost_parent_list'];
      if (xposts is List && xposts.isNotEmpty && xposts.first is Map) {
        post = Map<String, dynamic>.from(xposts.first as Map);
      }

      final title = ((post['title'] as String?) ?? '').trim();
      final author = ((post['author'] as String?) ?? '').trim();
      final choices = <MediaQualityChoice>[];
      final images = <String>[];

      final media = (post['secure_media'] ?? post['media']) as Map?;
      final rv = media?['reddit_video'] as Map?;
      if (rv != null) {
        final fallback = _cleanUrl((rv['fallback_url'] as String?) ?? '');
        final hls = _cleanUrl((rv['hls_url'] as String?) ?? '');
        final h = (rv['height'] as num?)?.toInt() ?? 720;
        final dur = (rv['duration'] as num?)?.toInt() ?? 0;

        String audioUrl = '';
        if (fallback.isNotEmpty && rv['has_audio'] != false) {
          audioUrl = await _probeRedditAudio(fallback, ua: ua);
        }
        if (fallback.isNotEmpty) {
          choices.add(MediaQualityChoice(
            label: _heightLabel(h),
            detail: audioUrl.isNotEmpty ? 'MP4 · Video+Audio' : 'MP4',
            url: fallback,
            audioUrl: audioUrl,
            height: h,
            referer: pageUrl,
            ua: ua,
          ));
        }
        if (hls.isNotEmpty) {
          choices.add(MediaQualityChoice(
            label: 'HD · HLS',
            detail: 'Reddit HLS (MP4)',
            url: hls,
            height: h,
            isHls: true,
            referer: pageUrl,
            ua: ua,
          ));
        }
        if (audioUrl.isNotEmpty) {
          choices.add(MediaQualityChoice(
            label: 'M4A Audio',
            detail: 'Reddit Audio',
            url: audioUrl,
            isAudioOnly: true,
            referer: pageUrl,
            ua: ua,
          ));
        }
        return UniversalExtractedMedia(
          platform: 'Reddit',
          title: title,
          author: author.isNotEmpty ? 'u/$author' : '',
          durationSec: dur,
          choices: choices,
          imageUrls: images,
        );
      }

      final meta = post['media_metadata'];
      if (meta is Map) {
        for (final entry in meta.values) {
          if (entry is! Map) continue;
          final s = entry['s'];
          if (s is Map) {
            final img = _cleanUrl((s['u'] ?? s['gif'] ?? '').toString());
            if (img.startsWith('http')) images.add(img);
          }
        }
      }
      final directImg = _cleanUrl((post['url_overridden_by_dest'] ?? post['url'] ?? '').toString());
      if (images.isEmpty && RegExp(r'\.(?:jpg|jpeg|png|webp|gif)(?:\?|$)', caseSensitive: false).hasMatch(directImg)) {
        images.add(directImg);
      }

      return UniversalExtractedMedia(
        platform: 'Reddit',
        title: title,
        author: author.isNotEmpty ? 'u/$author' : '',
        choices: choices,
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<String> _probeRedditAudio(String fallbackUrl, {required String ua}) async {
    final base = fallbackUrl.split('?').first;
    final slash = base.lastIndexOf('/');
    if (slash <= 0) return '';
    final prefix = base.substring(0, slash + 1);
    const candidates = ['CMAF_AUDIO_128.mp4', 'DASH_AUDIO_128.mp4', 'CMAF_AUDIO_64.mp4', 'DASH_AUDIO_64.mp4', 'DASH_audio.mp4', 'audio'];
    final results = await Future.wait<String?>(candidates.map((c) async {
      final url = '$prefix$c';
      try {
        final r = await AurexHttp.shared.head(Uri.parse(url), headers: {'User-Agent': ua}).timeout(const Duration(seconds: 3));
        if (r.statusCode == 200 || r.statusCode == 206) return url;
      } catch (_) {}
      return null;
    }));
    for (final hit in results) {
      if (hit != null && hit.isNotEmpty) return hit;
    }
    return '';
  }

  static Future<UniversalExtractedMedia> _extractX(String pageUrl, {required String ua}) async {
    final m = RegExp(r'/status(?:es)?/(\d{6,})').firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final tweetId = m.group(1)!;

    try {
      final res = await AurexHttp.shared
          .get(Uri.parse('https://api.vxtwitter.com/Twitter/status/$tweetId'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 6));
      if (res.statusCode == 200 && res.body.isNotEmpty) {
        final j = await decodeJsonAsync(res.body);
        if (j is Map) {
          final text = ((j['text'] as String?) ?? '').trim();
          final author = ((j['user_name'] ?? j['user_screen_name'] ?? '') as String).trim();
          final choices = <MediaQualityChoice>[];
          final images = <String>[];
          final mediaExt = (j['media_extended'] as List?)?.whereType<Map>().toList() ?? const [];
          var vidIdx = 0;
          for (final item in mediaExt) {
            final type = ((item['type'] as String?) ?? '').toLowerCase();
            final u = _cleanUrl((item['url'] as String?) ?? '');
            if (!u.startsWith('http')) continue;
            if (type == 'video' || type == 'gif') {
              vidIdx++;
              final sz = item['size'];
              final h = (sz is Map ? (sz['height'] as num?)?.toInt() : null) ?? 720;
              choices.add(MediaQualityChoice(
                label: vidIdx == 1 ? _heightLabel(h) : '${_heightLabel(h)} #$vidIdx',
                detail: type == 'gif' ? 'MP4 GIF' : 'X MP4',
                url: u,
                height: h,
                referer: pageUrl,
                ua: ua,
              ));
            } else if (type == 'image') {
              images.add(u);
            }
          }
          if (choices.isNotEmpty || images.isNotEmpty) {
            return UniversalExtractedMedia(
              platform: 'X',
              title: text.length > 80 ? '${text.substring(0, 80)}…' : text,
              author: author,
              choices: choices,
              imageUrls: images,
            );
          }
        }
      }
    } catch (_) {}

    try {
      final res = await AurexHttp.shared
          .get(Uri.parse('https://api.fxtwitter.com/status/$tweetId'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 5));
      if (res.statusCode == 200 && res.body.isNotEmpty) {
        final j = await decodeJsonAsync(res.body);
        final tw = j is Map ? j['tweet'] : null;
        if (tw is Map) {
          final text = ((tw['text'] as String?) ?? '').trim();
          final authObj = tw['author'];
          final author = authObj is Map ? ((authObj['name'] ?? authObj['screen_name'] ?? '') as String).trim() : '';
          final media = tw['media'];
          final choices = <MediaQualityChoice>[];
          final images = <String>[];
          var thumb = '';
          if (media is Map) {
            final vids = (media['videos'] as List?)?.whereType<Map>().toList() ?? const [];
            var vIdx = 0;
            for (final v in vids) {
              final u = _cleanUrl((v['url'] as String?) ?? '');
              if (!u.startsWith('http')) continue;
              vIdx++;
              final h = (v['height'] as num?)?.toInt() ?? _heightFromUrl(u);
              if (thumb.isEmpty) thumb = _cleanUrl((v['thumbnail_url'] as String?) ?? '');
              choices.add(MediaQualityChoice(
                label: vIdx == 1 ? (h > 0 ? _heightLabel(h) : 'HD') : '${h > 0 ? _heightLabel(h) : "HD"} #$vIdx',
                detail: 'X MP4',
                url: u,
                height: h,
                referer: pageUrl,
                ua: ua,
              ));
            }
            final photos = (media['photos'] as List?)?.whereType<Map>().toList() ?? const [];
            for (final ph in photos) {
              final u = _cleanUrl((ph['url'] as String?) ?? '');
              if (u.startsWith('http')) images.add(u);
            }
          }
          if (choices.isNotEmpty || images.isNotEmpty) {
            return UniversalExtractedMedia(
              platform: 'X',
              title: text.length > 80 ? '${text.substring(0, 80)}…' : text,
              author: author,
              thumbnailUrl: thumb,
              choices: choices,
              imageUrls: images,
            );
          }
        }
      }
    } catch (_) {}

    try {
      final synUrl = 'https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&token=4c2mmul6mnh';
      final res = await AurexHttp.shared.get(Uri.parse(synUrl), headers: {'User-Agent': ua}).timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final choices = <MediaQualityChoice>[];
      final images = <String>[];
      final mediaDetails = (j['mediaDetails'] as List?)?.whereType<Map>().toList() ?? const [];
      for (final md in mediaDetails) {
        final vi = md['video_info'];
        if (vi is Map) {
          final vars = ((vi['variants'] as List?) ?? const []).whereType<Map>().where((v) => ((v['content_type'] as String?) ?? '').contains('mp4')).toList();
          vars.sort((a, b) => ((b['bitrate'] as num?)?.toInt() ?? 0).compareTo((a['bitrate'] as num?)?.toInt() ?? 0));
          for (final v in vars) {
            final u = _cleanUrl((v['url'] as String?) ?? '');
            if (!u.startsWith('http')) continue;
            final br = (v['bitrate'] as num?)?.toInt() ?? 0;
            final h = _heightFromUrl(u);
            choices.add(MediaQualityChoice(
              label: h > 0 ? _heightLabel(h) : (br > 1500000 ? 'HD' : 'SD'),
              detail: [if (br > 0) '${(br / 1000).round()} kbps', 'MP4'].join(' · '),
              url: u,
              height: h,
              referer: pageUrl,
              ua: ua,
            ));
          }
        } else {
          final pUrl = _cleanUrl((md['media_url_https'] as String?) ?? '');
          if (pUrl.startsWith('http')) images.add('$pUrl?name=orig');
        }
      }
      final title = ((j['text'] as String?) ?? '').trim();
      final user = j['user'];
      final author = user is Map ? ((user['name'] as String?) ?? '') : '';
      return UniversalExtractedMedia(
        platform: 'X',
        title: title.length > 80 ? '${title.substring(0, 80)}…' : title,
        author: author,
        choices: choices,
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractVimeo(String pageUrl, {required String ua}) async {
    final m = RegExp(r'vimeo\.com/(?:video/|channels/[^/]+/|groups/[^/]+/videos/)?(\d{6,})').firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final id = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse('https://player.vimeo.com/video/$id/config'), headers: {'User-Agent': ua, 'Referer': pageUrl})
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final vid = j['video'] as Map?;
      final title = ((vid?['title'] as String?) ?? '').trim();
      final dur = (vid?['duration'] as num?)?.toInt() ?? 0;
      final owner = vid?['owner'] as Map?;
      final author = ((owner?['name'] as String?) ?? '').trim();
      final files = (j['request'] as Map?)?['files'] as Map?;
      if (files == null) return UniversalExtractedMedia.empty;

      final choices = <MediaQualityChoice>[];
      final prog = ((files['progressive'] as List?) ?? const []).whereType<Map>().toList()
        ..sort((a, b) => ((b['height'] as num?)?.toInt() ?? 0).compareTo((a['height'] as num?)?.toInt() ?? 0));
      for (final p in prog) {
        final u = _cleanUrl((p['url'] as String?) ?? '');
        if (!u.startsWith('http')) continue;
        final h = (p['height'] as num?)?.toInt() ?? 0;
        final fps = (p['fps'] as num?)?.toInt() ?? 30;
        choices.add(MediaQualityChoice(
          label: '${_heightLabel(h)}${fps >= 50 ? " ${fps}fps" : ""}',
          detail: 'Vimeo MP4',
          url: u,
          height: h,
          referer: pageUrl,
          ua: ua,
        ));
      }
      final hls = files['hls'] as Map?;
      final cdns = hls?['cdns'] as Map?;
      if (cdns != null && cdns.isNotEmpty) {
        final firstCdn = cdns.values.first;
        if (firstCdn is Map) {
          final hlsUrl = _cleanUrl((firstCdn['url'] as String?) ?? '');
          if (hlsUrl.startsWith('http')) {
            choices.add(MediaQualityChoice(
              label: 'HD · HLS',
              detail: 'Vimeo HLS (MP4)',
              url: hlsUrl,
              height: choices.isEmpty ? 0 : 1080,
              isHls: true,
              referer: pageUrl,
              ua: ua,
            ));
          }
        }
      }
      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: ua,
        durationSec: dur.toDouble(),
      );
      return UniversalExtractedMedia(platform: 'Vimeo', title: title, author: author, durationSec: dur, choices: expanded);
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractDailymotion(String pageUrl, {required String ua}) async {
    final m = RegExp(r'(?:dailymotion\.com/video/|dai\.ly/)([A-Za-z0-9]+)').firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final id = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse('https://www.dailymotion.com/player/metadata/video/$id'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final title = ((j['title'] as String?) ?? '').trim();
      final dur = (j['duration'] as num?)?.toInt() ?? 0;
      final owner = j['owner'] as Map?;
      final author = ((owner?['screenname'] as String?) ?? '').trim();
      final quals = j['qualities'];
      final choices = <MediaQualityChoice>[];
      if (quals is Map) {
        for (final entry in quals.entries) {
          final list = entry.value;
          if (list is! List) continue;
          for (final item in list.whereType<Map>()) {
            final u = _cleanUrl((item['url'] as String?) ?? '');
            if (!u.startsWith('http')) continue;
            final type = ((item['type'] as String?) ?? '').toLowerCase();
            final isHls = type.contains('mpegurl') || u.contains('.m3u8');
            final isAuto = entry.key.toString() == 'auto';
            final h = int.tryParse(entry.key.toString()) ?? (isAuto && isHls ? 0 : (isHls ? 1080 : 720));
            choices.add(MediaQualityChoice(
              label: isAuto ? 'Auto · HLS' : _heightLabel(h),
              detail: isHls ? 'Dailymotion HLS' : 'Dailymotion MP4',
              url: u,
              height: h,
              isHls: isHls,
              referer: pageUrl,
              ua: ua,
            ));
          }
        }
      }
      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: ua,
        durationSec: dur.toDouble(),
      );
      expanded.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
      return UniversalExtractedMedia(platform: 'Dailymotion', title: title, author: author, durationSec: dur, choices: expanded);
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractTikTok(
    String pageUrl, {
    AurexWebViewController? webController,
    required String ua,
  }) async {
    try {
      final apiUri = Uri.parse('https://www.tikwm.com/api/?url=${Uri.encodeQueryComponent(pageUrl)}&hd=1');
      final res = await AurexHttp.shared.get(apiUri, headers: {'User-Agent': ua}).timeout(const Duration(seconds: 7));
      if (res.statusCode == 200 && res.body.isNotEmpty) {
        final j = await decodeJsonAsync(res.body);
        if (j is Map && j['code'] == 0 && j['data'] is Map) {
          final d = Map<String, dynamic>.from(j['data'] as Map);
          final title = ((d['title'] as String?) ?? '').trim();
          final dur = (d['duration'] as num?)?.toInt() ?? 0;
          final authorMap = d['author'] as Map?;
          final author = ((authorMap?['nickname'] ?? authorMap?['unique_id'] ?? '') as String).trim();
          final choices = <MediaQualityChoice>[];
          final images = <String>[];

          final hd = _cleanUrl((d['hdplay'] as String?) ?? '');
          final hdSize = (d['hd_size'] as num?)?.toInt() ?? -1;
          final sd = _cleanUrl((d['play'] as String?) ?? '');
          final sdSize = (d['size'] as num?)?.toInt() ?? -1;
          final music = _cleanUrl((d['music'] as String?) ?? '');

          if (hd.startsWith('http')) {
            choices.add(MediaQualityChoice(
              label: 'HD (No WM)',
              detail: ['MP4', if (hdSize > 0) formatBytes(hdSize)].join(' · '),
              url: hd,
              height: 1080,
              estBytes: hdSize,
              referer: 'https://www.tiktok.com/',
              ua: ua,
            ));
          }
          if (sd.startsWith('http') && sd != hd) {
            choices.add(MediaQualityChoice(
              label: 'SD (No WM)',
              detail: ['MP4', if (sdSize > 0) formatBytes(sdSize)].join(' · '),
              url: sd,
              height: 720,
              estBytes: sdSize,
              referer: 'https://www.tiktok.com/',
              ua: ua,
            ));
          }
          if (music.startsWith('http')) {
            choices.add(MediaQualityChoice(
              label: 'MP3 Audio',
              detail: 'Original Sound',
              url: music,
              isAudioOnly: true,
              referer: 'https://www.tiktok.com/',
              ua: ua,
            ));
          }
          final rawImgs = (d['images'] as List?) ?? const [];
          for (final im in rawImgs) {
            final iu = _cleanUrl(im.toString());
            if (iu.startsWith('http')) images.add(iu);
          }
          if (choices.isNotEmpty || images.isNotEmpty) {
            return UniversalExtractedMedia(
              platform: 'TikTok',
              title: title,
              author: author,
              durationSec: dur,
              choices: choices,
              imageUrls: images,
            );
          }
        }
      }
    } catch (_) {}

    if (webController != null) {
      return _extractFromLiveWebView(pageUrl, webController, platform: 'TikTok', ua: ua);
    }
    return UniversalExtractedMedia.empty;
  }

  static Future<UniversalExtractedMedia> _extractBilibili(
    String pageUrl, {
    AurexWebViewController? webController,
    required String ua,
  }) async {
    final bvMatch = RegExp(r'(BV[0-9A-Za-z]{10})').firstMatch(pageUrl);
    if (bvMatch != null) {
      final bvid = bvMatch.group(1)!;
      try {
        final hdrs = {'User-Agent': ua, 'Referer': 'https://www.bilibili.com/'};
        final viewRes = await AurexHttp.shared
            .get(Uri.parse('https://api.bilibili.com/x/web-interface/view?bvid=$bvid'), headers: hdrs)
            .timeout(const Duration(seconds: 6));
        if (viewRes.statusCode == 200) {
          final vj = await decodeJsonAsync(viewRes.body);
          if (vj is Map && vj['code'] == 0 && vj['data'] is Map) {
            final vd = vj['data'] as Map;
            final cid = (vd['cid'] as num?)?.toInt() ?? 0;
            final title = ((vd['title'] as String?) ?? '').trim();
            final dur = (vd['duration'] as num?)?.toInt() ?? 0;
            final owner = vd['owner'] as Map?;
            final author = ((owner?['name'] as String?) ?? '').trim();
            if (cid > 0) {
              final playRes = await AurexHttp.shared
                  .get(Uri.parse('https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=80&fnval=16'), headers: hdrs)
                  .timeout(const Duration(seconds: 6));
              if (playRes.statusCode == 200) {
                final pj = await decodeJsonAsync(playRes.body);
                final pd = (pj is Map ? pj['data'] : null) as Map?;
                final choices = <MediaQualityChoice>[];
                final dash = pd?['dash'] as Map?;
                if (dash != null) {
                  final auds = ((dash['audio'] as List?) ?? const []).whereType<Map>().toList()
                    ..sort((a, b) => ((b['bandwidth'] as num?)?.toInt() ?? 0).compareTo((a['bandwidth'] as num?)?.toInt() ?? 0));
                  final bestAudUrl = auds.isNotEmpty ? _cleanUrl((auds.first['baseUrl'] ?? auds.first['base_url'] ?? '').toString()) : '';
                  final vids = ((dash['video'] as List?) ?? const []).whereType<Map>().toList()
                    ..sort((a, b) => ((b['height'] as num?)?.toInt() ?? 0).compareTo((a['height'] as num?)?.toInt() ?? 0));
                  final seenH = <int>{};
                  for (final v in vids) {
                    final vu = _cleanUrl((v['baseUrl'] ?? v['base_url'] ?? '').toString());
                    final h = (v['height'] as num?)?.toInt() ?? 720;
                    if (!vu.startsWith('http') || !seenH.add(h)) continue;
                    choices.add(MediaQualityChoice(
                      label: _heightLabel(h),
                      detail: bestAudUrl.isNotEmpty ? 'Bilibili MP4 (Mux)' : 'Bilibili MP4',
                      url: vu,
                      audioUrl: bestAudUrl,
                      height: h,
                      referer: 'https://www.bilibili.com/',
                      ua: ua,
                    ));
                  }
                  if (bestAudUrl.startsWith('http')) {
                    choices.add(MediaQualityChoice(
                      label: 'M4A Audio',
                      detail: 'Bilibili Audio',
                      url: bestAudUrl,
                      isAudioOnly: true,
                      referer: 'https://www.bilibili.com/',
                      ua: ua,
                    ));
                  }
                }
                final durls = ((pd?['durl'] as List?) ?? const []).whereType<Map>().toList();
                for (final d in durls) {
                  final du = _cleanUrl((d['url'] as String?) ?? '');
                  if (du.startsWith('http')) {
                    choices.add(MediaQualityChoice(
                      label: 'HD MP4',
                      detail: 'Bilibili Direct',
                      url: du,
                      height: 720,
                      estBytes: (d['size'] as num?)?.toInt() ?? -1,
                      referer: 'https://www.bilibili.com/',
                      ua: ua,
                    ));
                  }
                }
                if (choices.isNotEmpty) {
                  return UniversalExtractedMedia(platform: 'Bilibili', title: title, author: author, durationSec: dur, choices: choices);
                }
              }
            }
          }
        }
      } catch (_) {}
    }
    if (webController != null) {
      return _extractFromLiveWebView(pageUrl, webController, platform: 'Bilibili', ua: ua);
    }
    return UniversalExtractedMedia.empty;
  }


  static Future<UniversalExtractedMedia> _extractStreamable(String pageUrl, {required String ua}) async {
    final m = RegExp(r'streamable\.com/(?:e/|o/|s/)?([A-Za-z0-9]{4,12})', caseSensitive: false).firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final code = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse('https://api.streamable.com/videos/$code'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final title = ((j['title'] as String?) ?? '').trim();
      final thumb = _cleanUrl((j['thumbnail_url'] as String?) ?? '');
      final files = j['files'] as Map?;
      if (files == null) return UniversalExtractedMedia.empty;
      final choices = <MediaQualityChoice>[];
      for (final key in ['mp4', 'mp4-mobile']) {
        final f = files[key];
        if (f is! Map) continue;
        var u = _cleanUrl((f['url'] as String?) ?? '');
        if (u.startsWith('//')) u = 'https:$u';
        if (!u.startsWith('http')) continue;
        final h = (f['height'] as num?)?.toInt() ?? (key == 'mp4' ? 720 : 360);
        final sz = (f['size'] as num?)?.toInt() ?? -1;
        choices.add(MediaQualityChoice(
          label: _heightLabel(h),
          detail: ['Streamable MP4', if (sz > 0) formatBytes(sz)].join(' · '),
          url: u,
          height: h,
          estBytes: sz,
          referer: pageUrl,
          ua: ua,
        ));
      }
      choices.sort((a, b) => b.height.compareTo(a.height));
      return UniversalExtractedMedia(
        platform: 'Streamable',
        title: title,
        thumbnailUrl: thumb.startsWith('//') ? 'https:$thumb' : thumb,
        choices: choices,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractTwitchClip(String pageUrl, {required String ua}) async {
    final m = RegExp(r'(?:clips\.twitch\.tv/|twitch\.tv/[^/]+/clip/)([A-Za-z0-9_-]{8,})', caseSensitive: false).firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final slug = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .post(
            Uri.parse('https://gql.twitch.tv/gql'),
            headers: {
              'Client-ID': 'kimne78kx3ncx6brgo4mv6wki5h1ko',
              'Content-Type': 'application/json',
              'User-Agent': ua,
            },
            body: jsonEncode({
              'operationName': 'VideoAccessToken_Clip',
              'variables': {'slug': slug},
              'extensions': {
                'persistedQuery': {
                  'version': 1,
                  'sha256Hash': '36b89d2507fce29e5ca551df756d27c1cfe079e2609642b4390aa4c35796eb11',
                },
              },
            }),
          )
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      final dataMap = j is Map ? j['data'] : null;
      final clip = (dataMap is Map ? dataMap['clip'] : null) as Map?;
      if (clip == null) return UniversalExtractedMedia.empty;
      final tok = clip['playbackAccessToken'] as Map?;
      final sig = ((tok?['signature'] as String?) ?? '').trim();
      final val = ((tok?['value'] as String?) ?? '').trim();
      if (sig.isEmpty || val.isEmpty) return UniversalExtractedMedia.empty;
      final quals = ((clip['videoQualities'] as List?) ?? const []).whereType<Map>().toList();
      final choices = <MediaQualityChoice>[];
      for (final q in quals) {
        final src = _cleanUrl((q['sourceURL'] as String?) ?? '');
        if (!src.startsWith('http')) continue;
        final h = int.tryParse((q['quality'] ?? '').toString()) ?? 720;
        final fps = (q['frameRate'] as num?)?.round() ?? 30;
        final sep = src.contains('?') ? '&' : '?';
        final signed = '$src${sep}sig=${Uri.encodeQueryComponent(sig)}&token=${Uri.encodeQueryComponent(val)}';
        choices.add(MediaQualityChoice(
          label: '${_heightLabel(h)}${fps >= 50 ? " ${fps}fps" : ""}',
          detail: 'Twitch Clip MP4',
          url: signed,
          height: h,
          referer: pageUrl,
          ua: ua,
        ));
      }
      choices.sort((a, b) => b.height.compareTo(a.height));
      return UniversalExtractedMedia(platform: 'Twitch', choices: choices);
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractBluesky(String pageUrl, {required String ua}) async {
    final m = RegExp(r'bsky\.app/profile/([^/?#]+)/post/([A-Za-z0-9]+)', caseSensitive: false).firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final actor = m.group(1)!;
    final rkey = m.group(2)!;
    try {
      String did = actor;
      if (!did.startsWith('did:')) {
        final hr = await AurexHttp.shared
            .get(Uri.parse('https://public.api.bsky.app/xrpc/com.atproto.identity.resolveHandle?handle=${Uri.encodeQueryComponent(actor)}'), headers: {'User-Agent': ua})
            .timeout(const Duration(seconds: 5));
        if (hr.statusCode != 200) return UniversalExtractedMedia.empty;
        final hj = await decodeJsonAsync(hr.body);
        did = hj is Map ? ((hj['did'] as String?) ?? '') : '';
        if (did.isEmpty) return UniversalExtractedMedia.empty;
      }
      final atUri = 'at://$did/app.bsky.feed.post/$rkey';
      final tr = await AurexHttp.shared
          .get(Uri.parse('https://public.api.bsky.app/xrpc/app.bsky.feed.getPostThread?uri=${Uri.encodeQueryComponent(atUri)}&depth=0'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 6));
      if (tr.statusCode != 200 || tr.body.isEmpty) return UniversalExtractedMedia.empty;
      final tj = await decodeJsonAsync(tr.body);
      final threadMap = tj is Map ? tj['thread'] : null;
      final post = (threadMap is Map ? threadMap['post'] : null) as Map?;
      if (post == null) return UniversalExtractedMedia.empty;
      final authorMap = post['author'] as Map?;
      final author = ((authorMap?['displayName'] ?? authorMap?['handle'] ?? '') as String).trim();
      final rec = post['record'] as Map?;
      final text = ((rec?['text'] as String?) ?? '').trim();
      final embed = post['embed'] as Map?;
      final choices = <MediaQualityChoice>[];
      final images = <String>[];
      String thumb = '';

      void absorbEmbed(Map? emb) {
        if (emb == null) return;
        final pl = _cleanUrl((emb['playlist'] as String?) ?? '');
        if (pl.startsWith('http')) {
          final ar = emb['aspectRatio'] as Map?;
          final h = (ar?['height'] as num?)?.toInt() ?? 720;
          choices.add(MediaQualityChoice(
            label: _heightLabel(h),
            detail: 'Bluesky HLS (MP4)',
            url: pl,
            height: h,
            isHls: true,
            referer: pageUrl,
            ua: ua,
          ));
          final th = _cleanUrl((emb['thumbnail'] as String?) ?? '');
          if (th.startsWith('http')) thumb = th;
        }
        final imgs = (emb['images'] as List?)?.whereType<Map>().toList() ?? const [];
        for (final im in imgs) {
          final fu = _cleanUrl((im['fullsize'] ?? im['thumb'] ?? '').toString());
          if (fu.startsWith('http')) images.add(fu);
        }
        if (emb['media'] is Map) absorbEmbed(emb['media'] as Map);
      }

      absorbEmbed(embed);
      return UniversalExtractedMedia(
        platform: 'Bluesky',
        title: text.length > 80 ? '${text.substring(0, 80)}…' : text,
        author: author,
        thumbnailUrl: thumb,
        choices: choices,
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractRumble(String pageUrl, {required String ua}) async {
    try {
      String embedId = '';
      final em = RegExp(r'rumble\.com/embed/([A-Za-z0-9]+)', caseSensitive: false).firstMatch(pageUrl);
      if (em != null) {
        embedId = em.group(1)!;
      } else {
        final oe = await AurexHttp.shared
            .get(Uri.parse('https://rumble.com/api/Media/oembed.json?url=${Uri.encodeQueryComponent(pageUrl)}'), headers: {'User-Agent': ua})
            .timeout(const Duration(seconds: 6));
        if (oe.statusCode == 200) {
          final oj = await decodeJsonAsync(oe.body);
          final html = oj is Map ? ((oj['html'] as String?) ?? '') : '';
          final hm = RegExp(r'rumble\.com/embed/([A-Za-z0-9]+)').firstMatch(html);
          if (hm != null) embedId = hm.group(1)!;
        }
      }
      if (embedId.isEmpty) return UniversalExtractedMedia.empty;
      final jr = await AurexHttp.shared
          .get(Uri.parse('https://rumble.com/embedJS/u3/?request=video&ver=2&v=$embedId'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 6));
      if (jr.statusCode != 200 || jr.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(jr.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final title = ((j['title'] as String?) ?? '').trim();
      final author = ((j['author'] is Map ? j['author']['name'] : '') ?? '').toString().trim();
      final dur = (j['duration'] as num?)?.toInt() ?? 0;
      final thumb = _cleanUrl((j['i'] as String?) ?? '');
      final uaMap = j['ua'];
      final choices = <MediaQualityChoice>[];
      if (uaMap is Map) {
        final mp4Map = uaMap['mp4'];
        if (mp4Map is Map) {
          for (final entry in mp4Map.entries) {
            final v = entry.value;
            if (v is! Map) continue;
            final u = _cleanUrl((v['url'] as String?) ?? '');
            if (!u.startsWith('http')) continue;
            final h = int.tryParse(entry.key.toString()) ?? 720;
            final meta = v['meta'] as Map?;
            final sz = (meta?['size'] as num?)?.toInt() ?? -1;
            choices.add(MediaQualityChoice(
              label: _heightLabel(h),
              detail: ['Rumble MP4', if (sz > 0) formatBytes(sz)].join(' · '),
              url: u,
              height: h,
              estBytes: sz,
              referer: pageUrl,
              ua: ua,
            ));
          }
        }
        final hlsMap = uaMap['hls'];
        if (hlsMap is Map && choices.isEmpty) {
          final auto = hlsMap['auto'];
          final hu = auto is Map ? _cleanUrl((auto['url'] as String?) ?? '') : '';
          if (hu.startsWith('http')) {
            choices.add(MediaQualityChoice(
              label: 'HD · HLS',
              detail: 'Rumble HLS (MP4)',
              url: hu,
              height: 1080,
              isHls: true,
              referer: pageUrl,
              ua: ua,
            ));
          }
        }
      }
      choices.sort((a, b) => b.height.compareTo(a.height));
      return UniversalExtractedMedia(platform: 'Rumble', title: title, author: author, thumbnailUrl: thumb, durationSec: dur, choices: choices);
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractKick(String pageUrl, {required String ua}) async {
    try {
      final clipM = RegExp(r'clip=([A-Za-z0-9_-]+)|/clips/([A-Za-z0-9_-]+)').firstMatch(pageUrl);
      if (clipM != null) {
        final cid = clipM.group(1) ?? clipM.group(2) ?? '';
        if (cid.isNotEmpty) {
          final r = await AurexHttp.shared
              .get(Uri.parse('https://kick.com/api/v2/clips/$cid'), headers: {'User-Agent': ua, 'Accept': 'application/json'})
              .timeout(const Duration(seconds: 6));
          if (r.statusCode == 200) {
            final j = await decodeJsonAsync(r.body);
            final clip = j is Map ? j['clip'] : null;
            if (clip is Map) {
              final cu = _cleanUrl((clip['clip_url'] as String?) ?? '');
              if (cu.startsWith('http')) {
                final isHls = cu.toLowerCase().contains('.m3u8');
                return UniversalExtractedMedia(
                  platform: 'Kick',
                  title: ((clip['title'] as String?) ?? '').trim(),
                  thumbnailUrl: _cleanUrl((clip['thumbnail_url'] as String?) ?? ''),
                  durationSec: (clip['duration'] as num?)?.toInt() ?? 0,
                  choices: [
                    MediaQualityChoice(
                      label: isHls ? 'HD · HLS' : 'HD MP4',
                      detail: 'Kick Clip',
                      url: cu,
                      height: 1080,
                      isHls: isHls,
                      referer: pageUrl,
                      ua: ua,
                    ),
                  ],
                );
              }
            }
          }
        }
      }
      final vodM = RegExp(r'kick\.com/video/([0-9a-f-]{16,})', caseSensitive: false).firstMatch(pageUrl);
      if (vodM != null) {
        final vid = vodM.group(1)!;
        final r = await AurexHttp.shared
            .get(Uri.parse('https://kick.com/api/v1/video/$vid'), headers: {'User-Agent': ua, 'Accept': 'application/json'})
            .timeout(const Duration(seconds: 6));
        if (r.statusCode == 200) {
          final j = await decodeJsonAsync(r.body);
          if (j is Map) {
            final src = _cleanUrl((j['source'] as String?) ?? '');
            if (src.startsWith('http')) {
              return UniversalExtractedMedia(
                platform: 'Kick',
                title: ((j['livestream'] is Map ? j['livestream']['session_title'] : '') ?? '').toString().trim(),
                choices: [
                  MediaQualityChoice(
                    label: 'HD · HLS',
                    detail: 'Kick VOD',
                    url: src,
                    height: 1080,
                    isHls: src.toLowerCase().contains('.m3u8'),
                    referer: pageUrl,
                    ua: ua,
                  ),
                ],
              );
            }
          }
        }
      }
      return UniversalExtractedMedia.empty;
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractPinterest(String pageUrl, {required String ua}) async {
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse(pageUrl), headers: {'User-Agent': ua, 'Accept': 'text/html'})
          .timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final html = res.body.length > 300000 ? res.body.substring(0, 300000) : res.body;
      final titleMatch = _metaTitleRe.firstMatch(html);
      final title = titleMatch != null ? _decodeHtmlEntities(titleMatch.group(1) ?? '').trim() : '';
      final choices = <MediaQualityChoice>[];
      final images = <String>[];
      final seen = <String>{};

      for (final m in RegExp(r'''https?://v\d*\.pinimg\.com/videos/[^\s"'<>\\]+\.(?:mp4|m3u8)''', caseSensitive: false).allMatches(html)) {
        final u = _cleanUrl(m.group(0) ?? '');
        if (!u.startsWith('http') || !seen.add(u)) continue;
        final isHls = u.toLowerCase().contains('.m3u8');
        final h = _heightFromUrl(u);
        choices.add(MediaQualityChoice(
          label: isHls ? 'HD · HLS' : (h > 0 ? _heightLabel(h) : 'HD MP4'),
          detail: isHls ? 'Pinterest HLS' : 'Pinterest MP4',
          url: u,
          height: h > 0 ? h : 720,
          isHls: isHls,
          referer: pageUrl,
          ua: ua,
        ));
      }
      for (final m in RegExp(r'''https?://i\.pinimg\.com/originals/[^\s"'<>\\]+\.(?:jpg|jpeg|png|webp|gif)''', caseSensitive: false).allMatches(html)) {
        final iu = _cleanUrl(m.group(0) ?? '');
        if (iu.startsWith('http') && seen.add(iu)) images.add(iu);
        if (images.length >= 8) break;
      }
      choices.sort((a, b) => b.height.compareTo(a.height));
      return UniversalExtractedMedia(
        platform: 'Pinterest',
        title: title,
        choices: choices.take(6).toList(),
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractWistia(String pageUrl, {required String ua}) async {
    final m = RegExp(
      r'(?:wistia\.com/medias/|wistia\.net/embed/(?:iframe|medias)/|wvideo=)([A-Za-z0-9]{8,})',
      caseSensitive: false,
    ).firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final id = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .get(Uri.https('fast.wistia.com', '/embed/medias/$id.json'), headers: {'User-Agent': ua})
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      final media = (j is Map ? j['media'] : null) as Map?;
      if (media == null) return UniversalExtractedMedia.empty;
      final title = ((media['name'] as String?) ?? '').trim();
      final dur = (media['duration'] as num?)?.round() ?? 0;
      final assets = ((media['assets'] as List?) ?? const []).whereType<Map>().toList();
      final choices = <MediaQualityChoice>[];
      final seen = <String>{};
      String thumb = '';
      for (final a in assets) {
        final type = ((a['type'] as String?) ?? '').toLowerCase();
        final ct = ((a['contentType'] ?? a['content_type'] ?? '') as String).toLowerCase();
        final ext = ((a['ext'] as String?) ?? '').toLowerCase();
        var u = _cleanUrl((a['url'] as String?) ?? '');
        if (!u.startsWith('http')) continue;
        if (type == 'still_image' && thumb.isEmpty) {
          thumb = u;
          continue;
        }
        final isHls = ext == 'm3u8' || ct.contains('mpegurl') || u.toLowerCase().contains('.m3u8');
        final isMp4 = ext == 'mp4' || ct.contains('video/mp4') || type == 'original' || type.contains('mp4');
        if (!isHls && !isMp4) continue;
        if (isMp4 && u.endsWith('.bin')) {
          u = '${u.substring(0, u.length - 4)}.mp4';
        }
        if (!seen.add(u)) continue;
        final h = (a['height'] as num?)?.toInt() ?? 0;
        final sz = (a['size'] as num?)?.toInt() ?? -1;
        choices.add(MediaQualityChoice(
          label: isHls ? (h > 0 ? '${_heightLabel(h)} · HLS' : 'HLS') : (h > 0 ? _heightLabel(h) : 'MP4'),
          detail: [if (sz > 0) formatBytes(sz), isHls ? 'Wistia HLS' : 'Wistia MP4'].join(' · '),
          url: u,
          height: isHls && h <= 0 ? 0 : h,
          estBytes: sz,
          isHls: isHls,
          referer: pageUrl,
          ua: ua,
        ));
      }
      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: ua,
        durationSec: dur.toDouble(),
      );
      expanded.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
      return UniversalExtractedMedia(
        platform: 'Wistia',
        title: title,
        thumbnailUrl: thumb,
        durationSec: dur,
        choices: expanded,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractLoom(String pageUrl, {required String ua}) async {
    final m = RegExp(r'loom\.com/(?:share|embed)/([a-f0-9]{16,})', caseSensitive: false).firstMatch(pageUrl);
    if (m == null) return UniversalExtractedMedia.empty;
    final id = m.group(1)!;
    try {
      final res = await AurexHttp.shared
          .post(
            Uri.https('www.loom.com', '/api/campaigns/sessions/$id/transcoded-url'),
            headers: {
              'User-Agent': ua,
              'Accept': 'application/json',
              'Content-Type': 'application/json',
              'Referer': pageUrl,
            },
            body: '{}',
          )
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final u = _cleanUrl((j['url'] as String?) ?? '');
      if (!u.startsWith('http')) return UniversalExtractedMedia.empty;
      final isHls = u.toLowerCase().contains('.m3u8');
      final rawChoices = <MediaQualityChoice>[
        MediaQualityChoice(
          label: isHls ? 'HLS' : 'HD MP4',
          detail: isHls ? 'Loom HLS' : 'Loom MP4',
          url: u,
          height: isHls ? 0 : 720,
          isHls: isHls,
          referer: pageUrl,
          ua: ua,
        ),
      ];
      final expanded = await _expandHlsChoicesIfNeeded(rawChoices, referer: pageUrl, ua: ua);
      return UniversalExtractedMedia(platform: 'Loom', choices: expanded);
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<UniversalExtractedMedia> _extractPeerTube(String pageUrl, {required String ua}) async {
    final m = RegExp(r'/(?:videos/watch|w)/([A-Za-z0-9_-]{8,})').firstMatch(pageUrl);
    final uri = Uri.tryParse(pageUrl);
    if (m == null || uri == null || !uri.hasScheme || uri.host.isEmpty) return UniversalExtractedMedia.empty;
    final id = m.group(1)!;
    try {
      final apiUri = Uri(
        scheme: uri.scheme,
        host: uri.host,
        port: uri.hasPort ? uri.port : null,
        path: '/api/v1/videos/$id',
      );
      final res = await AurexHttp.shared
          .get(apiUri, headers: {'User-Agent': ua, 'Accept': 'application/json'})
          .timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map || j['uuid'] == null) return UniversalExtractedMedia.empty;
      final title = ((j['name'] as String?) ?? '').trim();
      final dur = (j['duration'] as num?)?.round() ?? 0;
      final ch = (j['channel'] ?? j['account']) as Map?;
      final author = ((ch?['displayName'] ?? ch?['name'] ?? '') as String).trim();
      final rawThumb = ((j['thumbnailPath'] ?? j['previewPath'] ?? '') as String).trim();
      final thumb = rawThumb.isNotEmpty ? uri.resolve(rawThumb).toString() : '';

      final choices = <MediaQualityChoice>[];
      final seen = <String>{};

      void addFiles(List? rawList) {
        if (rawList == null) return;
        for (final f in rawList.whereType<Map>()) {
          final fu = _cleanUrl(((f['fileDownloadUrl'] ?? f['fileUrl'] ?? '') as String));
          if (!fu.startsWith('http') || !seen.add(fu)) continue;
          final resMap = f['resolution'] as Map?;
          final h = (resMap?['id'] as num?)?.toInt() ?? _heightFromUrl(fu);
          final fps = (f['fps'] as num?)?.toInt() ?? 30;
          final sz = (f['size'] as num?)?.toInt() ?? -1;
          choices.add(MediaQualityChoice(
            label: h > 0 ? '${_heightLabel(h)}${fps >= 50 ? " ${fps}fps" : ""}' : 'MP4',
            detail: ['PeerTube MP4', if (sz > 0) formatBytes(sz)].join(' · '),
            url: fu,
            height: h,
            estBytes: sz,
            referer: pageUrl,
            ua: ua,
          ));
        }
      }

      addFiles(j['files'] as List?);
      final playlists = ((j['streamingPlaylists'] as List?) ?? const []).whereType<Map>().toList();
      for (final pl in playlists) {
        addFiles(pl['files'] as List?);
        final pu = _cleanUrl((pl['playlistUrl'] as String?) ?? '');
        if (pu.startsWith('http') && seen.add(pu)) {
          choices.add(MediaQualityChoice(
            label: 'HLS',
            detail: 'PeerTube HLS',
            url: pu,
            height: choices.isEmpty ? 0 : 1080,
            isHls: true,
            referer: pageUrl,
            ua: ua,
          ));
        }
      }

      if (choices.isEmpty) return UniversalExtractedMedia.empty;
      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: ua,
        durationSec: dur.toDouble(),
      );
      expanded.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
      return UniversalExtractedMedia(
        platform: 'PeerTube',
        title: title,
        author: author,
        thumbnailUrl: thumb,
        durationSec: dur,
        choices: expanded,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static String _originOf(String rawUrl) {
    final u = Uri.tryParse(rawUrl.trim());
    if (u == null || !u.hasScheme || u.host.isEmpty) return '';
    final defPort = !u.hasPort || (u.scheme == 'https' && u.port == 443) || (u.scheme == 'http' && u.port == 80);
    return defPort ? '${u.scheme}://${u.host}' : '${u.scheme}://${u.host}:${u.port}';
  }

  static String _decodeKvsUrl(String rawUrl, String licenseCode) {
    final cleaned = rawUrl.trim();
    if (!cleaned.startsWith('function/0/')) return cleaned;
    final stripped = cleaned.substring('function/0/'.length);
    final parts = stripped.split('/');
    if (parts.length < 6) return stripped;
    final hash = parts[5];
    if (hash.length < 32 || licenseCode.isEmpty) return stripped;

    final lcDigits = licenseCode.replaceAll(RegExp(r'[^0-9]'), '');
    if (lcDigits.isEmpty) return stripped;
    var magic = '';
    for (var i = 0; i < lcDigits.length; i++) {
      final d = int.tryParse(lcDigits[i]) ?? 0;
      magic += (d == 0 ? 1 : d).toString();
    }
    final half = magic.length ~/ 2;
    if (half <= 0) return stripped;
    final a = int.tryParse(magic.substring(0, half)) ?? 0;
    final b = int.tryParse(magic.substring(half)) ?? 0;
    final diff = ((a - b).abs() * 2).toString();
    if (diff.isEmpty) return stripped;

    final kvsSeed = List<int>.filled(16, 0);
    for (var i = 0; i < 16; i++) {
      final d1 = int.tryParse(lcDigits[i % lcDigits.length]) ?? 0;
      final d2 = int.tryParse(diff[i % diff.length]) ?? 0;
      kvsSeed[i] = d1 + d2;
    }

    final chars = hash.split('');
    final len = chars.length;
    for (var i = len - 1; i >= 0; i--) {
      var swapIdx = i;
      for (var j = i; j < 16; j++) {
        swapIdx += kvsSeed[j];
      }
      swapIdx %= len;
      final tmp = chars[i];
      chars[i] = chars[swapIdx];
      chars[swapIdx] = tmp;
    }
    parts[5] = chars.join();
    return parts.join('/');
  }

  static Future<List<MediaQualityChoice>> _expandHlsChoicesIfNeeded(
    List<MediaQualityChoice> rawChoices, {
    required String referer,
    required String ua,
    String cookie = '',
    double durationSec = 0,
  }) async {
    final targets = rawChoices.where((c) => (c.isHls || c.isDash) && c.height <= 0).take(3).toList();
    if (targets.isEmpty) return rawChoices;
    final origin = _originOf(referer);
    final hdrs = <String, String>{
      'User-Agent': ua,
      if (referer.isNotEmpty) 'Referer': referer,
      if (origin.isNotEmpty) 'Origin': origin,
      if (cookie.isNotEmpty) 'Cookie': cookie,
    };
    final expandedAll = <MediaQualityChoice>[];
    final replacedMasterUrls = <String>{};
    await Future.wait(targets.map((target) async {
      try {
        var reqHdrs = Map<String, String>.from(hdrs);
        var effRef = referer;
        var effOrig = origin;
        var res = await AurexHttp.shared
            .get(Uri.parse(target.url), headers: reqHdrs)
            .timeout(const Duration(seconds: 6));
        if (res.statusCode == 403 && reqHdrs.containsKey('Origin')) {
          reqHdrs = Map<String, String>.from(reqHdrs)..remove('Origin');
          res = await AurexHttp.shared
              .get(Uri.parse(target.url), headers: reqHdrs)
              .timeout(const Duration(seconds: 6));
          if (res.statusCode == 200) effOrig = '';
        }
        if (res.statusCode == 403 && reqHdrs.containsKey('Referer')) {
          reqHdrs = Map<String, String>.from(reqHdrs)
            ..remove('Origin')
            ..remove('Referer');
          res = await AurexHttp.shared
              .get(Uri.parse(target.url), headers: reqHdrs)
              .timeout(const Duration(seconds: 6));
          if (res.statusCode == 200) {
            effOrig = '';
            effRef = '';
          }
        }
        if (res.statusCode != 200) return;
        if (target.isHls && res.body.contains('#EXTM3U') && res.body.contains('#EXT-X-STREAM-INF')) {
          var effDur = durationSec;
          var parsed = HlsParser.inspectMaster(
            masterUrl: target.url,
            body: res.body,
            referer: effRef,
            origin: effOrig,
            ua: ua,
            cookie: cookie,
            durationSec: effDur,
          );
          if (effDur <= 0 && parsed.isNotEmpty) {
            final probeTarget = parsed.firstWhere((c) => !c.isAudioOnly, orElse: () => parsed.first);
            try {
              final vr = await AurexHttp.shared
                  .get(Uri.parse(probeTarget.url), headers: reqHdrs)
                  .timeout(const Duration(seconds: 3));
              if (vr.statusCode == 200 && vr.body.contains('#EXTINF:')) {
                final d = HlsParser.parseMediaDurationSec(vr.body);
                if (d > 1.0) {
                  effDur = d;
                  parsed = HlsParser.inspectMaster(
                    masterUrl: target.url,
                    body: res.body,
                    referer: effRef,
                    origin: effOrig,
                    ua: ua,
                    cookie: cookie,
                    durationSec: effDur,
                  );
                }
              }
            } catch (_) {}
          }
          if (parsed.isNotEmpty) {
            replacedMasterUrls.add(target.url);
            expandedAll.addAll(parsed);
          }
        } else if (target.isDash && res.body.contains('<MPD')) {
          final parsed = DashParser.inspectMpd(
            mpdUrl: target.url,
            xml: res.body,
            inlineXml: res.body.length <= 260000 ? res.body : '',
            referer: effRef,
            origin: effOrig,
            ua: ua,
            cookie: cookie,
          );
          if (parsed.isNotEmpty) {
            replacedMasterUrls.add(target.url);
            expandedAll.addAll(parsed);
          }
        }
      } catch (_) {}
    }));
    if (expandedAll.isEmpty) return rawChoices;
    final merged = <MediaQualityChoice>[...expandedAll];
    final seen = expandedAll.map((e) => e.url).toSet();
    for (final c in rawChoices) {
      if (replacedMasterUrls.contains(c.url)) continue;
      if (seen.add(c.url)) merged.add(c);
    }
    merged.sort((a, b) {
      if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
      return b.height.compareTo(a.height);
    });
    return merged;
  }

  static Future<List<MediaQualityChoice>> _resolveMediaDefinitionsJson(
    String jsonUrl, {
    required String referer,
    required String ua,
    String cookie = '',
    required String platform,
  }) async {
    final out = <MediaQualityChoice>[];
    try {
      final origin = _originOf(referer);
      final res = await AurexHttp.shared
          .get(
            Uri.parse(jsonUrl),
            headers: {
              'User-Agent': ua,
              'Accept': 'application/json,*/*',
              if (referer.isNotEmpty) 'Referer': referer,
              if (origin.isNotEmpty) 'Origin': origin,
              if (cookie.isNotEmpty) 'Cookie': cookie,
            },
          )
          .timeout(const Duration(seconds: 6));
      if (res.statusCode != 200 || res.body.isEmpty) return out;
      final decoded = await decodeJsonAsync(res.body);
      if (decoded is! List) return out;
      final seen = <String>{};
      for (final item in decoded.whereType<Map>()) {
        final vu = _cleanUrl((item['videoUrl'] ?? item['url'] ?? '').toString());
        if (!vu.startsWith('http') || !seen.add(vu)) continue;
        final fmt = (item['format'] ?? '').toString().toLowerCase();
        final isHls = fmt == 'hls' || vu.toLowerCase().contains('.m3u8');
        final qRaw = item['quality'];
        final h = int.tryParse((qRaw is List && qRaw.isNotEmpty ? qRaw.first : qRaw).toString().replaceAll(RegExp(r'[^0-9]'), '')) ?? _heightFromUrl(vu);
        out.add(MediaQualityChoice(
          label: h > 0 ? _heightLabel(h) : (isHls ? 'HLS' : 'MP4'),
          detail: [if (platform.isNotEmpty) platform, isHls ? 'HLS' : 'MP4'].join(' · '),
          url: vu,
          height: h,
          isHls: isHls,
          referer: referer,
          origin: origin,
          ua: ua,
          cookie: cookie,
        ));
      }
    } catch (_) {}
    return out;
  }

  static Future<UniversalExtractedMedia> _extractFromLiveWebView(
    String pageUrl,
    AurexWebViewController web, {
    required String platform,
    required String ua,
  }) async {
    try {
      const js = r'''(function(){
try{
 var out={title:document.title||'',author:'',thumb:'',dur:0,ua:navigator.userAgent||'',licenseCode:'',videos:[],audios:[],images:[],embeds:[],mediaDefUrls:[]};
 var seenV={},seenA={},seenI={},seenE={};
 function abs(u){try{return new URL(u,document.baseURI).href;}catch(e){return '';}}
 function isSeg(u){
  var p=String(u||'').toLowerCase().split('#')[0].split('?')[0];
  return /\.(ts|m4s|cmfv|cmfa|vtt|srt|jpg|jpeg|png|webp|gif|svg|css|js|ico|woff2?|ttf|otf)$/.test(p)||/\/(seg|segment|chunk|frag)[-_]?\d+/i.test(p)||/\/init\.mp4$/i.test(p);
 }
 function addV(u,w,h,lbl){
  if(!u||typeof u!=='string')return;
  u=u.trim();
  if(u.indexOf('function/0/')===0){
   if(!seenV[u]){seenV[u]=1;out.videos.push({u:u,w:w||0,h:h||0,l:lbl||''});}
   return;
  }
  u=abs(u);
  if(!u||u.indexOf('http')!==0||seenV[u]||isSeg(u))return;
  seenV[u]=1;
  out.videos.push({u:u,w:w||0,h:h||0,l:lbl||''});
 }
 function addA(u,lbl){
  u=abs(u);
  if(!u||u.indexOf('http')!==0||seenA[u]||isSeg(u))return;
  seenA[u]=1;
  out.audios.push({u:u,l:lbl||''});
 }
 function addI(u){
  u=abs(u);
  if(!u||u.indexOf('http')!==0||seenI[u])return;
  seenI[u]=1;
  out.images.push(u);
 }
 function addE(u){
  u=abs(u);
  if(!u||u.indexOf('http')!==0||seenE[u]||out.embeds.length>=8)return;
  var low=u.toLowerCase();
  if(/doubleclick|googlesyndication|adservice|recaptcha|facebook\.com\/plugins|platform\.twitter|accounts\.google/.test(low))return;
  seenE[u]=1;
  out.embeds.push(u);
 }
 var ogT=document.querySelector('meta[property="og:title"],meta[name="twitter:title"]');
 if(ogT&&ogT.content)out.title=ogT.content;
 var ogI=document.querySelector('meta[property="og:image"],meta[name="twitter:image"]');
 if(ogI&&ogI.content)out.thumb=abs(ogI.content);
 var ogVs=document.querySelectorAll('meta[property="og:video"],meta[property="og:video:secure_url"],meta[property="og:video:url"],meta[name="twitter:player:stream"]');
 for(var i=0;i<ogVs.length;i++){if(ogVs[i].content)addV(ogVs[i].content,0,0,'Page Video');}
 var ogAs=document.querySelectorAll('meta[property="og:audio"],meta[property="og:audio:secure_url"]');
 for(var i=0;i<ogAs.length;i++){if(ogAs[i].content)addA(ogAs[i].content,'Page Audio');}

 function scanDom(root,depth){
  if(!root||depth>3)return;
  var vids=root.querySelectorAll?root.querySelectorAll('video'):[];
  for(var i=0;i<vids.length;i++){
   var v=vids[i];
   if(isFinite(v.duration)&&v.duration>out.dur)out.dur=Math.floor(v.duration);
   if(!out.thumb&&v.poster)out.thumb=abs(v.poster);
   var s=v.currentSrc||v.getAttribute('src')||'';
   if(s&&s.indexOf('blob:')!==0)addV(s,v.videoWidth||0,v.videoHeight||0,'Video');
   var srcs=v.querySelectorAll('source');
   for(var j=0;j<srcs.length;j++){
    var su=srcs[j].src||srcs[j].getAttribute('src')||'';
    if(su&&su.indexOf('blob:')!==0)addV(su,v.videoWidth||0,v.videoHeight||0,srcs[j].getAttribute('label')||srcs[j].getAttribute('size')||'Video');
   }
  }
  var auds=root.querySelectorAll?root.querySelectorAll('audio'):[];
  for(var i=0;i<auds.length;i++){
   var a=auds[i];
   var s=a.currentSrc||a.getAttribute('src')||'';
   if(s&&s.indexOf('blob:')!==0)addA(s,'Audio');
   var srcs=a.querySelectorAll('source');
   for(var j=0;j<srcs.length;j++){
    var su=srcs[j].src||srcs[j].getAttribute('src')||'';
    if(su&&su.indexOf('blob:')!==0)addA(su,'Audio');
   }
  }
  if(depth<3&&root.querySelectorAll){
   var hosts=root.querySelectorAll('shreddit-player,media-player,media-controller,mux-player,vimeo-player,vidstack-player,video-js,jwplayer');
   for(var k=0;k<hosts.length&&k<20;k++){if(hosts[k].shadowRoot)scanDom(hosts[k].shadowRoot,depth+1);}
  }
 }
 scanDom(document,0);

 try{
  if(window.html5player){
   var hp=window.html5player;
   var hls=(typeof hp.getHLS==='function'?hp.getHLS():hp.url_hls)||'';
   var hi=(typeof hp.getVideoUrlHigh==='function'?hp.getVideoUrlHigh():hp.url_high)||'';
   var lo=(typeof hp.getVideoUrlLow==='function'?hp.getVideoUrlLow():hp.url_low)||'';
   if(hls)addV(hls,0,0,'HLS');
   if(hi)addV(hi,0,720,'HD MP4');
   if(lo)addV(lo,0,360,'SD MP4');
   if(!out.thumb&&hp.url_thumb169)out.thumb=abs(hp.url_thumb169);
  }
  var wKeys=Object.keys(window);
  for(var wi=0;wi<wKeys.length;wi++){
   var wk=wKeys[wi];
   if(wk.indexOf('flashvars')===0){
    var fv=window[wk];
    if(fv&&typeof fv==='object'){
     if(fv.license_code&&!out.licenseCode)out.licenseCode=String(fv.license_code);
     if(fv.video_title&&!out.title)out.title=String(fv.video_title);
     if(fv.image_url&&!out.thumb)out.thumb=abs(String(fv.image_url));
     if(Array.isArray(fv.mediaDefinitions)){
      for(var mi=0;mi<fv.mediaDefinitions.length;mi++){
       var md=fv.mediaDefinitions[mi];
       if(!md||!md.videoUrl)continue;
       var vu=String(md.videoUrl);
       var fmt=String(md.format||'').toLowerCase();
       var qh=parseInt(String(Array.isArray(md.quality)?md.quality[0]:(md.quality||'0')).replace(/[^0-9]/g,''),10)||0;
       if(fmt==='mp4'&&vu.indexOf('get_media')>=0){
        if(out.mediaDefUrls.length<3)out.mediaDefUrls.push(abs(vu));
       }else{
        addV(vu,0,qh,qh>0?(qh+'p'):(fmt==='hls'?'HLS':'MP4'));
       }
      }
     }
     var kvsKeys=[['video_url','video_url_text'],['video_alt_url','video_alt_url_text'],['video_alt_url2','video_alt_url2_text'],['video_alt_url3','video_alt_url3_text'],['video_alt_url4','video_alt_url4_text']];
     for(var ki=0;ki<kvsKeys.length;ki++){
      var kv=fv[kvsKeys[ki][0]];
      var kl=String(fv[kvsKeys[ki][1]]||'');
      if(typeof kv==='string'&&kv.length>8){
       var kh=parseInt(kl.replace(/[^0-9]/g,''),10)||0;
       addV(kv,0,kh,kl||'MP4');
      }
     }
    }
   }
  }
  var xSrcList=[];
  if(window.initials){
   if(!out.dur&&window.initials.videoModel&&window.initials.videoModel.duration>0)out.dur=Math.round(window.initials.videoModel.duration);
   if(!out.dur&&window.initials.xplayerSettings&&window.initials.xplayerSettings.video&&window.initials.xplayerSettings.video.duration>0)out.dur=Math.round(window.initials.xplayerSettings.video.duration);
   if(window.initials.xplayerSettings&&window.initials.xplayerSettings.sources)xSrcList.push(window.initials.xplayerSettings.sources);
   if(window.initials.videoModel&&window.initials.videoModel.sources)xSrcList.push(window.initials.videoModel.sources);
  }
  xSrcList.forEach(function(xs){
   if(!xs||typeof xs!=='object')return;
   if(xs.hls&&typeof xs.hls==='object'){
    Object.keys(xs.hls).forEach(function(ck){
     var ho=xs.hls[ck];
     if(typeof ho==='string'&&ho.indexOf('http')===0)addV(ho,0,0,'HLS');
     else if(ho&&typeof ho==='object'){
      if(ho.url)addV(ho.url,0,0,'HLS');
      if(ho.fallback)addV(ho.fallback,0,0,'HLS');
     }
    });
   }
   ['standard','mp4','download'].forEach(function(bk){
    var blk=xs[bk];if(!blk||typeof blk!=='object')return;
    function walkX(node,hintKey){
     if(!node)return;
     var kh=parseInt(String(hintKey||'0').replace(/[^0-9]/g,''),10)||0;
     if(typeof node==='string'&&node.indexOf('http')===0){addV(node,0,kh,hintKey||'MP4');return;}
     if(Array.isArray(node)){node.forEach(function(it){walkX(it,hintKey);});return;}
     if(typeof node==='object'){
      var qh=parseInt(String(node.label||node.quality||hintKey||'0').replace(/[^0-9]/g,''),10)||kh;
      if(node.url&&typeof node.url==='string')addV(node.url,0,qh,node.label||node.quality||hintKey||'MP4');
      if(node.fallback&&typeof node.fallback==='string')addV(node.fallback,0,qh,node.label||node.quality||hintKey||'MP4');
      Object.keys(node).forEach(function(nk){if(nk!=='url'&&nk!=='fallback'&&nk!=='label'&&nk!=='quality')walkX(node[nk],nk);});
     }
    }
    walkX(blk,'');
   });
  });
  if(typeof window.jwplayer==='function'){
   var jp=window.jwplayer(),ji=jp&&jp.getPlaylistItem?jp.getPlaylistItem():null;
   if(ji){
    if(ji.file)addV(ji.file,0,0,'JW');
    if(Array.isArray(ji.sources))ji.sources.forEach(function(s){if(s&&s.file){var qh=parseInt(String(s.label||'0').replace(/[^0-9]/g,''),10)||0;addV(s.file,0,qh,s.label||'JW');}});
   }
  }
 }catch(e){}

 if(window.performance&&performance.getEntriesByType){
  var es=performance.getEntriesByType('resource')||[];
  for(var i=es.length-1;i>=0&&i>=es.length-120;i--){
   var u=es[i]&&es[i].name||'';
   if(!u||u.indexOf('http')!==0||isSeg(u))continue;
   var l=u.toLowerCase();
   if(/\.(mp3|m4a|aac|ogg|opus)(\?|#|$)|mime=audio(%2f|\/)/i.test(l))addA(u,'Audio');
   else if(/\.(m3u8|mpd|mp4|webm|m4v)(\?|#|$)|format=m3u8|format=mpd|mpegurl|dash\+xml|mime=video(%2f|\/)/i.test(l))addV(u,0,0,'Stream');
  }
 }

 var scripts=document.querySelectorAll('script[type="application/ld+json"],script[type="application/json"],script:not([src])');
 var scannedChars=0;
 var urlRe=/"(?:contentUrl|video_url|video_alt_url\d?|videoUrl|playable_url_quality_hd|playable_url|browser_native_hd_url|browser_native_sd_url|hd_src_no_ratelimit|hd_src|sd_src|hls_url|hlsManifestUrl|manifest_url|dash_url|stream_url|progressive_url|base_url|mp4|file|src)"\s*:\s*"((?:function\/0\/)?https?:\\?\/\\?\/[^"]+)"/gi;
 var hpRe=/html5player\.setVideo(?:HLS|UrlHigh|UrlLow)\(\s*['"]([^'"]+)['"]\s*\)/gi;
 var lcRe=/license_code\s*[:=]\s*['"](\$?\d{10,})['"]/i;
 for(var i=0;i<scripts.length&&scannedChars<750000;i++){
  var txt=scripts[i].textContent||'';
  if(txt.length<20||txt.length>550000)continue;
  scannedChars+=txt.length;
  if(!out.licenseCode){var lm=lcRe.exec(txt);if(lm)out.licenseCode=lm[1];}
  var hm;hpRe.lastIndex=0;
  while((hm=hpRe.exec(txt))!==null){addV(hm[1],0,0,'Stream');}
  var m;urlRe.lastIndex=0;var hits=0;
  while((m=urlRe.exec(txt))!==null&&hits<16){
   hits++;
   var u=m[1].replace(/\\\//g,'/').replace(/\\u0026/g,'&').replace(/&amp;/g,'&');
   var low=u.toLowerCase();
   if(/\.(mp3|m4a|aac|ogg|opus)(\?|#|$)/i.test(low))addA(u,'Audio');
   else if(/(\.m3u8|\.mpd|\.mp4|\.webm|function\/0\/|video|fbcdn\.net|cdninstagram\.com|v1\.pinimg\.com|phncdn|xhcdn)/i.test(low))addV(u,0,0,'HD');
  }
 }

 var imgs=document.querySelectorAll('article img, main img, [role="presentation"] img');
 for(var i=0;i<imgs.length&&out.images.length<12;i++){
  var im=imgs[i];
  var nw=im.naturalWidth||0,nh=im.naturalHeight||0;
  if(nw>=400&&nh>=400){
   var best=im.currentSrc||im.src||'';
   if(best)addI(best);
  }
 }

 var ifs=document.querySelectorAll('iframe');
 for(var i=0;i<ifs.length&&out.embeds.length<8;i++){
  var eu=ifs[i].getAttribute('src')||ifs[i].getAttribute('data-src')||'';
  if(eu)addE(eu);
 }
 return JSON.stringify(out);
}catch(e){return '';}
})()''';
      final raw = await web.evaluateJs(js).timeout(const Duration(seconds: 3));
      if (raw.isEmpty || raw == 'null' || raw == '""') return UniversalExtractedMedia.empty;
      dynamic decoded = await decodeJsonAsync(raw);
      if (decoded is String) {
        if (decoded.isEmpty) return UniversalExtractedMedia.empty;
        decoded = await decodeJsonAsync(decoded);
      }
      if (decoded is! Map) return UniversalExtractedMedia.empty;
      final title = ((decoded['title'] as String?) ?? '').trim();
      final author = ((decoded['author'] as String?) ?? '').trim();
      final thumb = ((decoded['thumb'] as String?) ?? '').trim();
      final dur = (decoded['dur'] as num?)?.toInt() ?? 0;
      final liveUa = ((decoded['ua'] as String?) ?? '').trim();
      final licenseCode = ((decoded['licenseCode'] as String?) ?? '').trim();
      final effUa = liveUa.isNotEmpty ? liveUa : ua;
      final cookies = HostPolicy.isNoCookieReplayHost(pageUrl) ? '' : await NativeBridge.getCookies(pageUrl);

      final choices = <MediaQualityChoice>[];
      final seen = <String>{};

      for (final mdUrl in ((decoded['mediaDefUrls'] as List?) ?? const []).map((e) => _cleanUrl(e.toString()))) {
        if (!mdUrl.startsWith('http')) continue;
        final resolved = await _resolveMediaDefinitionsJson(
          mdUrl,
          referer: pageUrl,
          ua: effUa,
          cookie: cookies,
          platform: platform,
        );
        for (final c in resolved) {
          if (seen.add(c.url)) choices.add(c);
        }
      }

      for (final v in ((decoded['videos'] as List?) ?? const []).whereType<Map>()) {
        var u = ((v['u'] as String?) ?? '').trim();
        if (u.startsWith('function/0/')) {
          u = _decodeKvsUrl(u, licenseCode);
        }
        u = _cleanUrl(u);
        if (!u.startsWith('http') || !seen.add(u)) continue;
        final low = u.toLowerCase();
        final isHls = low.contains('.m3u8') || low.contains('mpegurl') || low.contains('/master.txt');
        final isDash = !isHls && (low.contains('.mpd') || low.contains('dash+xml'));
        final rawH = (v['h'] as num?)?.toInt() ?? 0;
        final h = rawH > 0 ? rawH : _heightFromUrl(u);
        final lbl = ((v['l'] as String?) ?? '').trim();
        choices.add(MediaQualityChoice(
          label: h > 0 ? _heightLabel(h) : (isHls ? 'HLS' : (isDash ? 'DASH' : (lbl.isNotEmpty ? lbl : 'MP4'))),
          detail: [if (platform.isNotEmpty) platform, isHls ? 'HLS Stream' : (isDash ? 'DASH Stream' : 'Direct Video')].join(' · '),
          url: u,
          height: h,
          isHls: isHls,
          isDash: isDash,
          referer: pageUrl,
          ua: effUa,
          cookie: cookies,
        ));
      }
      for (final a in ((decoded['audios'] as List?) ?? const []).whereType<Map>()) {
        final u = _cleanUrl((a['u'] as String?) ?? '');
        if (!u.startsWith('http') || !seen.add(u)) continue;
        choices.add(MediaQualityChoice(
          label: u.toLowerCase().contains('.mp3') ? 'MP3' : 'M4A',
          detail: [if (platform.isNotEmpty) platform, 'Audio'].join(' · '),
          url: u,
          isAudioOnly: true,
          referer: pageUrl,
          ua: effUa,
          cookie: cookies,
        ));
      }

      final images = ((decoded['images'] as List?) ?? const [])
          .map((e) => _cleanUrl(e.toString()))
          .where((u) => u.startsWith('http'))
          .toList();

      if (choices.isEmpty) {
        final embeds = ((decoded['embeds'] as List?) ?? const [])
            .map((e) => _cleanUrl(e.toString()))
            .where((u) => u.startsWith('http'))
            .toList();
        for (final emb in embeds.take(4)) {
          final embRes = await _extractEmbedUrl(
            emb,
            parentUrl: pageUrl,
            ua: effUa,
            fallbackTitle: title,
            fallbackThumb: thumb,
            fallbackDur: dur,
            fallbackImages: images,
          );
          if (!embRes.isEmpty) return embRes;
        }
      }

      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: effUa,
        cookie: cookies,
        durationSec: dur.toDouble(),
      );
      expanded.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
      return UniversalExtractedMedia(
        platform: platform,
        title: title,
        author: author,
        thumbnailUrl: thumb,
        durationSec: dur,
        choices: expanded.take(12).toList(),
        imageUrls: images.take(20).toList(),
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static Future<String> _resolveDoodStreamUrl(
    String pageUrl,
    String html, {
    required String ua,
    String cookie = '',
  }) async {
    final info = JsUnpacker.extractDoodPassInfo(html);
    if (info == null) return '';
    try {
      final base = Uri.parse(pageUrl);
      final passUri = base.resolve(info.passPath);
      final r = await AurexHttp.shared
          .get(
            passUri,
            headers: {
              'User-Agent': ua,
              'Referer': pageUrl,
              if (cookie.isNotEmpty) 'Cookie': cookie,
            },
          )
          .timeout(const Duration(seconds: 6));
      if (r.statusCode != 200 || r.body.isEmpty) return '';
      final prefix = r.body.trim();
      if (!prefix.startsWith('http')) return '';
      const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789';
      final salt = StringBuffer();
      var seed = DateTime.now().millisecondsSinceEpoch;
      for (var i = 0; i < 10; i++) {
        seed = (seed * 1103515245 + 12345) & 0x7fffffff;
        salt.write(chars[seed % chars.length]);
      }
      final exp = DateTime.now().millisecondsSinceEpoch;
      final tok = info.token.isNotEmpty ? '?token=${info.token}&expiry=$exp' : '?expiry=$exp';
      return '$prefix$salt$tok';
    } catch (_) {
      return '';
    }
  }

  static Future<UniversalExtractedMedia> _extractEmbedUrl(
    String emb, {
    required String parentUrl,
    required String ua,
    String fallbackTitle = '',
    String fallbackThumb = '',
    int fallbackDur = 0,
    List<String> fallbackImages = const [],
    int depth = 0,
  }) async {
    if (depth > 2) return UniversalExtractedMedia.empty;
    if (YoutubeExtractor.isYouTubeUrl(emb)) {
      final yt = await YoutubeExtractor.extract(emb);
      if (yt != null && yt.choices.isNotEmpty) {
        return UniversalExtractedMedia(
          platform: 'YouTube Embed',
          title: yt.title.isNotEmpty ? yt.title : fallbackTitle,
          author: yt.author,
          thumbnailUrl: yt.thumbnailUrl.isNotEmpty ? yt.thumbnailUrl : fallbackThumb,
          durationSec: yt.durationSec > 0 ? yt.durationSec : fallbackDur,
          choices: yt.choices,
          imageUrls: fallbackImages.take(20).toList(),
        );
      }
    } else if (emb.contains('vimeo.com')) {
      final vm = await _extractVimeo(emb, ua: ua);
      if (!vm.isEmpty) return vm;
    } else if (emb.contains('dailymotion.com')) {
      final dm = await _extractDailymotion(emb, ua: ua);
      if (!dm.isEmpty) return dm;
    } else if (emb.contains('streamable.com')) {
      final st = await _extractStreamable(emb, ua: ua);
      if (!st.isEmpty) return st;
    } else if (emb.contains('rumble.com')) {
      final rm = await _extractRumble(emb, ua: ua);
      if (!rm.isEmpty) return rm;
    } else if (emb.contains('twitch.tv')) {
      final tw = await _extractTwitchClip(emb, ua: ua);
      if (!tw.isEmpty) return tw;
    } else if (emb.contains('wistia.com') || emb.contains('wistia.net')) {
      final ws = await _extractWistia(emb, ua: ua);
      if (!ws.isEmpty) return ws;
    } else if (emb.contains('loom.com')) {
      final lm = await _extractLoom(emb, ua: ua);
      if (!lm.isEmpty) return lm;
    } else if (emb.contains('videodelivery.net') || emb.contains('cloudflarestream.com')) {
      final cfM = RegExp(r'/([a-f0-9]{32})(?:/|\?|$)', caseSensitive: false).firstMatch(emb);
      final cfUri = Uri.tryParse(emb);
      if (cfM != null && cfUri != null && cfUri.host.isNotEmpty) {
        final cfId = cfM.group(1)!;
        final hlsUrl = Uri(scheme: 'https', host: cfUri.host, path: '/$cfId/manifest/video.m3u8').toString();
        final expanded = await _expandHlsChoicesIfNeeded(
          [
            MediaQualityChoice(
              label: 'HLS',
              detail: 'Cloudflare Stream',
              url: hlsUrl,
              height: 0,
              isHls: true,
              referer: parentUrl,
              ua: ua,
            ),
          ],
          referer: parentUrl,
          ua: ua,
        );
        if (expanded.isNotEmpty) {
          return UniversalExtractedMedia(
            platform: 'Cloudflare Stream',
            title: fallbackTitle,
            thumbnailUrl: fallbackThumb,
            durationSec: fallbackDur,
            choices: expanded,
            imageUrls: fallbackImages.take(20).toList(),
          );
        }
      }
    } else if (!HostPolicy.isNoCookieReplayHost(emb)) {
      final gen = await _extractGenericHtml(
        emb,
        platform: 'Embed',
        ua: ua,
        refererOverride: parentUrl,
        allowNestedEmbed: depth < 1,
        embedDepth: depth + 1,
      );
      if (!gen.isEmpty) {
        return UniversalExtractedMedia(
          platform: gen.platform,
          title: gen.title.isNotEmpty ? gen.title : fallbackTitle,
          thumbnailUrl: gen.thumbnailUrl.isNotEmpty ? gen.thumbnailUrl : fallbackThumb,
          durationSec: fallbackDur,
          choices: gen.choices,
          imageUrls: fallbackImages.take(20).toList(),
        );
      }
    }
    return UniversalExtractedMedia.empty;
  }

  static Future<UniversalExtractedMedia> _extractGenericHtml(
    String pageUrl, {
    required String platform,
    required String ua,
    String refererOverride = '',
    bool allowNestedEmbed = true,
    int embedDepth = 0,
  }) async {
    try {
      final cookies = HostPolicy.isNoCookieReplayHost(pageUrl) ? '' : await NativeBridge.getCookies(pageUrl);
      final reqRef = refererOverride.isNotEmpty ? refererOverride : pageUrl;
      final origin = _originOf(reqRef);
      final res = await AurexHttp.shared
          .get(
            Uri.parse(pageUrl),
            headers: {
              'User-Agent': ua,
              'Accept': 'text/html,application/xhtml+xml,*/*',
              if (refererOverride.isNotEmpty) 'Referer': refererOverride,
              if (origin.isNotEmpty && refererOverride.isNotEmpty) 'Origin': origin,
              if (cookies.isNotEmpty) 'Cookie': cookies,
            },
          )
          .timeout(const Duration(seconds: 7));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final html = res.body.length > 900000 ? res.body.substring(0, 900000) : res.body;
      final baseUri = Uri.tryParse(pageUrl);
      final titleMatch = _metaTitleRe.firstMatch(html);
      final title = titleMatch != null ? _decodeHtmlEntities(titleMatch.group(1) ?? '').trim() : '';
      final imgMatch = _metaImageRe.firstMatch(html);
      final thumb = imgMatch != null ? _cleanUrl(imgMatch.group(1) ?? '') : '';

      final lcMatch = RegExp(r'''license_code\s*[:=]\s*['"](\$?\d{10,})['"]''', caseSensitive: false).firstMatch(html);
      final licenseCode = lcMatch?.group(1) ?? '';

      final seen = <String>{};
      final choices = <MediaQualityChoice>[];

      void addCandidate(String rawUrl, {int hintHeight = 0, String hintLabel = ''}) {
        var clean = rawUrl.trim();
        if (clean.startsWith('function/0/')) {
          clean = _decodeKvsUrl(clean, licenseCode);
        }
        clean = _cleanUrl(clean);
        if (clean.isEmpty) return;
        if (!clean.startsWith('http') && baseUri != null) {
          clean = baseUri.resolve(clean).toString();
        }
        if (!clean.startsWith('http') || !seen.add(clean)) return;
        if (SmartMediaFilterEngine.isDecorativeOrIrrelevantUrl(clean)) return;
        final low = clean.toLowerCase();
        if (RegExp(r'\.(?:jpg|jpeg|png|webp|gif|svg|css|js|ico|woff2?)(?:\?|#|$)').hasMatch(low)) return;
        final isAudio = RegExp(r'\.(?:mp3|m4a|aac|ogg|oga|opus|flac|wav)(?:\?|#|$)').hasMatch(low);
        final isHls = low.contains('.m3u8') || low.contains('mpegurl') || low.contains('/master.txt');
        final isDash = !isHls && (low.contains('.mpd') || low.contains('dash+xml'));
        if (!(isAudio || isHls || isDash || low.contains('.mp4') || low.contains('.webm') || low.contains('video'))) return;
        final h = hintHeight > 0 ? hintHeight : _heightFromUrl(clean);
        final audLbl = low.contains('.flac')
            ? 'FLAC'
            : (low.contains('.opus') ? 'OPUS' : (low.contains('.wav') ? 'WAV' : (low.contains('.ogg') || low.contains('.oga') ? 'OGG' : (low.contains('.aac') ? 'AAC' : (low.contains('.mp3') ? 'MP3' : 'M4A')))));
        choices.add(MediaQualityChoice(
          label: isAudio
              ? audLbl
              : (h > 0 ? _heightLabel(h) : (isHls ? 'HLS' : (isDash ? 'DASH' : (hintLabel.isNotEmpty ? hintLabel : 'MP4')))),
          detail: isAudio ? 'Extracted Audio' : (isHls ? 'Extracted HLS' : (isDash ? 'Extracted DASH' : 'Extracted Video')),
          url: clean,
          height: h,
          isHls: isHls,
          isDash: isDash,
          isAudioOnly: isAudio,
          referer: pageUrl,
          origin: _originOf(pageUrl),
          ua: ua,
          cookie: cookies,
        ));
      }

      for (final m in RegExp(r'''html5player\.setVideo(?:HLS|UrlHigh|UrlLow)\(\s*['"]([^'"]+)['"]\s*\)''', caseSensitive: false).allMatches(html)) {
        addCandidate(m.group(1) ?? '');
      }
      for (final m in RegExp(r'''(?:video_url|video_alt_url\d?)\s*[:=]\s*['"]((?:function/0/)?https?://[^'"]+)['"]''', caseSensitive: false).allMatches(html)) {
        addCandidate(m.group(1) ?? '');
      }
      for (final m in RegExp(r'''"videoUrl"\s*:\s*"(https?:\\?/\\?/[^"]+)"''', caseSensitive: false).allMatches(html)) {
        final vu = _cleanUrl(m.group(1) ?? '');
        if (vu.contains('get_media')) {
          final resolved = await _resolveMediaDefinitionsJson(vu, referer: pageUrl, ua: ua, cookie: cookies, platform: platform);
          for (final c in resolved) {
            if (seen.add(c.url)) choices.add(c);
          }
        } else {
          addCandidate(vu);
        }
      }
      for (final m in RegExp(r'''(?:file|src)\s*:\s*['"](https?://[^'"]+\.(?:m3u8|mpd|mp4|webm|/master\.txt)[^'"]*)['"]''', caseSensitive: false).allMatches(html)) {
        addCandidate(m.group(1) ?? '');
      }

      final unpackedBlocks = JsUnpacker.unpackAll(html);
      for (final u in JsUnpacker.extractMovieHostUrls(html)) {
        addCandidate(u);
      }
      for (final block in unpackedBlocks) {
        for (final u in JsUnpacker.extractMovieHostUrls(block)) {
          addCandidate(u);
        }
      }
      if (html.contains('/pass_md5/')) {
        final doodUrl = await _resolveDoodStreamUrl(pageUrl, html, ua: ua, cookie: cookies);
        if (doodUrl.startsWith('http')) {
          addCandidate(doodUrl, hintLabel: 'MP4');
        }
      }
      if (html.contains('stream_data')) {
        for (final m in RegExp(r'''['"](?:4k|1080p|720p|480p|360p|240p|m3u8(?:_\d+p)?)['"]\s*:\s*\[\s*['"](https?://[^'"]+)['"]''', caseSensitive: false).allMatches(html)) {
          addCandidate(m.group(1) ?? '');
        }
      }
      if (html.contains('xplayerSettings') || html.contains('videoModel')) {
        for (final m in RegExp(r'''"(?:url|fallback|hls)"\s*:\s*"(https?:\\?/\\?/[^"]+(?:\.m3u8|\.mp4|xhcdn|xhpingcdn)[^"]*)"''', caseSensitive: false).allMatches(html)) {
          addCandidate(m.group(1) ?? '');
        }
      }

      for (final m in _metaVideoRe.allMatches(html)) addCandidate(m.group(1) ?? '');
      for (final m in _ldContentUrlRe.allMatches(html)) addCandidate(m.group(1) ?? '');
      for (final m in _jsonMediaRe.allMatches(html)) addCandidate(m.group(1) ?? '');
      for (final m in _tagSrcRe.allMatches(html)) addCandidate(m.group(1) ?? '');
      if (choices.isEmpty) {
        for (final m in _directStreamRe.allMatches(html)) {
          addCandidate(m.group(0) ?? '');
          if (choices.length >= 6) break;
        }
      }

      if (choices.isEmpty && allowNestedEmbed) {
        for (final m in RegExp(r'''<iframe[^>]+(?:src|data-src)\s*=\s*['"]([^'"]+)['"]''', caseSensitive: false).allMatches(html)) {
          var emb = _cleanUrl(m.group(1) ?? '');
          if (emb.isEmpty) continue;
          if (!emb.startsWith('http') && baseUri != null) emb = baseUri.resolve(emb).toString();
          if (!emb.startsWith('http')) continue;
          final embRes = await _extractEmbedUrl(emb, parentUrl: pageUrl, ua: ua, fallbackTitle: title, fallbackThumb: thumb, depth: embedDepth);
          if (!embRes.isEmpty) return embRes;
        }
      }

      final expanded = await _expandHlsChoicesIfNeeded(
        choices,
        referer: pageUrl,
        ua: ua,
        cookie: cookies,
      );
      expanded.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        return b.height.compareTo(a.height);
      });
      return UniversalExtractedMedia(
        platform: platform,
        title: title,
        thumbnailUrl: thumb,
        choices: expanded.take(10).toList(),
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  /// Optional user-configured Cobalt v10 API fallback (`tunnel`, `redirect`, `local-processing`, `picker`).
  static Future<UniversalExtractedMedia> extractViaCobalt(
    String pageUrl, {
    required String platform,
    required String ua,
    String videoQuality = '1080',
  }) async {
    final ep = CobaltPrefs.endpoint;
    if (!ep.startsWith('http://') && !ep.startsWith('https://')) return UniversalExtractedMedia.empty;
    try {
      final hdrs = <String, String>{
        'Accept': 'application/json',
        'Content-Type': 'application/json',
        'User-Agent': ua,
        if (CobaltPrefs.apiKey.isNotEmpty) 'Authorization': 'Api-Key ${CobaltPrefs.apiKey}',
      };
      final res = await AurexHttp.shared
          .post(
            Uri.parse(ep),
            headers: hdrs,
            body: jsonEncode({
              'url': pageUrl,
              'videoQuality': videoQuality,
              'filenameStyle': 'pretty',
            }),
          )
          .timeout(const Duration(seconds: 9));
      if (res.statusCode != 200 || res.body.isEmpty) return UniversalExtractedMedia.empty;
      final j = await decodeJsonAsync(res.body);
      if (j is! Map) return UniversalExtractedMedia.empty;
      final status = ((j['status'] as String?) ?? '').toLowerCase();
      final choices = <MediaQualityChoice>[];
      final images = <String>[];

      if (status == 'tunnel' || status == 'redirect') {
        final u = _cleanUrl((j['url'] as String?) ?? '');
        final fname = ((j['filename'] as String?) ?? '').trim();
        if (u.startsWith('http')) {
          final isAud = RegExp(r'\.(?:mp3|m4a|ogg|opus|wav)$', caseSensitive: false).hasMatch(fname);
          choices.add(MediaQualityChoice(
            label: isAud ? 'Audio (Cobalt)' : '1080p (Cobalt)',
            detail: fname.isNotEmpty ? fname : 'Cobalt Stream',
            url: u,
            height: isAud ? 0 : 1080,
            isAudioOnly: isAud,
            ua: ua,
          ));
        }
      } else if (status == 'local-processing') {
        final tunnels = (j['tunnel'] as List?)?.map((e) => _cleanUrl(e.toString())).where((u) => u.startsWith('http')).toList() ?? const [];
        final out = j['output'];
        final fname = out is Map ? ((out['filename'] as String?) ?? '').trim() : '';
        if (tunnels.length >= 2) {
          choices.add(MediaQualityChoice(
            label: '1080p (Cobalt Mux)',
            detail: fname.isNotEmpty ? fname : 'Cobalt Video+Audio',
            url: tunnels[0],
            audioUrl: tunnels[1],
            height: 1080,
            ua: ua,
          ));
        } else if (tunnels.length == 1) {
          final isAud = ((j['type'] as String?) ?? '').toLowerCase() == 'audio';
          choices.add(MediaQualityChoice(
            label: isAud ? 'Audio (Cobalt)' : '1080p (Cobalt)',
            detail: fname.isNotEmpty ? fname : 'Cobalt Stream',
            url: tunnels[0],
            height: isAud ? 0 : 1080,
            isAudioOnly: isAud,
            ua: ua,
          ));
        }
      } else if (status == 'picker') {
        final items = (j['picker'] as List?)?.whereType<Map>().toList() ?? const [];
        var idx = 0;
        for (final it in items) {
          final type = ((it['type'] as String?) ?? '').toLowerCase();
          final u = _cleanUrl((it['url'] as String?) ?? '');
          if (!u.startsWith('http')) continue;
          if (type == 'photo') {
            images.add(u);
          } else {
            idx++;
            choices.add(MediaQualityChoice(
              label: idx == 1 ? 'HD (Cobalt)' : 'Clip #$idx',
              detail: 'Cobalt Media',
              url: u,
              height: 1080,
              ua: ua,
            ));
          }
        }
        final aud = _cleanUrl((j['audio'] as String?) ?? '');
        if (aud.startsWith('http')) {
          choices.add(MediaQualityChoice(
            label: 'Audio (Cobalt)',
            detail: 'Extracted Audio',
            url: aud,
            isAudioOnly: true,
            ua: ua,
          ));
        }
      }

      return UniversalExtractedMedia(
        platform: platform.isNotEmpty ? platform : 'Cobalt',
        choices: choices,
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  static String _cleanUrl(String raw) => raw
      .replaceAll(r'\/', '/')
      .replaceAll(r'\u0026', '&')
      .replaceAll(r'\u003d', '=')
      .replaceAll('&amp;', '&')
      .trim();

  static String _decodeHtmlEntities(String s) => s
      .replaceAll('&amp;', '&')
      .replaceAll('&quot;', '"')
      .replaceAll('&#39;', "'")
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>');

  static int _heightFromUrl(String u) => inferHeightFromUrl(u);

  static String _heightLabel(int h) {
    if (h >= 2160) return '4K';
    if (h >= 1440) return '2K';
    if (h > 0) return '${h}p';
    return 'HD';
  }

  /// Dedicated Instagram Reel / Post / TV extractor (embed captioned HTML + JSON-LD + og:video).
  static Future<UniversalExtractedMedia> _extractInstagram(String pageUrl, {required String ua}) async {
    try {
      final clean = pageUrl.split('?').first.replaceAll(RegExp(r'/+$'), '');
      final shortcodeMatch = RegExp(r'/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)').firstMatch(clean);
      final candidates = <String>[
        if (shortcodeMatch != null) 'https://www.instagram.com/p/${shortcodeMatch.group(1)}/embed/captioned/',
        pageUrl,
      ];
      final seenUrls = <String>{};
      final choices = <MediaQualityChoice>[];
      final images = <String>[];
      String title = '';
      String thumb = '';

      for (final target in candidates) {
        if (choices.isNotEmpty) break;
        final res = await AurexHttp.shared
            .get(
              Uri.parse(target),
              headers: {
                'User-Agent': ua,
                'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
                'Accept-Language': 'en-US,en;q=0.9',
              },
            )
            .timeout(const Duration(seconds: 8));
        if (res.statusCode < 200 || res.statusCode >= 300 || res.body.isEmpty) continue;
        final body = res.body;

        if (title.isEmpty) {
          final tm = RegExp(r'<meta[^>]+property="og:title"[^>]+content="([^"]+)"', caseSensitive: false).firstMatch(body) ??
              RegExp(r'<title[^>]*>([^<]+)</title>', caseSensitive: false).firstMatch(body);
          if (tm != null) title = _decodeHtmlEntities(tm.group(1)!).trim();
        }
        if (thumb.isEmpty) {
          final th = RegExp(r'<meta[^>]+property="og:image"[^>]+content="([^"]+)"', caseSensitive: false).firstMatch(body);
          if (th != null) thumb = _cleanUrl(th.group(1)!);
        }

        for (final re in [
          RegExp(r'"video_url"\s*:\s*"(https?:[^"]+)"'),
          RegExp(r'"contentUrl"\s*:\s*"(https?:[^"]+\.mp4[^"]*)"'),
          RegExp(r'<meta[^>]+property="og:video(?::secure_url)?"[^>]+content="(https?:[^"]+)"', caseSensitive: false),
        ]) {
          for (final m in re.allMatches(body)) {
            final u = _cleanUrl(m.group(1)!);
            if (!u.startsWith('http') || !seenUrls.add(u)) continue;
            final h = _heightFromUrl(u);
            choices.add(MediaQualityChoice(
              label: h > 0 ? _heightLabel(h) : 'HD MP4',
              detail: 'Instagram Video',
              url: u,
              height: h > 0 ? h : 720,
              ua: ua,
              referer: 'https://www.instagram.com/',
            ));
          }
        }

        if (choices.isEmpty && thumb.startsWith('http') && !images.contains(thumb)) {
          images.add(thumb);
        }
      }

      if (choices.isEmpty && images.isEmpty) return UniversalExtractedMedia.empty;
      return UniversalExtractedMedia(
        platform: 'Instagram',
        title: title,
        thumbnailUrl: thumb,
        choices: choices,
        imageUrls: images,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }

  /// Dedicated Facebook Watch / Reel / Video extractor (native HD/SD JSON fields + og:video).
  static Future<UniversalExtractedMedia> _extractFacebook(String pageUrl, {required String ua}) async {
    try {
      final res = await AurexHttp.shared
          .get(
            Uri.parse(pageUrl),
            headers: {
              'User-Agent': ua,
              'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
              'Accept-Language': 'en-US,en;q=0.9',
              'Sec-Fetch-Mode': 'navigate',
            },
          )
          .timeout(const Duration(seconds: 9));
      if (res.statusCode < 200 || res.statusCode >= 300 || res.body.isEmpty) {
        return UniversalExtractedMedia.empty;
      }
      final body = res.body;
      final seenUrls = <String>{};
      final choices = <MediaQualityChoice>[];

      String title = '';
      final tm = RegExp(r'<meta[^>]+property="og:title"[^>]+content="([^"]+)"', caseSensitive: false).firstMatch(body) ??
          RegExp(r'<title[^>]*>([^<]+)</title>', caseSensitive: false).firstMatch(body);
      if (tm != null) title = _decodeHtmlEntities(tm.group(1)!).trim();

      String thumb = '';
      final th = RegExp(r'<meta[^>]+property="og:image"[^>]+content="([^"]+)"', caseSensitive: false).firstMatch(body);
      if (th != null) thumb = _cleanUrl(th.group(1)!);

      void addCandidate(String rawUrl, String label, int height) {
        final u = _cleanUrl(rawUrl);
        if (!u.startsWith('http') || !seenUrls.add(u)) return;
        choices.add(MediaQualityChoice(
          label: label,
          detail: 'Facebook MP4',
          url: u,
          height: height,
          ua: ua,
          referer: 'https://www.facebook.com/',
        ));
      }

      for (final re in [
        RegExp(r'"browser_native_hd_url"\s*:\s*"(https?:[^"]+)"'),
        RegExp(r'"playable_url_quality_hd"\s*:\s*"(https?:[^"]+)"'),
        RegExp(r'"hd_src(?:_no_ratelimit)?"\s*:\s*"(https?:[^"]+)"'),
      ]) {
        for (final m in re.allMatches(body)) {
          addCandidate(m.group(1)!, 'HD (720p+)', 720);
        }
      }
      for (final re in [
        RegExp(r'"browser_native_sd_url"\s*:\s*"(https?:[^"]+)"'),
        RegExp(r'"playable_url"\s*:\s*"(https?:[^"]+)"'),
        RegExp(r'"sd_src(?:_no_ratelimit)?"\s*:\s*"(https?:[^"]+)"'),
      ]) {
        for (final m in re.allMatches(body)) {
          addCandidate(m.group(1)!, 'SD (480p)', 480);
        }
      }
      if (choices.isEmpty) {
        for (final m in RegExp(
          r'<meta[^>]+property="og:video(?::secure_url)?"[^>]+content="(https?:[^"]+)"',
          caseSensitive: false,
        ).allMatches(body)) {
          addCandidate(m.group(1)!, 'Video', 480);
        }
      }

      if (choices.isEmpty) return UniversalExtractedMedia.empty;
      return UniversalExtractedMedia(
        platform: 'Facebook',
        title: title,
        thumbnailUrl: thumb,
        choices: choices,
      );
    } catch (_) {
      return UniversalExtractedMedia.empty;
    }
  }
}
