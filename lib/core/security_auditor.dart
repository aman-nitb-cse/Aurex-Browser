import 'package:http/http.dart' as http;

class SecurityHeaderCheck {
  final String name;
  final bool present;
  final String value;
  final String tip;

  const SecurityHeaderCheck({
    required this.name,
    required this.present,
    this.value = '',
    required this.tip,
  });
}

class SecurityAuditReport {
  final String url;
  final int statusCode;
  final String grade; // A+ | A | B | C | D
  final int score; // 0..100
  final bool isHttps;
  final String serverHeader;
  final String contentType;
  final List<SecurityHeaderCheck> checks;
  final String? error;

  const SecurityAuditReport({
    required this.url,
    this.statusCode = 0,
    this.grade = '—',
    this.score = 0,
    this.isHttps = false,
    this.serverHeader = '',
    this.contentType = '',
    this.checks = const [],
    this.error,
  });
}

/// Lightweight HTTP Security Headers Auditor (zero external packages).
/// Probes the target URL with HEAD (fallback GET) and grades real transport & browser-hardening headers.
class AurexSecurityAuditor {
  static final http.Client _client = http.Client();

  static Future<SecurityAuditReport> auditUrl(String rawUrl) async {
    final uri = Uri.tryParse(rawUrl.trim());
    if (uri == null || !uri.hasScheme) {
      return SecurityAuditReport(url: rawUrl, error: 'Invalid URL');
    }

    try {
      http.Response res;
      try {
        res = await _client
            .head(uri, headers: const {'User-Agent': 'AurexBrowser/13.0'})
            .timeout(const Duration(seconds: 7));
        if (res.statusCode == 405 || res.statusCode == 403 || res.headers.isEmpty) {
          res = await _client
              .get(uri, headers: const {'User-Agent': 'AurexBrowser/13.0', 'Range': 'bytes=0-1024'})
              .timeout(const Duration(seconds: 7));
        }
      } catch (_) {
        res = await _client
            .get(uri, headers: const {'User-Agent': 'AurexBrowser/13.0', 'Range': 'bytes=0-1024'})
            .timeout(const Duration(seconds: 7));
      }

      final h = <String, String>{};
      res.headers.forEach((k, v) => h[k.toLowerCase()] = v.trim());

      final isHttps = uri.scheme.toLowerCase() == 'https';
      final hsts = h['strict-transport-security'] ?? '';
      final csp = h['content-security-policy'] ?? '';
      final xfo = h['x-frame-options'] ?? '';
      final xcto = h['x-content-type-options'] ?? '';
      final refPol = h['referrer-policy'] ?? '';
      final permPol = h['permissions-policy'] ?? '';

      final checks = <SecurityHeaderCheck>[
        SecurityHeaderCheck(
          name: 'HTTPS Transport',
          present: isHttps,
          value: isHttps ? 'TLS Encrypted' : 'Plain HTTP',
          tip: 'Encrypts traffic in transit',
        ),
        SecurityHeaderCheck(
          name: 'Strict-Transport-Security (HSTS)',
          present: hsts.isNotEmpty,
          value: hsts,
          tip: 'Forces browsers to use HTTPS only',
        ),
        SecurityHeaderCheck(
          name: 'Content-Security-Policy (CSP)',
          present: csp.isNotEmpty,
          value: csp.length > 90 ? '${csp.substring(0, 90)}…' : csp,
          tip: 'Mitigates XSS & script injection',
        ),
        SecurityHeaderCheck(
          name: 'X-Frame-Options',
          present: xfo.isNotEmpty || csp.toLowerCase().contains('frame-ancestors'),
          value: xfo.isNotEmpty ? xfo : (csp.toLowerCase().contains('frame-ancestors') ? 'via CSP frame-ancestors' : ''),
          tip: 'Prevents clickjacking iframes',
        ),
        SecurityHeaderCheck(
          name: 'X-Content-Type-Options',
          present: xcto.toLowerCase().contains('nosniff'),
          value: xcto,
          tip: 'Blocks MIME-type sniffing attacks',
        ),
        SecurityHeaderCheck(
          name: 'Referrer-Policy',
          present: refPol.isNotEmpty,
          value: refPol,
          tip: 'Limits URL leakage across sites',
        ),
        SecurityHeaderCheck(
          name: 'Permissions-Policy',
          present: permPol.isNotEmpty,
          value: permPol.length > 80 ? '${permPol.substring(0, 80)}…' : permPol,
          tip: 'Restricts camera/mic/sensor APIs',
        ),
      ];

      var score = 0;
      if (isHttps) score += 25;
      if (hsts.isNotEmpty) score += 20;
      if (csp.isNotEmpty) score += 20;
      if (checks[3].present) score += 10;
      if (checks[4].present) score += 10;
      if (refPol.isNotEmpty) score += 8;
      if (permPol.isNotEmpty) score += 7;

      final grade = score >= 92
          ? 'A+'
          : (score >= 78 ? 'A' : (score >= 60 ? 'B' : (score >= 40 ? 'C' : 'D')));

      return SecurityAuditReport(
        url: rawUrl,
        statusCode: res.statusCode,
        grade: grade,
        score: score,
        isHttps: isHttps,
        serverHeader: h['server'] ?? '',
        contentType: h['content-type'] ?? '',
        checks: checks,
      );
    } catch (e) {
      return SecurityAuditReport(url: rawUrl, error: e.toString());
    }
  }
}
