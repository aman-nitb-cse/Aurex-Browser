import 'dart:convert';

/// Pure-Dart host & account security policy matching Kotlin `BrowserState.kt`.
/// Prevents anti-bot / integrity / automation flags across Meta, TikTok, Snapchat, LinkedIn,
/// Discord, WhatsApp, Telegram, banks, passkeys, and auth subdomains.
class HostPolicy {
  static const List<String> handsOffDomains = [
    'instagram.com', 'instagr.am', 'cdninstagram.com', 'fbcdn.net',
    'facebook.com', 'fb.com', 'fb.me', 'fb.watch', 'fbsbx.com',
    'meta.com', 'threads.net', 'threads.com', 'messenger.com',
    'whatsapp.com', 'wa.me',
    'tiktok.com', 'tiktokv.com', 'tiktokcdn.com', 'tiktokcdn-us.com',
    'byteoversea.com', 'ibytedtos.com', 'muscdn.com',
    'snapchat.com', 'snap.com', 'sc-cdn.net',
    'linkedin.com', 'licdn.com',
    'discord.com', 'discordapp.com', 'discordapp.net',
    'telegram.org',
  ];

  static const List<String> metaCdnDomains = [
    'instagram.com', 'instagr.am', 'cdninstagram.com', 'fbcdn.net',
  ];

  static const List<String> noCookieReplayDomains = [
    'x.com', 'twitter.com', 'twimg.com', 't.co',
    'reddit.com', 'redd.it', 'redditstatic.com', 'redditmedia.com',
    'pinterest.com', 'pinimg.com',
    'twitch.tv', 'quora.com', 'tumblr.com', 'bsky.app', 'mastodon.social',
  ];

  static const List<String> fpExemptAccountDomains = [
    'google.com', 'google.co.in', 'youtube.com', 'github.com', 'gitlab.com',
    'chatgpt.com', 'openai.com', 'claude.ai', 'anthropic.com',
    'apple.com', 'icloud.com', 'microsoft.com', 'live.com', 'microsoftonline.com',
    'imdb.com', 'amazon.in', 'amazon.com', 'primevideo.com', 'netflix.com',
    'hotstar.com', 'jiocinema.com', 'flipkart.com', 'spotify.com',
    'mercadolibre.com', 'mercadolibre.com.ar', 'mercadolibre.com.mx',
    'mercadolibre.com.co', 'mercadolibre.cl', 'mercadolibre.com.pe',
    'mercadolibre.com.uy', 'mercadolibre.com.ve', 'mercadolibre.com.ec',
    'mercadolivre.com.br', 'mercadopago.com', 'mercadopago.com.ar',
    'mercadopago.com.mx', 'mercadopago.com.br', 'mercadopago.com.co',
    'mercadopago.cl', 'meli.com',
    'auth0.com', 'okta.com', 'duosecurity.com', 'passkeys.io', 'webauthn.io',
    'dropbox.com', 'notion.so', 'proton.me', 'protonmail.com',
    'bitwarden.com', '1password.com',
    'binance.com', 'coinbase.com',
    'paypal.com', 'stripe.com', 'razorpay.com', 'paytm.com', 'phonepe.com',
    'sbi.co.in', 'onlinesbi.sbi', 'hdfcbank.com', 'icicibank.com',
    'axisbank.com', 'kotak.com',
  ];

  static const List<String> authSubdomainPrefixes = [
    'accounts.', 'account.', 'login.', 'signin.', 'sign-in.', 'auth.', 'sso.',
    'id.', 'oauth.', 'verify.', 'passkey.', 'passkeys.', 'webauthn.', '2fa.',
    'mfa.', 'security.',
  ];

  static const List<String> trustedDownloadDomains = [
    'github.com', 'githubusercontent.com', 'githubassets.com',
    'gitlab.com', 'codeberg.org', 'bitbucket.org',
    'f-droid.org', 'izzysoft.de', 'apkmirror.com', 'apkpure.com', 'apkpure.net',
    'uptodown.com', 'sourceforge.net', 'orionstore.in', 'openapk.net',
    'drive.google.com', 'googleusercontent.com', 'dropbox.com', 'dropboxusercontent.com',
    'mediafire.com', 'mega.nz', 'telegram.org', 't.me', 'whatsapp.com',
  ];

