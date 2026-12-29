import '../browser_models.dart' show formatBytes, hostOfUrl;

/// Pure-Dart port of Kotlin `Components.kt` URL formatting, SSRF host guard & media scoring utilities.

String formatSpeed(int bps) => bps <= 0 ? '' : '${formatBytes(bps)}/s';

String prettyUrl(String url) {
  final u = url.trim();
  if (u.isEmpty) return '';
  var s = u;
  if (s.startsWith('https://')) {
    s = s.substring(8);
  } else if (s.startsWith('http://')) {
    s = s.substring(7);
  }
  if (s.startsWith('www.')) s = s.substring(4);
  while (s.endsWith('/')) {
    s = s.substring(0, s.length - 1);
  }
  return s.isEmpty ? hostOfUrl(u) : s;
}

String timeAgo(int timestampMs) {
  final diffMs = (DateTime.now().millisecondsSinceEpoch - timestampMs).clamp(0, 1 << 62);
  final mins = diffMs ~/ 60000;
  if (mins < 1) return 'Just now';
  if (mins < 60) return '${mins}m ago';
  if (mins < 1440) return '${mins ~/ 60}h ago';
  if (mins < 10080) return '${mins ~/ 1440}d ago';
  return '${mins ~/ 10080}w ago';
}

String decodedUrlLower(String url) {
  try {
    return Uri.decodeFull(url).toLowerCase();
  } catch (_) {
    return url.toLowerCase();
  }
}

final RegExp _dimWxHRe = RegExp(r'(?:^|[^0-9])(\d{3,4})[xX](\d{3,4})(?:[^0-9]|$)');
final RegExp _heightPRe = RegExp(r'(?:^|[^0-9])(4320|2160|1440|1080|720|540|480|360|240|144)p(?:[^a-z0-9]|$)', caseSensitive: false);
final RegExp _heightParamRe = RegExp(r'(?:quality|res|resolution|height|q|h|r|vid|h264|av1|vp9)[=_\-/](4320|2160|1440|1080|720|540|480|360|240|144)(?:p)?(?:[^0-9]|$)', caseSensitive: false);
final RegExp _heightGenericRe = RegExp(r'(?:[_/\-.]|vid/)(4320|2160|1440|1080|720|540|480|360|240)(?:p|[._/\-]|$)', caseSensitive: false);

/// Accurately predicts video height (e.g. 2160, 1440, 1080, 720, 480, 360, 240) from a stream URL or label.
int inferHeightFromUrl(String url) {
  final u = url.trim();
  if (u.isEmpty) return 0;
  final low = u.toLowerCase();
  // 1. Explicit WxH (e.g. 1920x1080 -> 1080, 1080x1920 -> 1080, 3840x2160 -> 2160)
  for (final m in _dimWxHRe.allMatches(low)) {
    final w = int.tryParse(m.group(1) ?? '') ?? 0;
    final h = int.tryParse(m.group(2) ?? '') ?? 0;
    if (w >= 144 && w <= 7680 && h >= 144 && h <= 4320) {
      final minor = w < h ? w : h;
      if (minor >= 144 && minor <= 4320) return minor;
    }
  }
  // 2. Explicit <height>p (e.g. 1080p, 720p, 2160p)
  final mp = _heightPRe.firstMatch(low);
  if (mp != null) return int.tryParse(mp.group(1)!) ?? 0;
  // 3. Explicit quality/res/h264 param (e.g. quality=720, _h264_1080)
  final mParam = _heightParamRe.firstMatch(low);
  if (mParam != null) return int.tryParse(mParam.group(1)!) ?? 0;
  // 4. Token-bounded standard resolution number (e.g. /1080/ or _720.mp4)
  final mGen = _heightGenericRe.firstMatch(low);
  if (mGen != null) return int.tryParse(mGen.group(1)!) ?? 0;
  // 5. Named resolution tokens
  if (RegExp(r'(?:^|[^a-z0-9])(4k|uhd)(?:[^a-z0-9]|$)').hasMatch(low)) return 2160;
  if (RegExp(r'(?:^|[^a-z0-9])(2k|qhd)(?:[^a-z0-9]|$)').hasMatch(low)) return 1440;
  if (RegExp(r'(?:^|[^a-z0-9])fhd(?:[^a-z0-9]|$)').hasMatch(low)) return 1080;
  return 0;
}

