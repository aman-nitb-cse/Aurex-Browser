/// Aurex Shield — High-speed AdBlocker, Tracker Blocker, Zero-Flash Dark Mode,
/// Safari-style Hide Distracting Items (Element Zapper) & 1DM-style Video/Media Sniffer.
class AdBlockEngine {
  static const Set<String> _blockedHosts = {
    'doubleclick.net', 'googlesyndication.com', 'googleadservices.com',
    'google-analytics.com', 'googletagmanager.com', 'googletagservices.com',
    'adservice.google.com', 'pagead2.googlesyndication.com', 'tpc.googlesyndication.com',
    'adnxs.com', 'adsrvr.org', 'advertising.com', 'adform.net', 'adroll.com',
    'amazon-adsystem.com', 'aax.amazon-adsystem.com', 'fls-na.amazon.com',
    'taboola.com', 'outbrain.com', 'mgid.com', 'revcontent.com', 'criteo.com',
    'criteo.net', 'pubmatic.com', 'rubiconproject.com', 'openx.net', 'casalemedia.com',
    'indexww.com', 'smartadserver.com', 'bidswitch.net', 'sharethrough.com',
    'moatads.com', 'doubleverify.com', 'adsafeprotected.com', 'scorecardresearch.com',
    'quantserve.com', 'hotjar.com', 'mixpanel.com', 'segment.io', 'amplitude.com',
    'clarity.ms', 'bat.bing.com', 'ads.twitter.com', 'analytics.twitter.com',
    'ads-api.twitter.com', 'connect.facebook.net', 'an.facebook.com',
    'pixel.facebook.com', 'ads.linkedin.com', 'px.ads.linkedin.com',
    'ads.tiktok.com', 'analytics.tiktok.com', 'ads.pinterest.com',
    'ad.doubleclick.net', 'static.ads-twitter.com', 'popads.net', 'popcash.net',
    'propellerads.com', 'exoclick.com', 'juicyads.com', 'trafficjunky.net',
    'adsterra.com', 'hilltopads.net', 'clickadu.com', 'pushame.com',
    'zeotap.com', 'branch.io', 'app.adjust.com', 'appsflyer.com', 'onesignal.com',
    'sentry.io', 'bugsnag.com', 'newrelic.com', 'nr-data.net',
    'chartbeat.com', 'parsely.com', 'omtrdc.net', 'demdex.net', 'krxd.net',
    'bluekai.com', 'rlcdn.com', 'mathtag.com', 'turn.com', 'yieldmo.com',
    '33across.com', 'triplelift.com', 'media.net', 'zemanta.com', 'teads.tv',
    'spotxchange.com', 'springserve.com', 'innovid.com', 'fwmrm.net',
    'imasdk.googleapis.com', 's0.2mdn.net', 'adclick.g.doubleclick.net',
  };

  static final RegExp _blockedPathPattern = RegExp(
    r'(/pagead/|/ptracking|/api/stats/ads|/adserver/|/adsystem/|/prebid\.|/vast\.xml|/popunder)',
    caseSensitive: false,
  );

  static bool shouldBlockUrl(String rawUrl) {
    final uri = Uri.tryParse(rawUrl);
    if (uri == null) return false;
    final host = uri.host.toLowerCase();
    if (host.isEmpty) return false;

    if (_blockedHosts.contains(host)) return true;
    var idx = host.indexOf('.');
    while (idx > 0) {
      final sub = host.substring(idx + 1);
      if (_blockedHosts.contains(sub)) return true;
      idx = host.indexOf('.', idx + 1);
    }

    if (_blockedPathPattern.hasMatch(uri.path)) return true;
    return false;
  }

  /// Cosmetic CSS hiding common ad containers, sticky banners & YouTube ad overlays.
  static const String cosmeticAdBlockCss = '''
[id^="google_ads_iframe"], [id*="div-gpt-ad"], .adsbygoogle, ins.adsbygoogle,
iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
.taboola-widget, #taboola-below-article-thumbnails, .OUTBRAIN,
ytd-ad-slot-renderer, ytd-banner-promo-renderer, ytd-promoted-sparkles-web-renderer,
ytm-promoted-sparkles-web-renderer, .ytp-ad-overlay-container, .ytp-ad-message-container {
  display: none !important;
  visibility: hidden !important;
  height: 0 !important;
  min-height: 0 !important;
  pointer-events: none !important;
}
''';

