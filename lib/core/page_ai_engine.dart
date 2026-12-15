import 'dart:convert';
import 'package:http/http.dart' as http;
import 'browser_models.dart';

enum AiProvider {
  offline('Offline AI', 'Instant local summary & Q&A (Zero API key)', ''),
  gemini('Gemini', 'Google Gemini API (BYOK)', 'gemini-2.5-flash'),
  claude('Claude', 'Anthropic Messages API (BYOK)', 'claude-sonnet-4-20250514'),
  openai('OpenAI', 'OpenAI-compatible API (BYOK)', 'gpt-4o-mini'),
  ollama('Local Ollama', 'On-device Ollama (localhost:11434)', 'llama3.2');

  final String label;
  final String subtitle;
  final String defaultModel;
  const AiProvider(this.label, this.subtitle, this.defaultModel);

  static AiProvider fromName(String? raw) {
    for (final v in AiProvider.values) {
      if (v.name == raw) return v;
    }
    return AiProvider.offline;
  }
}

class OfflinePageSummary {
  final List<String> bullets;
  final List<String> keywords;
  final int wordCount;
  final int readMinutes;

  const OfflinePageSummary({
    required this.bullets,
    required this.keywords,
    required this.wordCount,
    required this.readMinutes,
  });
}

class AiChatMessage {
  final bool isUser;
  final String text;
  final int timestampMs;

  const AiChatMessage({
    required this.isUser,
    required this.text,
    required this.timestampMs,
  });
}

/// Hybrid Page Intelligence Engine:
/// 1. 0ms 100% Offline Extractive Summarizer & Keyword Q&A (works anywhere with zero API keys)
/// 2. Optional Bring-Your-Own-Key (BYOK) Chat via Gemini, Claude, OpenAI, or Local Ollama
class PageAiEngine {
  static final http.Client _client = http.Client();

  static const Set<String> _stopwords = {
    'the', 'and', 'for', 'that', 'this', 'with', 'from', 'are', 'was', 'were',
    'have', 'has', 'had', 'not', 'but', 'you', 'your', 'our', 'their', 'they',
    'will', 'would', 'can', 'could', 'should', 'about', 'into', 'than', 'then',
    'them', 'these', 'those', 'there', 'here', 'when', 'where', 'what', 'which',
    'who', 'how', 'why', 'all', 'any', 'both', 'each', 'more', 'most', 'other',
    'some', 'such', 'only', 'own', 'same', 'too', 'very', 'just', 'also', 'been',
    'being', 'over', 'after', 'before', 'between', 'under', 'while', 'through',
    'its', 'it', 'she', 'him', 'her', 'his', 'out', 'off', 'one', 'two', 'new',
    'use', 'using', 'used', 'make', 'like', 'may', 'many', 'much', 'well', 'even',
  };

  static List<String> _tokenize(String text) => RegExp(r'[a-zA-Z0-9]{3,}')
      .allMatches(text.toLowerCase())
      .map((m) => m.group(0)!)
      .where((w) => !_stopwords.contains(w))
      .toList(growable: false);

  static List<String> _splitSentences(ReaderArticle article) {
    final raw = <String>[];
    for (final b in article.blocks) {
      if (b.type == 'code') continue;
      final parts = b.text.split(RegExp(r'(?<=[.!?])\s+'));
      for (final p in parts) {
        final clean = p.trim();
        if (clean.length >= 36 && clean.length <= 360) {
          raw.add(clean);
        }
      }
      if (raw.length >= 160) break;
    }
    return raw;
  }

