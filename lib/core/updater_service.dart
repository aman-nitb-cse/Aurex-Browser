import 'dart:convert';
import 'dart:io';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_prefs.dart';
import 'browser_models.dart';
import 'engines/download_tools_engine.dart';
import 'rust_core_ffi.dart';

enum UpdateCheckStatus { upToDate, available, failed }

class UpdateCheckResult {
  final UpdateCheckStatus status;
  final UpdateInfo? info;
  final String reason;
  const UpdateCheckResult(this.status, {this.info, this.reason = ''});
}

class UpdaterService {
  static const String repo = 'aman-nitb-cse/Aurex-Browser';
  static const String currentVersion = '5.0.0';
  static const int forceBehind = 2;
  static const String releasesApi = 'https://api.github.com/repos/$repo/releases?per_page=30';
  static const String latestReleaseApi = 'https://api.github.com/repos/$repo/releases/latest';

  static const _kCache = 'upd_cache';
  static const _kAuto = 'upd_auto';
  static const _kLast = 'upd_last';
  static const int _autoCheckIntervalMs = 3 * 3600 * 1000;

  static final RegExp _markdownStripRe = RegExp(r'[#*`>]');
  static final RegExp _versionDigitsRe = RegExp(r'\d+');

  static List<int> parseVersion(String v) {
    final clean = v.trim().replaceFirst(RegExp(r'^[vV]'), '').split('-').first;
    return _versionDigitsRe.allMatches(clean).map((m) => int.tryParse(m.group(0) ?? '') ?? 0).toList();
  }

  static int compareVersions(List<int> a, List<int> b) {
    final len = a.length > b.length ? a.length : b.length;
    for (var i = 0; i < len; i++) {
      final x = i < a.length ? a[i] : 0;
      final y = i < b.length ? b[i] : 0;
      if (x != y) return x.compareTo(y);
    }
    return 0;
  }

  static int behindCountOf(List<String> all, String installed) {
    final cur = parseVersion(installed);
    var count = 0;
    for (final v in all) {
      if (compareVersions(parseVersion(v), cur) > 0) count++;
    }
    return count;
  }

  static Future<bool> isAutoCheckEnabled() async => (await AurexPrefs.get()).getBool(_kAuto) ?? true;
  static Future<void> setAutoCheckEnabled(bool on) async => (await AurexPrefs.get()).setBool(_kAuto, on);

  static Future<bool> shouldRunQuietCheck() async {
    final sp = await AurexPrefs.get();
    if (!(sp.getBool(_kAuto) ?? true)) return false;
    return (DateTime.now().millisecondsSinceEpoch - (sp.getInt(_kLast) ?? 0)) >= _autoCheckIntervalMs;
  }

  static Future<UpdateInfo?> cached() async {
    try {
      final sp = await AurexPrefs.get();
      final raw = sp.getString(_kCache);
      if (raw == null || raw.isEmpty) return null;
      final o = jsonDecode(raw);
      if (o is! Map) return null;
      final all = ((o['a'] as List?) ?? const []).map((e) => e.toString()).toList();
      final behind = behindCountOf(all, currentVersion);
      if (behind <= 0) { await sp.remove(_kCache); return null; }
      return UpdateInfo(
        version: (o['v'] as String?) ?? '',
        notes: (o['n'] as String?) ?? '',
        apkUrl: (o['u'] as String?) ?? '',
        sizeBytes: (o['s'] as num?)?.toInt() ?? -1,
        sha256: (o['h'] as String?) ?? '',
        pageUrl: (o['p'] as String?) ?? 'https://github.com/$repo/releases',
        allVersions: all,
        behindCount: behind,
      );
    } catch (_) { return null; }
  }

