import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_prefs.dart';
import 'engines/aurex_http.dart';
import 'engines/json_isolate.dart';
import 'native_bridge.dart';
import 'rust_core_ffi.dart';

class BackupScope {
  final bool includeSettings;
  final bool includeBookmarks;
  final bool includeHistory;
  final bool includeTabs;

  const BackupScope({
    this.includeSettings = true,
    this.includeBookmarks = true,
    this.includeHistory = true,
    this.includeTabs = true,
  });

  bool get isEmpty => !includeSettings && !includeBookmarks && !includeHistory && !includeTabs;

  BackupScope copyWith({bool? includeSettings, bool? includeBookmarks, bool? includeHistory, bool? includeTabs}) => BackupScope(
        includeSettings: includeSettings ?? this.includeSettings,
        includeBookmarks: includeBookmarks ?? this.includeBookmarks,
        includeHistory: includeHistory ?? this.includeHistory,
        includeTabs: includeTabs ?? this.includeTabs,
      );
}

class BackupManifest {
  final int schemaVersion;
  final int createdAtMs;
  final int bookmarkCount;
  final int historyCount;
  final int tabCount;
  final bool hasSettings;

  const BackupManifest({this.schemaVersion = 5, required this.createdAtMs, this.bookmarkCount = 0, this.historyCount = 0, this.tabCount = 0, this.hasSettings = false});

  String summaryLine() {
    final parts = <String>[];
    if (hasSettings) parts.add('Settings');
    if (bookmarkCount > 0) parts.add('$bookmarkCount bookmarks');
    if (tabCount > 0) parts.add('$tabCount tabs');
    if (historyCount > 0) parts.add('$historyCount history');
    return parts.isEmpty ? 'Encrypted snapshot' : parts.join(' · ');
  }

  static BackupManifest fromSnapshot(Map<String, dynamic> data) {
    final portable = data['portable'] is Map ? Map<String, dynamic>.from(data['portable'] as Map) : const <String, dynamic>{};
    final bmCount = ((data['bookmarks'] as List?)?.length ?? 0) +
        ((data['privateBookmarks'] as List?)?.length ?? 0) +
        (data['bookmarks'] is List ? 0 : ((portable['bookmarks'] as List?)?.length ?? 0));
    final histCount = (data['history'] as List?)?.length ?? ((portable['history'] as List?)?.length ?? 0);
    final tabCount = (data['openTabs'] as List?)?.length ?? ((portable['tabs'] as List?)?.length ?? 0);
    final hasSettings = data['settings'] is Map || portable['settings'] is Map;
    return BackupManifest(
      schemaVersion: (data['v'] as num?)?.toInt() ?? (data['schemaVersion'] as num?)?.toInt() ?? 5,
      createdAtMs: (data['exportedAt'] as num?)?.toInt() ?? (data['createdAt'] as num?)?.toInt() ?? DateTime.now().millisecondsSinceEpoch,
      bookmarkCount: bmCount,
      historyCount: histCount,
      tabCount: tabCount,
      hasSettings: hasSettings,
    );
  }
}

class RestoreSummary {
  final bool restoredSettings;
  final int bookmarksRestored;
  final int historyRestored;
  final int tabsRestored;

  const RestoreSummary({this.restoredSettings = false, this.bookmarksRestored = 0, this.historyRestored = 0, this.tabsRestored = 0});

  String summaryText() {
    final parts = <String>[];
    if (restoredSettings) parts.add('settings');
    if (bookmarksRestored > 0) parts.add('$bookmarksRestored bookmarks');
    if (tabsRestored > 0) parts.add('$tabsRestored tabs');
    if (historyRestored > 0) parts.add('$historyRestored history');
    return parts.isEmpty ? 'Backup restored' : 'Restored ${parts.join(', ')}';
  }
}

class CloudAccount {
  final bool connected;
  final String name;
  final String email;
  final String photoUrl;
  final int lastBackupMs;
  final int lastBackupSizeBytes;
  final String lastBackupSummary;
  final bool autoBackup;
  final int autoBackupFreq;
  final int lastLocalBackupMs;

