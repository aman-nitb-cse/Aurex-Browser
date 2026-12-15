import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

class PickedFileData {
  final String name;
  final Uint8List bytes;
  const PickedFileData({required this.name, required this.bytes});
}

class NativeBridge {
  static const _ch = MethodChannel('com.aurex.browser/native');

  static bool get _isAndroid => !kIsWeb && Platform.isAndroid;

  static void setIncomingUrlHandler(void Function(String url, bool webAppMode) onUrl) {
    if (!_isAndroid) return;
    _ch.setMethodCallHandler((call) async {
      if (call.method == 'openUrl' && call.arguments is Map) {
        final m = Map<String, dynamic>.from(call.arguments as Map);
        final u = (m['url'] as String?) ?? '';
        final wa = (m['webAppMode'] as bool?) ?? false;
        if (u.isNotEmpty) onUrl(u, wa);
      }
    });
  }

  static Future<({String? url, bool webAppMode})> consumeInitialLaunch() async {
    if (!_isAndroid) return (url: null, webAppMode: false);
    try {
      final raw = await _ch.invokeMethod<Map>('consumeInitialLaunch');
      if (raw == null) return (url: null, webAppMode: false);
      return (
        url: raw['url'] as String?,
        webAppMode: (raw['webAppMode'] as bool?) ?? false,
      );
    } catch (_) {
      return (url: null, webAppMode: false);
    }
  }

  static Future<bool> isAurexVaultInstalled() async {
    if (!_isAndroid) return false;
    try {
      return await _ch.invokeMethod<bool>('isAurexVaultInstalled') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> openAurexVault() async {
    if (!_isAndroid) return false;
    try {
      return await _ch.invokeMethod<bool>('openAurexVault') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<bool> shareText(String text, {String subject = ''}) async {
    final clean = text.trim();
    if (clean.isEmpty) return false;
    if (_isAndroid) {
      try {
        return await _ch.invokeMethod<bool>('shareText', {'text': clean, 'subject': subject}) ?? false;
      } catch (_) {}
    }
    await Clipboard.setData(ClipboardData(text: clean));
    return false;
  }

  static Future<bool> ttsSpeak(String text, {double rate = 1.0}) async {
    if (!_isAndroid || text.trim().isEmpty) return false;
    try {
      return await _ch.invokeMethod<bool>('ttsSpeak', {'text': text, 'rate': rate}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> ttsStop() async {
    if (!_isAndroid) return;
    try {
      await _ch.invokeMethod<void>('ttsStop');
    } catch (_) {}
  }

  static Future<String?> getSilentDriveToken() async {
    if (!_isAndroid) return null;
    try {
      final tok = await _ch.invokeMethod<String>('getSilentDriveToken');
      return (tok != null && tok.isNotEmpty) ? tok : null;
    } catch (_) {
      return null;
    }
  }

  static Future<bool> enterPipMode({int width = 16, int height = 9}) async {
    if (!_isAndroid) return false;
    try {
      return await _ch.invokeMethod<bool>('enterPipMode', {'width': width, 'height': height}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> setBrightness(double value) async {
    if (!_isAndroid) return;
    try {
      await _ch.invokeMethod<void>('setBrightness', value);
    } catch (_) {}
  }

  static Future<double> getBrightness() async {
    if (!_isAndroid) return 0.6;
    try {
      return (await _ch.invokeMethod<double>('getBrightness')) ?? 0.6;
    } catch (_) {
      return 0.6;
    }
  }

  static Future<void> setVolume(double value) async {
    if (!_isAndroid) return;
    try {
      await _ch.invokeMethod<void>('setVolume', value.clamp(0.0, 1.0));
    } catch (_) {}
  }

  static Future<double> getVolume() async {
    if (!_isAndroid) return 0.6;
    try {
      return (await _ch.invokeMethod<double>('getVolume')) ?? 0.6;
    } catch (_) {
      return 0.6;
    }
  }

  static Future<bool> pinWebAppShortcut({required String url, required String title}) async {
    if (!_isAndroid) return false;
    try {
      return await _ch.invokeMethod<bool>('pinWebAppShortcut', {'url': url, 'title': title}) ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<int> renderPdfInfo(Uint8List bytes) async {
    if (!_isAndroid) return 0;
    try {
      return (await _ch.invokeMethod<int>('renderPdfInfo', bytes)) ?? 0;
    } catch (_) {
      return 0;
    }
  }

  static Future<Uint8List?> renderPdfPage(int pageIndex) async {
    if (!_isAndroid) return null;
    try {
      return await _ch.invokeMethod<Uint8List>('renderPdfPage', pageIndex);
    } catch (_) {
      return null;
    }
  }

  /// Saves bytes via Android SAF on Android, or directly into `~/Downloads/AurexBrowser/` on Desktop.
  static Future<String?> saveFileBytes({
    required String fileName,
    required Uint8List bytes,
    String mime = 'application/octet-stream',
  }) async {
    if (_isAndroid) {
      try {
        final ok = await _ch.invokeMethod<bool>('saveFile', {
              'fileName': fileName,
              'mime': mime,
              'bytes': bytes,
            }) ??
            false;
        return ok ? fileName : null;
      } catch (_) {
        return null;
      }
    }
    try {
      final home = Platform.environment['HOME'] ?? Platform.environment['USERPROFILE'] ?? Directory.systemTemp.path;
      final dir = Directory('$home${Platform.pathSeparator}Downloads${Platform.pathSeparator}AurexBrowser');
      if (!await dir.exists()) await dir.create(recursive: true);
      final out = File('${dir.path}${Platform.pathSeparator}$fileName');
      await out.writeAsBytes(bytes, flush: true);
      return out.path;
    } catch (_) {
      return null;
    }
  }

  /// Picks a file via Android SAF (`ACTION_OPEN_DOCUMENT`) on Android.
  static Future<PickedFileData?> pickFile({String mime = '*/*'}) async {
    if (!_isAndroid) return null;
    try {
      final raw = await _ch.invokeMethod<Map>('pickFile', mime);
      if (raw == null) return null;
      final bytes = raw['bytes'];
      if (bytes is! Uint8List || bytes.isEmpty) return null;
      return PickedFileData(name: (raw['name'] as String?) ?? 'file', bytes: bytes);
    } catch (_) {
      return null;
    }
  }
}
