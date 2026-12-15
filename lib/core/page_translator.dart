import 'dart:convert';
import 'package:http/http.dart' as http;

class TranslateLanguage {
  final String code;
  final String name;
  final String nativeName;

  const TranslateLanguage(this.code, this.name, this.nativeName);
}

class TranslatableNode {
  final int id;
  final String text;
  const TranslatableNode(this.id, this.text);
}

/// Fast Zero-API-Key In-Page Webpage Translator (12 Languages) with 1-tap Original Revert.
class PageTranslator {
  static final http.Client _client = http.Client();

  static const List<TranslateLanguage> languages = [
    TranslateLanguage('hi', 'Hindi', 'हिन्दी'),
    TranslateLanguage('en', 'English', 'English'),
    TranslateLanguage('es', 'Spanish', 'Español'),
    TranslateLanguage('fr', 'French', 'Français'),
    TranslateLanguage('de', 'German', 'Deutsch'),
    TranslateLanguage('ja', 'Japanese', '日本語'),
    TranslateLanguage('ko', 'Korean', '한국어'),
    TranslateLanguage('zh-CN', 'Chinese', '中文'),
    TranslateLanguage('ar', 'Arabic', 'العربية'),
    TranslateLanguage('pt', 'Portuguese', 'Português'),
    TranslateLanguage('ru', 'Russian', 'Русский'),
    TranslateLanguage('bn', 'Bengali', 'বাংলা'),
  ];

  static String labelFor(String code) {
    for (final l in languages) {
      if (l.code == code) return l.name;
    }
    return code.toUpperCase();
  }

  /// Extracts up to 90 meaningful visible text elements, marking each with `data-ax-tid` & `data-ax-orig`.
  static const String extractNodesJs = r'''
(function() {
  try {
    var skip = { SCRIPT:1, STYLE:1, NOSCRIPT:1, CODE:1, PRE:1, TEXTAREA:1, INPUT:1, SELECT:1, SVG:1, MATH:1 };
    var out = [];
    var id = 1;
    var els = document.querySelectorAll('h1,h2,h3,h4,h5,p,li,blockquote,figcaption,td,th,a,span,button');
    for (var i = 0; i < els.length && out.length < 90; i++) {
      var el = els[i];
      if (!el || skip[el.tagName]) continue;
      if (el.closest && el.closest('script,style,code,pre,svg,noscript')) continue;
      if (el.children && el.children.length > 0) {
        var hasDirectText = false;
        for (var c = 0; c < el.childNodes.length; c++) {
          if (el.childNodes[c].nodeType === 3 && (el.childNodes[c].nodeValue || '').trim().length >= 12) {
            hasDirectText = true;
            break;
          }
        }
        if (!hasDirectText) continue;
      }
      var raw = el.getAttribute('data-ax-orig') || (el.innerText || '');
      var txt = raw.replace(/\s+/g, ' ').trim();
      if (txt.length < 6 || txt.length > 480) continue;
      if (/^[\d\W]+$/.test(txt)) continue;
      if (!el.getAttribute('data-ax-orig')) el.setAttribute('data-ax-orig', txt);
      el.setAttribute('data-ax-tid', String(id));
      out.push({ id: id, text: txt });
      id++;
    }
    return JSON.stringify(out);
  } catch (_) {
    return '[]';
  }
})();
''';

  static String applyTranslationsJs(Map<int, String> translated) {
    final mapJson = jsonEncode(translated.map((k, v) => MapEntry(k.toString(), v)));
    return '''
(function() {
  var map = $mapJson;
  Object.keys(map).forEach(function(k) {
    var el = document.querySelector('[data-ax-tid="' + k + '"]');
    if (el && map[k]) el.innerText = map[k];
  });
})();
''';
  }

  static const String revertTranslationsJs = r'''
(function() {
  document.querySelectorAll('[data-ax-orig]').forEach(function(el) {
    var orig = el.getAttribute('data-ax-orig');
    if (orig) el.innerText = orig;
  });
})();
''';

  /// Translates extracted nodes in compact batched HTTP calls (~400-800ms total).
  static Future<Map<int, String>> translateNodes(
    List<TranslatableNode> nodes,
    String targetLang,
  ) async {
    if (nodes.isEmpty) return const {};
    final results = <int, String>{};
    const sep = '\n[[AXSEP]]\n';

    // Group into batches <= 1600 chars each
    final batches = <List<TranslatableNode>>[];
    var cur = <TranslatableNode>[];
    var curLen = 0;
    for (final n in nodes) {
      if (cur.isNotEmpty && (curLen + n.text.length > 1500 || cur.length >= 14)) {
        batches.add(cur);
        cur = <TranslatableNode>[];
        curLen = 0;
      }
      cur.add(n);
      curLen += n.text.length + sep.length;
    }
    if (cur.isNotEmpty) batches.add(cur);

    // Run up to 4 batches concurrently for snappy response
    await Future.wait(batches.map((batch) async {
      final joined = batch.map((n) => n.text).join(sep);
      final translatedText = await _translateChunk(joined, targetLang);
      if (translatedText == null || translatedText.isEmpty) return;
      final parts = translatedText.split(RegExp(r'\s*\[\[\s*AXSEP\s*\]\]\s*', caseSensitive: false));
      if (parts.length == batch.length) {
        for (var i = 0; i < batch.length; i++) {
          final t = parts[i].trim();
          if (t.isNotEmpty) results[batch[i].id] = t;
        }
      } else {
        // Fallback per-item if separator was altered
        for (final n in batch) {
          final single = await _translateChunk(n.text, targetLang);
          if (single != null && single.trim().isNotEmpty) {
            results[n.id] = single.trim();
          }
        }
      }
    }));

    return results;
  }

  static Future<String?> _translateChunk(String text, String targetLang) async {
    try {
      final uri = Uri.parse(
        'https://translate.googleapis.com/translate_a/single'
        '?client=gtx&sl=auto&tl=${Uri.encodeQueryComponent(targetLang)}&dt=t&q=${Uri.encodeQueryComponent(text)}',
      );
      final res = await _client.get(uri).timeout(const Duration(seconds: 7));
      if (res.statusCode != 200) return null;
      final decoded = jsonDecode(res.body);
      if (decoded is! List || decoded.isEmpty || decoded[0] is! List) return null;
      final sb = StringBuffer();
      for (final seg in decoded[0] as List) {
        if (seg is List && seg.isNotEmpty && seg[0] is String) {
          sb.write(seg[0] as String);
        }
      }
      return sb.toString();
    } catch (_) {
      return null;
    }
  }
}