  /// Instant pure-Dart extractive summarizer (TF + lead-position + title-overlap scoring).
  static OfflinePageSummary summarizeOffline(ReaderArticle article) {
    final sentences = _splitSentences(article);
    final titleWords = _tokenize(article.title).toSet();

    final freq = <String, int>{};
    for (final s in sentences) {
      for (final w in _tokenize(s)) {
        freq[w] = (freq[w] ?? 0) + 1;
      }
    }

    final sortedWords = freq.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    final keywords = sortedWords
        .where((e) => e.key.length >= 4 && !RegExp(r'^\d+$').hasMatch(e.key))
        .take(8)
        .map((e) => e.key)
        .toList(growable: false);

    if (sentences.isEmpty) {
      return OfflinePageSummary(
        bullets: const ['No long-form article paragraphs detected on this page.'],
        keywords: keywords,
        wordCount: article.wordCount,
        readMinutes: article.readMinutes,
      );
    }

    final maxFreq = sortedWords.isNotEmpty ? sortedWords.first.value.toDouble() : 1.0;
    final scored = <(int idx, double score, String text)>[];
    for (var i = 0; i < sentences.length; i++) {
      final s = sentences[i];
      final words = _tokenize(s);
      if (words.isEmpty) continue;
      var sc = 0.0;
      for (final w in words) {
        sc += (freq[w] ?? 0) / maxFreq;
        if (titleWords.contains(w)) sc += 0.65;
      }
      sc /= (words.length + 3);
      // Slight lead-paragraph boost for crisp context
      if (i < 3) sc *= 1.25;
      scored.add((i, sc, s));
    }

    scored.sort((a, b) => b.$2.compareTo(a.$2));
    final picked = <(int idx, String text)>[];
    for (final cand in scored) {
      final lower = cand.$3.toLowerCase();
      final dup = picked.any((p) => p.$2.toLowerCase() == lower);
      if (!dup) picked.add((cand.$1, cand.$3));
      if (picked.length >= 5) break;
    }
    // Present takeaways in original document order for natural reading flow
    picked.sort((a, b) => a.$1.compareTo(b.$1));

    return OfflinePageSummary(
      bullets: picked.map((e) => e.$2).toList(growable: false),
      keywords: keywords,
      wordCount: article.wordCount,
      readMinutes: article.readMinutes,
    );
  }

  /// Instant offline passage retriever when using Offline AI mode.
  static String answerOffline(ReaderArticle article, String question) {
    final q = question.trim();
    if (q.isEmpty) return '';
    final ql = q.toLowerCase();
    if (ql.contains('summar') || ql.contains('tldr') || ql.contains('tl;dr') || ql.contains('key point')) {
      final sum = summarizeOffline(article);
      return sum.bullets.map((b) => '• $b').join('\n\n');
    }

    final qTokens = _tokenize(q).toSet();
    final sentences = _splitSentences(article);
    if (qTokens.isEmpty || sentences.isEmpty) {
      return 'Tip: Switch to Gemini, Claude, OpenAI, or Local Ollama in AI settings for conversational answers — or ask with specific keywords from this page.';
    }

    final scored = <(int idx, double score, String text)>[];
    for (var i = 0; i < sentences.length; i++) {
      final sTokens = _tokenize(sentences[i]).toSet();
      var hits = 0.0;
      for (final qt in qTokens) {
        if (sTokens.contains(qt)) {
          hits += 2.0;
        } else if (sentences[i].toLowerCase().contains(qt)) {
          hits += 1.0;
        }
      }
      if (hits > 0) scored.add((i, hits, sentences[i]));
    }
    scored.sort((a, b) => b.$2.compareTo(a.$2));
    if (scored.isEmpty) {
      return 'No direct match for "$q" found in this page text. Try different keywords or connect an AI provider (Gemini / Claude / OpenAI / Ollama).';
    }
    final top = scored.take(3).toList()..sort((a, b) => a.$1.compareTo(b.$1));
    return 'Matching excerpts from this page:\n\n${top.map((e) => '• ${e.$3}').join('\n\n')}';
  }

