/// Aurex Shield — High-speed AdBlocker, Tracker Blocker, Zero-Flash Dark Mode,
/// Safari-style Element Zapper & 1DM-style Video/Media Sniffer.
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

  /// O(1) subdomain walk check (< 0.05 ms per request) with optional custom user filter rules.
  static bool shouldBlockUrl(String rawUrl, {Set<String> customHosts = const {}}) {
    final uri = Uri.tryParse(rawUrl);
    if (uri == null) return false;
    final host = uri.host.toLowerCase();
    if (host.isEmpty) return false;

    if (_blockedHosts.contains(host) || customHosts.contains(host)) return true;
    var idx = host.indexOf('.');
    while (idx > 0) {
      final sub = host.substring(idx + 1);
      if (_blockedHosts.contains(sub) || customHosts.contains(sub)) return true;
      idx = host.indexOf('.', idx + 1);
    }

    if (_blockedPathPattern.hasMatch(uri.path)) return true;
    return false;
  }

  static const Set<String> _trackingParams = {
    'utm_source', 'utm_medium', 'utm_campaign', 'utm_term', 'utm_content', 'utm_id',
    'fbclid', 'gclid', 'gbraid', 'wbraid', 'dclid', 'yclid', 'msclkid',
    'mc_cid', 'mc_eid', 'igshid', 'si', 'spm', 'vero_id', 'hsenc', '_hsmi',
    'mkt_tok', 'oly_anon_id', 'oly_enc_id', 'rb_clickid', 's_cid',
  };

  /// Strips common marketing/tracking query parameters cleanly while keeping functional query args intact.
  static String stripTrackingParams(String rawUrl) {
    final uri = Uri.tryParse(rawUrl);
    if (uri == null || uri.queryParameters.isEmpty) return rawUrl;
    var removed = false;
    final cleanParams = <String, dynamic>{};
    uri.queryParametersAll.forEach((k, v) {
      final lk = k.toLowerCase();
      if (_trackingParams.contains(lk) || lk.startsWith('utm_')) {
        removed = true;
      } else {
        cleanParams[k] = v.length == 1 ? v.first : v;
      }
    });
    if (!removed) return rawUrl;
    return uri.replace(queryParameters: cleanParams.isEmpty ? null : cleanParams).toString();
  }

  /// Safely upgrades public `http://` URLs to `https://` while leaving localhost & LAN IPs untouched.
  static ({String url, bool upgraded}) upgradeToHttpsIfSafe(String rawUrl) {
    final uri = Uri.tryParse(rawUrl);
    if (uri == null || uri.scheme.toLowerCase() != 'http') {
      return (url: rawUrl, upgraded: false);
    }
    final h = uri.host.toLowerCase();
    final isLocal = h == 'localhost' ||
        h == '127.0.0.1' ||
        h == '0.0.0.0' ||
        h.endsWith('.local') ||
        h.startsWith('192.168.') ||
        h.startsWith('10.') ||
        RegExp(r'^172\.(1[6-9]|2\d|3[0-1])\.').hasMatch(h);
    if (isLocal) return (url: rawUrl, upgraded: false);
    return (url: uri.replace(scheme: 'https').toString(), upgraded: true);
  }

  /// Lightweight Anti-Fingerprinting & Global Privacy Control (GPC) hardening script.
  static const String antiFingerprintJs = r'''
(function() {
  if (window.__aurexPrivacyHardened) return;
  window.__aurexPrivacyHardened = true;
  try {
    Object.defineProperty(navigator, 'globalPrivacyControl', { get: function() { return true; }, configurable: true });
    Object.defineProperty(navigator, 'doNotTrack', { get: function() { return '1'; }, configurable: true });
    Object.defineProperty(navigator, 'hardwareConcurrency', { get: function() { return 4; }, configurable: true });
    if ('deviceMemory' in navigator) {
      Object.defineProperty(navigator, 'deviceMemory', { get: function() { return 4; }, configurable: true });
    }
    if (navigator.getBattery) {
      navigator.getBattery = function() { return Promise.reject(new Error('Blocked by Aurex Shield')); };
    }
    if (navigator.sendBeacon) {
      var origBeacon = navigator.sendBeacon.bind(navigator);
      navigator.sendBeacon = function(url, data) {
        if (typeof url === 'string' && /(analytics|doubleclick|facebook|tiktok|clarity|hotjar|segment|sentry|telemetry|metrics)/i.test(url)) {
          return true;
        }
        return origBeacon(url, data);
      };
    }
  } catch (_) {}
})();
''';

  /// Cosmetic CSS hiding common ad containers, sticky banners & cookie walls.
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

  /// Lightweight YouTube ad auto-skipper & popup suppressor injected when AdBlock is ON.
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

  /// Smart Web Dark Mode CSS — inverts light pages while preserving natural images, videos & canvas.
  static const String forceDarkModeCss = '''
html {
  filter: invert(0.92) hue-rotate(180deg) !important;
  background-color: #0e1118 !important;
}
img, video, picture, canvas, svg image, iframe, [style*="background-image"] {
  filter: invert(1) hue-rotate(180deg) !important;
}
''';

  /// Interactive Safari-style Distracting Item Remover ("Element Zapper"):
  /// Tap any annoying sticky header/popup/ad banner -> poofs it away cleanly!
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

  /// 1DM-style Media & Video Stream Sniffer JS — reports MP4, HLS (.m3u8), DASH (.mpd) & audio streams
  /// back to Flutter via `window.flutter_inappwebview.callHandler('aurexBridge', ...)`.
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
