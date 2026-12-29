import 'dart:convert';

class JsUnpacker {
  static const String _alphabet62 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';

  static final RegExp _packerHeadRe = RegExp(
    r'eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[rd]\s*\)',
    caseSensitive: false,
  );
  static final RegExp _wordRe = RegExp(r'\b\w+\b');
  static final RegExp _hexEscRe = RegExp(r'\\x([0-9a-fA-F]{2})');
  static final RegExp _uniEscRe = RegExp(r'\\u([0-9a-fA-F]{4})');
  static final RegExp _atobRe = RegExp(r'''atob\(\s*['"]([A-Za-z0-9+/=_-]{16,4096})['"]\s*\)''');
  static final RegExp _charCodeRe = RegExp(r'String\.fromCharCode\(\s*([0-9,\s]{12,1200})\s*\)');
  static final RegExp _streamtapeRe = RegExp(
    r'''(?:no)?robotlink['"]?\s*\)\.innerHTML\s*=\s*['"]([^'"]+)['"]\s*\+\s*\(?\s*['"]([^'"]+)['"]\s*\)?\.substring\((\d+)\)(?:\.substring\((\d+)\))?''',
    caseSensitive: false,
  );
  static final RegExp _streamtapeFallbackRe = RegExp(
    r'''getElementById\(\s*['"](?:id)?(?:no)?robotlink['"]\s*\)\.innerHTML\s*=\s*['"]([^'"]+)['"]\s*\+\s*\(?\s*['"]([^'"]+)['"]\s*\)?\.substring\((\d+)\)''',
    caseSensitive: false,
  );
  static final RegExp _doodPassRe = RegExp(r'''['"](/pass_md5/[^'"\s]+)['"]''');
  static final RegExp _doodTokenRe = RegExp(r'''token=([A-Za-z0-9_-]{6,64})''');
  static final RegExp _mdWurlRe = RegExp(r'''MDCore\.wurl\s*=\s*['"]([^'"]+)['"]''');
  static final RegExp _voeSourceRe = RegExp(
    r'''['"](?:hls|mp4|file|source)['"]\s*:\s*['"]([^'"]{12,2048})['"]''',
    caseSensitive: false,
  );
  static final RegExp _directMediaUrlRe = RegExp(
    r'''https?:\\?/\\?/[^\s"'<>\\]+(?:\.(?:m3u8|mpd|mp4|webm|m4v)|/master\.txt|/playlist\.txt|mpegurl|format=m3u8)[^\s"'<>\\]*''',
    caseSensitive: false,
  );

  static String _encodeBase(int value, int radix) {
    if (radix <= 1) return value.toString();
    if (value == 0) return '0';
    final buf = StringBuffer();
    var n = value;
    while (n > 0) {
      final rem = n % radix;
      buf.write(rem < _alphabet62.length ? _alphabet62[rem] : '');
      n ~/= radix;
    }
    return buf.toString().split('').reversed.join();
  }

  static ({String value, int endIdx})? _readJsString(String src, int startQuoteIdx) {
    if (startQuoteIdx < 0 || startQuoteIdx >= src.length) return null;
    final quote = src.codeUnitAt(startQuoteIdx);
    if (quote != 39 && quote != 34) return null;
    final out = StringBuffer();
    var i = startQuoteIdx + 1;
    while (i < src.length) {
      final c = src.codeUnitAt(i);
      if (c == 92 && i + 1 < src.length) {
        final next = src.codeUnitAt(i + 1);
        if (next == 110) {
          out.write('\n');
        } else if (next == 114) {
          out.write('\r');
        } else if (next == 116) {
          out.write('\t');
        } else {
          out.writeCharCode(next);
        }
        i += 2;
        continue;
      }
      if (c == quote) {
        return (value: out.toString(), endIdx: i + 1);
      }
      out.writeCharCode(c);
      i++;
    }
    return null;
  }