  /// Sends a grounded prompt about the current webpage to Gemini, Claude, OpenAI, or Local Ollama.
  static Future<String> askProvider({
    required AiProvider provider,
    required String apiKey,
    required String modelName,
    required String customEndpoint,
    required ReaderArticle article,
    required String userPrompt,
  }) async {
    if (provider == AiProvider.offline) {
      return answerOffline(article, userPrompt);
    }

    final pageText = _buildCompactContext(article);
    final systemPrompt =
        'You are Aurex AI inside Aurex Browser. Answer concisely, accurately, and clearly based on the provided webpage content.';
    final combinedUser =
        'Page Title: ${article.title}\nURL: ${article.url}\n\n--- PAGE CONTENT ---\n$pageText\n--- END PAGE CONTENT ---\n\nRequest: $userPrompt';

    final model = modelName.trim().isNotEmpty ? modelName.trim() : provider.defaultModel;
    final key = apiKey.trim();

    try {
      switch (provider) {
        case AiProvider.gemini:
          if (key.isEmpty) return 'Please add your Gemini API key in AI Setup first.';
          final uri = Uri.parse(
            'https://generativelanguage.googleapis.com/v1beta/models/${Uri.encodeComponent(model)}:generateContent?key=${Uri.encodeQueryComponent(key)}',
          );
          final res = await _client
              .post(
                uri,
                headers: const {'Content-Type': 'application/json'},
                body: jsonEncode({
                  'systemInstruction': {
                    'parts': [
                      {'text': systemPrompt}
                    ]
                  },
                  'contents': [
                    {
                      'role': 'user',
                      'parts': [
                        {'text': combinedUser}
                      ]
                    }
                  ],
                }),
              )
              .timeout(const Duration(seconds: 30));
          final body = jsonDecode(res.body);
          if (res.statusCode >= 200 && res.statusCode < 300) {
            final text = body['candidates']?[0]?['content']?['parts']?[0]?['text'] as String?;
            return (text != null && text.trim().isNotEmpty) ? text.trim() : 'Empty response from Gemini.';
          }
          return 'Gemini error (${res.statusCode}): ${body['error']?['message'] ?? res.body}';

        case AiProvider.claude:
          if (key.isEmpty) return 'Please add your Anthropic Claude API key in AI Setup first.';
          final res = await _client
              .post(
                Uri.parse('https://api.anthropic.com/v1/messages'),
                headers: {
                  'Content-Type': 'application/json',
                  'x-api-key': key,
                  'anthropic-version': '2023-06-01',
                },
                body: jsonEncode({
                  'model': model,
                  'max_tokens': 1024,
                  'system': systemPrompt,
                  'messages': [
                    {'role': 'user', 'content': combinedUser}
                  ],
                }),
              )
              .timeout(const Duration(seconds: 30));
          final body = jsonDecode(res.body);
          if (res.statusCode >= 200 && res.statusCode < 300) {
            final text = body['content']?[0]?['text'] as String?;
            return (text != null && text.trim().isNotEmpty) ? text.trim() : 'Empty response from Claude.';
          }
          return 'Claude error (${res.statusCode}): ${body['error']?['message'] ?? res.body}';

        case AiProvider.openai:
          if (key.isEmpty) return 'Please add your OpenAI-compatible API key in AI Setup first.';
          final base = customEndpoint.trim().isNotEmpty
              ? customEndpoint.trim()
              : 'https://api.openai.com/v1/chat/completions';
          final res = await _client
              .post(
                Uri.parse(base),
                headers: {
                  'Content-Type': 'application/json',
                  'Authorization': 'Bearer $key',
                },
                body: jsonEncode({
                  'model': model,
                  'messages': [
                    {'role': 'system', 'content': systemPrompt},
                    {'role': 'user', 'content': combinedUser},
                  ],
                }),
              )
              .timeout(const Duration(seconds: 30));
          final body = jsonDecode(res.body);
          if (res.statusCode >= 200 && res.statusCode < 300) {
            final text = body['choices']?[0]?['message']?['content'] as String?;
            return (text != null && text.trim().isNotEmpty) ? text.trim() : 'Empty response from OpenAI.';
          }
          return 'OpenAI error (${res.statusCode}): ${body['error']?['message'] ?? res.body}';

        case AiProvider.ollama:
          final base = customEndpoint.trim().isNotEmpty
              ? customEndpoint.trim()
              : 'http://localhost:11434/api/chat';
          final res = await _client
              .post(
                Uri.parse(base),
                headers: const {'Content-Type': 'application/json'},
                body: jsonEncode({
                  'model': model,
                  'stream': false,
                  'messages': [
                    {'role': 'system', 'content': systemPrompt},
                    {'role': 'user', 'content': combinedUser},
                  ],
                }),
              )
              .timeout(const Duration(seconds: 45));
          final body = jsonDecode(res.body);
          if (res.statusCode >= 200 && res.statusCode < 300) {
            final text = body['message']?['content'] as String?;
            return (text != null && text.trim().isNotEmpty) ? text.trim() : 'Empty response from Ollama.';
          }
          return 'Ollama error (${res.statusCode}): ${res.body}';

        case AiProvider.offline:
          return answerOffline(article, userPrompt);
      }
    } catch (e) {
      return 'Request failed: $e';
    }
  }

  static String _buildCompactContext(ReaderArticle article) {
    final sb = StringBuffer();
    for (final b in article.blocks) {
      if (sb.length >= 9000) break;
      sb.writeln(b.text);
    }
    final s = sb.toString().trim();
    return s.length > 9000 ? '${s.substring(0, 9000)}…' : s;
  }
}
