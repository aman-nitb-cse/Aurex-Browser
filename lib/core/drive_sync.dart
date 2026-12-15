import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:google_sign_in/google_sign_in.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_crypto.dart';
import 'native_bridge.dart';

/// Aurex Browser Google Drive Single-Slot + HTTP ETag (`304 Not Modified`) Live Sync Client.
/// - Safe on Android, macOS, Windows & Linux (Google Sign-In natively active on Android/macOS/iOS).
/// - Zero startup Credential Manager popup (uses cached token + silent native Play Services refresh).
class BrowserDriveSync {
  static const String webServerClientId =
      '358799232064-u9psm6u3opdb8pck0lue0la8mv9sf1q1.apps.googleusercontent.com';

  static const String folderName = 'Aurex Browser Sync';
  static const String canonicalFileName = 'aurex_browser.axb4';

  static const List<String> _driveScopes = <String>[
    'https://www.googleapis.com/auth/drive.file',
  ];

  static const _kFolderId = 'ab_drive_folder_id';
  static const _kFileId = 'ab_drive_file_id';
  static const _kOwnerEmail = 'ab_drive_owner_email';
  static const _kLastEtag = 'ab_drive_last_etag';
  static const _kAccessToken = 'ab_drive_access_token';
  static const _kTokenExpMs = 'ab_drive_token_exp_ms';

  static const _pollTimeout = Duration(seconds: 7);
  static const _uploadTimeout = Duration(seconds: 14);

  final http.Client _client = http.Client();
  Future<void>? _initFuture;

  GoogleSignInAccount? currentAccount;
  String? _sessionEmail;
  SharedPreferences? _sp;
  Map<String, String>? _cachedHeaders;
  DateTime? _tokenExpiresAt;
  String? _memFolderId;
  String? _memFileId;
  String? _memEtag;
  String? _memOwnerEmail;
  String? _lastUploadedBlobHash;

  static bool get isSignInSupported =>
      !kIsWeb && (Platform.isAndroid || Platform.isIOS || Platform.isMacOS);

  bool get isConnected =>
      currentAccount != null || (_sessionEmail != null && _sessionEmail!.isNotEmpty);

  String? get activeEmail => currentAccount?.email ?? _sessionEmail;

  Future<SharedPreferences> _prefs() async => _sp ??= await SharedPreferences.getInstance();

  Future<void> _ensureInitialized() {
    if (!isSignInSupported) return Future<void>.value();
    return _initFuture ??= GoogleSignIn.instance.initialize(
      serverClientId: webServerClientId,
    );
  }

  Future<void> restoreCachedSession(String email) async {
    final clean = email.trim();
    if (clean.isEmpty) return;
    _sessionEmail = clean;
    final sp = await _prefs();
    final savedToken = sp.getString(_kAccessToken);
    final expMs = sp.getInt(_kTokenExpMs) ?? 0;
    if (savedToken != null &&
        savedToken.isNotEmpty &&
        expMs > DateTime.now().millisecondsSinceEpoch + 60000) {
      _cachedHeaders = <String, String>{'Authorization': 'Bearer $savedToken'};
      _tokenExpiresAt = DateTime.fromMillisecondsSinceEpoch(expMs);
    }
  }

  Future<void> _saveToken(String token) async {
    final exp = DateTime.now().add(const Duration(minutes: 50));
    _cachedHeaders = <String, String>{'Authorization': 'Bearer $token'};
    _tokenExpiresAt = exp;
    final sp = await _prefs();
    unawaited(sp.setString(_kAccessToken, token));
    unawaited(sp.setInt(_kTokenExpMs, exp.millisecondsSinceEpoch));
  }

  Future<GoogleSignInAccount?> signInInteractive() async {
    if (!isSignInSupported) return null;
    await _ensureInitialized();
    try {
      await GoogleSignIn.instance.signOut();
    } catch (_) {}
    try {
      final acc = await GoogleSignIn.instance.authenticate(scopeHint: _driveScopes);
      final auth = await acc.authorizationClient.authorizeScopes(_driveScopes);
      currentAccount = acc;
      _sessionEmail = acc.email;
      if (auth.accessToken.isNotEmpty) {
        await _saveToken(auth.accessToken);
      }
      return currentAccount;
    } catch (_) {
      return null;
    }
  }

