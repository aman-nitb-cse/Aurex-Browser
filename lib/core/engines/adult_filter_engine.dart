import 'package:flutter/services.dart';
import '../aurex_prefs.dart';
import '../rust_core_ffi.dart';

/// Unified Adult Content Filter & SafeSearch Enforcer backed by the shared
/// Rust `aurex-adblock::adult` engine (single source of truth with Kotlin `AdultFilter.kt`).
class AdultFilterEngine {
  static final AdultFilterEngine instance = AdultFilterEngine._();
  AdultFilterEngine._();

  final Set<String> _userAllowed = <String>{};
  bool _initialized = false;

  AurexRustCoreFfi _ffi() {
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    return ffi;
  }

  int get domainCount => _ffi().adultDomainCount();
  Set<String> get userAllowed => Set.unmodifiable(_userAllowed);

  Future<void> init() async {
    if (_initialized) return;
    _initialized = true;
    final sp = await AurexPrefs.get();
    _userAllowed
      ..clear()
      ..addAll((sp.getStringList('adultAllowed_v1') ?? const []).map(_normHost).where((h) => h.isNotEmpty));
    final ffi = _ffi();
    if (ffi.hasAdultFilterAcceleration) {
      ffi.adultSetUserAllowed(_userAllowed.join('\n'));
      if (ffi.adultDomainCount() == 0) {
        try {
          final raw = await rootBundle.loadString('assets/adult_domains.txt');
          ffi.adultLoadDomains(raw);
        } catch (_) {}
      }
    }
  }

  static String _normHost(String h) {
    var s = h.trim().toLowerCase();
    if (s.startsWith('www.')) s = s.substring(4);
    while (s.endsWith('.')) {
      s = s.substring(0, s.length - 1);
    }
    return s;
  }

  Future<void> setUserAllowed(Set<String> hosts) async {
    _userAllowed
      ..clear()
      ..addAll(hosts.map(_normHost).where((h) => h.isNotEmpty));
    final ffi = _ffi();
    if (ffi.hasAdultFilterAcceleration) {
      ffi.adultSetUserAllowed(_userAllowed.join('\n'));
    }
    final sp = await AurexPrefs.get();
    await sp.setStringList('adultAllowed_v1', _userAllowed.toList());
  }

  void allowHostForSession(String host) {
    final h = _normHost(host);
    if (h.isEmpty) return;
    _ffi().adultAllowSession(h);
  }

  void clearSessionUnlocks() => _ffi().adultClearSessionUnlocks();

  bool isSessionUnlocked(String host) => _ffi().adultIsSessionUnlocked(host);

  bool isListed(String host) => _ffi().adultIsListed(host);

  bool canAllow(String url) {
    try {
      final h = _normHost(Uri.parse(url).host);
      return h.isNotEmpty && !isListed(h);
    } catch (_) {
      return false;
    }
  }

  bool skipsPageScan(String host) => _ffi().adultSkipsPageScan(host);

  bool isAdultHost(String host) => _ffi().adultIsAdultHost(host);

  bool isAllowlisted(String host) => _ffi().adultIsAllowlisted(host);

  bool matches(String url) => _ffi().adultMatchesUrl(url);

  /// Rewrites major search engine URLs to strict SafeSearch, or returns null if unchanged.
  static String? safeSearchUrl(String url) {
    Uri? uri;
    try {
      uri = Uri.parse(url);
    } catch (_) {
      return null;
    }
    final scheme = uri.scheme.toLowerCase();
    if (scheme != 'http' && scheme != 'https') return null;
    final host = uri.host.toLowerCase();
    final path = uri.path;
    String? name;
    String? value;
    final bareHost = host.startsWith('www.') ? host.substring(4) : host;
    if (bareHost.startsWith('google.') && bareHost.length <= 14 && (path == '/search' || path == '/m/search')) {
      name = 'safe';
      value = 'active';
    } else if ((host == 'bing.com' || host.endsWith('.bing.com')) &&
        (path == '/search' || path == '/images/search' || path == '/videos/search')) {
      name = 'adlt';
      value = 'strict';
    } else if ((host == 'duckduckgo.com' || host.endsWith('.duckduckgo.com')) && uri.queryParameters.containsKey('q')) {
      name = 'kp';
      value = '1';
    } else if (host.endsWith('search.yahoo.com') && path == '/search') {
      name = 'vm';
      value = 'r';
    } else if (host == 'search.brave.com' && (path == '/search' || path == '/images' || path == '/videos')) {
      name = 'safesearch';
      value = 'strict';
    } else if ((host == 'ecosia.org' || host.endsWith('.ecosia.org')) && path == '/search') {
      name = 'safeSearch';
      value = 'strict';
    } else if ((host.startsWith('yandex.') || host.contains('.yandex.')) && path.startsWith('/search')) {
      name = 'fyandex';
      value = '1';
    } else if ((host == 'qwant.com' || host.endsWith('.qwant.com')) && uri.queryParameters.containsKey('q')) {
      name = 'safesearch';
      value = '2';
    }
    if (name == null || value == null) return null;
    if (uri.queryParameters[name] == value) return null;
    final hashAt = url.indexOf('#');
    final frag = hashAt >= 0 ? url.substring(hashAt) : '';
    final base = hashAt >= 0 ? url.substring(0, hashAt) : url;
    final q = base.indexOf('?');
    final head = q >= 0 ? base.substring(0, q) : base;
    final kept = q >= 0
        ? base
            .substring(q + 1)
            .split('&')
            .where((p) => p.isNotEmpty && p.split('=').first.toLowerCase() != name!.toLowerCase())
            .toList()
        : <String>[];
    kept.add('$name=$value');
    return '$head?${kept.join('&')}$frag';
  }
}