  static Future<UpdateCheckResult> checkReleases() async {
    try {
      final res = await http.get(
        Uri.parse(releasesApi),
        headers: const {'Accept': 'application/vnd.github+json', 'User-Agent': 'Aurex-Browser/$currentVersion'},
      ).timeout(const Duration(seconds: 10));
      if (res.statusCode != 200) return UpdateCheckResult(UpdateCheckStatus.failed, reason: 'GitHub answered ${res.statusCode}');
      final arr = jsonDecode(res.body);
      if (arr is! List) return const UpdateCheckResult(UpdateCheckStatus.failed, reason: 'Invalid release feed');
      final rels = <({String ver, Map<String, dynamic> obj})>[];
      for (final item in arr) {
        if (item is! Map) continue;
        final m = Map<String, dynamic>.from(item);
        if (m['draft'] == true || m['prerelease'] == true) continue;
        final tag = ((m['tag_name'] as String?) ?? '').trim();
        if (parseVersion(tag).isEmpty) continue;
        rels.add((ver: tag.replaceFirst(RegExp(r'^[vV]'), ''), obj: m));
      }
      rels.sort((a, b) => compareVersions(parseVersion(b.ver), parseVersion(a.ver)));
      final all = rels.map((e) => e.ver).toList();
      final behind = behindCountOf(all, currentVersion);
      final sp = await AurexPrefs.get();
      await sp.setInt(_kLast, DateTime.now().millisecondsSinceEpoch);
      if (behind <= 0 || rels.isEmpty) { await sp.remove(_kCache); return const UpdateCheckResult(UpdateCheckStatus.upToDate); }
      final latest = rels.first;
      Map<String, dynamic>? picked;
      var bestScore = -1;
      for (final a in ((latest.obj['assets'] as List?) ?? const [])) {
        if (a is! Map) continue;
        final name = ((a['name'] as String?) ?? '').toLowerCase();
        if (!name.endsWith('.apk')) continue;
        if (name.contains('armeabi') || name.contains('x86')) continue;
        final score = name == 'aurex_browser.apk'
            ? 100
            : (name.contains('arm64') ? 30 : 10) + (name.contains('aurex') ? 5 : 0);
        if (score > bestScore) { bestScore = score; picked = Map<String, dynamic>.from(a); }
      }
      final rawBody = ((latest.obj['body'] as String?) ?? '').replaceAll(_markdownStripRe, '').trim();
      final rawUrl = ((picked?['browser_download_url'] as String?) ?? '').trim();
      final rawDigest = ((picked?['digest'] as String?) ?? '').replaceFirst('sha256:', '').trim();
      final pageUrl = ((latest.obj['html_url'] as String?) ?? '').trim();
      final info = UpdateInfo(
        version: latest.ver,
        notes: rawBody.length > 700 ? rawBody.substring(0, 700) : rawBody,
        apkUrl: rawUrl.startsWith('https://') ? rawUrl : '',
        sizeBytes: (picked?['size'] as num?)?.toInt() ?? -1,
        sha256: rawDigest.length == 64 ? rawDigest : '',
        pageUrl: pageUrl.isNotEmpty ? pageUrl : 'https://github.com/$repo/releases',
        allVersions: all,
        behindCount: behind,
      );
      await sp.setString(_kCache, jsonEncode(info.toJson()));
      return UpdateCheckResult(UpdateCheckStatus.available, info: info);
    } catch (e) {
      return UpdateCheckResult(UpdateCheckStatus.failed, reason: e.toString());
    }
  }

  static Future<UpdateInfo?> checkLatest() async {
    final res = await checkReleases();
    return res.status == UpdateCheckStatus.available ? res.info : null;
  }

  static Future<bool> verifyApkSha256(String filePath, String expectedHex) async {
    final cleanExp = expectedHex.trim().toLowerCase();
    if (cleanExp.length != 64) return true;
    try {
      final f = File(filePath);
      if (!await f.exists()) return false;
      final ffi = AurexRustCoreFfi.instance;
      if (!ffi.isAvailable) ffi.init();
      String? actual;
      if (ffi.hasDownloaderAcceleration) {
        actual = await ffi.dlFileSha256Async(filePath);
      }
      actual ??= await DownloadTools.computeFileSha256InIsolate(filePath);
      return actual != null && actual.trim().toLowerCase() == cleanExp;
    } catch (_) { return false; }
  }
}