  Future<bool> ensureAuthorizedInteractive() async {
    if (!isConnected) return false;
    final silent = await _authHeaders(forceRefresh: false);
    if (silent != null) return true;
    if (!isSignInSupported) return false;

    await _ensureInitialized();
    try {
      var acc = currentAccount;
      if (acc == null) {
        final f = GoogleSignIn.instance.attemptLightweightAuthentication();
        acc = f != null ? await f : null;
        acc ??= await GoogleSignIn.instance.authenticate(scopeHint: _driveScopes);
        currentAccount = acc;
        _sessionEmail = acc.email;
      }
      final existing = await acc.authorizationClient.authorizationForScopes(_driveScopes);
      if (existing != null && existing.accessToken.isNotEmpty) {
        await _saveToken(existing.accessToken);
        return true;
      }
      final granted = await acc.authorizationClient.authorizeScopes(_driveScopes);
      if (granted.accessToken.isNotEmpty) {
        await _saveToken(granted.accessToken);
        return true;
      }
    } catch (_) {}
    return false;
  }

  Future<void> signOut() async {
    if (isSignInSupported) {
      await _ensureInitialized();
      try {
        await GoogleSignIn.instance.signOut();
      } catch (_) {}
    }
    currentAccount = null;
    _sessionEmail = null;
    _cachedHeaders = null;
    _tokenExpiresAt = null;
    _memFolderId = null;
    _memFileId = null;
    _memEtag = null;
    _memOwnerEmail = null;
    _lastUploadedBlobHash = null;
    final sp = await _prefs();
    await sp.remove(_kFolderId);
    await sp.remove(_kFileId);
    await sp.remove(_kOwnerEmail);
    await sp.remove(_kLastEtag);
    await sp.remove(_kAccessToken);
    await sp.remove(_kTokenExpMs);
  }

  Future<Map<String, String>?> _authHeaders({bool forceRefresh = false}) async {
    if (!isConnected) return null;
    final now = DateTime.now();
    if (!forceRefresh &&
        _cachedHeaders != null &&
        _tokenExpiresAt != null &&
        now.isBefore(_tokenExpiresAt!.subtract(const Duration(minutes: 2)))) {
      return _cachedHeaders;
    }
    final nativeTok = await NativeBridge.getSilentDriveToken();
    if (nativeTok != null && nativeTok.isNotEmpty) {
      await _saveToken(nativeTok);
      return _cachedHeaders;
    }
    final acc = currentAccount;
    if (acc != null) {
      try {
        final auth = await acc.authorizationClient.authorizationForScopes(_driveScopes);
        if (auth != null && auth.accessToken.isNotEmpty) {
          await _saveToken(auth.accessToken);
          return _cachedHeaders;
        }
      } catch (_) {}
    }
    return null;
  }

  Future<void> _hydrateMemCache(String emailLc) async {
    if (_memOwnerEmail == emailLc && (_memFileId != null || _memFolderId != null)) return;
    final sp = await _prefs();
    if (sp.getString(_kOwnerEmail)?.toLowerCase() == emailLc) {
      _memOwnerEmail = emailLc;
      _memFolderId = sp.getString(_kFolderId);
      _memFileId = sp.getString(_kFileId);
      _memEtag = sp.getString(_kLastEtag);
    } else {
      _memOwnerEmail = emailLc;
      _memFolderId = null;
      _memFileId = null;
      _memEtag = null;
    }
  }