  const CloudAccount({
    required this.connected,
    required this.name,
    required this.email,
    required this.photoUrl,
    required this.lastBackupMs,
    this.lastBackupSizeBytes = 0,
    this.lastBackupSummary = '',
    this.autoBackup = false,
    this.autoBackupFreq = 0,
    this.lastLocalBackupMs = 0,
  });

  String initials() {
    final src = name.trim().isNotEmpty ? name.trim() : email.trim();
    if (src.isEmpty) return 'A';
    final words = src.split(RegExp(r'\s+')).where((w) => w.isNotEmpty).toList();
    if (words.length >= 2) return '${words[0][0]}${words[1][0]}'.toUpperCase();
    return src.substring(0, src.length >= 2 ? 2 : 1).toUpperCase();
  }

  static String autoFreqLabel(int freq) => switch (freq) { 1 => 'Weekly', 2 => 'Monthly', _ => 'Daily' };
  static int autoFreqIntervalMs(int freq) => switch (freq) { 1 => 7 * 86400000, 2 => 30 * 86400000, _ => 86400000 };

  static const empty = CloudAccount(connected: false, name: '', email: '', photoUrl: '', lastBackupMs: 0);
}

class CloudBackupService {
  static const int schemaVersion = 5;
  static const String _backupFileName = 'aurex_backup.axb';
  static const String _magic = 'AXB4';
  static const int _currentScopeVer = 2;

  static const _kEmail = 'cb_email';
  static const _kName = 'cb_name';
  static const _kPhoto = 'cb_photo';
  static const _kToken = 'cb_token';
  static const _kTokenExp = 'cb_token_exp';
  static const _kScopeVer = 'cb_scope_ver';
  static const _kFileId = 'cb_appdata_file_id_v2';
  static const _kLegacyFileId = 'cb_file_id';
  static const _kLastMs = 'cb_last_backup_ms';
  static const _kLastSize = 'cb_last_backup_size';
  static const _kLastSummary = 'cb_last_backup_summary';
  static const _kLastHash = 'cb_last_content_hash';
  static const _kAutoBackup = 'cb_auto_backup';
  static const _kAutoFreq = 'cb_auto_freq';
  static const _kLastLocalMs = 'cb_last_local_backup_ms';

  http.Client get _http => AurexHttp.shared;
  bool _opBusy = false;
  // Keep OAuth access tokens in memory only — never persist bearer tokens to SharedPreferences.
  String _memToken = '';
  int _memTokenExp = 0;

  Future<CloudAccount> readAccount() async {
    final sp = await AurexPrefs.get();
    if (sp.containsKey(_kToken) || sp.containsKey(_kTokenExp)) {
      await sp.remove(_kToken);
      await sp.remove(_kTokenExp);
    }
    final email = sp.getString(_kEmail) ?? '';
    return CloudAccount(
      connected: email.isNotEmpty,
      name: sp.getString(_kName) ?? '',
      email: email,
      photoUrl: sp.getString(_kPhoto) ?? '',
      lastBackupMs: sp.getInt(_kLastMs) ?? 0,
      lastBackupSizeBytes: sp.getInt(_kLastSize) ?? 0,
      lastBackupSummary: sp.getString(_kLastSummary) ?? '',
      autoBackup: sp.getBool(_kAutoBackup) ?? false,
      autoBackupFreq: (sp.getInt(_kAutoFreq) ?? 0).clamp(0, 2),
      lastLocalBackupMs: sp.getInt(_kLastLocalMs) ?? 0,
    );
  }

  Future<void> recordLocalBackupSuccess() async =>
      (await AurexPrefs.get()).setInt(_kLastLocalMs, DateTime.now().millisecondsSinceEpoch);

  Future<void> setAutoBackup(bool on) async => (await AurexPrefs.get()).setBool(_kAutoBackup, on);
  Future<void> setAutoBackupFreq(int freq) async => (await AurexPrefs.get()).setInt(_kAutoFreq, freq.clamp(0, 2));

