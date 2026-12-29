import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'bridge_contracts.dart';
import 'rust_core_ffi.dart';

class NativeBridge {
  static const _ch = MethodChannel(AurexBridgeContracts.nativeChannel);
  static final Set<void Function(bool onWifi)> _networkListeners = {};
  static final Set<void Function(Map<String, dynamic> info)> _networkProfileListeners = {};
  static final Set<void Function(bool charging)> _powerListeners = {};
  static final Set<void Function(String event, Map<String, dynamic> data)> _blobListeners = {};

  static void addNetworkStateListener(void Function(bool onWifi) listener) =>
      _networkListeners.add(listener);

  static void removeNetworkStateListener(void Function(bool onWifi) listener) =>
      _networkListeners.remove(listener);

  static void addNetworkProfileListener(void Function(Map<String, dynamic> info) listener) =>
      _networkProfileListeners.add(listener);

  static void removeNetworkProfileListener(void Function(Map<String, dynamic> info) listener) =>
      _networkProfileListeners.remove(listener);

  static void addPowerStateListener(void Function(bool charging) listener) =>
      _powerListeners.add(listener);

  static void removePowerStateListener(void Function(bool charging) listener) =>
      _powerListeners.remove(listener);

  static void addBlobEventListener(void Function(String event, Map<String, dynamic> data) listener) =>
      _blobListeners.add(listener);

  static void removeBlobEventListener(void Function(String event, Map<String, dynamic> data) listener) =>
      _blobListeners.remove(listener);

  static void dispatchBlobEvent(String event, Map<String, dynamic> data) {
    for (final cb in _blobListeners.toList()) {
      cb(event, data);
    }
  }

  static void listenNativeEvents({
    required void Function(String url) onUrl,
    void Function(String url)? onShareDownloadUrl,
    required void Function(Map<String, dynamic> ttsState) onTtsState,
    required void Function(String action) onDownloadNotifAction,
    required void Function(String action) onBgMediaAction,
    required void Function(bool inPip, {bool closed, bool audioMode}) onPipModeChanged,
    void Function(bool entering)? onPipEntering,
    void Function(String action, {bool? playing})? onPipAction,
    required void Function(bool critical) onMemoryPressure,
    required void Function() onOpenMediaHub,
    void Function(Map<String, dynamic> req)? onWebAppPlayRequest,
    required void Function(Map<String, dynamic> state) onAudioPlayerState,
    void Function(Map<String, dynamic> state)? onCentralMediaState,
    void Function(String extId, String text, String bgColor)? onExtensionBadge,
    void Function(Map<String, dynamic> metrics)? onWindowMetricsSettled,
    void Function(bool active)? onNativeFullscreenChanged,
  }) {
    _ch.setMethodCallHandler((call) async {
      final args = call.arguments as Map?;
      if (call.method == 'onOpenExternalUrl') {
        final u = (args?['url'] as String?)?.trim() ?? '';
        if (u.isNotEmpty) onUrl(u);
      } else if (call.method == 'onShareDownloadUrl') {
        final u = (args?['url'] as String?)?.trim() ?? '';
        if (u.isNotEmpty) (onShareDownloadUrl ?? onUrl)(u);
      } else if (call.method == 'onTtsState') {
        if (args != null) onTtsState(Map<String, dynamic>.from(args));
      } else if (call.method == 'onDownloadNotifAction') {
        final act = (args?['action'] as String?) ?? '';
        if (act.isNotEmpty) onDownloadNotifAction(act);
      } else if (call.method == 'onBgMediaAction') {
        final act = (args?['action'] as String?) ?? '';
        if (act.isNotEmpty) onBgMediaAction(act);
      } else if (call.method == 'onPipEntering') {
        onPipEntering?.call((args?['entering'] as bool?) ?? true);
      } else if (call.method == 'onPipAction') {
        final act = (args?['action'] as String?) ?? '';
        if (act.isNotEmpty) onPipAction?.call(act, playing: args?['playing'] as bool?);
      } else if (call.method == 'onPipModeChanged') {
        onPipModeChanged(
          (args?['inPip'] as bool?) ?? false,
          closed: (args?['closed'] as bool?) ?? false,
          audioMode: (args?['audioMode'] as bool?) ?? false,
        );
      } else if (call.method == 'onMemoryPressure') {
        onMemoryPressure((args?['critical'] as bool?) ?? false);
      } else if (call.method == 'onOpenMediaHub') {
        onOpenMediaHub();
      } else if (call.method == 'onWebAppPlayRequest') {
        if (args != null && onWebAppPlayRequest != null) {
          onWebAppPlayRequest(Map<String, dynamic>.from(args));
        }
      } else if (call.method == 'onAudioPlayerState') {
        if (args != null) onAudioPlayerState(Map<String, dynamic>.from(args));
      } else if (call.method == 'onCentralMediaState') {
        if (args != null && onCentralMediaState != null) onCentralMediaState(Map<String, dynamic>.from(args));
      } else if (call.method == 'onExtensionBadge') {
        if (args != null && onExtensionBadge != null) {
          final id = (args['extId'] as String?) ?? '';
          final txt = (args['text'] as String?) ?? '';
          final col = (args['bgColor'] as String?) ?? '';
          if (id.isNotEmpty) onExtensionBadge(id, txt, col);
        }
      } else if (call.method == 'onNetworkStateChanged') {
        final onWifi = (args?['onWifi'] as bool?) ?? false;
        for (final cb in _networkListeners.toList()) {
          cb(onWifi);
        }
        if (args != null && _networkProfileListeners.isNotEmpty) {
          final info = Map<String, dynamic>.from(args);
          for (final cb in _networkProfileListeners.toList()) {
            cb(info);
          }
        }
      } else if (call.method == 'onPowerStateChanged') {
        final charging = (args?['charging'] as bool?) ?? false;
        for (final cb in _powerListeners.toList()) {
          cb(charging);
        }
      } else if (call.method == 'onWindowMetricsSettled') {
        if (args != null) {
          onWindowMetricsSettled?.call(Map<String, dynamic>.from(args));
        }
      } else if (call.method == 'onNativeFullscreenChanged') {
        onNativeFullscreenChanged?.call((args?['active'] as bool?) ?? false);
      }
    });
  }



  static Future<bool> requestMediaPermissions() async {
    try {
      return await _ch.invokeMethod<bool>('requestMediaPermissions') ?? false;
    } catch (_) {
      return false;
    }
  }

  static final Map<String, String?> _thumbResolved = {};
  static final Map<String, Future<String?>> _thumbInFlight = {};

  static String? getCachedMediaThumbSync(String uriOrPath, {bool isVideo = true}) {
    final k = '${isVideo ? 'v' : 'a'}|$uriOrPath';
    return _thumbResolved[k];
  }

  static Future<String?> getMediaThumb(String uriOrPath, {bool isVideo = true}) {
    if (uriOrPath.isEmpty) return Future.value(null);
    final k = '${isVideo ? 'v' : 'a'}|$uriOrPath';
    if (_thumbResolved.containsKey(k)) {
      return Future.value(_thumbResolved[k]);
    }
    final existing = _thumbInFlight[k];
    if (existing != null) return existing;
    final fut = () async {
      try {
        final path = await _ch.invokeMethod<String>('getMediaThumb', {
          'uri': uriOrPath,
          'isVideo': isVideo,
        });
        final valid = (path != null && path.isNotEmpty) ? path : null;
        if (_thumbResolved.length > 300) _thumbResolved.clear();
        _thumbResolved[k] = valid;
        return valid;
      } catch (_) {
        return null;
      } finally {
        _thumbInFlight.remove(k);
      }
    }();
    _thumbInFlight[k] = fut;
    return fut;
  }

