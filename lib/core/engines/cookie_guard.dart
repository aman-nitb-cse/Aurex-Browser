/// Pure-Dart port of Kotlin `CookieGuard.kt`.
/// Prevents manually attached session `Cookie` headers from leaking across cross-site redirects
/// (CDNs, trackers, link shorteners) while preserving same-site subdomain cookies.
class CookieGuard {
  static const Set<String> _multiPartTlds = {
    'co.in', 'ac.in', 'org.in', 'gov.in', 'edu.in', 'net.in', 'res.in', 'nic.in',
    'co.uk', 'ac.uk', 'org.uk', 'gov.uk', 'com.au', 'net.au', 'org.au', 'edu.au',
    'co.jp', 'ne.jp', 'or.jp', 'com.br', 'com.mx', 'com.cn', 'com.sg', 'com.hk',
    'co.nz', 'co.kr', 'co.za', 'com.tr', 'com.tw', 'com.my', 'com.pk', 'com.bd',
  };

  static final RegExp _ipv4Re = RegExp(r'^[0-9.]+$');

  static String hostOf(String url) {
    try {
      return Uri.parse(url).host.toLowerCase();
    } catch (_) {
      return '';
    }
  }

  static String registrableDomain(String host) {
    var clean = host.trim().toLowerCase();
    if (clean.startsWith('www.')) clean = clean.substring(4);
    if (clean.startsWith('m.')) clean = clean.substring(2);
    while (clean.startsWith('.')) {
      clean = clean.substring(1);
    }
    while (clean.endsWith('.')) {
      clean = clean.substring(0, clean.length - 1);
    }
    if (clean.isEmpty || _ipv4Re.hasMatch(clean)) return clean;
    final parts = clean.split('.').where((p) => p.isNotEmpty).toList();
    if (parts.length <= 2) return clean;
    final last2 = '${parts[parts.length - 2]}.${parts[parts.length - 1]}';
    if (_multiPartTlds.contains(last2) && parts.length >= 3) {
      return '${parts[parts.length - 3]}.$last2';
    }
    return last2;
  }

  static bool sameSite(String a, String b) {
    final ha = a.trim().toLowerCase();
    final hb = b.trim().toLowerCase();
    if (ha.isEmpty || hb.isEmpty) return false;
    if (ha == hb) return true;
    final ra = registrableDomain(ha);
    final rb = registrableDomain(hb);
    return ra.isNotEmpty && ra == rb;
  }

  /// Returns [headers] with any `Cookie` header stripped when [targetUrl] leaves [homeHost].
  static Map<String, String> sanitizeHeadersForRedirect({
    required String targetUrl,
    required String homeHost,
    required Map<String, String> headers,
  }) {
    if (homeHost.isEmpty) return headers;
    final targetHost = hostOf(targetUrl);
    if (sameSite(targetHost, homeHost)) return headers;
    final out = <String, String>{};
    headers.forEach((k, v) {
      if (k.toLowerCase() != 'cookie') out[k] = v;
    });
    return out;
  }
}