final RegExp _mediaExtRe = RegExp(
  r'\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)',
  caseSensitive: false,
);
final RegExp _mediaMimeRe = RegExp(r'[?&](mime|type)=(video|audio)/', caseSensitive: false);
final RegExp _mediaFmtRe = RegExp(r'[?&](format|type)=(m3u8|mpd|mp4|webm|mpegurl)', caseSensitive: false);
final RegExp _segExtRe = RegExp(r'\.(ts|m4s|cmfv|cmfa)(\?|#|$)', caseSensitive: false);
final RegExp _segPathRe = RegExp(r'/(seg|segment|chunk|frag|slice)[-_]?\d+', caseSensitive: false);
final RegExp _audioExtRe = RegExp(r'\.(mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)', caseSensitive: false);
final RegExp _audioMimeRe = RegExp(r'[?&]mime=audio/', caseSensitive: false);
final RegExp _itagRe = RegExp(r'[?&]itag=\d+', caseSensitive: false);
final RegExp _ipv4LiteralRe = RegExp(r'^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$');

const List<String> _unwantedMediaHostHints = [
  'tenor.com', 'giphy.com', 'gfycat.com', 'twimg.com/tweet_video',
  'doubleclick.net', 'googlesyndication.com', 'googleadservices.com', 'imasdk.googleapis.com',
  'adnxs.com', 'adsrvr.org', 'taboola.com', 'outbrain.com', 'criteo.com', 'teads.tv',
  'connatix.com', 'primis.tech', 'exoclick.com', 'trafficjunky.net',
];

final RegExp _unwantedMediaPathRe = RegExp(
  r'(?:^|[/_\-.?&])(?:'
  r'sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|'
  r'notification[-_]?sound|hover[-_]?sound|pop[-_]?sound|ui[-_]?chime|chime[-_]?sound|ui[-_]?ding|ding[-_]?(?:sound|sfx)|beep[-_]?(?:sound|sfx)|whoosh[-_]?(?:sound|sfx)|'
  r'storyboard|sprite[-_]?(?:sheet|anim|thumb|preview)|hover[-_]?preview|thumb[-_]?preview|mini[-_]?preview|vpreview|'
  r'preroll|pre[-_]?roll|midroll|postroll|ad[-_]?video|ad[-_]?break|vast[-_]?(?:ad|tag|video|xml)|vpaid|'
  r'hero[-_]?bg|bg[-_]?video|background[-_]?video|ambient[-_]?(?:bg|video|loop)|decorative[-_]?(?:vid|video|bg|loop|anim)|'
  r'banner[-_]?vid|banner[-_]?video|lottie|(?:loading|ui)[-_]?(?:spinner|loader)|(?:spinner|loader|skeleton|placeholder)[-_]?(?:anim|vid|video|bg|loop|ui)|'
  r'avatar[-_]?(?:loop|anim|vid|video|clip)|sticker[-_]?(?:pack|anim|loop|vid)|emoji[-_]?(?:anim|loop|vid)|gifv?'
  r')(?:[/_\-.?&#]|$)',
  caseSensitive: false,
);

const List<String> _drmAudioHosts = [
  'spotify.com', 'music.apple.com', 'music.amazon.', 'jiosaavn.com',
  'gaana.com', 'wynk.in', 'tidal.com', 'deezer.com', 'pandora.com', 'audible.',
];


String _pathOnly(String lowerUrl) {
  var p = lowerUrl;
  final hash = p.indexOf('#');
  if (hash >= 0) p = p.substring(0, hash);
  final q = p.indexOf('?');
  if (q >= 0) p = p.substring(0, q);
  return p;
}

bool _hostMatchesAny(String host, List<String> patterns) {
  for (final h in patterns) {
    if (h.endsWith('.')) {
      if (host.contains(h)) return true;
    } else if (host == h || host.endsWith('.$h')) {
      return true;
    }
  }
  return false;
}

/// True when [url] is an individual HLS/DASH media segment (.ts / .m4s / seg-001).
bool isSegmentUrl(String url) {
  if (url.trim().isEmpty) return false;
  final lower = url.toLowerCase();
  final path = _pathOnly(lower);
  if (path.endsWith('.m3u8') || path.endsWith('.mpd')) return false;
  if (_segExtRe.hasMatch(lower)) return true;
  if (_segPathRe.hasMatch(path) &&
      !lower.contains('m3u8') &&
      !lower.contains('playlist') &&
      !lower.contains('master')) {
    return true;
  }
  return false;
}

