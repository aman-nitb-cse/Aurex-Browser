import 'dart:convert';
import '../native_bridge.dart';
import 'host_policy.dart';

/// Pure-Dart video page resolver, permalink normalizer & title sanitizer
/// matching Kotlin `VideoPage.kt`, `VideoDl.kt`, and `YtDlpEngine` URL matchers.
class VideoPageEngine {
  static const String videoDlOffHint = 'Video download is off · turn it on in Settings → Downloads';

  static final RegExp _ytIdRe = RegExp(r'^[A-Za-z0-9_-]{11}$');
  static final RegExp _igPermalinkRe = RegExp(
    r'^https?://(?:www\.|m\.)?instagram\.com/(?:[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]{5,})',
    caseSensitive: false,
  );
  static final RegExp _ytHostRe = RegExp(
    r'(?:^|\.)(?:youtube\.com|youtube-nocookie\.com|youtu\.be)$',
    caseSensitive: false,
  );
  static final RegExp _ytItemPathRe = RegExp(
    r'(?:[?&]v=[A-Za-z0-9_-]{11}|^/(?:shorts|live|embed)/[A-Za-z0-9_-]{11}|youtu\.be/[A-Za-z0-9_-]{11})',
    caseSensitive: false,
  );
  static final RegExp _okHostRe = RegExp(r'(?:^|\.)(?:ok\.ru|odnoklassniki\.ru)$', caseSensitive: false);
  static final RegExp _okVideoPathRe = RegExp(r'^/(?:video|videoembed|live)/\d+', caseSensitive: false);
  static final RegExp _genericVideoHostPathRe = RegExp(
    r'(?:vimeo\.com/\d+|dailymotion\.com/video/|dai\.ly/|twitch\.tv/(?:videos/|\w+/clip/)|reddit\.com/r/[^/]+/comments/|twitter\.com/[^/]+/status/|x\.com/[^/]+/status/|tiktok\.com/@[^/]+/video/|facebook\.com/(?:watch|reel|[^/]+/videos/)|fb\.watch/)',
    caseSensitive: false,
  );
  static final RegExp _siteSuffixRe = RegExp(
    r'\s*(?:[-|•·–—]\s*(?:YouTube|YouTube Music|Instagram|TikTok|X|Twitter|Reddit|Vimeo|Dailymotion|Facebook|Twitch|OK\.ru|Watch Online).*$)',
    caseSensitive: false,
  );
  static final RegExp _leadingCountRe = RegExp(r'^\(\d+\)\s*');
  static final RegExp _illegalFileRe = RegExp(r'[\\/:*?"<>|\r\n\t]+');

  /// Exact Kotlin `VideoPage.INFO_JS` for live YouTube SPA video id & title extraction.
  static const String infoJs = r'''(function(){
  function vid(s){var m=(s||'').match(/[?&]v=([A-Za-z0-9_-]{11})/);return m?m[1]:'';}
  try{
    var id='',title='';
    var p=document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');
    var d=(p&&p.getVideoData)?p.getVideoData():null;
    if(d){id=d.video_id||'';title=d.title||'';}
    if(!id){var sh=location.pathname.match(/^\/(?:shorts|live|embed)\/([A-Za-z0-9_-]{11})/);if(sh)id=sh[1];}
    if(!id)id=vid(location.href);
    if(!id){var c=document.querySelector('link[rel=canonical]');if(c)id=vid(c.href);}
    if(!id){var o=document.querySelector('meta[property="og:url"]');if(o)id=vid(o.content);}
    if(!id&&window.ytInitialPlayerResponse&&ytInitialPlayerResponse.videoDetails){
      id=ytInitialPlayerResponse.videoDetails.videoId||'';
      title=title||ytInitialPlayerResponse.videoDetails.title||'';
    }
    if(!title){var t=document.querySelector('meta[property="og:title"]');title=(t&&t.content)||document.title||'';}
    return JSON.stringify({id:id,title:title,url:location.href});
  }catch(e){
    return JSON.stringify({id:'',title:document.title||'',url:location.href});
  }
})()''';

