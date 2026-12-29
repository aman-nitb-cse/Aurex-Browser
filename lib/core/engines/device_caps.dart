import '../native_bridge.dart';

/// Pure-Dart video decode capability & resolution tier classifier matching Kotlin `DeviceCaps.kt`.
/// Queries Android `MediaCodecList` hardware limits once via a thin OS probe and runs all
/// tier/codec/FPS/HDR calculations in pure Dart.
class DeviceCaps {
  static const int _alwaysOkHeight = 1080;
  static const int _hdrBitMask = 0x10000;

  static final RegExp _fpsRe = RegExp(r'p(\d{2,3})$');
  static final Map<int, bool> _heightMemo = <int, bool>{};
  static final Map<String, bool> _decodeMemo = <String, bool>{};

  static bool _loaded = false;
  static bool _hw2k = true;
  static bool _hw4k = true;
  static bool _hw8k = false;
  // mime -> max hardware supported [longSide, shortSide, maxFps]
  static final Map<String, List<int>> _codecMaxHw = <String, List<int>>{};

  /// Strips any HDR marker bit from encoded stream heights.
  static int plainHeight(int height) {
    if (height <= 0) return 0;
    if (height >= _hdrBitMask) return height & 0xFFFF;
    return height;
  }

  static int _tierShort(int s) {
    if (s >= 4300) return 4320;
    if (s >= 2100) return 2160;
    if (s >= 1400) return 1440;
    if (s >= 1000) return 1080;
    if (s >= 700) return 720;
    if (s >= 460) return 480;
    if (s >= 340) return 360;
    if (s >= 230) return 240;
    return 144;
  }

  static int _tierLong(int l) {
    if (l >= 7600) return 4320;
    if (l >= 3800) return 2160;
    if (l >= 2500) return 1440;
    if (l >= 1900) return 1080;
    if (l >= 1250) return 720;
    if (l >= 830) return 480;
    if (l >= 600) return 360;
    if (l >= 420) return 240;
    return 144;
  }

  /// Orientation- and aspect-ratio-independent resolution tier (144 .. 4320). 0 = unknown.
  static int tierOf(int width, int height) {
    final h = plainHeight(height);
    if (h <= 0) return 0;
    final s = width > 0 ? (width < h ? width : h) : h;
    final l = width > 0 ? (width > h ? width : h) : (h * 16 ~/ 9);
    final ts = _tierShort(s);
    final tl = _tierLong(l);
    return ts > tl ? ts : tl;
  }

  static int fpsFromLabel(String label, {int explicitFps = 0}) {
    if (explicitFps > 0) return explicitFps;
    final m = _fpsRe.firstMatch(label);
    return m != null ? (int.tryParse(m.group(1) ?? '') ?? 30) : 30;
  }

  static String? mimeOf(String vcodec) {
    final c = vcodec.toLowerCase();
    if (c.startsWith('avc1') || c.startsWith('h264')) return 'video/avc';
    if (c.startsWith('vp09') || c.startsWith('vp9')) return 'video/x-vnd.on2.vp9';
    if (c.startsWith('av01')) return 'video/av01';
    if (c.startsWith('hev1') || c.startsWith('hvc1') || c.startsWith('hevc') || c.startsWith('h265')) {
      return 'video/hevc';
    }
    return null;
  }

  static Future<void> warmUp() async {
    if (_loaded) return;
    _loaded = true;
    final caps = await NativeBridge.getHardwareDecoderCaps();
    if (caps.isEmpty) return;
    _hw2k = (caps['hw2k'] as bool?) ?? _hw2k;
    _hw4k = (caps['hw4k'] as bool?) ?? _hw4k;
    _hw8k = (caps['hw8k'] as bool?) ?? _hw8k;
    final rawCodecs = caps['codecs'];
    if (rawCodecs is Map) {
      rawCodecs.forEach((k, v) {
        if (k is String && v is List && v.length >= 3) {
          _codecMaxHw[k.toLowerCase()] = [
            (v[0] as num).toInt(),
            (v[1] as num).toInt(),
            (v[2] as num).toInt(),
          ];
        }
      });
    }
    _heightMemo.clear();
    _decodeMemo.clear();
  }

  static bool supportsHeight(int height) {
    final h = plainHeight(height);
    if (h <= _alwaysOkHeight) return true;
    return _heightMemo.putIfAbsent(h, () {
      if (h >= 4320) return _hw8k;
      if (h >= 2160) return _hw4k;
      if (h >= 1440) return _hw2k;
      return true;
    });
  }

  static bool decodesRaw(String vcodec, int width, int height, int fps, {bool hardwareOnly = true}) {
    final mime = mimeOf(vcodec);
    if (mime == null) return tierOf(width, height) <= _alwaysOkHeight;
    final h = plainHeight(height);
    if (h <= 0) return true;
    final w = width > 0 ? width : (h * 16 ~/ 9);
    final f = fps > 0 ? fps : 30;
    final key = '$mime:$w:$h:$f:$hardwareOnly';
    return _decodeMemo.putIfAbsent(key, () {
      if (!hardwareOnly) return tierOf(w, h) <= 2160 || _hw8k;
      final limits = _codecMaxHw[mime];
      if (limits != null) {
        final longSide = w > h ? w : h;
        final shortSide = w < h ? w : h;
        return longSide <= limits[0] && shortSide <= limits[1] && (f <= 30 || f <= limits[2]);
      }
      return supportsHeight(h);
    });
  }
}