  Future<({bool ok, bool cancelled, String message, CloudAccount account})> signIn() async {
    final res = await NativeBridge.googleSignIn();
    if (res['ok'] != true) {
      final cancelled = res['cancelled'] == true;
      return (
        ok: false,
        cancelled: cancelled,
        message: cancelled ? '' : ((res['error'] as String?) ?? 'Google Sign-In failed'),
        account: await readAccount(),
      );
    }
    final sp = await AurexPrefs.get();
    final email = (res['email'] as String?) ?? '';
    final name = (res['name'] as String?) ?? '';
    final photo = (res['photo'] as String?) ?? '';
    final token = (res['accessToken'] as String?) ?? '';
    await sp.setString(_kEmail, email);
    await sp.setString(_kName, name);
    await sp.setString(_kPhoto, photo);
    _memToken = token;
    _memTokenExp = DateTime.now().millisecondsSinceEpoch + 45 * 60 * 1000;
    await sp.remove(_kToken);
    await sp.remove(_kTokenExp);
    await sp.setInt(_kScopeVer, _currentScopeVer);
    await sp.remove(_kFileId);
    await sp.remove(_kLegacyFileId);
    if ((name.isEmpty || photo.isEmpty) && token.isNotEmpty) await _fetchAndSaveUserInfo(token, sp);
    await syncCloudBackupMeta();
    final freshAcc = await readAccount();
    return (
      ok: true,
      cancelled: false,
      message: 'Signed in as ${freshAcc.name.isNotEmpty ? freshAcc.name : freshAcc.email}',
      account: freshAcc,
    );
  }

  Future<CloudAccount?> refreshProfileIfNeeded() async {
    final acc = await readAccount();
    if (!acc.connected || (acc.name.isNotEmpty && acc.photoUrl.isNotEmpty)) return null;
    final token = await _validToken();
    if (token == null || token.isEmpty) return null;
    final sp = await AurexPrefs.get();
    return (await _fetchAndSaveUserInfo(token, sp)) ? await readAccount() : null;
  }

  Future<bool> _fetchAndSaveUserInfo(String token, SharedPreferences sp) async {
    try {
      final res = await _http.get(Uri.parse('https://www.googleapis.com/oauth2/v2/userinfo'), headers: {'Authorization': 'Bearer $token'}).timeout(const Duration(seconds: 8));
      if (res.statusCode != 200) return false;
      final data = jsonDecode(res.body);
      if (data is! Map) return false;
      final n = ((data['name'] as String?) ?? '').trim();
      final rawPic = ((data['picture'] as String?) ?? '').trim();
      final pic = rawPic.contains('=s96-c') ? rawPic.replaceAll('=s96-c', '=s192-c') : rawPic;
      var changed = false;
      if (n.isNotEmpty && (sp.getString(_kName) ?? '') != n) { await sp.setString(_kName, n); changed = true; }
      if (pic.isNotEmpty && (sp.getString(_kPhoto) ?? '') != pic) { await sp.setString(_kPhoto, pic); changed = true; }
      return changed;
    } catch (_) { return false; }
  }

  Future<void> signOut() async {
    _memToken = '';
    _memTokenExp = 0;
    await NativeBridge.googleSignOut();
    final sp = await AurexPrefs.get();
    for (final k in [_kEmail, _kName, _kPhoto, _kToken, _kTokenExp, _kScopeVer, _kFileId, _kLegacyFileId, _kLastMs, _kLastSize, _kLastSummary, _kLastHash]) {
      await sp.remove(k);
    }
  }

  Future<String?> _validToken({bool forceRefresh = false}) async {
    final sp = await AurexPrefs.get();
    if (sp.containsKey(_kToken) || sp.containsKey(_kTokenExp)) {
      await sp.remove(_kToken);
      await sp.remove(_kTokenExp);
    }
    final scopeOk = (sp.getInt(_kScopeVer) ?? 0) == _currentScopeVer;
    if (!scopeOk) {
      _memToken = '';
      _memTokenExp = 0;
      await sp.remove(_kFileId);
      await sp.remove(_kLegacyFileId);
    }
    if (!forceRefresh && scopeOk) {
      if (_memToken.isNotEmpty && DateTime.now().millisecondsSinceEpoch < _memTokenExp) {
        return _memToken;
      }
    }
    final email = sp.getString(_kEmail) ?? '';
    if (email.isEmpty) return null;
    final fresh = await NativeBridge.googleRefreshToken(email);
    if (fresh != null && fresh.isNotEmpty) {
      _memToken = fresh;
      _memTokenExp = DateTime.now().millisecondsSinceEpoch + 45 * 60 * 1000;
      await sp.setInt(_kScopeVer, _currentScopeVer);
      return fresh;
    }
    return null;
  }

