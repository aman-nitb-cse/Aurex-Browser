import '../browser_models.dart';
import 'media_url_utils.dart';

/// Smart Media Intelligence & Relevance Filter Engine.
///
/// Ensures real video & audio streams are captured across all websites while
/// aggressively suppressing decorative hero backgrounds, GIF loops, UI
/// animation clips, hover previews, storyboards, ads, and UI sound effects.
class SmartMediaFilterEngine {
  SmartMediaFilterEngine._();

  /// Minimum byte size for progressive MP4/WEBM videos when Content-Length is known.
  /// Filters out tiny looping UI animations, stickers, and GIF-as-MP4 clips.
  static const int minProgressiveVideoBytes = 160 * 1024; // 160 KB

  /// Minimum byte size for standalone audio files when Content-Length is known.
  /// Filters out UI click/chime/notification sound effects while keeping real clips.
  static const int minAudioBytes = 28 * 1024; // 28 KB

  static final RegExp _decorativePathRe = RegExp(
    r'(?:^|[/_\-.?&])(?:'
    r'sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|'
    r'notification[-_]?sound|hover[-_]?sound|pop[-_]?sound|ui[-_]?chime|chime[-_]?sound|ui[-_]?ding|ding[-_]?(?:sound|sfx)|beep[-_]?(?:sound|sfx)|whoosh[-_]?(?:sound|sfx)|'
    r'storyboard|sprite[-_]?(?:sheet|anim|thumb|preview)|hover[-_]?(?:preview|vid|video)|thumb[-_]?preview|mini[-_]?preview|vpreview|reel[-_]?preview|card[-_]?preview|'
    r'preroll|pre[-_]?roll|midroll|postroll|ad[-_]?video|ad[-_]?break|vast[-_]?(?:ad|tag|video|xml)|vpaid|'
    r'hero[-_]?(?:bg|vid|video|loop)|bg[-_]?video|background[-_]?video|ambient[-_]?(?:bg|video|loop)|decorative[-_]?(?:vid|video|bg|loop|anim)|'
    r'promo[-_]?(?:vid|video|bg|loop)|marketing[-_]?(?:vid|video|bg|loop)|homepage[-_]?(?:vid|video|bg|loop)|landing[-_]?(?:vid|video|bg|loop)|teaser[-_]?(?:vid|video|clip|loop)|'
    r'banner[-_]?vid|banner[-_]?video|lottie|(?:loading|ui)[-_]?(?:spinner|loader)|(?:spinner|loader|skeleton|placeholder)[-_]?(?:anim|vid|video|bg|loop|ui)|'
    r'avatar[-_]?(?:loop|anim|vid|video|clip)|sticker[-_]?(?:pack|anim|loop|vid)|emoji[-_]?(?:anim|loop|vid)|gifv?'
    r')(?:[/_\-.?&#]|$)',
    caseSensitive: false,
  );

  static final RegExp _gifExtRe = RegExp(
    r'\.(?:gif|gifv|webp|apng|lottie|svg)(\?|#|$)',
    caseSensitive: false,
  );

  /// True if [url] clearly points to a decorative animation, GIF loop, ad,
  /// hover preview, storyboard, or UI sound effect.
  static bool isDecorativeOrIrrelevantUrl(String? url) {
    if (url == null || url.trim().isEmpty) return true;
    final lower = url.trim().toLowerCase();
    if (lower.startsWith('blob:') || lower.startsWith('data:')) return true;
    if (!lower.startsWith('http://') && !lower.startsWith('https://')) return true;

    if (isUnwantedMediaUrl(lower)) return true;
    if (_gifExtRe.hasMatch(lower)) return true;
    if (lower.contains('/ads/') ||
        lower.contains('/adserver') ||
        lower.contains('/vast/') ||
        lower.contains('/vpaid/')) {
      return true;
    }

    return _decorativePathRe.hasMatch(lower);
  }

  /// Decides whether a detected [stream] should be accepted into a tab's
  /// downloadable / playable media list.
  static bool shouldAcceptStream(DetectedStream stream) {
    if (stream.kind == 'YT_VID' || stream.kind == 'YT_AUD') {
      return stream.url.trim().isNotEmpty;
    }

    final url = stream.url.trim();
    if (url.isEmpty) return false;
    if (isSegmentUrl(url)) return false;
    if (isDecorativeOrIrrelevantUrl(url)) return false;

    final kind = stream.kind.toUpperCase();
    final sz = stream.sizeBytes;

    // Manifests (HLS / DASH) are small text files — always accept if URL is clean.
    if (kind == 'HLS' || kind == 'DASH') {
      return true;
    }

    // Progressive video: reject tiny decorative loops / GIF-as-MP4 when size is known.
    if (kind == 'MP4' || kind == 'WEBM' || kind == 'VIDEO') {
      if (sz > 0 && sz < minProgressiveVideoBytes) {
        return false;
      }
      return true;
    }

    // Standalone audio: reject micro UI chimes / click SFX when size is known.
    if (kind == 'AUDIO') {
      if (sz > 0 && sz < minAudioBytes) {
        return false;
      }
      return true;
    }

    return true;
  }

  /// Relevance score for sorting detected streams (higher = better primary media).
  static int scoreStream(DetectedStream s) {
    var sc = 0;
    final low = s.url.toLowerCase();
    final kind = s.kind.toUpperCase();

    if (kind == 'HLS') {
      sc += 420;
      if (s.inlinePlaylist.contains('#EXT-X-STREAM-INF')) {
        sc += 220;
      } else if (s.inlinePlaylist.isNotEmpty) {
        sc += 90;
      }
      if (low.contains('master') || low.contains('playlist') || low.contains('index')) {
        sc += 40;
      }
    } else if (kind == 'DASH') {
      sc += 400;
      if (s.inlinePlaylist.contains('<MPD')) sc += 180;
    } else if (kind == 'MP4' || kind == 'WEBM' || kind == 'VIDEO') {
      sc += 300;
      if (s.sizeBytes >= 2 * 1024 * 1024) {
        sc += 140;
      } else if (s.sizeBytes >= 500 * 1024) {
        sc += 50;
      } else if (s.sizeBytes > 0 && s.sizeBytes < minProgressiveVideoBytes) {
        sc -= 260;
      }
    } else if (kind == 'AUDIO') {
      sc += 180;
      if (s.sizeBytes >= 250 * 1024) sc += 60;
      if (low.contains('.flac') || low.contains('.m4a') || low.contains('.mp3') || low.contains('.opus')) {
        sc += 20;
      }
    }

    if (s.origin.isNotEmpty) sc += 25;
    if (s.audioUrl.isNotEmpty) sc += 30;
    if (low.contains('preview') || low.contains('trailer') || low.contains('teaser') || low.contains('thumb')) {
      sc -= 160;
    }
    return sc;
  }
}