  /// Lightweight YouTube ad auto-skipper injected when AdBlock is ON.
  static const String youtubeAdSkipJs = r'''
(function() {
  if (window.__aurexShieldLoaded) return;
  window.__aurexShieldLoaded = true;
  if (!/youtube\.com$/i.test(location.hostname)) return;
  setInterval(function() {
    var skip = document.querySelector('.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern');
    if (skip) skip.click();
    var player = document.querySelector('.ad-showing video');
    if (player && isFinite(player.duration) && player.duration > 0) {
      player.muted = true;
      player.currentTime = player.duration;
    }
  }, 450);
})();
''';

  /// Zero-Flash Dark Mode CSS — inverts light pages cleanly while preserving media.
  static const String forceDarkModeCss = '''
html {
  filter: invert(0.92) hue-rotate(180deg) !important;
  background-color: #0e1118 !important;
}
img, video, picture, canvas, svg image, iframe, [style*="background-image"] {
  filter: invert(1) hue-rotate(180deg) !important;
}
''';

  /// Safari-style Hide Distracting Items ("Element Zapper"):
  /// Tap any annoying popup/banner/sticky bar -> poofs away smoothly!
  static String elementZapperJs(bool enable) => enable
      ? r'''
(function() {
  if (window.__aurexZapperOn) return;
  window.__aurexZapperOn = true;
  window.__aurexZapperHandler = function(e) {
    e.preventDefault();
    e.stopPropagation();
    var el = e.target;
    if (!el || el === document.body || el === document.documentElement) return;
    el.style.transition = 'opacity 180ms ease, transform 180ms ease';
    el.style.opacity = '0';
    el.style.transform = 'scale(0.94)';
    setTimeout(function() { el.remove(); }, 180);
  };
  document.addEventListener('click', window.__aurexZapperHandler, true);
})();
'''
      : r'''
(function() {
  if (!window.__aurexZapperOn) return;
  window.__aurexZapperOn = false;
  if (window.__aurexZapperHandler) {
    document.removeEventListener('click', window.__aurexZapperHandler, true);
    window.__aurexZapperHandler = null;
  }
})();
''';

  /// 1DM-style Media & Video Stream Sniffer JS.
  static const String mediaSnifferJs = r'''
(function() {
  if (window.__aurexMediaSniffer) return;
  window.__aurexMediaSniffer = true;
  var seen = Object.create(null);
  function classify(u) {
    if (!u || typeof u !== 'string') return '';
    if (/\.m3u8(\?|$)/i.test(u)) return 'hls';
    if (/\.mpd(\?|$)/i.test(u)) return 'dash';
    if (/\.(mp4|webm|mkv|mov)(\?|$)/i.test(u)) return 'mp4';
    if (/\.(mp3|m4a|aac|ogg|opus)(\?|$)/i.test(u)) return 'audio';
    return '';
  }
  function report(url, kind) {
    if (!url || !/^https?:\/\//i.test(url) || seen[url]) return;
    seen[url] = true;
    try {
      if (window.flutter_inappwebview && window.flutter_inappwebview.callHandler) {
        window.flutter_inappwebview.callHandler('aurexBridge', {
          type: 'media',
          url: url,
          kind: kind || 'mp4',
          title: document.title || 'Detected Media'
        });
      }
    } catch (_) {}
  }
  function scanDom() {
    document.querySelectorAll('video, video source, audio, audio source').forEach(function(el) {
      var src = el.currentSrc || el.src || el.getAttribute('src') || '';
      if (src && /^https?:\/\//i.test(src)) {
        report(src, classify(src) || (el.tagName === 'AUDIO' ? 'audio' : 'mp4'));
      }
    });
    if (performance && performance.getEntriesByType) {
      performance.getEntriesByType('resource').forEach(function(r) {
        var k = classify(r.name);
        if (k) report(r.name, k);
      });
    }
  }
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input) {
      try {
        var u = typeof input === 'string' ? input : (input && input.url);
        var k = classify(u);
        if (k) report(u, k);
      } catch (_) {}
      return origFetch.apply(this, arguments);
    };
  }
  var origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {
    try {
      var k = classify(url);
      if (k) report(url, k);
    } catch (_) {}
    return origOpen.apply(this, arguments);
  };
  scanDom();
  setInterval(scanDom, 2500);
})();
''';
}