  /// Exact Kotlin `VideoPage.OK_INFO_JS` for live OK.ru video page resolution.
  static const String okInfoJs = r'''(function(){
  function idIn(s){
    if(!s)return '';
    s=String(s);
    var m=s.match(/\/(?:video|videoembed|live)\/(-?\d{6,})/)||s.match(/[?&](?:st\.)?mvId=(-?\d+)/)||
          s.match(/"?(?:movieId|mvId|movie_id)"?\s*[:=]\s*"?(-?\d{6,})/);
    return m?m[1]:'';
  }
  /* A feed post / status page names no video in its address: walk up from the video that is playing (or the biggest one
     on screen) and take the id from the first card that holds exactly one video link / player. Several different ids
     in one container means "cannot tell which", and nothing is guessed. */
  function near(){
    var vs=document.getElementsByTagName('video'),el=null,best=-1;
    for(var i=0;i<vs.length;i++){
      var b=vs[i].getBoundingClientRect();
      var a=Math.max(0,Math.min(b.right,innerWidth)-Math.max(b.left,0))*Math.max(0,Math.min(b.bottom,innerHeight)-Math.max(b.top,0));
      if(!vs[i].paused)a+=1e9;
      if(a>best){best=a;el=vs[i];}
    }
    var n=el;
    for(var d=0;n&&d<16;d++,n=n.parentElement){
      var at=n.attributes;
      for(var k=0;at&&k<at.length;k++){var r=idIn(at[k].value);if(r)return r;}
      var ids={},cnt=0,
          nodes=n.querySelectorAll?n.querySelectorAll('a[href*="/video/"],a[href*="mvId="],[data-options*="movieId"]'):[];
      for(var j=0;j<nodes.length&&j<40;j++){
        var r2=idIn(nodes[j].getAttribute('href'))||idIn(nodes[j].getAttribute('data-options'));
        if(r2&&!ids[r2]){ids[r2]=1;cnt++;}
      }
      if(cnt===1){for(var key in ids)return key;}
      if(cnt>1)return '';
    }
    return '';
  }
  try{
    var c=document.querySelector('link[rel=canonical]'),
        o=document.querySelector('meta[property="og:url"]'),
        v=document.querySelector('meta[property="og:video"],meta[property="og:video:url"]'),
        f=document.querySelector('iframe[src*="/videoembed/"]'),
        t=document.querySelector('meta[property="og:title"]'),
        nr='';
    try{nr=near();}catch(e){}
    return JSON.stringify({
      canonical:c?c.href:'', ogUrl:o?o.content:'', ogVideo:v?v.content:'', player:f?f.src:'', near:nr,
      title:(t&&t.content)||document.title||''
    });
  }catch(e){return JSON.stringify({});}
})()''';

  static String? instagramPermalink(String? url) {
    final raw = (url ?? '').trim();
    if (raw.isEmpty) return null;
    final m = _igPermalinkRe.firstMatch(raw);
    if (m == null) return null;
    final code = m.group(1);
    if (code == null || code.isEmpty) return null;
    final low = raw.toLowerCase();
    final kind = low.contains('/reel') ? 'reel' : (low.contains('/tv/') ? 'tv' : 'p');
    return 'https://www.instagram.com/$kind/$code/';
  }

  static bool isInstagramUrl(String? url) =>
      instagramPermalink(url) != null || (url ?? '').toLowerCase().contains('instagram.com/');

  static bool isYoutubeUrl(String? url) {
    final raw = (url ?? '').trim();
    if (raw.isEmpty) return false;
    final uri = Uri.tryParse(raw);
    return uri != null && _ytHostRe.hasMatch(uri.host);
  }

  static bool isOkUrl(String? url) {
    final raw = (url ?? '').trim();
    if (raw.isEmpty) return false;
    final uri = Uri.tryParse(raw);
    return uri != null && _okHostRe.hasMatch(uri.host);
  }

