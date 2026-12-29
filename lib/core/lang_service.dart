import 'dart:convert';
import 'dart:isolate';
import 'dart:ui' as ui;
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_prefs.dart';

class AurexLang {
  final String code;
  final String nativeName;
  final String englishName;
  final String webTag;
  const AurexLang(this.code, this.nativeName, this.englishName, [String? web]) : webTag = web ?? code;
}

enum LangPhase { idle, queued, downloading, translating, ready, failed }

class LangDl {
  final LangPhase phase;
  final double progress;
  const LangDl(this.phase, [this.progress = 0.0]);
}

const List<AurexLang> kAurexLanguages = [
  AurexLang('en', 'English', 'English', 'en'), AurexLang('hi', 'हिन्दी', 'Hindi'),
  AurexLang('es', 'Español', 'Spanish'), AurexLang('zh', '中文 (简体)', 'Chinese', 'zh-CN'),
  AurexLang('ar', 'العربية', 'Arabic'), AurexLang('pt', 'Português', 'Portuguese'),
  AurexLang('bn', 'বাংলা', 'Bengali'), AurexLang('ru', 'Русский', 'Russian'),
  AurexLang('ja', '日本語', 'Japanese'), AurexLang('fr', 'Français', 'French'),
  AurexLang('de', 'Deutsch', 'German'), AurexLang('ur', 'اردو', 'Urdu'),
  AurexLang('id', 'Bahasa Indonesia', 'Indonesian'), AurexLang('tr', 'Türkçe', 'Turkish'),
  AurexLang('ko', '한국어', 'Korean'), AurexLang('it', 'Italiano', 'Italian'),
  AurexLang('vi', 'Tiếng Việt', 'Vietnamese'), AurexLang('mr', 'मराठी', 'Marathi'),
  AurexLang('te', 'తెలుగు', 'Telugu'), AurexLang('ta', 'தமிழ்', 'Tamil'),
  AurexLang('gu', 'ગુજરાતી', 'Gujarati'), AurexLang('kn', 'ಕನ್ನಡ', 'Kannada'),
  AurexLang('fa', 'فارسی', 'Persian'), AurexLang('th', 'ไทย', 'Thai'),
  AurexLang('pl', 'Polski', 'Polish'), AurexLang('uk', 'Українська', 'Ukrainian'),
  AurexLang('nl', 'Nederlands', 'Dutch'), AurexLang('ms', 'Bahasa Melayu', 'Malay'),
  AurexLang('tl', 'Filipino', 'Filipino', 'fil'), AurexLang('sw', 'Kiswahili', 'Swahili'),
  AurexLang('ro', 'Română', 'Romanian'), AurexLang('el', 'Ελληνικά', 'Greek'),
  AurexLang('he', 'עברית', 'Hebrew'), AurexLang('cs', 'Čeština', 'Czech'),
  AurexLang('sv', 'Svenska', 'Swedish'), AurexLang('hu', 'Magyar', 'Hungarian'),
];

class _LiteralPat {
  final String key;
  final List<String> parts;
  final int literalLen;
  const _LiteralPat(this.key, this.parts, this.literalLen);

  List<String>? match(String text) {
    final first = parts.first;
    final last = parts.last;
    if (first.isNotEmpty && !text.startsWith(first)) return null;
    if (last.isNotEmpty && !text.endsWith(last)) return null;
    var cursor = first.length;
    final endLimit = text.length - last.length;
    if (cursor > endLimit) return null;
    final groups = <String>[];
    for (var i = 1; i < parts.length - 1; i++) {
      final sep = parts[i];
      final hit = text.indexOf(sep, cursor);
      if (hit < 0 || hit > endLimit) return null;
      groups.add(text.substring(cursor, hit));
      cursor = hit + sep.length;
    }
    groups.add(text.substring(cursor, endLimit));
    return groups;
  }
}

class _LiteralHit {
  final String key;
  final List<String>? groups;
  const _LiteralHit(this.key, this.groups);
}