  Future<String> computeContentHash(Map<String, dynamic> snapshot) async {
    final normalized = Map<String, dynamic>.from(snapshot)..remove('exportedAt');
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    return ffi.sha256HexString(jsonEncode(normalized)) ?? '';
  }

  Future<Uint8List> _encryptSnapshot(String jsonText, String email) async {
    final normEmail = email.trim().toLowerCase();
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    final native = await ffi.axb4EncryptJsonAsync(jsonText, flags: 0x01, email: normEmail);
    if (native != null && native.isNotEmpty) return native;
    throw StateError('Native Rust AXB4 encryption unavailable');
  }

  Future<String?> _decryptSnapshot(Uint8List blob, String email) async {
    if (blob.length <= 50) return null;
    final magic = ascii.decode(blob.sublist(0, 4), allowInvalid: true);
    if (magic != _magic) return null;
    final normEmail = email.trim().toLowerCase();
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    return ffi.axb4DecryptJsonAsync(blob, email: normEmail);
  }

  Future<({String? id, int sizeBytes, int modifiedMs, String description, bool authExpired, bool scopeDenied})> _findBackupMeta(String token, {bool bypassCache = false}) async {
    final sp = await AurexPrefs.get();
    if (!bypassCache) {
      final cached = sp.getString(_kFileId);
      if (cached != null && cached.isNotEmpty) {
        return (id: cached, sizeBytes: sp.getInt(_kLastSize) ?? 0, modifiedMs: sp.getInt(_kLastMs) ?? 0, description: sp.getString(_kLastSummary) ?? '', authExpired: false, scopeDenied: false);
      }
    }
    final q = Uri.encodeQueryComponent("name='$_backupFileName' and trashed=false");
    final res = await _http.get(
      Uri.parse('https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&orderBy=modifiedTime%20desc&pageSize=1&fields=files(id,size,modifiedTime,description)'),
      headers: {'Authorization': 'Bearer $token'},
    ).timeout(const Duration(seconds: 12));
    if (res.statusCode == 401) return (id: null, sizeBytes: 0, modifiedMs: 0, description: '', authExpired: true, scopeDenied: false);
    if (res.statusCode == 403) return (id: null, sizeBytes: 0, modifiedMs: 0, description: '', authExpired: false, scopeDenied: true);
    if (res.statusCode != 200) return (id: null, sizeBytes: 0, modifiedMs: 0, description: '', authExpired: false, scopeDenied: false);
    final files = (jsonDecode(res.body)['files'] as List?) ?? const [];
    if (files.isEmpty) return (id: null, sizeBytes: 0, modifiedMs: 0, description: '', authExpired: false, scopeDenied: false);
    final first = files.first as Map;
    final id = (first['id'] as String?) ?? '';
    final size = int.tryParse((first['size'] ?? '').toString()) ?? 0;
    final modMs = DateTime.tryParse((first['modifiedTime'] as String?) ?? '')?.millisecondsSinceEpoch ?? 0;
    final desc = ((first['description'] as String?) ?? '').trim();
    if (id.isNotEmpty) {
      await sp.setString(_kFileId, id);
      if (size > 0) await sp.setInt(_kLastSize, size);
      if (modMs > 0) await sp.setInt(_kLastMs, modMs);
      if (desc.isNotEmpty) await sp.setString(_kLastSummary, desc);
    }
    return (id: id.isEmpty ? null : id, sizeBytes: size, modifiedMs: modMs, description: desc, authExpired: false, scopeDenied: false);
  }

  Future<CloudAccount> syncCloudBackupMeta() async {
    try {
      for (var attempt = 0; attempt < 2; attempt++) {
        final token = await _validToken(forceRefresh: attempt == 1);
        if (token == null) break;
        final meta = await _findBackupMeta(token, bypassCache: true);
        if (meta.authExpired && attempt == 0) continue;
        break;
      }
    } catch (_) {}
    return readAccount();
  }