  static String unpackSingle(String payload, int radix, int count, List<String> symtab) {
    if (payload.isEmpty || symtab.isEmpty) return payload;
    final lookup = <String, String>{};
    final limit = count < symtab.length ? count : symtab.length;
    for (var i = 0; i < limit; i++) {
      final rep = symtab[i];
      if (rep.isNotEmpty) {
        lookup[_encodeBase(i, radix)] = rep;
      }
    }
    if (lookup.isEmpty) return payload;
    return payload.replaceAllMapped(_wordRe, (m) {
      final tok = m.group(0)!;
      return lookup[tok] ?? tok;
    });
  }

  static List<String> unpackAll(String htmlOrJs, {int maxBlocks = 8, int maxDepth = 2}) {
    if (!htmlOrJs.contains('function(p,a,c,k,e') && !htmlOrJs.contains('function (p,a,c,k,e')) {
      return const [];
    }
    final results = <String>[];
    var searchPos = 0;
    while (results.length < maxBlocks) {
      final head = _packerHeadRe.firstMatch(htmlOrJs.substring(searchPos));
      if (head == null) break;
      final absStart = searchPos + head.end;
      final argsOpen = htmlOrJs.indexOf('}(', absStart);
      if (argsOpen < 0 || argsOpen - absStart > 1600) {
        searchPos = absStart + 1;
        continue;
      }
      var pos = argsOpen + 2;
      while (pos < htmlOrJs.length && htmlOrJs.codeUnitAt(pos) <= 32) {
        pos++;
      }
      final payloadRes = _readJsString(htmlOrJs, pos);
      if (payloadRes == null) {
        searchPos = argsOpen + 2;
        continue;
      }
      pos = payloadRes.endIdx;
      final tailSlice = htmlOrJs.substring(pos, pos + 40 < htmlOrJs.length ? pos + 40 : htmlOrJs.length);
      final nums = RegExp(r'^\s*,\s*(\d{1,2})\s*,\s*(\d{1,5})\s*,\s*').firstMatch(tailSlice);
      if (nums == null) {
        searchPos = pos;
        continue;
      }
      final radix = (int.tryParse(nums.group(1)!) ?? 36).clamp(2, 62);
      final count = int.tryParse(nums.group(2)!) ?? 0;
      pos += nums.end;
      final symRes = _readJsString(htmlOrJs, pos);
      if (symRes == null) {
        searchPos = pos;
        continue;
      }
      final symtab = symRes.value.split('|');
      final unpacked = unpackSingle(payloadRes.value, radix, count > 0 ? count : symtab.length, symtab);
      if (unpacked.isNotEmpty) {
        results.add(unpacked);
        if (maxDepth > 1 && unpacked.contains('function(p,a,c,k,e')) {
          results.addAll(unpackAll(unpacked, maxBlocks: 2, maxDepth: maxDepth - 1));
        }
      }
      searchPos = symRes.endIdx;
    }
    return results;
  }

  static String unescapeJs(String input) {
    var s = input;
    if (s.contains(r'\x')) {
      s = s.replaceAllMapped(_hexEscRe, (m) {
        final code = int.tryParse(m.group(1)!, radix: 16);
        return (code != null && code >= 32 && code <= 126) ? String.fromCharCode(code) : m.group(0)!;
      });
    }
    if (s.contains(r'\u')) {
      s = s.replaceAllMapped(_uniEscRe, (m) {
        final code = int.tryParse(m.group(1)!, radix: 16);
        return (code != null && code >= 32 && code <= 126) ? String.fromCharCode(code) : m.group(0)!;
      });
    }
    if (s.contains('String.fromCharCode')) {
      s = s.replaceAllMapped(_charCodeRe, (m) {
        final parts = m.group(1)!.split(',');
        final buf = StringBuffer();
        for (final p in parts) {
          final v = int.tryParse(p.trim());
          if (v != null && v >= 32 && v <= 126) buf.writeCharCode(v);
        }
        return buf.isNotEmpty ? buf.toString() : m.group(0)!;
      });
    }
    return s;
  }