class LangService {
  static const String auto = 'auto';
  static const String _ph = '\x01';
  static const _kAppLang = 'appLangCode';
  static const _kWebLang = 'webLangCode';
  static const _kPackSchema = 4;

  static const Set<String> _rtlCodes = {'ar', 'ur', 'fa', 'he'};
  static const LangDl _readyDl = LangDl(LangPhase.ready, 1.0);
  static const _LiteralHit _noHit = _LiteralHit('', null);

  String appLangChoice = auto;
  String webLangChoice = auto;
  final Set<String> downloadedPacks = kAurexLanguages.map((l) => l.code).toSet();
  String? downloadingCode;
  int version = 0;

  final Map<String, String> _activeGlossary = {};
  final Map<String, String> _activeGlossaryLower = {};
  final Map<String, String> _dynamicCache = {};
  final Set<String> _exactLiterals = {};
  List<_LiteralPat> _literalPatterns = const [];
  final Map<String, _LiteralHit> _resolveMemo = {};
  bool _literalsLoaded = false;
  String _loadedGlossaryCode = '';

  static AurexLang byCode(String code) =>
      kAurexLanguages.firstWhere((l) => l.code == code, orElse: () => kAurexLanguages.first);

  static String? _deviceCodeOrNull() {
    final sys = ui.PlatformDispatcher.instance.locale.languageCode.toLowerCase();
    for (final l in kAurexLanguages) {
      if (l.code == sys) return l.code;
    }
    return null;
  }

  static bool deviceSupported() => _deviceCodeOrNull() != null;
  static String deviceName() {
    final c = _deviceCodeOrNull();
    return c != null ? byCode(c).nativeName : 'English';
  }

  String codeFor(String choice) => choice != auto ? byCode(choice).code : (_deviceCodeOrNull() ?? 'en');
  String get effectiveAppCode => codeFor(appLangChoice);
  AurexLang get effectiveAppLang => byCode(effectiveAppCode);
  bool get isRtl => _rtlCodes.contains(effectiveAppCode);
  static bool isRtlCode(String code) => _rtlCodes.contains(code);

  String get effectiveWebTag {
    if (webLangChoice != auto) return byCode(webLangChoice).webTag;
    final uiCode = effectiveAppCode;
    return uiCode == 'en' ? '' : byCode(uiCode).webTag;
  }

  String nameOfUi() => effectiveAppLang.nativeName;
  String nameOfWebAuto() => appLangChoice == auto ? deviceName() : nameOfUi();
  String nameOfWeb() => webLangChoice == auto ? nameOfWebAuto() : byCode(webLangChoice).nativeName;

  LangDl packOf(String code) => _readyDl;

  bool isReady(String code) => true;

  String? webHeader() {
    final tag = effectiveWebTag;
    if (tag.isEmpty) return null;
    final base = tag.split('-').first;
    final sb = StringBuffer(tag);
    if (base != tag) sb.write(',$base;q=0.9');
    if (base != 'en') sb.write(',en;q=0.5');
    return sb.toString();
  }

  String webScript() {
    final tag = effectiveWebTag;
    if (tag.isEmpty) return '';
    final base = tag.split('-').first;
    final langs = base != tag ? [tag, base] : [tag];
    final jsonList = jsonEncode(langs);
    return "\n;(function(){try{var L=$jsonList;"
        "Object.defineProperty(Navigator.prototype,'language',{get:function(){return L[0];},configurable:true});"
        "Object.defineProperty(Navigator.prototype,'languages',{get:function(){return L.slice();},configurable:true});"
        "}catch(e){}})();\n";
  }

  Future<void> init() async {
    final sp = await AurexPrefs.get();
    appLangChoice = sp.getString(_kAppLang) ?? auto;
    webLangChoice = sp.getString(_kWebLang) ?? auto;
    await _ensureLiteralsLoaded();
    await _ensureGlossaryLoadedFor(effectiveAppCode);
  }