  Future<({bool ok, String message})> backupNow(Map<String, dynamic> snapshot, {bool skipIfUnchanged = false}) async {
    if (_opBusy) return (ok: false, message: 'Cloud operation already in progress');
    _opBusy = true;
    try {
      final acc = await readAccount();
      if (!acc.connected) return (ok: false, message: 'Sign in with Google first');
      final sp = await AurexPrefs.get();
      final contentHash = await computeContentHash(snapshot);
      if (skipIfUnchanged && sp.getString(_kLastHash) == contentHash && acc.lastBackupMs > 0) {
        return (ok: true, message: 'Cloud backup already up to date');
      }
      final summary = BackupManifest.fromSnapshot(snapshot).summaryLine();
      final encrypted = await _encryptSnapshot(jsonEncode(snapshot), acc.email);
      for (var attempt = 0; attempt < 2; attempt++) {
        final token = await _validToken(forceRefresh: attempt == 1);
        if (token == null) return (ok: false, message: 'Sign out & sign in again to enable hidden Drive backup');
        final found = await _findBackupMeta(token);
        if (found.authExpired && attempt == 0) continue;
        if (found.scopeDenied) return (ok: false, message: 'Sign out & sign in again to grant hidden AppData access');
        var fileId = found.id;
        final boundary = 'aurex_bk_${DateTime.now().millisecondsSinceEpoch}';
        Uint8List bodyFor(Map<String, dynamic> meta) {
          final b = BytesBuilder();
          b.add(utf8.encode('--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n'));
          b.add(utf8.encode(jsonEncode(meta)));
          b.add(utf8.encode('\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n'));
          b.add(encrypted);
          b.add(utf8.encode('\r\n--$boundary--\r\n'));
          return b.toBytes();
        }
        final appProps = {'aurexKind': 'snapshot', 'aurexPlatform': 'flutter_android', 'aurexSchema': '$schemaVersion'};
        http.Response resp;
        if (fileId != null && fileId.isNotEmpty) {
          resp = await _http.patch(
            Uri.parse('https://www.googleapis.com/upload/drive/v3/files/${Uri.encodeComponent(fileId)}?uploadType=multipart&fields=id,size,modifiedTime'),
            headers: {'Authorization': 'Bearer $token', 'Content-Type': 'multipart/related; boundary=$boundary'},
            body: bodyFor({'name': _backupFileName, 'mimeType': 'application/octet-stream', 'description': summary, 'appProperties': appProps}),
          ).timeout(const Duration(seconds: 45));
          if (resp.statusCode == 401 && attempt == 0) continue;
          if (resp.statusCode == 403) return (ok: false, message: 'Sign out & sign in again to grant hidden AppData access');
          if (resp.statusCode == 404) {
            await sp.remove(_kFileId);
            final fresh = await _findBackupMeta(token, bypassCache: true);
            if (fresh.authExpired && attempt == 0) continue;
            if (fresh.id != null && fresh.id!.isNotEmpty) {
              fileId = fresh.id;
              resp = await _http.patch(
                Uri.parse('https://www.googleapis.com/upload/drive/v3/files/${Uri.encodeComponent(fileId!)}?uploadType=multipart&fields=id,size,modifiedTime'),
                headers: {'Authorization': 'Bearer $token', 'Content-Type': 'multipart/related; boundary=$boundary'},
                body: bodyFor({'name': _backupFileName, 'mimeType': 'application/octet-stream', 'description': summary, 'appProperties': appProps}),
              ).timeout(const Duration(seconds: 45));
              if (resp.statusCode == 401 && attempt == 0) continue;
              if (resp.statusCode == 403) return (ok: false, message: 'Sign out & sign in again to grant hidden AppData access');
              if (resp.statusCode == 404) fileId = null;
            } else {
              fileId = null;
            }
          }
        } else { resp = http.Response('', 404); }
        if (fileId == null || fileId.isEmpty) {
          resp = await _http.post(
            Uri.parse('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,size,modifiedTime'),
            headers: {'Authorization': 'Bearer $token', 'Content-Type': 'multipart/related; boundary=$boundary'},
            body: bodyFor({'name': _backupFileName, 'mimeType': 'application/octet-stream', 'description': summary, 'parents': ['appDataFolder'], 'appProperties': appProps}),
          ).timeout(const Duration(seconds: 45));
          if (resp.statusCode == 401 && attempt == 0) continue;
          if (resp.statusCode == 403) return (ok: false, message: 'Sign out & sign in again to grant hidden AppData access');
        }
        if (resp.statusCode >= 200 && resp.statusCode < 300) {
          final id = (jsonDecode(resp.body) as Map)['id'] as String?;
          if (id != null && id.isNotEmpty) await sp.setString(_kFileId, id);
          await sp.setInt(_kLastMs, DateTime.now().millisecondsSinceEpoch);
          await sp.setInt(_kLastSize, encrypted.length);
          await sp.setString(_kLastSummary, summary);
          await sp.setString(_kLastHash, contentHash);
          return (ok: true, message: 'Encrypted .axb backup saved · $summary');
        }
        return (ok: false, message: 'Drive upload failed (HTTP ${resp.statusCode})');
      }
      return (ok: false, message: 'Google session expired · sign in again');
    } on SocketException { return (ok: false, message: 'No internet connection'); }
    on TimeoutException { return (ok: false, message: 'Google Drive request timed out'); }
    catch (_) { return (ok: false, message: 'Backup failed · try again'); }
    finally { _opBusy = false; }
  }