/// True when [url] or [mime] points to an HLS playlist.
bool isHlsUrl(String url, {String? mime}) {
  if (mime != null && mime.toLowerCase().contains('mpegurl')) return true;
  if (url.trim().isEmpty || isSegmentUrl(url)) return false;
  final lower = url.toLowerCase();
  final path = _pathOnly(lower);
  if (path.endsWith('.m3u8') ||
      lower.contains('.m3u8?') ||
      lower.contains('.m3u8&') ||
      lower.contains('.m3u8#')) {
    return true;
  }
  if (lower.contains('mpegurl') || lower.contains('format=m3u8') || lower.contains('type=m3u8')) {
    return true;
  }
  if (path.endsWith('/m3u8') || path.endsWith('-m3u8') || path.endsWith('_m3u8')) return true;
  return false;
}

/// True for DRM-locked audio streaming sites where direct download/external play is not useful.
bool isDrmAudioHost(String? url) {
  if (url == null || url.trim().isEmpty) return false;
  final host = hostOfUrl(url).toLowerCase();
  return host.isNotEmpty && _hostMatchesAny(host, _drmAudioHosts);
}


final RegExp _audioStreamExtRe = RegExp(
  r'\.(?:mp3|m4a|aac|opus|ogg|oga|flac|wav|weba)(?:[?#&]|$)',
  caseSensitive: false,
);

/// True when a detected stream URL or kind represents an audio-only track.
bool isAudioStreamUrl(String? url, {String kind = ''}) {
  final k = kind.trim().toUpperCase();
  if (k == 'AUDIO' || k == 'MP3' || k == 'M4A' || k == 'AAC' || k == 'OPUS' || k == 'OGG' || k == 'FLAC' || k == 'WAV') {
    return true;
  }
  if (url == null || url.trim().isEmpty) return false;
  final low = url.toLowerCase();
  if (_audioStreamExtRe.hasMatch(low)) return true;
  if (low.contains('mime=audio') || low.contains('mime%3daudio') || low.contains('itag=140') || low.contains('itag=251') || low.contains('itag=250') || low.contains('itag=249')) {
    return true;
  }
  return false;
}

/// True for loopback, link-local, or private RFC-1918 LAN hosts (SSRF guard).
bool isPrivateOrLocalHost(String? rawHost) {
  var h = (rawHost ?? '').trim().toLowerCase();
  if (h.startsWith('[')) h = h.substring(1);
  if (h.endsWith(']')) h = h.substring(0, h.length - 1);
  if (h.isEmpty) return true;
  if (h == 'localhost' ||
      h.endsWith('.localhost') ||
      h.endsWith('.local') ||
      h.endsWith('.internal') ||
      h == '::1' ||
      h == '0:0:0:0:0:0:0:1' ||
      h.startsWith('fe80:') ||
      h.startsWith('fc') ||
      h.startsWith('fd')) {
    return true;
  }
  final m = _ipv4LiteralRe.firstMatch(h);
  if (m != null) {
    final a = int.tryParse(m.group(1) ?? '');
    final b = int.tryParse(m.group(2) ?? '');
    if (a == null || b == null) return true;
    if (a == 0 || a == 10 || a == 127) return true;
    if (a == 169 && b == 254) return true;
    if (a == 192 && b == 168) return true;
    if (a == 172 && b >= 16 && b <= 31) return true;
    if (a == 100 && b >= 64 && b <= 127) return true;
  }
  return false;
}

/// True only for valid public `http://` or `https://` URLs (blocks LAN/loopback SSRF & non-http schemes).
bool isSafePublicHttpUrl(String? url) {
  if (url == null || url.trim().isEmpty || url.length > 4096) return false;
  final low = url.toLowerCase();
  if (!low.startsWith('https://') && !low.startsWith('http://')) return false;
  final h = hostOfUrl(url);
  return h.isNotEmpty && !isPrivateOrLocalHost(h);
}

bool isYoutubeMusicUrl(String? url) {
  if (url == null || url.trim().isEmpty) return false;
  return hostOfUrl(url).toLowerCase() == 'music.youtube.com';
}