  Future<void> reloadFromPrefs() async {
    final sp = await AurexPrefs.get();
    appLangChoice = sp.getString(_kAppLang) ?? auto;
    webLangChoice = sp.getString(_kWebLang) ?? auto;
    await _ensureLiteralsLoaded();
    await _ensureGlossaryLoadedFor(effectiveAppCode);
    version++;
  }

  Future<void> onSystemLocaleChanged() async {
    if (appLangChoice == auto) {
      await _ensureGlossaryLoadedFor(effectiveAppCode);
      version++;
    }
  }

  Future<void> save() async {
    final sp = await AurexPrefs.get();
    await sp.setString(_kAppLang, appLangChoice);
    await sp.setString(_kWebLang, webLangChoice);
    await sp.setInt('uiSchema_${effectiveAppCode}', _kPackSchema);
    await _ensureGlossaryLoadedFor(effectiveAppCode);
    version++;
  }

  Future<void> _ensureLiteralsLoaded() async {
    if (_literalsLoaded) return;
    _literalsLoaded = true;
    try {
      final raw = await rootBundle.loadString('assets/ui_literals.txt');
      final parsed = await Isolate.run(() => _parseLiterals(raw));
      _exactLiterals..clear()..addAll(parsed.$1);
      _literalPatterns = parsed.$2;
      _resolveMemo.clear();
    } catch (_) {}
  }