  Future<bool> maybeRunAutoBackup(Map<String, dynamic> Function() buildSnapshot) async {
    final acc = await readAccount();
    if (!acc.connected || !acc.autoBackup || _opBusy) return false;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (acc.lastBackupMs > 0 && (now - acc.lastBackupMs) < CloudAccount.autoFreqIntervalMs(acc.autoBackupFreq)) return false;
    return (await backupNow(buildSnapshot(), skipIfUnchanged: true)).ok;
  }

  Future<({bool ok, Map<String, dynamic>? data, BackupManifest? manifest, String message})> restoreBackup() async {
    if (_opBusy) return (ok: false, data: null, manifest: null, message: 'Cloud operation already in progress');
    _opBusy = true;
    try {
      final acc = await readAccount();
      if (!acc.connected) return (ok: false, data: null, manifest: null, message: 'Sign in with Google first');
      for (var attempt = 0; attempt < 2; attempt++) {
        final token = await _validToken(forceRefresh: attempt == 1);
        if (token == null) return (ok: false, data: null, manifest: null, message: 'Sign out & sign in again to enable hidden Drive backup');
        final found = await _findBackupMeta(token, bypassCache: attempt == 1);
        if (found.authExpired && attempt == 0) continue;
        if (found.scopeDenied) return (ok: false, data: null, manifest: null, message: 'Sign out & sign in again to grant hidden AppData access');
        final fileId = found.id;
        if (fileId == null || fileId.isEmpty) return (ok: false, data: null, manifest: null, message: 'No cloud backup found for ${acc.email}');
        final res = await _http.get(Uri.parse('https://www.googleapis.com/drive/v3/files/${Uri.encodeComponent(fileId)}?alt=media'), headers: {'Authorization': 'Bearer $token'}).timeout(const Duration(seconds: 45));
        if (res.statusCode == 401 && attempt == 0) continue;
        if (res.statusCode == 403) return (ok: false, data: null, manifest: null, message: 'Sign out & sign in again to grant hidden AppData access');
        if (res.statusCode == 404 && attempt == 0) { await (await AurexPrefs.get()).remove(_kFileId); continue; }
        if (res.statusCode < 200 || res.statusCode >= 300) return (ok: false, data: null, manifest: null, message: 'Drive download failed (HTTP ${res.statusCode})');
        final plain = await _decryptSnapshot(res.bodyBytes, acc.email);
        if (plain == null) return (ok: false, data: null, manifest: null, message: 'Could not decrypt backup (wrong account or corrupted)');
        final decoded = await decodeJsonAsync(plain);
        if (decoded is! Map) return (ok: false, data: null, manifest: null, message: 'Backup file format invalid');
        final map = Map<String, dynamic>.from(decoded);
        return (ok: true, data: map, manifest: BackupManifest.fromSnapshot(map), message: 'Backup ready to restore');
      }
      return (ok: false, data: null, manifest: null, message: 'Google session expired · sign in again');
    } on SocketException { return (ok: false, data: null, manifest: null, message: 'No internet connection'); }
    on TimeoutException { return (ok: false, data: null, manifest: null, message: 'Google Drive request timed out'); }
    catch (_) { return (ok: false, data: null, manifest: null, message: 'Restore failed · try again'); }
    finally { _opBusy = false; }
  }