  Future<String?> _findOrCreateFolderId(Map<String, String> headers, String email) async {
    final emailLc = email.toLowerCase();
    await _hydrateMemCache(emailLc);
    if (_memFolderId != null && _memFolderId!.isNotEmpty) return _memFolderId;

    final sp = await _prefs();
    final q = Uri.encodeQueryComponent(
      "mimeType='application/vnd.google-apps.folder' and name='$folderName' and trashed=false",
    );
    final res = await _client
        .get(
          Uri.parse('https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id)&pageSize=1'),
          headers: headers,
        )
        .timeout(_pollTimeout);
    if (res.statusCode == 200) {
      final files = (jsonDecode(res.body)['files'] as List?) ?? const [];
      if (files.isNotEmpty) {
        final id = files.first['id'] as String;
        _memOwnerEmail = emailLc;
        _memFolderId = id;
        await sp.setString(_kOwnerEmail, email);
        await sp.setString(_kFolderId, id);
        return id;
      }
    }
    final createRes = await _client
        .post(
          Uri.parse('https://www.googleapis.com/drive/v3/files?fields=id'),
          headers: {...headers, 'Content-Type': 'application/json; charset=UTF-8'},
          body: jsonEncode({
            'name': folderName,
            'mimeType': 'application/vnd.google-apps.folder',
          }),
        )
        .timeout(_uploadTimeout);
    if (createRes.statusCode >= 200 && createRes.statusCode < 300) {
      final id = jsonDecode(createRes.body)['id'] as String?;
      if (id != null && id.isNotEmpty) {
        _memOwnerEmail = emailLc;
        _memFolderId = id;
        await sp.setString(_kOwnerEmail, email);
        await sp.setString(_kFolderId, id);
        return id;
      }
    }
    return null;
  }

  Future<String?> _searchRemoteFileId(Map<String, String> headers) async {
    final q = Uri.encodeQueryComponent("name='$canonicalFileName' and trashed=false");
    final res = await _client
        .get(
          Uri.parse(
            'https://www.googleapis.com/drive/v3/files?q=$q&orderBy=modifiedTime%20desc&pageSize=1&fields=files(id)',
          ),
          headers: headers,
        )
        .timeout(_pollTimeout);
    if (res.statusCode != 200) return null;
    final files = (jsonDecode(res.body)['files'] as List?) ?? const [];
    if (files.isEmpty) return null;
    return (files.first as Map<String, dynamic>)['id'] as String?;
  }

  Future<Uint8List?> downloadIfChanged({bool force = false}) async {
    final email = activeEmail;
    var headers = await _authHeaders();
    if (email == null || email.isEmpty || headers == null) return null;

    final emailLc = email.toLowerCase();
    await _hydrateMemCache(emailLc);
    var fileId = _memFileId;
    final lastEtag = _memEtag;

    if (fileId == null || fileId.isEmpty) {
      fileId = await _searchRemoteFileId(headers);
      if (fileId == null || fileId.isEmpty) return null;
      _memOwnerEmail = emailLc;
      _memFileId = fileId;
      final sp = await _prefs();
      await sp.setString(_kOwnerEmail, email);
      await sp.setString(_kFileId, fileId);
    }

    final etagToSend = force ? null : lastEtag;
    final uri = Uri.parse('https://www.googleapis.com/drive/v3/files/${Uri.encodeComponent(fileId)}?alt=media');

    Future<http.Response> fetchOnce(Map<String, String> h) => _client
        .get(
          uri,
          headers: {
            ...h,
            if (etagToSend != null && etagToSend.isNotEmpty) 'If-None-Match': etagToSend,
          },
        )
        .timeout(_pollTimeout);

    var dl = await fetchOnce(headers);
    if (dl.statusCode == 401) {
      headers = await _authHeaders(forceRefresh: true);
      if (headers == null) return null;
      dl = await fetchOnce(headers);
    }
    if (dl.statusCode == 304) return null;
    if (dl.statusCode == 404) {
      _memFileId = null;
      _memEtag = null;
      final sp = await _prefs();
      await sp.remove(_kFileId);
      await sp.remove(_kLastEtag);
      return null;
    }
    if (dl.statusCode < 200 || dl.statusCode >= 300) return null;

    final newEtag = dl.headers['etag'];
    if (newEtag != null && newEtag.isNotEmpty && newEtag != _memEtag) {
      _memEtag = newEtag;
      final sp = await _prefs();
      unawaited(sp.setString(_kLastEtag, newEtag));
    }

    final bytes = dl.bodyBytes;
    if (!force && _lastUploadedBlobHash != null) {
      final h = await AurexCrypto.sha256Hex(bytes);
      if (h == _lastUploadedBlobHash) return null;
    }
    return bytes;
  }