  static String _unescape(String s) {
    if (!s.contains(r'\')) return s;
    final sb = StringBuffer();
    for (var i = 0; i < s.length; i++) {
      final c = s[i];
      if (c == r'\' && i + 1 < s.length) {
        sb.write(s[i + 1] == 'n' ? '\n' : s[i + 1]);
        i++;
      } else {
        sb.write(c);
      }
    }
    return sb.toString();
  }

  static (Set<String>, List<_LiteralPat>) _parseLiterals(String raw) {
    final ex = <String>{};
    final pats = <_LiteralPat>[];
    for (final lineRaw in raw.split('\n')) {
      if (lineRaw.isEmpty) continue;
      final line = _unescape(lineRaw);
      if (!line.contains(_ph)) {
        ex.add(line);
      } else {
        final parts = line.split(_ph);
        final n = parts.length - 1;
        final litLen = parts.fold<int>(0, (acc, p) => acc + p.length);
        final anchored = parts.first.isNotEmpty || parts.last.isNotEmpty;
        final middleEmpty = parts.length > 2 && parts.sublist(1, parts.length - 1).any((p) => p.isEmpty);
        if (n >= 1 && n <= 9 && !middleEmpty && (litLen >= 4 || (anchored && litLen >= 3))) {
          pats.add(_LiteralPat(line, parts, litLen));
        }
      }
    }
    pats.sort((a, b) => b.literalLen.compareTo(a.literalLen));
    return (ex, pats);
  }

  Future<void> _ensureGlossaryLoadedFor(String code) async {
    if (code == 'en') {
      if (_loadedGlossaryCode.isNotEmpty) {
        _activeGlossary.clear();
        _activeGlossaryLower.clear();
        _loadedGlossaryCode = '';
      }
      return;
    }
    if (_loadedGlossaryCode == code && _activeGlossary.isNotEmpty) return;
    try {
      final raw = await rootBundle.loadString('assets/lang_glossary.tsv');
      final parsed = await Isolate.run(() => _parseGlossaryForLang(raw, code));
      _activeGlossary..clear()..addAll(parsed.$1);
      _activeGlossaryLower..clear()..addAll(parsed.$2);
      _loadedGlossaryCode = code;
      _resolveMemo.clear();
    } catch (_) {}
  }

  static (Map<String, String>, Map<String, String>) _parseGlossaryForLang(String raw, String targetCode) {
    final exact = <String, String>{};
    final lower = <String, String>{};
    final lines = raw.split('\n');
    if (lines.isEmpty) return (exact, lower);
    final keys = lines.first.split('\t');
    var inTarget = false;
    for (var i = 1; i < lines.length; i++) {
      final line = lines[i].trimRight();
      if (line.isEmpty) continue;
      if (line.startsWith('@')) {
        final lang = line.substring(1).trim().toLowerCase();
        if (inTarget && lang != targetCode) break;
        inTarget = lang == targetCode;
        continue;
      }
      if (!inTarget) continue;
      final tab = line.indexOf('\t');
      if (tab <= 0) continue;
      final keyIdx = int.tryParse(line.substring(0, tab));
      if (keyIdx == null || keyIdx < 0 || keyIdx >= keys.length) continue;
      final val = line.substring(tab + 1).trim();
      if (val.isNotEmpty) {
        final k = keys[keyIdx];
        exact[k] = val;
        lower[k.toLowerCase()] = val;
      }
    }
    return (exact, lower);
  }

  _LiteralHit? _resolvePattern(String text) {
    if (text.length < 2 || text.length > 400) return null;
    final cached = _resolveMemo[text];
    if (cached != null) return identical(cached, _noHit) ? null : cached;
    if (_resolveMemo.length > 3000) _resolveMemo.clear();
    _LiteralHit hit = _noHit;
    if (_exactLiterals.contains(text)) {
      hit = _LiteralHit(text, null);
    } else if (_literalPatterns.isNotEmpty) {
      for (final p in _literalPatterns) {
        final g = p.match(text);
        if (g != null) { hit = _LiteralHit(p.key, g); break; }
      }
    }
    _resolveMemo[text] = hit;
    return identical(hit, _noHit) ? null : hit;
  }

  String t(String english) {
    final code = effectiveAppCode;
    if (code == 'en' || english.isEmpty) return english;
    if (_loadedGlossaryCode == code) {
      final direct = _activeGlossary[english] ?? _activeGlossaryLower[english.toLowerCase()];
      if (direct != null && direct.isNotEmpty) return direct;
      final hit = _resolvePattern(english);
      if (hit != null) {
        final tr = _activeGlossary[hit.key] ?? _activeGlossaryLower[hit.key.toLowerCase()];
        if (tr != null && tr.isNotEmpty) {
          final g = hit.groups;
          if (g == null) return tr;
          final sb = StringBuffer();
          for (var i = 0; i < tr.length; i++) {
            final ch = tr[i];
            if (ch == _ph && i + 1 < tr.length) {
              final d = tr.codeUnitAt(i + 1) - 48;
              if (d >= 0 && d <= 8) { if (d < g.length) sb.write(g[d]); i++; continue; }
            }
            sb.write(ch);
          }
          return sb.toString();
        }
      }
    }
    final fromDyn = _dynamicCache['$code|$english'];
    if (fromDyn != null && fromDyn.isNotEmpty) return fromDyn;
    return english;
  }

  String tf(String template, List<Object> args) {
    var out = t(template);
    for (final a in args) { out = out.replaceFirst(_ph, a.toString()); }
    return out;
  }

  Future<void> refreshDownloadedPacks() async {}

  Future<({bool ok, String message})> downloadPack(String code) async =>
      (ok: true, message: '${byCode(code).nativeName} built-in offline ready');

  Future<bool> deletePack(String code) async => false;

  Future<String> translateDynamic(String text) async {
    final trimmed = text.trim();
    if (trimmed.isEmpty) return trimmed;
    return t(trimmed);
  }

  Future<String> translateDynamicBlock(String text, {String? cacheKey}) async {
    final code = effectiveAppCode;
    final trimmed = text.trim();
    if (code == 'en' || trimmed.isEmpty) return trimmed;
    final key = '$code|blk|${cacheKey ?? trimmed.hashCode}';
    if (_dynamicCache.containsKey(key)) return _dynamicCache[key]!;
    final out = <String>[];
    for (final line in trimmed.split('\n').take(24)) {
      final tLine = line.trim();
      out.add(tLine.isEmpty ? '' : await translateDynamic(tLine));
    }
    final joined = out.join('\n').trim();
    if (joined.isNotEmpty) {
      if (_dynamicCache.length >= 160) _dynamicCache.remove(_dynamicCache.keys.first);
      _dynamicCache[key] = joined;
      return joined;
    }
    return trimmed;
  }
}