  static final RegExp verticalSwipeFeedRe = RegExp(
    r'^https?://(?:[a-z0-9-]+\.)*(?:(?:youtube(?:-nocookie)?\.com/shorts(?:/|\?|#|$))|(?:instagram\.com/(?:reels?|stories)(?:/|\?|#|$))|(?:facebook\.com/(?:reels?|stories)(?:/|\?|#|$))|(?:tiktok\.com(?:/|\?|#|$))|(?:(?:story\.)?snapchat\.com/(?:spotlight|stories|s/)))',
    caseSensitive: false,
  );

  static String extractHostFast(String? urlOrHost) {
    final s = (urlOrHost ?? '').trim();
    if (s.isEmpty) return '';
    final sch = s.indexOf('://');
    final start = sch >= 0 ? sch + 3 : 0;
    var end = s.length;
    for (var i = start; i < end; i++) {
      final c = s.codeUnitAt(i);
      if (c == 47 || c == 63 || c == 35 || c == 58) {
        end = i;
        break;
      }
      if (c == 64) {
        return extractHostFast(s.substring(i + 1));
      }
    }
    return (start == 0 && end == s.length) ? s.toLowerCase() : s.substring(start, end).toLowerCase();
  }

  static bool _matchesAny(String? urlOrHost, List<String> domains) {
    final host = extractHostFast(urlOrHost);
    if (host.isEmpty) return false;
    for (final d in domains) {
      if (host == d || host.endsWith('.$d')) return true;
    }
    return false;
  }

  static bool isHandsOffHost(String? urlOrHost) => _matchesAny(urlOrHost, handsOffDomains);

  static bool isMetaCdnHost(String? urlOrHost) => _matchesAny(urlOrHost, metaCdnDomains);

  static bool isNoCookieReplayHost(String? urlOrHost) =>
      isHandsOffHost(urlOrHost) || _matchesAny(urlOrHost, noCookieReplayDomains);

  static bool isSocialOrAuthFpExemptHost(String? urlOrHost) {
    if (isNoCookieReplayHost(urlOrHost) || _matchesAny(urlOrHost, fpExemptAccountDomains)) {
      return true;
    }
    final host = extractHostFast(urlOrHost);
    if (host.isEmpty) return false;
    for (final p in authSubdomainPrefixes) {
      if (host.startsWith(p)) return true;
    }
    return false;
  }

  static bool isTrustedDownloadHost(String? urlOrHost) =>
      _matchesAny(urlOrHost, trustedDownloadDomains);

  static bool isVerticalSwipeFeedUrl(String? url) =>
      url != null && url.trim().isNotEmpty && verticalSwipeFeedRe.hasMatch(url.trim());
}

/// Persisted per-host CDN learning profile (LRU capped at 100 hosts, 7-day TTL).
/// Remembers each CDN's optimal concurrency, rate-limit ceiling, and average TTFB
/// so repeat downloads from the same host start at peak speed from second 1.
class HostCdnProfile {
  int bestWorkers;
  int rateLimitCeiling;
  int avgTtfbMs;
  bool? supportsRange;
  int updatedAtMs;

  HostCdnProfile({
    this.bestWorkers = 0,
    this.rateLimitCeiling = 0,
    this.avgTtfbMs = 0,
    this.supportsRange,
    required this.updatedAtMs,
  });

  Map<String, dynamic> toJson() => {
        'bw': bestWorkers,
        'rl': rateLimitCeiling,
        'rt': avgTtfbMs,
        if (supportsRange != null) 'rg': supportsRange,
        'at': updatedAtMs,
      };

  factory HostCdnProfile.fromJson(Map<String, dynamic> m) => HostCdnProfile(
        bestWorkers: (m['bw'] as num?)?.toInt() ?? 0,
        rateLimitCeiling: (m['rl'] as num?)?.toInt() ?? 0,
        avgTtfbMs: (m['rt'] as num?)?.toInt() ?? 0,
        supportsRange: m['rg'] as bool?,
        updatedAtMs: (m['at'] as num?)?.toInt() ?? 0,
      );
}