  static bool isOkVideoPage(String? url) {
    final raw = (url ?? '').trim();
    if (raw.isEmpty) return false;
    final uri = Uri.tryParse(raw);
    return uri != null && _okHostRe.hasMatch(uri.host) && _okVideoPathRe.hasMatch(uri.path);
  }

  static bool isItemUrl(String? url) {
    final raw = (url ?? '').trim();
    if (!raw.toLowerCase().startsWith('http')) return false;
    if (instagramPermalink(raw) != null) return true;
    if (isOkVideoPage(raw)) return true;
    if (isYoutubeUrl(raw)) {
      final uri = Uri.tryParse(raw);
      final target = uri == null ? raw : '${uri.host}${uri.path}${uri.hasQuery ? "?${uri.query}" : ""}';
      return _ytItemPathRe.hasMatch(target);
    }
    return _genericVideoHostPathRe.hasMatch(raw);
  }

  /// Cleans noisy webpage titles for filenames & download labels (exact Kotlin `VideoPage.clean`).
  static String cleanTitle(String? title) {
    var t = (title ?? '').replaceAll(RegExp(r'\s+'), ' ').trim();
    if (t.isEmpty) return 'Video';
    t = t.replaceFirst(_leadingCountRe, '');
    t = t.replaceFirst(_siteSuffixRe, '').trim();
    t = t.replaceAll(_illegalFileRe, ' ').replaceAll(RegExp(r'\s+'), ' ').trim();
    if (t.length > 96) t = t.substring(0, 96).trim();
    return t.isEmpty ? 'Video' : t;
  }

  /// Resolves the exact live video page URL & clean title for [fallbackUrl] / [fallbackTitle].
  /// Never injects scripts on hands-off domains (Instagram/Meta/etc.).
  static Future<({String url, String title})> resolveLive({
    required String fallbackUrl,
    required String fallbackTitle,
    AurexWebViewController? webController,
  }) async {
    final igLink = instagramPermalink(fallbackUrl);
    if (igLink != null) {
      return (url: igLink, title: cleanTitle(fallbackTitle));
    }
    if (webController == null || HostPolicy.isHandsOffHost(fallbackUrl)) {
      return (url: fallbackUrl, title: cleanTitle(fallbackTitle));
    }
    if (isYoutubeUrl(fallbackUrl)) {
      final res = await _evalJsonObj(webController, infoJs);
      if (res != null) {
        final id = (res['id'] as String?)?.trim() ?? '';
        final liveUrl = (res['url'] as String?)?.trim() ?? '';
        final liveTitle = (res['title'] as String?)?.trim() ?? '';
        final resolvedUrl = _ytIdRe.hasMatch(id)
            ? 'https://www.youtube.com/watch?v=$id'
            : (liveUrl.startsWith('http') ? liveUrl : fallbackUrl);
        return (url: resolvedUrl, title: cleanTitle(liveTitle.isNotEmpty ? liveTitle : fallbackTitle));
      }
    } else if (isOkUrl(fallbackUrl)) {
      final res = await _evalJsonObj(webController, okInfoJs);
      if (res != null) {
        final liveUrl = (res['url'] as String?)?.trim() ?? '';
        final liveTitle = (res['title'] as String?)?.trim() ?? '';
        return (
          url: liveUrl.startsWith('http') ? liveUrl : fallbackUrl,
          title: cleanTitle(liveTitle.isNotEmpty ? liveTitle : fallbackTitle),
        );
      }
    }
    return (url: fallbackUrl, title: cleanTitle(fallbackTitle));
  }

  static Future<Map<String, dynamic>?> _evalJsonObj(AurexWebViewController wv, String js) async {
    try {
      final raw = await wv.evaluateJs(js);
      if (raw.isEmpty || raw == 'null') return null;
      var decoded = jsonDecode(raw);
      if (decoded is String) decoded = jsonDecode(decoded);
      if (decoded is Map) return Map<String, dynamic>.from(decoded);
    } catch (_) {}
    return null;
  }
}