/// True for decorative animations, GIF loops, UI sound effects, ads, thumbnails & previews.
bool isUnwantedMediaUrl(String? url) {
  if (url == null || url.trim().isEmpty) return true;
  final lower = url.toLowerCase();
  if (lower.startsWith('blob:') || lower.startsWith('data:')) return false;
  for (final h in _unwantedMediaHostHints) {
    if (lower.contains(h)) return true;
  }
  final path = _pathOnly(lower);
  if (path.endsWith('.gif') ||
      path.endsWith('.gifv') ||
      path.endsWith('.webp') ||
      path.endsWith('.lottie')) {
    return true;
  }
  if (lower.contains('/ads/') || lower.contains('/adserver') || lower.contains('/vast/')) {
    return true;
  }
  return _unwantedMediaPathRe.hasMatch(lower);
}

bool isUsefulMediaUrl(String? url) {
  if (url == null || url.trim().isEmpty) return false;
  final lower = url.toLowerCase();
  if (lower.startsWith('blob:') || lower.startsWith('data:')) return false;
  if (isSegmentUrl(url) || isUnwantedMediaUrl(url)) return false;
  return mediaScore(url) > 0;
}

bool isMediaUrl(String url) {
  if (url.trim().isEmpty) return false;
  final lower = url.toLowerCase();
  if (lower.startsWith('blob:') || lower.startsWith('data:')) return false;
  if (isSegmentUrl(lower) || isUnwantedMediaUrl(lower)) return false;
  if (_mediaExtRe.hasMatch(lower)) return true;
  if (isHlsUrl(lower)) return true;
  if (lower.contains('googlevideo.com/videoplayback') ||
      lower.contains('manifest.googlevideo.com') ||
      lower.contains('googlevideo.com/api/manifest')) {
    return true;
  }
  if (lower.contains('format=mpd')) return true;
  if ((lower.contains('.fbcdn.net') || lower.contains('cdninstagram.com')) &&
      (lower.contains('.mp4') || lower.contains('.m4v') || lower.contains('video'))) {
    return true;
  }
  if (!lower.contains('mime') && !lower.contains('type=') && !lower.contains('format=')) {
    return false;
  }
  final decoded = lower.contains('%') ? decodedUrlLower(url) : lower;
  return _mediaMimeRe.hasMatch(decoded) || _mediaFmtRe.hasMatch(decoded);
}

String mediaKind(String url) {
  final lower = decodedUrlLower(url);
  final path = url.toLowerCase();
  if (isHlsUrl(lower)) return 'HLS';
  if (lower.contains('.mpd') || lower.contains('dash+xml')) return 'DASH';
  if (_audioExtRe.hasMatch(path) || _audioMimeRe.hasMatch(lower)) return 'AUDIO';
  return 'VIDEO';
}

/// Larger score = better candidate for the built-in player & downloader.
int mediaScore(String url) {
  final lower = url.toLowerCase();
  if (lower.startsWith('blob:') || lower.startsWith('data:')) return -1000;
  if (isSegmentUrl(lower)) return -500;
  if (lower.contains('preroll') ||
      lower.contains('pre-roll') ||
      lower.contains('sprite') ||
      lower.contains('storyboard')) {
    return -300;
  }
  final decoded = decodedUrlLower(url);
  int score;
  if (isHlsUrl(lower)) {
    score = 135;
  } else if (lower.contains('.mpd')) {
    score = 125;
  } else if (lower.contains('.mp4') || lower.contains('.m4v') || lower.contains('.mov')) {
    score = 115;
  } else if (lower.contains('.webm')) {
    score = 110;
  } else if (lower.contains('.mkv')) {
    score = 105;
  } else if (lower.contains('videoplayback')) {
    score = 100;
  } else {
    score = 70;
  }
  if (lower.contains('master') || lower.contains('playlist') || lower.contains('index.m3u8')) score += 10;
  if (decoded.contains('mime=video/')) score += 14;
  if (decoded.contains('mime=audio/')) score -= 26;
  if (_itagRe.hasMatch(decoded)) score += 6;
  if (lower.contains('&range=') || lower.contains('?range=')) score -= 20;
  if (mediaKind(url) == 'AUDIO') score -= 18;
  if (lower.contains('thumb') || lower.contains('poster') || lower.contains('preview')) score -= 35;
  if (lower.contains('trailer') || lower.contains('teaser')) score -= 12;
  return score;
}
