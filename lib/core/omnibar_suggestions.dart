import 'dart:convert';
import 'package:http/http.dart' as http;
import 'browser_models.dart';
import 'omnibar_calculator.dart';

enum SuggestionKind { calc, bang, bookmark, history, search, directUrl }

class OmnibarSuggestion {
  final SuggestionKind kind;
  final String title;
  final String subtitle;
  final String targetUrl;
  final String host;

  const OmnibarSuggestion({
    required this.kind,
    required this.title,
    required this.subtitle,
    required this.targetUrl,
    this.host = '',
  });
}

class QuickBang {
  final String trigger;
  final String label;
  final String host;
  final String urlPrefix;

  const QuickBang(this.trigger, this.label, this.host, this.urlPrefix);
}

/// Smart Omnibar Engine:
/// - Instant 0ms local ranking across Bookmarks & History
/// - Developer & Power-User Quick-Bangs (`!yt`, `!gh`, `!lc`, `!w`, `!rd`, `!g`, `!ddg`)
/// - Optional live search autocomplete (strictly bypassed in Private tabs)
class OmnibarSuggestionsEngine {
  static final http.Client _client = http.Client();

  static const List<QuickBang> bangs = [
    QuickBang('!yt', 'Search YouTube', 'youtube.com', 'https://www.youtube.com/results?search_query='),
    QuickBang('!gh', 'Search GitHub', 'github.com', 'https://github.com/search?q='),
    QuickBang('!lc', 'Search LeetCode', 'leetcode.com', 'https://leetcode.com/problemset/?search='),
    QuickBang('!w', 'Search Wikipedia', 'wikipedia.org', 'https://en.wikipedia.org/w/index.php?search='),
    QuickBang('!rd', 'Search Reddit', 'reddit.com', 'https://www.reddit.com/search/?q='),
    QuickBang('!g', 'Search Google', 'google.com', 'https://www.google.com/search?q='),
    QuickBang('!ddg', 'Search DuckDuckGo', 'duckduckgo.com', 'https://duckduckgo.com/?q='),
    QuickBang('!so', 'Search Stack Overflow', 'stackoverflow.com', 'https://stackoverflow.com/search?q='),
  ];

  /// Resolves `!bang query` directly into a target URL (custom bangs checked first, then built-ins).
  static String? resolveBangUrl(String raw, {List<CustomBang> customBangs = const []}) {
    final s = raw.trim();
    if (!s.startsWith('!')) return null;
    final space = s.indexOf(' ');
    final trig = (space > 0 ? s.substring(0, space) : s).toLowerCase();
    final rest = space > 0 ? s.substring(space + 1).trim() : '';
    for (final cb in customBangs) {
      if (cb.trigger.toLowerCase() == trig) {
        return cb.buildUrl(rest);
      }
    }
    for (final b in bangs) {
      if (b.trigger == trig) {
        if (rest.isEmpty) return 'https://${b.host}';
        return '${b.urlPrefix}${Uri.encodeQueryComponent(rest)}';
      }
    }
    return null;
  }

  /// Instant synchronous local matches (Custom & Built-in Quick-Bangs + Bookmarks + History).
  static List<OmnibarSuggestion> buildLocalSuggestions({
    required String query,
    required List<BookmarkItem> bookmarks,
    required List<HistoryEntry> history,
    required SearchEngine engine,
    List<CustomBang> customBangs = const [],
  }) {
    final q = query.trim();
    if (q.isEmpty) return const [];
    final lower = q.toLowerCase();
    final results = <OmnibarSuggestion>[];
    final seenUrls = <String>{};

    // 0. Instant 0ms Calculator / Unit Converter / Base Converter
    final calc = OmnibarCalculator.evaluate(q);
    if (calc != null) {
      results.add(OmnibarSuggestion(
        kind: SuggestionKind.calc,
        title: '= ${calc.formattedAnswer}',
        subtitle: calc.detailLabel,
        targetUrl: calc.formattedAnswer,
      ));
    }

    // 1. Quick-Bang matches when starting with '!'
    if (lower.startsWith('!')) {
      final space = q.indexOf(' ');
      final trigPart = (space > 0 ? q.substring(0, space) : q).toLowerCase();
      final rest = space > 0 ? q.substring(space + 1).trim() : '';
      for (final cb in customBangs) {
        if (cb.trigger.toLowerCase().startsWith(trigPart)) {
          results.add(OmnibarSuggestion(
            kind: SuggestionKind.bang,
            title: rest.isEmpty ? '${cb.trigger} · ${cb.label}' : '${cb.label}: $rest',
            subtitle: cb.host.isNotEmpty ? cb.host : cb.urlTemplate,
            targetUrl: cb.buildUrl(rest),
            host: cb.host,
          ));
        }
      }
      for (final b in bangs) {
        if (b.trigger.startsWith(trigPart)) {
          final url = rest.isEmpty ? 'https://${b.host}' : '${b.urlPrefix}${Uri.encodeQueryComponent(rest)}';
          results.add(OmnibarSuggestion(
            kind: SuggestionKind.bang,
            title: rest.isEmpty ? '${b.trigger} · ${b.label}' : '${b.label}: $rest',
            subtitle: b.host,
            targetUrl: url,
            host: b.host,
          ));
        }
      }
      if (results.isNotEmpty) return results.take(7).toList(growable: false);
    }

    // 2. Local Bookmark matches
    for (final b in bookmarks) {
      if (b.title.toLowerCase().contains(lower) || b.url.toLowerCase().contains(lower)) {
        final key = b.url.toLowerCase();
        if (seenUrls.add(key)) {
          results.add(OmnibarSuggestion(
            kind: SuggestionKind.bookmark,
            title: b.title,
            subtitle: b.host.isNotEmpty ? b.host : b.url,
            targetUrl: b.url,
            host: b.host,
          ));
        }
      }
      if (results.length >= 4) break;
    }

    // 3. Local History matches
    for (final h in history) {
      if (h.title.toLowerCase().contains(lower) || h.url.toLowerCase().contains(lower)) {
        final key = h.url.toLowerCase();
        if (seenUrls.add(key)) {
          results.add(OmnibarSuggestion(
            kind: SuggestionKind.history,
            title: h.title,
            subtitle: h.host.isNotEmpty ? h.host : h.url,
            targetUrl: h.url,
            host: h.host,
          ));
        }
      }
      if (results.length >= 7) break;
    }

    return results;
  }

  /// Lightweight live search autocomplete (never called in Private mode).
  static Future<List<OmnibarSuggestion>> fetchSearchAutocomplete({
    required String query,
    required SearchEngine engine,
  }) async {
    final q = query.trim();
    if (q.length < 2 || q.startsWith('!') || q.contains('://')) return const [];
    try {
      final uri = Uri.parse(
        'https://suggestqueries.google.com/complete/search?client=firefox&q=${Uri.encodeQueryComponent(q)}',
      );
      final res = await _client.get(uri).timeout(const Duration(seconds: 2));
      if (res.statusCode != 200) return const [];
      final decoded = jsonDecode(res.body);
      if (decoded is! List || decoded.length < 2 || decoded[1] is! List) return const [];
      final terms = (decoded[1] as List).whereType<String>().take(4).toList(growable: false);
      return terms
          .map((t) => OmnibarSuggestion(
                kind: SuggestionKind.search,
                title: t,
                subtitle: 'Search ${engine.label}',
                targetUrl: '${engine.queryPrefix}${Uri.encodeQueryComponent(t)}',
              ))
          .toList(growable: false);
    } catch (_) {
      return const [];
    }
  }
}
