import 'dart:async';
import 'dart:convert';
import 'browser_models.dart';
import 'engines/aurex_http.dart';
import 'engines/dns_engine.dart';
import 'engines/media_url_utils.dart';
import 'engines/perf_tools.dart';

enum SuggestionKind { recent, bookmark, history, web }

class SearchSuggestion {
  final String text;
  final String subtitle;
  final String? url;
  final SuggestionKind kind;
  const SearchSuggestion({
    required this.text,
    this.subtitle = '',
    this.url,
    required this.kind,
  });
}

/// Pure-Dart Search Suggestions Engine matching Kotlin `SearchSuggestions.kt`:
///  - 0ms local predictions from Past Searches, Bookmarks, and History (1-char strict prefix, >=2-char prefix+contains)
///  - Speculative DoH DNS prewarm on top matched domain while user is still typing
///  - 0ms prefix-carryover cache (`predictCachedWeb`) so suggestions never flicker empty between keystrokes
///  - Live web autocomplete for Google, DuckDuckGo, Bing & Brave via shared `AurexHttp`
class SearchSuggestionEngine {
  static final Map<String, List<String>> _webCache = <String, List<String>>{};

  static void clearCache() => _webCache.clear();
  static void trim({bool aggressive = false}) {
    if (aggressive || _webCache.length > 32) _webCache.clear();
  }

  static void dispose() => _webCache.clear();

  static bool looksLikeDirectUrl(String raw) {
    final s = raw.trim();
    if (s.isEmpty || s.contains(' ')) return false;
    final low = s.toLowerCase();
    if (low.startsWith('http://') || low.startsWith('https://') || low.startsWith('about:') || low.startsWith('file:')) {
      return true;
    }
    if (s.contains('.') && !s.startsWith('.') && !s.endsWith('.')) {
      final dot = s.lastIndexOf('.');
      final tail = s.substring(dot + 1).split('/').first;
      if (tail.length >= 2 && tail.length <= 12) return true;
    }
    return false;
  }

  static List<SearchSuggestion> localSuggestions({
    required String query,
    required List<String> recentSearches,
    required List<Bookmark> bookmarks,
    required List<HistoryEntry> history,
    required bool isPrivate,
  }) {
    final q = query.trim();
    final ql = q.toLowerCase();
    final out = <SearchSuggestion>[];
    final seen = <String>{};

    if (ql.isEmpty) {
      if (!isPrivate) {
        for (final r in recentSearches.take(5)) {
          if (seen.add('q:${r.toLowerCase()}')) {
            out.add(SearchSuggestion(text: r, subtitle: 'Recent search', kind: SuggestionKind.recent));
          }
        }
      }
      return out;
    }

    final allowContains = ql.length >= 2;

    // 1. Past search predictions (prefix first, then contains for >=2 chars, up to 3)
    if (!isPrivate) {
      final prefixHits = <String>[];
      final containsHits = <String>[];
      for (final r in recentSearches) {
        final low = r.toLowerCase();
        if (low.startsWith(ql)) {
          prefixHits.add(r);
        } else if (allowContains && low.contains(ql)) {
          containsHits.add(r);
        }
      }
      var addedPast = 0;
      for (final p in [...prefixHits, ...containsHits]) {
        if (addedPast >= 3) break;
        if (seen.add('q:${p.toLowerCase()}')) {
          out.add(SearchSuggestion(text: p, subtitle: 'Recent search', kind: SuggestionKind.recent));
          addedPast++;
        }
      }
    }

    // 2. Bookmark matches (prefix-only for 1-char query, up to 2)
    var bmCount = 0;
    for (final b in bookmarks) {
      if (bmCount >= 2) break;
      final h = hostOfUrl(b.url).replaceFirst('www.', '').toLowerCase();
      final title = b.title.trim();
      final titleLow = title.toLowerCase();
      final matched = allowContains
          ? (titleLow.contains(ql) || h.contains(ql) || b.url.toLowerCase().contains(ql))
          : (titleLow.startsWith(ql) || h.startsWith(ql));
      if (matched) {
        final normUrl = b.url.split('#').first.replaceFirst(RegExp(r'/$'), '').toLowerCase();
        if (seen.add('u:$normUrl')) {
          out.add(SearchSuggestion(
            text: title.isNotEmpty ? title : (h.isNotEmpty ? h : b.url),
            subtitle: prettyUrl(b.url),
            url: b.url,
            kind: SuggestionKind.bookmark,
          ));
          bmCount++;
        }
      }
    }

    // 3. History matches (normal tabs only; prefix first, host-deduplicated, up to 2)
    if (!isPrivate && history.isNotEmpty) {
      final prefixHist = <HistoryEntry>[];
      final otherHist = <HistoryEntry>[];
      for (final h in history) {
        if (prefixHist.length >= 3 && otherHist.length >= 3) break;
        final hostClean = hostOfUrl(h.url).replaceFirst('www.', '').toLowerCase();
        final titleLow = h.title.toLowerCase();
        if (hostClean.startsWith(ql) || titleLow.startsWith(ql)) {
          prefixHist.add(h);
        } else if (allowContains && (hostClean.contains(ql) || titleLow.contains(ql))) {
          otherHist.add(h);
        }
      }
      var histCount = 0;
      for (final h in [...prefixHist, ...otherHist]) {
        if (histCount >= 2) break;
        final normUrl = h.url.split('#').first.replaceFirst(RegExp(r'/$'), '').toLowerCase();
        final hostKey = hostOfUrl(h.url).replaceFirst('www.', '').toLowerCase();
        if (seen.add('u:$normUrl') && seen.add('h:$hostKey')) {
          out.add(SearchSuggestion(
            text: h.title.trim().isNotEmpty ? h.title.trim() : prettyUrl(h.url),
            subtitle: prettyUrl(h.url),
            url: h.url,
            kind: SuggestionKind.history,
          ));
          histCount++;
        }
      }
    }

    // Speculatively prewarm DNS for the top matched site while user is typing
    if (out.isNotEmpty && out.first.url != null) {
      final topHost = hostOfUrl(out.first.url!);
      if (topHost.isNotEmpty) unawaited(DnsEngine.instance.resolve(topHost));
    }
    return out;
  }