  static String? tryDecodeBase64(String raw) {
    final cleaned = raw.trim().replaceAll('-', '+').replaceAll('_', '/');
    if (cleaned.length < 12) return null;
    final padLen = (4 - (cleaned.length % 4)) % 4;
    final padded = '$cleaned${'=' * padLen}';
    try {
      final bytes = base64Decode(padded);
      if (bytes.isEmpty) return null;
      var printable = 0;
      for (final b in bytes) {
        if ((b >= 32 && b <= 126) || b == 9 || b == 10 || b == 13) printable++;
      }
      if (printable / bytes.length < 0.88) return null;
      return utf8.decode(bytes, allowMalformed: true);
    } catch (_) {
      return null;
    }
  }

  static List<String> decodeAtobBlocks(String htmlOrJs) {
    if (!htmlOrJs.contains('atob(')) return const [];
    final out = <String>[];
    for (final m in _atobRe.allMatches(htmlOrJs)) {
      final dec = tryDecodeBase64(m.group(1) ?? '');
      if (dec != null && (dec.contains('http') || dec.contains('.m3u8') || dec.contains('.mp4'))) {
        out.add(dec);
        if (out.length >= 8) break;
      }
    }
    return out;
  }

  static String? extractStreamtapeUrl(String html) {
    final m = _streamtapeRe.firstMatch(html) ?? _streamtapeFallbackRe.firstMatch(html);
    if (m == null) return null;
    final prefix = (m.group(1) ?? '').trim();
    var tokenPart = (m.group(2) ?? '').trim();
    final sub1 = int.tryParse(m.group(3) ?? '') ?? 0;
    if (sub1 > 0 && sub1 < tokenPart.length) {
      tokenPart = tokenPart.substring(sub1);
    }
    if (m.groupCount >= 4 && m.group(4) != null) {
      final sub2 = int.tryParse(m.group(4)!) ?? 0;
      if (sub2 > 0 && sub2 < tokenPart.length) {
        tokenPart = tokenPart.substring(sub2);
      }
    }
    var combined = '$prefix$tokenPart';
    if (combined.startsWith('//')) combined = 'https:$combined';
    if (!combined.startsWith('http')) {
      combined = combined.startsWith('/') ? 'https://streamtape.com$combined' : 'https://$combined';
    }
    if (!combined.contains('get_video')) return null;
    return combined.contains('stream=1') ? combined : '$combined&stream=1';
  }

  static ({String passPath, String token})? extractDoodPassInfo(String html) {
    final pm = _doodPassRe.firstMatch(html);
    if (pm == null) return null;
    final passPath = pm.group(1) ?? '';
    if (passPath.isEmpty) return null;
    final tm = _doodTokenRe.firstMatch(html);
    return (passPath: passPath, token: tm?.group(1) ?? '');
  }

  static List<String> extractMovieHostUrls(String htmlOrUnpacked) {
    final out = <String>[];
    final seen = <String>{};

    void addRaw(String raw) {
      var u = raw.trim().replaceAll(r'\/', '/').replaceAll(r'\u0026', '&').replaceAll('&amp;', '&');
      if (u.startsWith('//')) u = 'https:$u';
      if (u.startsWith('http') && seen.add(u)) out.add(u);
    }

    final st = extractStreamtapeUrl(htmlOrUnpacked);
    if (st != null) addRaw(st);

    for (final m in _mdWurlRe.allMatches(htmlOrUnpacked)) {
      addRaw(m.group(1) ?? '');
    }

    for (final m in _voeSourceRe.allMatches(htmlOrUnpacked)) {
      final val = (m.group(1) ?? '').trim();
      if (val.startsWith('http') || val.startsWith('//')) {
        addRaw(val);
      } else {
        final dec = tryDecodeBase64(val);
        if (dec != null && dec.startsWith('http')) addRaw(dec);
      }
    }

    for (final dec in decodeAtobBlocks(htmlOrUnpacked)) {
      for (final m in _directMediaUrlRe.allMatches(dec)) {
        addRaw(m.group(0) ?? '');
      }
    }

    final unescaped = unescapeJs(htmlOrUnpacked);
    for (final m in _directMediaUrlRe.allMatches(unescaped)) {
      addRaw(m.group(0) ?? '');
      if (out.length >= 16) break;
    }
    return out;
  }
}
