import 'host_policy.dart';
import 'media_url_utils.dart';

/// Pure-Dart WebView navigation, header, UA, SSL, and scheme security policy
/// matching Kotlin `AurexWebView.kt` + `BrowserState.kt` Part B.
class WebViewPolicy {
  static const Set<String> safeAppSchemes = {
    'upi', 'tez', 'gpay', 'phonepe', 'paytmmp', 'bhim', 'credpay',
    'whatsapp', 'tg', 'market', 'mailto', 'sms', 'smsto', 'tel', 'geo',
  };

  static bool isSafeAppScheme(String? scheme) {
    if (scheme == null || scheme.isEmpty) return false;
    return safeAppSchemes.contains(scheme.toLowerCase());
  }

  /// Builds HTTP navigation headers in pure Dart respecting hands-off host rules.
  static Map<String, String> buildNavigationHeaders({
    required String url,
    required bool darkWeb,
    required bool gpcEnabled,
    required bool dntEnabled,
    required String websiteLangTag,
    bool bypassCache = false,
  }) {
    final headers = <String, String>{};
    if (!url.toLowerCase().startsWith('http')) return headers;
    final handsOff = HostPolicy.isHandsOffHost(url);
    if (bypassCache) {
      headers['Cache-Control'] = 'no-cache';
      headers['Pragma'] = 'no-cache';
    }
    headers['Sec-CH-Prefers-Color-Scheme'] = darkWeb ? 'dark' : 'light';
    if (!handsOff) {
      if (gpcEnabled) headers['Sec-GPC'] = '1';
      if (dntEnabled) headers['DNT'] = '1';
    }
    final lang = websiteLangTag.trim();
    if (lang.isNotEmpty && lang.toLowerCase() != 'auto') {
      headers['Accept-Language'] = '$lang,en;q=0.7';
    }
    return headers;
  }

  /// Returns an `https://` upgraded URL when HTTPS-Only is enabled on a public `http://` URL.
  static String? maybeUpgradeToHttps(String url, {required bool httpsOnly}) {
    if (!httpsOnly) return null;
    if (!url.toLowerCase().startsWith('http://')) return null;
    final host = HostPolicy.extractHostFast(url);
    if (host.isEmpty || isPrivateOrLocalHost(host)) return null;
    return 'https://${url.substring(7)}';
  }

  static String desktopUserAgent({int chromeMajor = 136}) {
    final m = chromeMajor.clamp(80, 400);
    return 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$m.0.0.0 Safari/537.36';
  }

  static String mobileUserAgent({int chromeMajor = 136}) {
    final m = chromeMajor.clamp(80, 400);
    return 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$m.0.0.0 Mobile Safari/537.36';
  }

  static String sslReasonForPrimaryError(int primaryError) {
    switch (primaryError) {
      case 1:
        return "The website's security certificate has expired.";
      case 2:
        return 'The certificate does not match this domain name.';
      case 3:
        return 'The certificate authority is not trusted.';
      case 0:
        return 'The certificate is not valid yet (check device clock).';
      default:
        return "The website's TLS certificate failed security verification.";
    }
  }
}