  Future<bool> uploadBlob(Uint8List encryptedBlob) async {
    final email = activeEmail;
    var headers = await _authHeaders();
    if (email == null || email.isEmpty || headers == null) return false;

    final emailLc = email.toLowerCase();
    await _hydrateMemCache(emailLc);
    var fileId = _memFileId;
    if (fileId == null || fileId.isEmpty) {
      fileId = await _searchRemoteFileId(headers);
    }

    Future<http.Response> patchMedia(String id, Map<String, String> h) => _client
        .patch(
          Uri.parse('https://www.googleapis.com/upload/drive/v3/files/${Uri.encodeComponent(id)}?uploadType=media&fields=id'),
          headers: {...h, 'Content-Type': 'application/octet-stream'},
          body: encryptedBlob,
        )
        .timeout(_uploadTimeout);

    http.Response resp;
    if (fileId != null && fileId.isNotEmpty) {
      resp = await patchMedia(fileId, headers);
      if (resp.statusCode == 401) {
        headers = await _authHeaders(forceRefresh: true);
        if (headers == null) return false;
        resp = await patchMedia(fileId, headers);
      }
      if (resp.statusCode == 404) {
        fileId = null;
        _memFileId = null;
      }
    } else {
      resp = http.Response('', 404);
    }

    if (fileId == null || fileId.isEmpty) {
      final folderId = await _findOrCreateFolderId(headers, email);
      if (folderId == null) return false;

      final boundary = 'aurex_browser_${DateTime.now().millisecondsSinceEpoch}';
      final b = BytesBuilder(copy: false);
      b.add(utf8.encode('--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n'));
      b.add(utf8.encode(jsonEncode({
        'name': canonicalFileName,
        'mimeType': 'application/octet-stream',
        'parents': [folderId],
        'appProperties': {'aurexKind': 'browser', 'aurexSchema': '4'},
      })));
      b.add(utf8.encode('\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n'));
      b.add(encryptedBlob);
      b.add(utf8.encode('\r\n--$boundary--\r\n'));
      final bodyBytes = b.toBytes();

      resp = await _client
          .post(
            Uri.parse('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id'),
            headers: {...headers, 'Content-Type': 'multipart/related; boundary=$boundary'},
            body: bodyBytes,
          )
          .timeout(_uploadTimeout);
    }

    if (resp.statusCode >= 200 && resp.statusCode < 300) {
      final o = jsonDecode(resp.body) as Map<String, dynamic>;
      final sp = await _prefs();
      if (o['id'] is String) {
        _memFileId = o['id'] as String;
        unawaited(sp.setString(_kFileId, _memFileId!));
      }
      final etag = resp.headers['etag'];
      if (etag != null && etag.isNotEmpty) {
        _memEtag = etag;
        unawaited(sp.setString(_kLastEtag, etag));
      }
      _memOwnerEmail = emailLc;
      unawaited(sp.setString(_kOwnerEmail, email));
      _lastUploadedBlobHash = await AurexCrypto.sha256Hex(encryptedBlob);
      return true;
    }
    return false;
  }

  Future<bool> deleteCloudBackup() async {
    final headers = await _authHeaders();
    if (headers == null) return false;
    final id = _memFileId ?? await _searchRemoteFileId(headers);
    if (id != null && id.isNotEmpty) {
      final del = await _client
          .delete(
            Uri.parse('https://www.googleapis.com/drive/v3/files/${Uri.encodeComponent(id)}'),
            headers: headers,
          )
          .timeout(_uploadTimeout);
      if (del.statusCode != 200 && del.statusCode != 204 && del.statusCode != 404) {
        return false;
      }
    }
    _memFileId = null;
    _memEtag = null;
    _lastUploadedBlobHash = null;
    final sp = await _prefs();
    await sp.remove(_kFileId);
    await sp.remove(_kLastEtag);
    return true;
  }
}