  Future<({bool ok, String message})> deleteCloudBackup() async {
    try {
      final acc = await readAccount();
      if (!acc.connected) return (ok: false, message: 'Not signed in');
      for (var attempt = 0; attempt < 2; attempt++) {
        final token = await _validToken(forceRefresh: attempt == 1);
        if (token == null) return (ok: false, message: 'Google session expired');
        final q = Uri.encodeQueryComponent("name='$_backupFileName' and trashed=false");
        final listRes = await _http.get(
          Uri.parse('https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&pageSize=10&fields=files(id)'),
          headers: {'Authorization': 'Bearer $token'},
        ).timeout(const Duration(seconds: 15));
        if (listRes.statusCode == 401 && attempt == 0) continue;
        if (listRes.statusCode == 403) return (ok: false, message: 'Sign out & sign in again to grant hidden AppData access');
        if (listRes.statusCode != 200) return (ok: false, message: 'Could not list cloud backup (HTTP ${listRes.statusCode})');
        final files = (jsonDecode(listRes.body)['files'] as List?) ?? const [];
        var retryAuth = false;
        for (final f in files.whereType<Map>()) {
          final id = (f['id'] as String?) ?? '';
          if (id.isEmpty) continue;
          final del = await _http.delete(Uri.parse('https://www.googleapis.com/drive/v3/files/${Uri.encodeComponent(id)}'), headers: {'Authorization': 'Bearer $token'}).timeout(const Duration(seconds: 15));
          if (del.statusCode == 401 && attempt == 0) { retryAuth = true; break; }
          if (del.statusCode != 200 && del.statusCode != 204 && del.statusCode != 404) return (ok: false, message: 'Could not delete cloud backup (HTTP ${del.statusCode})');
        }
        if (retryAuth) continue;
        final sp = await AurexPrefs.get();
        for (final k in [_kFileId, _kLegacyFileId, _kLastMs, _kLastSize, _kLastSummary, _kLastHash]) { await sp.remove(k); }
        return (ok: true, message: 'Cloud backup deleted from hidden Drive storage');
      }
      return (ok: false, message: 'Could not delete cloud backup');
    } on SocketException { return (ok: false, message: 'No internet connection'); }
    catch (_) { return (ok: false, message: 'Delete failed'); }
  }

  Future<Uint8List> encryptLocalBackup(Map<String, dynamic> snapshot, {String passphrase = ''}) async {
    final jsonText = jsonEncode(snapshot);
    final cleanPass = passphrase.trim();
    final flags = 0x01 | 0x02 | (cleanPass.isNotEmpty ? 0x04 : 0x00);
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    final native = await ffi.axb4EncryptJsonAsync(jsonText, flags: flags, passphrase: cleanPass);
    if (native != null && native.isNotEmpty) return native;
    throw StateError('Native Rust AXB4 encryption unavailable');
  }

  Future<({bool needsPassphrase, Map<String, dynamic>? data, BackupManifest? manifest})> decryptLocalBackup(
    Uint8List blob, {
    String passphrase = '',
    String email = '',
  }) async {
    if (blob.length <= 50) return (needsPassphrase: false, data: null, manifest: null);
    final magic = ascii.decode(blob.sublist(0, 4), allowInvalid: true);
    if (magic != _magic) {
      return (needsPassphrase: false, data: null, manifest: null);
    }
    final hasPass = (blob[4] & 0x04) != 0;
    final cleanPass = passphrase.trim();
    if (hasPass && cleanPass.isEmpty) return (needsPassphrase: true, data: null, manifest: null);
    final normEmail = email.trim().toLowerCase();
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    final plain = await ffi.axb4DecryptJsonAsync(blob, email: normEmail, passphrase: cleanPass);
    if (plain == null) return (needsPassphrase: hasPass, data: null, manifest: null);
    try {
      final decoded = await decodeJsonAsync(plain);
      if (decoded is! Map) return (needsPassphrase: false, data: null, manifest: null);
      final map = Map<String, dynamic>.from(decoded);
      return (needsPassphrase: false, data: map, manifest: BackupManifest.fromSnapshot(map));
    } catch (_) { return (needsPassphrase: false, data: null, manifest: null); }
  }

  void dispose() {}
}