  static List<String>? peekWebSuggestions(String rawQuery, String engineName) {
    final q = rawQuery.trim();
    if (q.isEmpty || q.length > 120 || looksLikeDirectUrl(q)) return null;
    return _webCache['${engineName.trim().toLowerCase()}|${q.toLowerCase()}'];
  }

  static List<String> predictCachedWeb(String rawQuery, String engineName) {
    final q = rawQuery.trim();
    if (q.isEmpty || q.length > 120 || looksLikeDirectUrl(q)) return const [];
    final eng = engineName.trim().toLowerCase();
    final ql = q.toLowerCase();
    final exact = _webCache['$eng|$ql'];
    if (exact != null) return exact;
    for (var cut = 1; cut <= 3 && cut < ql.length; cut++) {
      final prev = _webCache['$eng|${ql.substring(0, ql.length - cut)}'];
      if (prev == null) continue;
      final prefix = prev.where((s) => s.toLowerCase().startsWith(ql)).toList();
      if (prefix.isNotEmpty) return prefix;
      final loose = prev.where((s) => s.toLowerCase().contains(ql)).toList();
      if (loose.isNotEmpty) return loose;
    }
    return const [];
  }

  /// Backwards-compatible alias for `predictCachedWeb`.
  static List<String> peekCached(String query, String engineName) =>
      predictCachedWeb(query, engineName);

  static Future<List<String>> fetchWeb(String query, String engineName) async {
    final q = query.trim();
    if (q.isEmpty || q.length > 120 || looksLikeDirectUrl(q)) return const [];
    final engLow = engineName.trim().toLowerCase();
    final key = '$engLow|${q.toLowerCase()}';
    final cached = _webCache[key];
    if (cached != null) return cached;

    final encoded = Uri.encodeQueryComponent(q);
    final Uri uri = engLow.contains('duckduckgo')
        ? Uri.parse('https://duckduckgo.com/ac/?q=$encoded&type=list')
        : (engLow.contains('bing')
            ? Uri.parse('https://api.bing.com/osjson.aspx?query=$encoded')
            : (engLow.contains('brave')
                ? Uri.parse('https://search.brave.com/api/suggest?q=$encoded')
                : Uri.parse('https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded')));
    try {
      final res = await AurexHttp.shared
          .get(
            uri,
            headers: const {
              'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36',
              'Accept': 'application/json, text/javascript, */*; q=0.01',
            },
          )
          .timeout(const Duration(seconds: 3));
      if (res.statusCode != 200) return const [];
      final body = res.body.trim();
      if (!body.startsWith('[')) return const [];
      final decoded = jsonDecode(body);
      final list = <String>[];
      if (decoded is List && decoded.length >= 2 && decoded[1] is List) {
        final seen = <String>{};
        for (final item in decoded[1] as List) {
          final text = item.toString().trim();
          final low = text.toLowerCase();
          if (text.isNotEmpty && low != q.toLowerCase() && seen.add(low)) {
            list.add(text);
            if (list.length >= 6) break;
          }
        }
      }
      if (list.isNotEmpty) {
        final cap = AurexPerfTier.instance.low ? 48 : 96;
        if (_webCache.length >= cap) _webCache.clear();
        _webCache[key] = list;
      }
      return list;
    } catch (_) {
      return const [];
    }
  }

  /// Merges local predictions + live web autocomplete into a clean deduplicated list (max 6 rows).
  static List<SearchSuggestion> merge(
    List<SearchSuggestion> local,
    List<String> web, {
    int maxItems = 6,
  }) {
    if (web.isEmpty) return local.take(maxItems).toList();
    final out = <SearchSuggestion>[];
    final seenText = <String>{};
    for (final item in local) {
      if (out.length >= maxItems) break;
      seenText.add(item.text.toLowerCase());
      out.add(item);
    }
    for (final w in web) {
      if (out.length >= maxItems) break;
      if (seenText.add(w.toLowerCase())) {
        out.add(SearchSuggestion(text: w, kind: SuggestionKind.web));
      }
    }
    return out;
  }
}
