import 'dart:convert';
import 'package:http/http.dart' as http;
import 'browser_models.dart';

/// Pure-Dart RSS 2.0 & Atom 1.0 Feed Fetcher + XML Parser (zero external packages).
class AurexFeedParser {
  static final http.Client _client = http.Client();

  static String _cleanText(String raw) {
    var s = raw.trim();
    if (s.startsWith('<![CDATA[') && s.endsWith(']]>')) {
      s = s.substring(9, s.length - 3);
    }
    s = s.replaceAll(RegExp(r'<[^>]+>'), ' ');
    s = s
        .replaceAll('&amp;', '&')
        .replaceAll('&lt;', '<')
        .replaceAll('&gt;', '>')
        .replaceAll('&quot;', '"')
        .replaceAll('&#39;', "'")
        .replaceAll('&apos;', "'")
        .replaceAll('&nbsp;', ' ');
    return s.replaceAll(RegExp(r'\s+'), ' ').trim();
  }

  static String _firstTag(String block, List<String> tags) {
    for (final tag in tags) {
      final m = RegExp('<$tag\\b[^>]*>([\\s\\S]*?)</$tag>', caseSensitive: false).firstMatch(block);
      if (m != null) {
        final v = _cleanText(m.group(1) ?? '');
        if (v.isNotEmpty) return v;
      }
    }
    return '';
  }

  static String _extractLink(String block) {
    // 1. Standard RSS <link>https://...</link>
    final direct = _firstTag(block, ['link']);
    if (direct.startsWith('http://') || direct.startsWith('https://')) return direct;

    // 2. Atom <link rel="alternate" href="https://..."/> or <link href="https://..."/>
    final altM = RegExp(
      r'''<link\b[^>]*rel=["']alternate["'][^>]*href=["']([^"']+)["']''',
      caseSensitive: false,
    ).firstMatch(block);
    if (altM != null) {
      final u = _cleanText(altM.group(1) ?? '');
      if (u.startsWith('http')) return u;
    }
    final anyHref = RegExp(
      r'''<link\b[^>]*href=["']([^"']+)["']''',
      caseSensitive: false,
    ).firstMatch(block);
    if (anyHref != null) {
      final u = _cleanText(anyHref.group(1) ?? '');
      if (u.startsWith('http')) return u;
    }

    // 3. Fallback <guid> if it's a URL
    final guid = _firstTag(block, ['guid', 'id']);
    if (guid.startsWith('http://') || guid.startsWith('https://')) return guid;
    return '';
  }

  static Future<({String feedTitle, List<FeedArticle> articles})> fetchFeed(
    String feedUrl, {
    String fallbackTitle = '',
  }) async {
    final uri = Uri.tryParse(feedUrl.trim());
    if (uri == null || !uri.hasScheme) {
      return (feedTitle: fallbackTitle, articles: const <FeedArticle>[]);
    }
    try {
      final res = await _client.get(
        uri,
        headers: const {'User-Agent': 'AurexBrowser/8.0 (+RSS)'},
      ).timeout(const Duration(seconds: 9));
      if (res.statusCode < 200 || res.statusCode >= 300) {
        return (feedTitle: fallbackTitle, articles: const <FeedArticle>[]);
      }
      final xml = utf8.decode(res.bodyBytes, allowMalformed: true);
      return parseXml(xml, feedUrl: feedUrl, fallbackTitle: fallbackTitle);
    } catch (_) {
      return (feedTitle: fallbackTitle, articles: const <FeedArticle>[]);
    }
  }

  static ({String feedTitle, List<FeedArticle> articles}) parseXml(
    String xml, {
    required String feedUrl,
    String fallbackTitle = '',
  }) {
    final itemMatches = RegExp(r'<item\b[^>]*>([\s\S]*?)</item>', caseSensitive: false).allMatches(xml).toList();
    final entryMatches = itemMatches.isNotEmpty
        ? itemMatches
        : RegExp(r'<entry\b[^>]*>([\s\S]*?)</entry>', caseSensitive: false).allMatches(xml).toList();

    final firstItemIdx = entryMatches.isNotEmpty ? entryMatches.first.start : xml.length;
    final headerSlice = xml.substring(0, firstItemIdx.clamp(0, xml.length));
    final parsedTitle = _firstTag(headerSlice, ['title']);
    final host = Uri.tryParse(feedUrl)?.host.replaceFirst(RegExp(r'^www\.'), '') ?? feedUrl;
    final resolvedTitle = parsedTitle.isNotEmpty
        ? parsedTitle
        : (fallbackTitle.isNotEmpty ? fallbackTitle : host);

    final out = <FeedArticle>[];
    final seen = <String>{};
    for (final m in entryMatches) {
      final block = m.group(1) ?? '';
      final title = _firstTag(block, ['title']);
      final link = _extractLink(block);
      if (link.isEmpty || !seen.add(link)) continue;
      final summary = _firstTag(block, ['description', 'summary', 'content:encoded', 'content']);
      final published = _firstTag(block, ['pubDate', 'published', 'updated', 'dc:date']);

      out.add(FeedArticle(
        feedUrl: feedUrl,
        feedTitle: resolvedTitle,
        title: title.isNotEmpty ? title : link,
        url: link,
        summary: summary.length > 220 ? '${summary.substring(0, 220)}…' : summary,
        publishedLabel: published.length > 26 ? published.substring(0, 26) : published,
      ));
      if (out.length >= 25) break;
    }
    return (feedTitle: resolvedTitle, articles: out);
  }
}