  static Future<Map<String, dynamic>> scanLocalMedia({bool force = false}) async {
    try {
      final raw = await _ch.invokeMethod<Map>('scanLocalMedia', {'force': force});
      return raw == null ? const {} : Map<String, dynamic>.from(raw);
    } catch (_) {
      return const {};
    }
  }

  static Future<bool> hasAllFilesAccess() async {
    try {
      return await _ch.invokeMethod<bool>('hasAllFilesAccess') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openAllFilesAccessSettings() async {
    try {
      return await _ch.invokeMethod<bool>('openAllFilesAccessSettings') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> deleteLocalMedia(String uri) async {
    try {
      return await _ch.invokeMethod<bool>('deleteLocalMedia', {'uri': uri}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> shareLocalMedia(String uri, {String mime = '*/*'}) async {
    try {
      return await _ch.invokeMethod<bool>('shareLocalMedia', {'uri': uri, 'mime': mime}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> clearLocalResume({String? key}) async {
    try {
      await _ch.invokeMethod<void>('clearLocalResume', {'key': key});
    } catch (_) {}
  }

  static Future<List<Map<dynamic, dynamic>>> vaultList() async {
    try {
      final raw = await _ch.invokeMethod<List>('vaultList');
      return raw?.whereType<Map>().toList() ?? const [];
    } catch (_) {
      return const [];
    }
  }

  static Future<Map<String, dynamic>> vaultHide({
    required String source,
    required String title,
    required String originalName,
    required String mime,
    required int durationMs,
    required bool isVideo,
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('vaultHide', {
        'source': source,
        'title': title,
        'originalName': originalName,
        'mime': mime,
        'durationMs': durationMs,
        'isVideo': isVideo,
      });
      return raw == null ? {'ok': false, 'error': 'Vault error'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> vaultExport(String id) async {
    try {
      final raw = await _ch.invokeMethod<Map>('vaultExport', {'id': id});
      return raw == null ? {'ok': false, 'error': 'Export failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<bool> vaultDelete(String id) async {
    try {
      return await _ch.invokeMethod<bool>('vaultDelete', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> vaultShare(String id) async {
    try {
      final raw = await _ch.invokeMethod<Map>('vaultShare', {'id': id});
      return raw == null ? {'ok': false, 'error': 'Share failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<void> vaultClearShareCache() async {
    try {
      await _ch.invokeMethod<void>('vaultClearShareCache');
    } catch (_) {}
  }

  static Future<bool> enterBrowserPip() async {
    try {
      return await _ch.invokeMethod<bool>('enterBrowserPip') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> prewarmPlayer({
    required String url,
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool isHls = false,
    bool isDash = false,
    int startPosMs = 0,
  }) async {
    try {
      await _ch.invokeMethod<void>('prewarmPlayer', {
        'url': url,
        'audioUrl': audioUrl,
        'ua': ua,
        'referer': referer,
        'origin': origin,
        'cookie': cookie,
        'isHls': isHls,
        'isDash': isDash,
        'startPosMs': startPosMs,
      });
    } catch (_) {}
  }

  static Future<void> releasePrewarmedPlayer() async {
    try {
      await _ch.invokeMethod<void>('releasePrewarmedPlayer');
    } catch (_) {}
  }

  static Future<void> clearActiveWebView() async {
    try {
      await _ch.invokeMethod<void>('clearActiveWebView');
    } catch (_) {}
  }

  static Future<void> syncMediaPipState({
    required bool playingVideo,
    required bool autoPip,
    required bool bgNotif,
    required String title,
    required String subtitle,
    required bool playing,
    String thumbUrl = '',
    bool? hasNext,
    bool? eligible,
    bool? hasLiveMiniPip,
    bool? inlineWebPlayerActive,
    double? durationSec,
    double? positionSec,
    double? rate,
    int? mediaTabId,
    bool? audioOnly,
    String? pageUrl,
    bool? isPrivate,
  }) async {
    try {
      await _ch.invokeMethod<void>('syncMediaPipState', {
        'playingVideo': playingVideo,
        'autoPip': autoPip,
        'bgNotif': bgNotif,
        'title': title,
        'subtitle': subtitle,
        'playing': playing,
        'thumbUrl': thumbUrl,
        if (hasNext != null) 'hasNext': hasNext,
        if (eligible != null) 'eligible': eligible,
        if (hasLiveMiniPip != null) 'hasLiveMiniPip': hasLiveMiniPip,
        if (inlineWebPlayerActive != null) 'inlineWebPlayerActive': inlineWebPlayerActive,
        if (durationSec != null) 'durationSec': durationSec,
        if (positionSec != null) 'positionSec': positionSec,
        if (rate != null) 'rate': rate,
        if (mediaTabId != null) 'mediaTabId': mediaTabId,
        if (audioOnly != null) 'audioOnly': audioOnly,
        if (pageUrl != null) 'pageUrl': pageUrl,
        if (isPrivate != null) 'isPrivate': isPrivate,
      });
    } catch (_) {}
  }

  static Future<void> centralMediaAction(String action) async {
    try {
      await _ch.invokeMethod<void>('centralMediaAction', {'action': action});
    } catch (_) {}
  }

  static Future<void> centralMediaSeek(int positionMs) async {
    try {
      await _ch.invokeMethod<void>('centralMediaSeek', {'positionMs': positionMs});
    } catch (_) {}
  }

  static Future<Map<String, dynamic>?> centralMediaGetState() async {
    try {
      final raw = await _ch.invokeMethod<Map>('centralMediaGetState');
      return raw == null ? null : Map<String, dynamic>.from(raw);
    } catch (_) {
      return null;
    }
  }

  static Future<bool> exitWithPip() async {
    try {
      return await _ch.invokeMethod<bool>('exitWithPip') ?? false;
    } catch (_) {
      return false;
    }
  }


  static Future<bool> isOnWifi() async {
    try {
      return await _ch.invokeMethod<bool>('isOnWifi') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<bool> isCharging() async {
    try {
      return await _ch.invokeMethod<bool>('isCharging') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<void> updateDownloadNotif({
    required bool active,
    String title = '',
    String detail = '',
    int progress = 0,
    bool indeterminate = false,
    bool paused = false,
    String thumbUrl = '',
    List<Map<String, dynamic>> items = const [],
  }) async {
    try {
      await _ch.invokeMethod<void>('updateDownloadNotif', {
        'active': active,
        'title': title,
        'detail': detail,
        'progress': progress,
        'indeterminate': indeterminate,
        'paused': paused,
        'thumbUrl': thumbUrl,
        'items': items,
      });
    } catch (_) {}
  }

  static Future<void> showDownloadCompleteNotif({
    required int id,
    required String fileName,
    required String filePath,
    required String mime,
    required String sizeLabel,
    String thumbUrl = '',
  }) async {
    try {
      await _ch.invokeMethod<void>('showDownloadCompleteNotif', {
        'id': id,
        'fileName': fileName,
        'filePath': filePath,
        'mime': mime,
        'sizeLabel': sizeLabel,
        'thumbUrl': thumbUrl,
      });
    } catch (_) {}
  }

  static Future<String?> computeSha256(String path) async {
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    final rustHex = await ffi.dlFileSha256Async(path);
    if (rustHex != null && rustHex.isNotEmpty) return rustHex;
    try {
      return await _ch.invokeMethod<String>('computeSha256', {'path': path});
    } catch (_) {
      return null;
    }
  }

  static Future<bool> remuxToMp4(String srcPath, String outPath) async {
    try {
      return await _ch.invokeMethod<bool>('remuxToMp4', {'srcPath': srcPath, 'outPath': outPath}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extractAudioToM4a(String srcPath, String outPath) async {
    try {
      return await _ch.invokeMethod<bool>('extractAudioToM4a', {'srcPath': srcPath, 'outPath': outPath}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> muxVideoAndAudio({
    required String videoPath,
    required String audioPath,
    required String outPath,
    bool exportToPublic = false,
    String displayName = '',
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('muxVideoAndAudio', {
        'videoPath': videoPath,
        'audioPath': audioPath,
        'outPath': outPath,
        'exportToPublic': exportToPublic,
        'displayName': displayName,
      });
      return raw == null ? {'ok': false, 'error': 'Mux failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> exportMediaToGallery({
    required String path,
    required String name,
    required String mime,
    required String kind,
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('exportMediaToGallery', {
        'path': path,
        'name': name,
        'mime': mime,
        'kind': kind,
      });
      return raw == null ? {'ok': false, 'error': 'Export failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> exportFileToDownloads({
    required String path,
    required String name,
    required String mime,
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('exportFileToDownloads', {
        'path': path,
        'name': name,
        'mime': mime,
      });
      return raw == null ? {'ok': false, 'error': 'Export failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<bool> deleteExportedFile(String uriOrPath) async {
    if (uriOrPath.trim().isEmpty) return false;
    try {
      return await _ch.invokeMethod<bool>('deleteExportedFile', {'uri': uriOrPath}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> verifyDeviceAuth({
    String title = 'Unlock Private Tabs',
    String subtitle = 'Confirm your screen lock to continue',
  }) async {
    try {
      return await _ch.invokeMethod<bool>('verifyDeviceAuth', {'title': title, 'subtitle': subtitle}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> ttsStart(String title, String text) async {
    try {
      await _ch.invokeMethod<void>('ttsStart', {'title': title, 'text': text});
    } catch (_) {}
  }

  static Future<void> ttsToggle() async {
    try {
      await _ch.invokeMethod<void>('ttsToggle');
    } catch (_) {}
  }

  static Future<void> ttsSkip(int delta) async {
    try {
      await _ch.invokeMethod<void>('ttsSkip', {'delta': delta});
    } catch (_) {}
  }

  static Future<void> ttsSetSpeed(double speed) async {
    try {
      await _ch.invokeMethod<void>('ttsSetSpeed', {'speed': speed});
    } catch (_) {}
  }

  static Future<void> ttsStop() async {
    try {
      await _ch.invokeMethod<void>('ttsStop');
    } catch (_) {}
  }

  static Future<String?> consumeInitialUrl() async {
    try {
      return await _ch.invokeMethod<String>('consumeInitialUrl');
    } catch (_) {
      return null;
    }
  }

  static Future<String?> consumeInitialShareDownloadUrl() async {
    try {
      return await _ch.invokeMethod<String>('consumeInitialShareDownloadUrl');
    } catch (_) {
      return null;
    }
  }

  static Future<bool> consumeInitialMediaHub() async {
    try {
      return await _ch.invokeMethod<bool>('consumeInitialMediaHub') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> isStandalonePlayer() async {
    try {
      return await _ch.invokeMethod<bool>('isStandalonePlayer') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>?> consumeInitialWebAppPlay() async {
    try {
      final raw = await _ch.invokeMethod<dynamic>('consumeInitialWebAppPlay');
      if (raw is Map) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return null;
  }

  static Future<bool> returnFromStandalonePlayer() async {
    try {
      return await _ch.invokeMethod<bool>('returnFromStandalonePlayer') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openAurexPlayerWindow() async {
    try {
      return await _ch.invokeMethod<bool>('openAurexPlayerWindow') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openUrlInBrowserWindow(String url) async {
    try {
      return await _ch.invokeMethod<bool>('openUrlInBrowserWindow', {'url': url}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> isMediaLauncherEnabled() async {
    try {
      return await _ch.invokeMethod<bool>('isMediaLauncherEnabled') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> setMediaLauncherEnabled(bool enabled) async {
    try {
      return await _ch.invokeMethod<bool>('setMediaLauncherEnabled', {'enabled': enabled}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> pickWallpaperImage() async {
    try {
      final raw = await _ch.invokeMethod<Map>('pickWallpaperImage');
      return raw == null ? {'ok': false, 'error': 'Cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> pickSubtitleFile() async {
    try {
      final raw = await _ch.invokeMethod<Map>('pickSubtitleFile');
      return raw == null ? {'ok': false, 'error': 'Cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<void> clearWallpaperImage() async {
    try {
      await _ch.invokeMethod<void>('clearWallpaperImage');
    } catch (_) {}
  }

  static Future<void> shareText(String text, {String? subject}) async {
    try {
      await _ch.invokeMethod<void>('shareText', {
        'text': text,
        if (subject != null && subject.isNotEmpty) 'subject': subject,
      });
    } catch (_) {}
  }

  static Future<void> openExternalUrl(String url) async {
    try {
      await _ch.invokeMethod<void>('openExternalUrl', {'url': url});
    } catch (_) {}
  }

  static Future<void> openFile(String path, {String mime = '*/*'}) async {
    try {
      await _ch.invokeMethod<void>('openFile', {'path': path, 'mime': mime});
    } catch (_) {}
  }

  static Future<void> shareFile(String path, {String mime = '*/*'}) async {
    try {
      await _ch.invokeMethod<void>('shareFile', {'path': path, 'mime': mime});
    } catch (_) {}
  }

  static Future<bool> installApk(String path) async {
    try {
      return await _ch.invokeMethod<bool>('installApk', {'path': path}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> saveEditedImage({
    required String path,
    required double top,
    required double bottom,
    required List<Map<String, dynamic>> strokes,
    required bool saveToGallery,
    bool asJpg = false,
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('saveEditedImage', {
        'path': path,
        'top': top,
        'bottom': bottom,
        'strokes': strokes,
        'saveToGallery': saveToGallery,
        'asJpg': asJpg,
      });
      return raw == null ? {'ok': false, 'error': 'Save failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }


  static Future<Map<String, dynamic>> exportLocalBackup(Uint8List bytes, String fileName) async {
    try {
      final raw = await _ch.invokeMethod<Map>('exportLocalBackup', {'bytes': bytes, 'fileName': fileName});
      return raw == null ? {'ok': false, 'error': 'Export cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> importLocalBackup() async {
    try {
      final raw = await _ch.invokeMethod<Map>('importLocalBackup');
      return raw == null ? {'ok': false, 'error': 'Import cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }


  static Future<void> crashLogEvent(String level, String tag, String msg) async {
    try {
      await _ch.invokeMethod<void>('crashLogEvent', {'level': level, 'tag': tag, 'msg': msg});
    } catch (_) {}
  }

  static Future<String> crashGetReport() async {
    try {
      return await _ch.invokeMethod<String>('crashGetReport') ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<String> crashGetLast() async {
    try {
      return await _ch.invokeMethod<String>('crashGetLast') ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<void> crashClearLog() async {
    try {
      await _ch.invokeMethod<void>('crashClearLog');
    } catch (_) {}
  }

  static Future<int> getCacheSizeBytes() async {
    try {
      return await _ch.invokeMethod<int>('getCacheSizeBytes') ?? 0;
    } catch (_) {
      return 0;
    }
  }

  static Future<int> getFreeStorageBytes({String? path}) async {
    try {
      return await _ch.invokeMethod<int>('getFreeStorageBytes', {
            if (path != null && path.isNotEmpty) 'path': path,
          }) ??
          -1;
    } catch (_) {
      return -1;
    }
  }

  static Future<int> getStartupElapsedMs() async {
    try {
      return await _ch.invokeMethod<int>('getStartupElapsedMs') ?? 0;
    } catch (_) {
      return 0;
    }
  }

  static Future<void> audioPlayQueue({
    required List<Map<String, dynamic>> tracks,
    int startIndex = 0,
    bool shuffle = false,
    int startPositionMs = 0,
  }) async {
    try {
      await _ch.invokeMethod<void>('audioPlayQueue', {
        'tracks': tracks,
        'startIndex': startIndex,
        'shuffle': shuffle,
        if (startPositionMs > 0) 'startPositionMs': startPositionMs,
      });
    } catch (_) {}
  }

  static Future<void> audioToggle() async {
    try { await _ch.invokeMethod<void>('audioToggle'); } catch (_) {}
  }

  static Future<void> audioNext() async {
    try { await _ch.invokeMethod<void>('audioNext'); } catch (_) {}
  }

  static Future<void> audioPrevious() async {
    try { await _ch.invokeMethod<void>('audioPrevious'); } catch (_) {}
  }

  static Future<void> audioSeekTo(int positionMs) async {
    try { await _ch.invokeMethod<void>('audioSeekTo', {'positionMs': positionMs}); } catch (_) {}
  }

  static Future<void> audioJumpTo(int index) async {
    try { await _ch.invokeMethod<void>('audioJumpTo', {'index': index}); } catch (_) {}
  }

  static Future<void> audioRemoveAt(int index) async {
    try { await _ch.invokeMethod<void>('audioRemoveAt', {'index': index}); } catch (_) {}
  }

  static Future<void> audioToggleShuffle() async {
    try { await _ch.invokeMethod<void>('audioToggleShuffle'); } catch (_) {}
  }

  static Future<void> audioCycleRepeat() async {
    try { await _ch.invokeMethod<void>('audioCycleRepeat'); } catch (_) {}
  }

  static Future<void> audioSetSpeed(double speed) async {
    try { await _ch.invokeMethod<void>('audioSetSpeed', {'speed': speed}); } catch (_) {}
  }

  static Future<void> audioSetSleepTimer({int minutes = 0, bool endOfTrack = false}) async {
    try { await _ch.invokeMethod<void>('audioSetSleepTimer', {'minutes': minutes, 'endOfTrack': endOfTrack}); } catch (_) {}
  }

  static Future<void> audioSetEqPreset(int preset) async {
    try { await _ch.invokeMethod<void>('audioSetEqPreset', {'preset': preset}); } catch (_) {}
  }

  static Future<void> audioStop() async {
    try { await _ch.invokeMethod<void>('audioStop'); } catch (_) {}
  }

  static Future<void> configureDoh(int id, String custom) async {
    try {
      await _ch.invokeMethod<void>('configureDoh', {'id': id, 'custom': custom});
    } catch (_) {}
  }

  static Future<Map<String, dynamic>> testDoh(int id, String custom) async {
    try {
      final raw = await _ch.invokeMethod<Map>('testDoh', {'id': id, 'custom': custom});
      return raw == null ? {'ok': false, 'detail': 'Test failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'detail': e.toString()};
    }
  }

  static Future<void> setCustomFilterRules(
    List<String> domains,
    List<String> keywords, {
    List<String> cosmetic = const [],
  }) async {
    try {
      await _ch.invokeMethod<void>('setCustomFilterRules', {
        'domains': domains,
        'keywords': keywords,
        'cosmetic': cosmetic,
      });
    } catch (_) {}
  }

  static Future<Map<String, dynamic>> getFilterListsStatus() async {
    try {
      final raw = await _ch.invokeMethod<dynamic>('getFilterListsStatus');
      if (raw is Map) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return const {};
  }

  static Future<Map<String, dynamic>> toggleBuiltinFilterList(
    String id,
    bool enabled,
  ) async {
    try {
      final raw = await _ch.invokeMethod<dynamic>('toggleBuiltinFilterList', {
        'id': id,
        'enabled': enabled,
      });
      if (raw is Map) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return const {};
  }

  static Future<Map<String, dynamic>> setFilterUpdateInterval(int days) async {
    try {
      final raw = await _ch.invokeMethod<dynamic>('setFilterUpdateInterval', {
        'days': days,
      });
      if (raw is Map) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return const {};
  }

  static Future<Map<String, dynamic>> refreshNativeFilterLists({
    bool force = true,
  }) async {
    try {
      final raw = await _ch.invokeMethod<dynamic>('refreshNativeFilterLists', {
        'force': force,
      });
      if (raw is Map) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return const {};
  }

  static Future<bool> copyImageToClipboard({
    required String url,
    String referer = '',
    bool incognito = false,
  }) async {
    try {
      return await _ch.invokeMethod<bool>('copyImageToClipboard', {
            'url': url,
            'referer': referer,
            'incognito': incognito,
          }) ??
          false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> pruneStaleTempCache() async {
    try {
      await _ch.invokeMethod<void>('pruneStaleTempCache');
    } catch (_) {}
  }

  static Future<void> setWindowSecure(bool secure) async {
    try {
      await _ch.invokeMethod<void>('setWindowSecure', {'secure': secure});
    } catch (_) {}
  }

  static Future<void> setKeepScreenOn(bool on) async {
    try {
      await _ch.invokeMethod<void>('setKeepScreenOn', {'on': on});
    } catch (_) {}
  }

  static Future<double> getWindowBrightness() async {
    try {
      final v = await _ch.invokeMethod<num>('getWindowBrightness');
      return (v?.toDouble() ?? 0.5).clamp(0.02, 1.0);
    } catch (_) {
      return 0.5;
    }
  }

  static Future<void> setWindowBrightness(double value) async {
    try {
      await _ch.invokeMethod<void>('setWindowBrightness', {'value': value});
    } catch (_) {}
  }

  static Future<double> getMediaVolume() async {
    try {
      final v = await _ch.invokeMethod<num>('getMediaVolume');
      return (v?.toDouble() ?? 0.5).clamp(0.0, 1.0);
    } catch (_) {
      return 0.5;
    }
  }

  static Future<void> setMediaVolume(double value) async {
    try {
      await _ch.invokeMethod<void>('setMediaVolume', {'value': value.clamp(0.0, 1.0)});
    } catch (_) {}
  }

  static Future<void> clearPrivateWebViewData() async {
    try {
      await _ch.invokeMethod<void>('clearPrivateWebViewData');
    } catch (_) {}
  }

  static Future<bool> exitWebFullscreenIfActive() async {
    try {
      return await _ch.invokeMethod<bool>('exitWebFullscreenIfActive') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> setImmersiveSystemBars(bool immersive) async {
    try {
      await _ch.invokeMethod<bool>('setImmersiveSystemBars', {'immersive': immersive});
    } catch (_) {}
  }

  static Future<void> setPlayerOrientationPolicy(bool allowLandscape) async {
    try {
      await _ch.invokeMethod<bool>('setPlayerOrientationPolicy', {'allowLandscape': allowLandscape});
    } catch (_) {}
  }

  static Future<bool> ensureNotificationPermission() async {
    try {
      return await _ch.invokeMethod<bool>('ensureNotificationPermission') ?? true;
    } catch (_) {
      return true;
    }
  }


  static Future<bool> addHomeShortcut(
    String url,
    String title, {
    bool standalone = true,
    Uint8List? iconBytes,
  }) async {
    try {
      return await _ch.invokeMethod<bool>('addHomeShortcut', {
            'url': url,
            'title': title,
            'standalone': standalone,
            if (iconBytes != null && iconBytes.isNotEmpty) 'iconBytes': iconBytes,
          }) ??
          false;
    } catch (_) {
      return false;
    }
  }

  static Future<List<Map<String, dynamic>>> getInstalledWebApps() async {
    try {
      final raw = await _ch.invokeMethod<List<dynamic>>('getInstalledWebApps');
      if (raw == null) return const [];
      return raw.whereType<Map>().map((m) => Map<String, dynamic>.from(m)).toList();
    } catch (_) {
      return const [];
    }
  }

  static Future<bool> updateInstalledWebApp(String id, Map<String, dynamic> patch) async {
    try {
      return await _ch.invokeMethod<bool>('updateInstalledWebApp', {'id': id, ...patch}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> deleteInstalledWebApp(String id) async {
    try {
      return await _ch.invokeMethod<bool>('deleteInstalledWebApp', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> launchInstalledWebApp(String id, {String? url}) async {
    try {
      return await _ch.invokeMethod<bool>('launchInstalledWebApp', {
            'id': id,
            if (url != null && url.isNotEmpty) 'url': url,
          }) ??
          false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> pickWebAppIcon(String id) async {
    try {
      final res = await _ch.invokeMethod<Map<dynamic, dynamic>>('pickWebAppIcon', {'id': id});
      return res != null ? Map<String, dynamic>.from(res) : const {'ok': false};
    } catch (_) {
      return const {'ok': false};
    }
  }

  static Future<bool> isDefaultBrowser() async {
    try {
      return await _ch.invokeMethod<bool>('isDefaultBrowser') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openDefaultBrowserSettings() async {
    try {
      return await _ch.invokeMethod<bool>('openDefaultBrowserSettings') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> clearCookiesAndCache({required bool cookies, required bool cache}) async {
    try {
      await _ch.invokeMethod<void>('clearCookiesAndCache', {'cookies': cookies, 'cache': cache});
    } catch (_) {}
  }

  static Future<void> clearCookiesForHost(String host) async {
    try {
      await _ch.invokeMethod<void>('clearCookiesForHost', {'host': host});
    } catch (_) {}
  }

  static Future<String> getCookies(String url, {bool incognito = false}) async {
    if (incognito || !url.startsWith('http')) return '';
    try {
      return (await _ch.invokeMethod<String>('getCookies', {'url': url, 'incognito': incognito})) ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<Map<String, dynamic>> googleSignIn() async {
    try {
      final raw = await _ch.invokeMethod<Map>('googleSignIn');
      return raw == null ? {'ok': false, 'error': 'Cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<String?> googleRefreshToken(String email) async {
    try {
      return await _ch.invokeMethod<String>('googleRefreshToken', {'email': email});
    } catch (_) {
      return null;
    }
  }

  static Future<void> googleSignOut() async {
    try {
      await _ch.invokeMethod<void>('googleSignOut');
    } catch (_) {}
  }

  static Future<void> fireHaptic(String kind) async {
    try {
      await _ch.invokeMethod<void>('fireHaptic', {'kind': kind});
    } catch (_) {}
  }

  static Future<void> setHapticConfig({required bool enabled, required int intensity}) async {
    try {
      await _ch.invokeMethod<void>('setHapticConfig', {'enabled': enabled, 'intensity': intensity});
    } catch (_) {}
  }

  static Future<void> setReducedMotion(bool enabled) async {
    try {
      await _ch.invokeMethod<void>('setReducedMotion', {'enabled': enabled});
    } catch (_) {}
  }

  static Future<void> reportFullyDrawn() async {
    try {
      await _ch.invokeMethod<void>('reportFullyDrawn');
    } catch (_) {}
  }

  static Future<Map<String, dynamic>> getDeviceTelemetry() async {
    try {
      final raw = await _ch.invokeMethod<Map>('getDeviceTelemetry');
      return raw == null ? const {} : Map<String, dynamic>.from(raw);
    } catch (_) {
      return const {};
    }
  }

  static Future<Map<String, dynamic>> getHardwareDecoderCaps() async {
    try {
      final raw = await _ch.invokeMethod<Map>('getHardwareDecoderCaps');
      return raw == null ? const {} : Map<String, dynamic>.from(raw);
    } catch (_) {
      return const {};
    }
  }

  static Future<void> setDynamicIsland(bool enabled) async {
    try {
      await _ch.invokeMethod<void>('setDynamicIsland', {'enabled': enabled});
    } catch (_) {}
  }

  static Future<Map<String, dynamic>> getNotifIslandStatus() async {
    try {
      final raw = await _ch.invokeMethod<Map>('getNotifIslandStatus');
      return raw == null ? const {} : Map<String, dynamic>.from(raw);
    } catch (_) {
      return const {};
    }
  }

  static Future<void> openLiveUpdatesSettings() async {
    try {
      await _ch.invokeMethod<void>('openLiveUpdatesSettings');
    } catch (_) {}
  }

  static Future<bool> openDownloadsFolder() async {
    try {
      return await _ch.invokeMethod<bool>('openDownloadsFolder') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> rescuePageStreams(
    String url, {
    int timeoutMs = 7500,
    bool isYouTube = false,
  }) async {
    try {
      final raw = await _ch.invokeMethod<Map>('rescuePageStreams', {
        'url': url,
        'timeoutMs': timeoutMs,
        'isYouTube': isYouTube,
      }).timeout(Duration(milliseconds: timeoutMs + 2500));
      return raw == null ? const {} : Map<String, dynamic>.from(raw);
    } catch (_) {
      return const {};
    }
  }

  static Future<List<Map<String, dynamic>>> extList() async {
    try {
      final raw = await _ch.invokeMethod<List>('extList');
      if (raw == null) return const [];
      return raw.whereType<Map>().map((m) => Map<String, dynamic>.from(m)).toList();
    } catch (_) {
      return const [];
    }
  }

  static Future<bool> extToggle(String id, bool enabled) async {
    try {
      return await _ch.invokeMethod<bool>('extToggle', {'id': id, 'enabled': enabled}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extSetPinned(String id, bool pinned) async {
    try {
      return await _ch.invokeMethod<bool>('extSetPinned', {'id': id, 'pinned': pinned}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extSetSitePaused(String id, String host, bool paused) async {
    try {
      return await _ch.invokeMethod<bool>('extSetSitePaused', {'id': id, 'host': host, 'paused': paused}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extRemove(String id) async {
    try {
      return await _ch.invokeMethod<bool>('extRemove', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<String> extBuildManualRunScript(String id) async {
    try {
      return await _ch.invokeMethod<String>('extBuildManualRunScript', {'id': id}) ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<Map<String, dynamic>> extInstallFromStore(String input) async {
    try {
      final raw = await _ch.invokeMethod<Map>('extInstallFromStore', {'input': input});
      return raw == null ? {'ok': false, 'error': 'Install failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> extInstallFromCrxUrl(String url, {String suggestedName = ''}) async {
    try {
      final raw = await _ch.invokeMethod<Map>('extInstallFromCrxUrl', {
        'url': url,
        'suggestedName': suggestedName,
      });
      return raw == null ? {'ok': false, 'error': 'Install failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> extUpdateAll() async {
    try {
      final raw = await _ch.invokeMethod<Map>('extUpdateAll');
      return raw == null ? {'ok': false, 'error': 'Update failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<bool> extReloadBackground(String id) async {
    try {
      return await _ch.invokeMethod<bool>('extReloadBackground', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extClearStorage(String id) async {
    try {
      return await _ch.invokeMethod<bool>('extClearStorage', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<Map<String, dynamic>> extUpdateOne(String id) async {
    try {
      final raw = await _ch.invokeMethod<Map>('extUpdateOne', {'id': id});
      return raw == null ? {'ok': false, 'error': 'Update failed'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<bool> extReorder(List<String> orderedIds) async {
    try {
      return await _ch.invokeMethod<bool>('extReorder', {'orderedIds': orderedIds}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<List<Map<String, dynamic>>> extGetLogs(String id) async {
    try {
      final raw = await _ch.invokeMethod<List>('extGetLogs', {'id': id});
      if (raw == null) return const [];
      return raw.whereType<Map>().map((m) => Map<String, dynamic>.from(m)).toList();
    } catch (_) {
      return const [];
    }
  }

  static Future<bool> extClearLogs(String id) async {
    try {
      return await _ch.invokeMethod<bool>('extClearLogs', {'id': id}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<List<Map<String, dynamic>>> extListContextMenus({String context = 'all'}) async {
    try {
      final raw = await _ch.invokeMethod<List>('extListContextMenus', {'context': context});
      if (raw == null) return const [];
      return raw.whereType<Map>().map((m) => Map<String, dynamic>.from(m)).toList();
    } catch (_) {
      return const [];
    }
  }

  static Future<bool> extTriggerContextMenu({
    required String extId,
    required String menuId,
    String linkUrl = '',
    String srcUrl = '',
    String pageUrl = '',
    String selectionText = '',
  }) async {
    try {
      return await _ch.invokeMethod<bool>('extTriggerContextMenu', {
            'extId': extId,
            'menuId': menuId,
            'linkUrl': linkUrl,
            'srcUrl': srcUrl,
            'pageUrl': pageUrl,
            'selectionText': selectionText,
          }) ??
          false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> extSetAllowInIncognito(String id, bool allow) async {
    try {
      return await _ch.invokeMethod<bool>('extSetAllowInIncognito', {'id': id, 'allow': allow}) ?? false;
    } catch (_) {
      return false;
    }
  }


  static Future<Map<String, dynamic>> extPickAndInstallFile() async {
    try {
      final raw = await _ch.invokeMethod<Map>('extPickAndInstallFile');
      return raw == null ? {'ok': false, 'error': 'Cancelled'} : Map<String, dynamic>.from(raw);
    } catch (e) {
      return {'ok': false, 'error': e.toString()};
    }
  }

  static Future<Map<String, dynamic>> getRustCoreStatus() async {
    if (!kIsWeb && (Platform.isMacOS || Platform.isWindows || Platform.isLinux)) {
      final ffi = AurexRustCoreFfi.instance;
      ffi.init();
      return {
        'available': ffi.isAvailable,
        'version': ffi.version(),
        'platform': '${Platform.operatingSystem}-ffi',
      };
    }
    try {
      final raw = await _ch.invokeMethod<Map>('getRustCoreStatus');
      if (raw != null) return Map<String, dynamic>.from(raw);
    } catch (_) {}
    return const {
      'available': false,
      'version': 'dart-fallback',
      'platform': 'unknown',
    };
  }

  static Future<void> syncDistractionCss(String host, bool incognito, String css) async {
    try {
      await _ch.invokeMethod<void>('syncDistractionCss', {
        'host': host,
        'incognito': incognito,
        'css': css,
      });
    } catch (_) {}
  }

  static Future<void> syncAllDistractionCss(Map<String, String> map) async {
    try {
      await _ch.invokeMethod<void>('syncAllDistractionCss', {'map': map});
    } catch (_) {}
  }

  static Future<void> clearDistractionCss({bool incognitoOnly = false}) async {
    try {
      await _ch.invokeMethod<void>('clearDistractionCss', {'incognitoOnly': incognitoOnly});
    } catch (_) {}
  }

  static Future<void> exitApp() async {
    try {
      await _ch.invokeMethod<void>('exitApp');
    } catch (_) {}
  }
}

class AurexWebViewController {
  final int viewId;
  late final MethodChannel _ch;

  AurexWebViewController(
    this.viewId, {
    required void Function(String url, bool canBack, bool canForward) onPageStarted,
    required void Function(String url, String title, bool canBack, bool canForward) onPageFinished,
    required void Function(double progress) onProgress,
    required void Function(String title) onTitleChanged,
    required void Function(int count, String category, String domain, List<Map<String, dynamic>> events) onBlockedCount,
    required void Function(int current, int total) onFindMatches,
    required void Function(String url, String kind, int sizeBytes, String referer, String origin, String ua, String cookie, String inlinePlaylist) onStreamDetected,
    required void Function(String url, String ua, String disposition, String mime, int size) onDownloadRequested,
    required void Function(String url) onNewTabRequested,
    required void Function(bool visible) onToolbarVisibility,
    void Function()? onScrollIdle,
    required void Function(double progress, bool armed, bool triggered) onPullRefresh,
    required void Function(String url, String imageUrl, String title) onLongPressContext,
    required void Function(String host, String url, String kind) onPopupBlocked,
    required void Function(String host, String url, String reason) onSslError,
    required void Function(String kind, String title, String message, String defaultValue) onJsDialog,
    required void Function(String host, List<String> kinds) onSitePermissionRequest,
    required void Function(bool playing, bool hasVideo, double currentTime, double duration, double rate, String title, bool userInitiated, String artist, String artworkUrl) onMediaState,
    required void Function(String url) onSubtitleDetected,
    void Function(String url, String iconUrl)? onPageIconDetected,
    required void Function(int pages, int maxPages, double coverage) onShotProgress,
    required void Function(Map<String, dynamic> result) onShotDone,
    void Function(bool manual)? onShotModeChanged,
    required void Function(bool crashed) onRendererRecovered,
    required void Function(String url, int code, String description) onPageError,
    required void Function(String url, String title, bool canBack, bool canForward) onUrlChanged,
    void Function(bool fromCustomView)? onFullscreenPlayerRequested,
    void Function(Map<String, dynamic> data)? onSponsorSkip,
    void Function(int state, int width, int height, bool audible, double durationSec)? onPipVideoState,
    void Function(int state)? onPipAudioState,
    void Function(String extId, String title, String iconUrl)? onWebStoreInstallRequest,
    void Function(String extId, String title)? onWebStoreRemoveRequest,
    void Function(String url, String filename, String mime)? onCrxDownloadDetected,
    void Function(bool canUp, bool canDn)? onDistractionSelect,
    void Function()? onDistractionClear,
    void Function(String selector, String label, bool isModal)? onDistractionHide,
  }) {
    _ch = MethodChannel(AurexBridgeContracts.webViewChannel(viewId));
    _ch.setMethodCallHandler((call) async {
      final m = (call.arguments as Map?) ?? const {};
      switch (call.method) {
        case 'onPageStarted':
          onPageStarted(
            (m['url'] as String?) ?? '',
            (m['canGoBack'] as bool?) ?? false,
            (m['canGoForward'] as bool?) ?? false,
          );
          break;
        case 'onPageFinished':
          onPageFinished(
            (m['url'] as String?) ?? '',
            (m['title'] as String?) ?? '',
            (m['canGoBack'] as bool?) ?? false,
            (m['canGoForward'] as bool?) ?? false,
          );
          break;
        case 'onProgress':
          onProgress((m['progress'] as num?)?.toDouble() ?? 1.0);
          break;
        case 'onTitleChanged':
          onTitleChanged((m['title'] as String?) ?? '');
          break;
        case 'onBlockedCount':
          final rawEvents = m['events'];
          final events = <Map<String, dynamic>>[];
          if (rawEvents is List) {
            for (final item in rawEvents) {
              if (item is Map) {
                events.add(Map<String, dynamic>.from(item));
              }
            }
          }
          onBlockedCount(
            (m['count'] as num?)?.toInt() ?? 0,
            (m['category'] as String?) ?? 'ad',
            (m['domain'] as String?) ?? '',
            events,
          );
          break;
        case 'onFindMatches':
          onFindMatches(
            (m['current'] as num?)?.toInt() ?? 0,
            (m['total'] as num?)?.toInt() ?? 0,
          );
          break;
        case 'onStreamDetected':
          onStreamDetected(
            (m['url'] as String?) ?? '',
            (m['kind'] as String?) ?? 'MP4',
            (m['sizeBytes'] as num?)?.toInt() ?? -1,
            (m['referer'] as String?) ?? '',
            (m['origin'] as String?) ?? '',
            (m['ua'] as String?) ?? '',
            (m['cookie'] as String?) ?? '',
            (m['inlinePlaylist'] as String?) ?? '',
          );
          break;
        case 'onDownloadRequested':
          onDownloadRequested(
            (m['url'] as String?) ?? '',
            (m['ua'] as String?) ?? '',
            (m['disposition'] as String?) ?? '',
            (m['mime'] as String?) ?? '',
            (m['size'] as num?)?.toInt() ?? -1,
          );
          break;
        case 'onNewTabRequested':
          final u = (m['url'] as String?) ?? '';
          if (u.isNotEmpty) onNewTabRequested(u);
          break;
        case 'onToolbarVisibility':
          onToolbarVisibility((m['visible'] as bool?) ?? true);
          break;
        case 'onScrollIdle':
          onScrollIdle?.call();
          break;
        case 'onPullRefresh':
          onPullRefresh(
            (m['progress'] as num?)?.toDouble() ?? 0.0,
            (m['armed'] as bool?) ?? false,
            (m['triggered'] as bool?) ?? false,
          );
          break;
        case 'onLongPressContext':
          onLongPressContext(
            (m['url'] as String?) ?? '',
            (m['imageUrl'] as String?) ?? '',
            (m['title'] as String?) ?? '',
          );
          break;
        case 'onPopupBlocked':
          onPopupBlocked(
            (m['host'] as String?) ?? '',
            (m['url'] as String?) ?? '',
            (m['kind'] as String?) ?? '',
          );
          break;
        case 'onSslError':
          onSslError(
            (m['host'] as String?) ?? '',
            (m['url'] as String?) ?? '',
            (m['reason'] as String?) ?? '',
          );
          break;
        case 'onJsDialog':
          onJsDialog(
            (m['kind'] as String?) ?? 'alert',
            (m['title'] as String?) ?? 'Alert',
            (m['message'] as String?) ?? '',
            (m['defaultValue'] as String?) ?? '',
          );
          break;
        case 'onSitePermissionRequest':
          final rawKinds = (m['kinds'] as List?) ?? const [];
          onSitePermissionRequest(
            (m['host'] as String?) ?? '',
            rawKinds.map((e) => e.toString()).toList(),
          );
          break;
        case 'onMediaState':
          onMediaState(
            (m['playing'] as bool?) ?? false,
            (m['hasVideo'] as bool?) ?? false,
            (m['currentTime'] as num?)?.toDouble() ?? 0.0,
            (m['duration'] as num?)?.toDouble() ?? 0.0,
            (m['rate'] as num?)?.toDouble() ?? 1.0,
            (m['title'] as String?) ?? '',
            (m['userInitiated'] as bool?) ?? false,
            (m['artist'] as String?) ?? '',
            (m['artworkUrl'] as String?) ?? '',
          );
          break;
        case 'onSubtitleDetected':
          final su = (m['url'] as String?) ?? '';
          if (su.isNotEmpty) onSubtitleDetected(su);
          break;
        case 'onPageIconDetected':
          final pu = (m['url'] as String?) ?? '';
          final iu = (m['iconUrl'] as String?) ?? '';
          if (pu.isNotEmpty && iu.isNotEmpty) onPageIconDetected?.call(pu, iu);
          break;
        case 'onShotProgress':
          onShotProgress(
            (m['pages'] as num?)?.toInt() ?? 0,
            (m['maxPages'] as num?)?.toInt() ?? 35,
            (m['coverage'] as num?)?.toDouble() ?? 0.0,
          );
          break;
        case 'onShotModeChanged':
          onShotModeChanged?.call(m['manual'] == true);
          break;
        case 'onShotDone':
          onShotDone(Map<String, dynamic>.from(m));
          break;
        case 'onRendererRecovered':
          onRendererRecovered((m['crashed'] as bool?) ?? true);
          break;
        case 'onPageError':
          onPageError(
            (m['url'] as String?) ?? '',
            (m['code'] as num?)?.toInt() ?? -1,
            (m['description'] as String?) ?? 'Connection failed',
          );
          break;
        case 'onUrlChanged':
          onUrlChanged(
            (m['url'] as String?) ?? '',
            (m['title'] as String?) ?? '',
            (m['canGoBack'] as bool?) ?? false,
            (m['canGoForward'] as bool?) ?? false,
          );
          break;
        case 'onFullscreenPlayerRequested':
          onFullscreenPlayerRequested?.call((m['fromCustomView'] as bool?) ?? false);
          break;
        case 'onSponsorSkip':
          onSponsorSkip?.call(Map<String, dynamic>.from(m));
          break;
        case 'onPipVideoState':
          onPipVideoState?.call(
            (m['state'] as num?)?.toInt() ?? 0,
            (m['width'] as num?)?.toInt() ?? 0,
            (m['height'] as num?)?.toInt() ?? 0,
            (m['audible'] as bool?) ?? true,
            (m['duration'] as num?)?.toDouble() ?? 0.0,
          );
          break;
        case 'onPipAudioState':
          onPipAudioState?.call((m['state'] as num?)?.toInt() ?? 0);
          break;
        case 'onWebStoreInstallRequest':
          onWebStoreInstallRequest?.call(
            (m['extId'] as String?) ?? '',
            (m['title'] as String?) ?? '',
            (m['iconUrl'] as String?) ?? '',
          );
          break;
        case 'onWebStoreRemoveRequest':
          onWebStoreRemoveRequest?.call(
            (m['extId'] as String?) ?? '',
            (m['title'] as String?) ?? '',
          );
          break;
        case 'onCrxDownloadDetected':
          onCrxDownloadDetected?.call(
            (m['url'] as String?) ?? '',
            (m['filename'] as String?) ?? '',
            (m['mime'] as String?) ?? '',
          );
          break;
        case 'onDistractionSelect':
          onDistractionSelect?.call(
            (m['canUp'] as bool?) ?? false,
            (m['canDn'] as bool?) ?? false,
          );
          break;
        case 'onDistractionClear':
          onDistractionClear?.call();
          break;
        case 'onDistractionHide':
          onDistractionHide?.call(
            (m['selector'] as String?) ?? '',
            (m['label'] as String?) ?? 'Hidden item',
            (m['isModal'] as bool?) ?? false,
          );
          break;
        case 'onBlobDownloadStart':
        case 'onBlobDownloadChunk':
        case 'onBlobDownloadEnd':
        case 'onBlobDownloadError':
          NativeBridge.dispatchBlobEvent(call.method, Map<String, dynamic>.from(m));
          break;
      }
    });
  }

  Future<void> loadUrl(String url) => _ch.invokeMethod<void>('loadUrl', {'url': url});
  Future<void> allowRedirectUrl(String url, {bool openHere = true}) =>
      _ch.invokeMethod<void>('allowRedirectUrl', {'url': url, 'openHere': openHere});

  Future<void> allowAdultUrl(String url, {bool openHere = true}) =>
      _ch.invokeMethod<void>('allowAdultUrl', {'url': url, 'openHere': openHere});

  Future<void> clearAdultUnlocks() => _ch.invokeMethod<void>('clearAdultUnlocks');
  Future<void> setWebsiteLanguage(String lang) => _ch.invokeMethod<void>('setWebsiteLanguage', {'lang': lang});
  Future<void> setTextZoom(int percent) => _ch.invokeMethod<void>('setTextZoom', {'percent': percent});
  Future<void> syncSiteProfile({
    required bool desktop,
    required bool darkWeb,
    required bool adblock,
    required bool sitePopupAllowed,
    required int textZoom,
    String uaPreset = 'auto',
    String customUa = '',
    String? darkConfigJson,
    int? darkBgArgb,
  }) => _ch.invokeMethod<void>('syncSiteProfile', {
    'desktop': desktop,
    'uaPreset': uaPreset,
    'customUa': customUa,
    'darkWeb': darkWeb,
    'adblock': adblock,
    'sitePopupAllowed': sitePopupAllowed,
    'textZoom': textZoom,
    if (darkConfigJson != null) 'darkConfigJson': darkConfigJson,
    if (darkBgArgb != null) 'darkBgColor': darkBgArgb,
  });
  Future<void> setUserAgentPreset(String preset, {String customUa = ''}) =>
      _ch.invokeMethod<void>('setUserAgentPreset', {
        'preset': preset,
        'customUa': customUa,
      });
  Future<bool> goBack() async {
    try {
      return await _ch.invokeMethod<bool>('goBack') ?? false;
    } catch (_) {
      return false;
    }
  }
  Future<void> goForward() => _ch.invokeMethod<void>('goForward');
  Future<void> reload() => _ch.invokeMethod<void>('reload');
  Future<void> stopLoading() => _ch.invokeMethod<void>('stopLoading');
  Future<void> setDesktopMode(bool enabled) => _ch.invokeMethod<void>('setDesktopMode', {'enabled': enabled});
  Future<void> setDarkWeb(bool enabled, {String? configJson, int? bgArgb}) => _ch.invokeMethod<void>('setDarkWeb', {
        'enabled': enabled,
        if (configJson != null) 'configJson': configJson,
        if (bgArgb != null) 'bgColor': bgArgb,
      });
  Future<void> setPrivacyFlags({
    required bool adblock,
    required bool popupGuard,
    required bool stripTrackers,
    required bool adultFilter,
    required bool httpsOnly,
    required bool videoDetect,
    required bool pullToRefresh,
    required bool autoHideToolbar,
    required bool sitePopupAllowed,
    required bool backgroundPlay,
    bool? useAurexPlayer,
    bool? gpcEnabled,
    bool? dnt,
    bool? fingerprintShield,
    bool? thirdPartyCookies,
    bool? openInApps,
    bool? openInWebApps,
  }) =>
      _ch.invokeMethod<void>('setPrivacyFlags', {
        'adblock': adblock,
        'popupGuard': popupGuard,
        'stripTrackers': stripTrackers,
        'adultFilter': adultFilter,
        'httpsOnly': httpsOnly,
        'videoDetect': videoDetect,
        'pullToRefresh': pullToRefresh,
        'autoHideToolbar': autoHideToolbar,
        'sitePopupAllowed': sitePopupAllowed,
        'backgroundPlay': backgroundPlay,
        if (useAurexPlayer != null) 'useAurexPlayer': useAurexPlayer,
        if (gpcEnabled != null) 'gpc': gpcEnabled,
        if (dnt != null) 'dnt': dnt,
        if (fingerprintShield != null) 'fingerprintShield': fingerprintShield,
        if (thirdPartyCookies != null) 'thirdPartyCookies': thirdPartyCookies,
        if (openInApps != null) 'openInApps': openInApps,
        if (openInWebApps != null) 'openInWebApps': openInWebApps,
      });

  Future<String> evaluateJs(String script) async {
    try {
      return await _ch.invokeMethod<String>('evaluateJs', {'script': script}) ?? '';
    } catch (_) {
      return '';
    }
  }

  Future<void> _safeVoid(String method, [Map<String, dynamic>? args]) async {
    try {
      await _ch.invokeMethod<void>(method, args);
    } catch (_) {}
  }

  Future<void> setDynamicBootScript(String script) =>
      _safeVoid('setDynamicBootScript', {'script': script});
  Future<void> resolveSslError(bool proceed) =>
      _safeVoid('resolveSslError', {'proceed': proceed});
  Future<void> resolveJsDialog(bool ok, {String text = ''}) =>
      _safeVoid('resolveJsDialog', {'ok': ok, 'text': text});
  Future<void> resolveSitePermission(bool allow) =>
      _safeVoid('resolveSitePermission', {'allow': allow});
  Future<void> findAll(String query) => _safeVoid('findAll', {'query': query});
  Future<void> findNext(bool forward) => _safeVoid('findNext', {'forward': forward});
  Future<void> clearFind() => _safeVoid('clearFind');
  Future<String> readerMode() async {
    try {
      return (await _ch.invokeMethod<String>('readerMode')) ?? 'none';
    } catch (_) {
      return 'none';
    }
  }
  Future<String> extractArticleText() async {
    try {
      return (await _ch.invokeMethod<String>('extractArticleText')) ?? '';
    } catch (_) {
      return '';
    }
  }
  Future<void> setPaused(bool paused) => _safeVoid('setPaused', {'paused': paused});
  Future<void> mediaControl(String action, {double value = 0.0}) =>
      _safeVoid('mediaControl', {'action': action, 'value': value});
  Future<void> captureScreenshot({bool fullPage = true, int maxPages = 35, int bgColor = 0xFFFFFFFF}) =>
      _safeVoid('captureScreenshot', {'fullPage': fullPage, 'maxPages': maxPages, 'bgColor': bgColor});
  Future<void> setScreenshotMode(bool manual) =>
      _safeVoid('setScreenshotMode', {'manual': manual});
  Future<void> stopScreenshot() => _safeVoid('stopScreenshot');
  Future<void> cancelScreenshot() => _safeVoid('cancelScreenshot');
  Future<void> printPage() => _safeVoid('printPage');
  Future<void> clearCache() => _safeVoid('clearCache');
  Future<void> clearHistory() => _safeVoid('clearHistory');
  Future<void> clearFocus() => _safeVoid('clearFocus');

  Future<Uint8List?> captureSnapshot({int maxWidth = 360, bool allowSurfaceCopy = false}) async {
    try {
      final res = await _ch.invokeMethod<dynamic>('captureSnapshot', {
        'maxWidth': maxWidth,
        'allowSurfaceCopy': allowSurfaceCopy,
      });
      if (res is Uint8List && res.isNotEmpty) return res;
      return null;
    } catch (_) {
      return null;
    }
  }

  Future<Map<String, dynamic>?> getCertificateInfo() async {
    try {
      final res = await _ch.invokeMethod<dynamic>('getCertificateInfo');
      if (res is Map) return Map<String, dynamic>.from(res);
      return null;
    } catch (_) {
      return null;
    }
  }

  Future<void> setActive() => _safeVoid('setActive');

  Future<String?> pipCommand(String js) async {
    try {
      return await _ch.invokeMethod<String?>('pipCommand', {'js': js});
    } catch (_) {
      return null;
    }
  }

  Future<void> armSeamlessReparent([int ms = 4500]) async {
    try {
      await _ch.invokeMethod<void>('armSeamlessReparent', {'ms': ms});
    } catch (_) {}
  }

  Future<void> prepareForPip() async {
    try {
      await _ch.invokeMethod<void>('prepareForPip');
    } catch (_) {}
  }

  Future<void> onReturnFromPip() async {
    try {
      await _ch.invokeMethod<void>('onReturnFromPip');
    } catch (_) {}
  }

  Future<void> setPipLowPower(bool on) async {
    try {
      await _ch.invokeMethod<void>('setPipLowPower', {'on': on});
    } catch (_) {}
  }

  Future<void> setAutoplayGuard(bool blocked) async {
    try {
      await _ch.invokeMethod<void>('setAutoplayGuard', {'blocked': blocked});
    } catch (_) {}
  }

  void dispose() {
    _ch.setMethodCallHandler(null);
  }
}
