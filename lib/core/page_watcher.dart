import 'dart:convert';
import 'dart:typed_data';
import 'package:http/http.dart' as http;
import 'aurex_crypto.dart';
import 'browser_models.dart';

class PageWatchCheckResult {
  final bool ok;
  final bool changed;
  final String hash;
  final List<String> lines;
  final String diffSummary;
  final String? error;

  const PageWatchCheckResult({
    required this.ok,
    this.changed = false,
    this.hash = '',
    this.lines = const [],
    this.diffSummary = '',
    this.error,
  });
}

/// Pure-Dart Website Change Monitor (monitors exam results, portals, GitHub releases, price pages).
/// Strips dynamic scripts/styles/markup, hashes normalized visible text with SHA-256, and generates
/// a readable line-level diff summary whenever a watched webpage updates.
class AurexPageWatcher {
  static final http.Client _client = http.Client();

  static List<String> _extractNormalizedLines(String html) {
    var s = html;
    s = s.replaceAll(RegExp(r'<script\b[^>]*>[\s\S]*?</script>', caseSensitive: false), ' ');
    s = s.replaceAll(RegExp(r'<style\b[^>]*>[\s\S]*?</style>', caseSensitive: false), ' ');
    s = s.replaceAll(RegExp(r'<noscript\b[^>]*>[\s\S]*?</noscript>', caseSensitive: false), ' ');
    s = s.replaceAll(RegExp(r'<!--[\s\S]*?-->'), ' ');
    s = s.replaceAll(RegExp(r'</(p|div|li|tr|h[1-6]|br|section|article)>', caseSensitive: false), '\n');
    s = s.replaceAll(RegExp(r'<[^>]+>'), ' ');
    s = s
        .replaceAll('&amp;', '&')
        .replaceAll('&lt;', '<')
        .replaceAll('&gt;', '>')
        .replaceAll('&quot;', '"')
        .replaceAll('&#39;', "'")
        .replaceAll('&nbsp;', ' ');

    final out = <String>[];
    final seen = <String>{};
    for (final raw in s.split('\n')) {
      final line = raw.replaceAll(RegExp(r'\s+'), ' ').trim();
      if (line.length < 14 || line.length > 260) continue;
      if (seen.add(line)) {
        out.add(line);
        if (out.length >= 25) break;
      }
    }
    return out;
  }

  static Future<PageWatchCheckResult> checkPage(WatchedPage page) async {
    final uri = Uri.tryParse(page.url.trim());
    if (uri == null || !uri.hasScheme) {
      return const PageWatchCheckResult(ok: false, error: 'Invalid URL');
    }
    try {
      final res = await _client.get(
        uri,
        headers: const {'User-Agent': 'AurexBrowser/12.0 (PageWatcher)'},
      ).timeout(const Duration(seconds: 10));
      if (res.statusCode < 200 || res.statusCode >= 400) {
        return PageWatchCheckResult(ok: false, error: 'HTTP ${res.statusCode}');
      }
      final html = utf8.decode(res.bodyBytes, allowMalformed: true);
      final lines = _extractNormalizedLines(html);
      final canonical = lines.join('\n');
      final hash = await AurexCrypto.sha256Hex(Uint8List.fromList(utf8.encode(canonical)));

      final isFirstCheck = page.lastHash.isEmpty;
      final changed = !isFirstCheck && hash != page.lastHash;

      var diff = '';
      if (changed) {
        final prevSet = page.lastLines.toSet();
        final added = lines.where((l) => !prevSet.contains(l)).take(3).toList(growable: false);
        if (added.isNotEmpty) {
          diff = 'New: ${added.join(' · ')}';
        } else {
          diff = 'Page content updated (hash changed)';
        }
      } else if (isFirstCheck) {
        diff = 'Baseline snapshot captured (${lines.length} blocks)';
      }

      return PageWatchCheckResult(
        ok: true,
        changed: changed,
        hash: hash,
        lines: lines,
        diffSummary: diff,
      );
    } catch (e) {
      return PageWatchCheckResult(ok: false, error: e.toString());
    }
  }
}