class HostCdnProfiler {
  static const String _kPrefKey = 'dl_host_cdn_profiles_v1';
  static const int _maxHosts = 100;
  static const int _ttlMs = 7 * 24 * 3600 * 1000;

  static final Map<String, HostCdnProfile> _profiles = <String, HostCdnProfile>{};
  static bool _loaded = false;
  static int _lastPersistMs = 0;

  static Future<void> initFromPrefs(Future<String?> Function(String key) reader) async {
    if (_loaded) return;
    _loaded = true;
    try {
      final raw = await reader(_kPrefKey);
      if (raw == null || raw.isEmpty) return;
      final decoded = jsonDecode(raw);
      if (decoded is! Map) return;
      final now = DateTime.now().millisecondsSinceEpoch;
      decoded.forEach((k, v) {
        if (k is String && v is Map) {
          final prof = HostCdnProfile.fromJson(Map<String, dynamic>.from(v));
          if (prof.updatedAtMs > 0 && (now - prof.updatedAtMs) <= _ttlMs) {
            _profiles[k] = prof;
          }
        }
      });
    } catch (_) {}
  }

  static String? _hostKey(String url) {
    final h = HostPolicy.extractHostFast(url);
    return h.isEmpty ? null : h;
  }

  static HostCdnProfile? peek(String url) {
    final key = _hostKey(url);
    if (key == null) return null;
    final p = _profiles[key];
    if (p == null) return null;
    final now = DateTime.now().millisecondsSinceEpoch;
    if ((now - p.updatedAtMs) > _ttlMs) {
      _profiles.remove(key);
      return null;
    }
    return p;
  }

  static int recommendedMaxWorkers(String url, int defaultCap) {
    final p = peek(url);
    if (p == null) return defaultCap;
    if (p.rateLimitCeiling > 0 && p.rateLimitCeiling < defaultCap) {
      return p.rateLimitCeiling.clamp(1, defaultCap);
    }
    return defaultCap;
  }

  static int recommendedInitWorkers(String url, int defaultInit, int maxWorkers) {
    final p = peek(url);
    if (p == null || p.bestWorkers <= 0) return defaultInit.clamp(1, maxWorkers);
    return p.bestWorkers.clamp(1, maxWorkers);
  }

  static void recordOutcome(
    String url, {
    int? bestWorkers,
    int? rateLimitCeiling,
    int? ttfbMs,
    bool? supportsRange,
    Future<void> Function(String key, String value)? writer,
  }) {
    final key = _hostKey(url);
    if (key == null) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final existing = _profiles[key] ?? HostCdnProfile(updatedAtMs: now);
    if (bestWorkers != null && bestWorkers > 0) {
      existing.bestWorkers = existing.bestWorkers <= 0
          ? bestWorkers
          : ((existing.bestWorkers * 0.6) + (bestWorkers * 0.4)).round().clamp(1, 32);
    }
    if (rateLimitCeiling != null && rateLimitCeiling > 0) {
      existing.rateLimitCeiling = existing.rateLimitCeiling <= 0
          ? rateLimitCeiling
          : (rateLimitCeiling < existing.rateLimitCeiling ? rateLimitCeiling : existing.rateLimitCeiling);
    }
    if (ttfbMs != null && ttfbMs > 0 && ttfbMs < 30000) {
      existing.avgTtfbMs = existing.avgTtfbMs <= 0
          ? ttfbMs
          : ((existing.avgTtfbMs * 0.65) + (ttfbMs * 0.35)).round();
    }
    if (supportsRange != null) {
      existing.supportsRange = supportsRange;
    }
    existing.updatedAtMs = now;
    _profiles.remove(key);
    _profiles[key] = existing;

    while (_profiles.length > _maxHosts) {
      _profiles.remove(_profiles.keys.first);
    }

    if (writer != null && (now - _lastPersistMs) >= 4000) {
      _lastPersistMs = now;
      final payload = jsonEncode(_profiles.map((k, v) => MapEntry(k, v.toJson())));
      writer(_kPrefKey, payload).catchError((_) {});
    }
  }
}
