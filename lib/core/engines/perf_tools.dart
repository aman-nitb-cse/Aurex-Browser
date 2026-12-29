import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';
import '../native_bridge.dart';
import 'app_log.dart';
import 'aurex_http.dart';

/// 1. Cold-Start Telemetry matching Kotlin `StartupTimer`.
class StartupTimer {
  static final Stopwatch _sw = Stopwatch();
  static int firstFrameMs = -1;

  static void markAppStart() {
    if (!_sw.isRunning) _sw.start();
  }

  static void markFirstFrame() {
    if (firstFrameMs >= 0) return;
    if (!_sw.isRunning) _sw.start();
    firstFrameMs = _sw.elapsedMilliseconds.clamp(1, 600000);
    unawaited(NativeBridge.reportFullyDrawn());
    AppLog.info('Perf', 'cold-start firstFrame=${firstFrameMs}ms tier=${AurexPerfTier.instance.label}');
  }
}

/// 2. Hardware + Live Thermal / Power Tier matching Kotlin `PerfTier`.
class AurexPerfTier extends ChangeNotifier {
  static const int tierLow = 0;
  static const int tierBalanced = 1;
  static const int tierHigh = 2;

  static final AurexPerfTier instance = AurexPerfTier._();
  AurexPerfTier._();

  int tier = tierBalanced;
  int sdkInt = 30;
  int totalRamMb = 4096;
  int availRamMb = 2048;
  int cpuCores = 8;
  bool isLowRamDevice = false;
  bool userReducedMotion = false;
  bool systemReducedMotion = false;
  bool thermalWarm = false;
  bool powerSaveMode = false;
  bool hcppSupported = false;
  /// Compile-time A/B switch (--dart-define=AUREX_HCPP=true) so TLHC remains
  /// default until HCPP passes on-device A/B verification.
  static const bool hcppExperimentEnabled =
      bool.fromEnvironment('AUREX_HCPP', defaultValue: false);
  bool get useHcppForWebView => hcppExperimentEnabled && hcppSupported && sdkInt >= 34;
  String get webViewCompositionMode => useHcppForWebView
      ? 'HCPP'
      : (sdkInt >= 29 ? 'TLHC' : 'HC');

  bool get reducedMotion => userReducedMotion || systemReducedMotion;
  bool get low => tier == tierLow;
  bool get lightGpu => low || thermalWarm || powerSaveMode;
  bool get balanced => !low && tier == tierBalanced;
  bool get useShaders => !lightGpu && tier == tierHigh && sdkInt >= 33;

  String get label {
    if (userReducedMotion) return 'Reduced';
    if (tier == tierLow) return 'Low-RAM';
    if (tier == tierBalanced) return 'Balanced';
    return 'High';
  }

  void applyReducedMotion(bool on) {
    if (userReducedMotion == on) return;
    userReducedMotion = on;
    unawaited(NativeBridge.setReducedMotion(on));
    notifyListeners();
  }

  /// Probes Android 14+ Vulkan SurfaceControl (HCPP) availability once at boot
  /// so PlatformViewLink can synchronously select initHybridAndroidView when A/B enabled.
  Future<void> probeHcppSupport() async {
    try {
      hcppSupported = await HybridAndroidViewController.checkIfSupported();
    } catch (_) {
      hcppSupported = false;
    }
    AppLog.info(
      'Perf',
      'HCPP probe: supported=$hcppSupported experiment=$hcppExperimentEnabled mode=$webViewCompositionMode',
    );
  }

  Future<void> refreshFromSystem() async {
    final snap = await NativeBridge.getDeviceTelemetry();
    if (snap.isEmpty) return;
    sdkInt = (snap['sdkInt'] as num?)?.toInt() ?? sdkInt;
    totalRamMb = (snap['totalRamMb'] as num?)?.toInt() ?? totalRamMb;
    availRamMb = (snap['availRamMb'] as num?)?.toInt() ?? availRamMb;
    cpuCores = (snap['cpuCores'] as num?)?.toInt() ?? cpuCores;
    isLowRamDevice = (snap['isLowRamDevice'] as bool?) ?? isLowRamDevice;
    final largeHeapMb = (snap['largeMemoryClassMb'] as num?)?.toInt() ?? 512;
    systemReducedMotion = (snap['systemReducedMotion'] as bool?) ?? false;
    thermalWarm = (snap['thermalWarm'] as bool?) ?? false;
    powerSaveMode = (snap['powerSaveMode'] as bool?) ?? false;

    final ramGb = totalRamMb / 1024.0;
    if (isLowRamDevice || ramGb < 3.6 || cpuCores <= 4 || largeHeapMb < 256) {
      tier = tierLow;
    } else if (sdkInt < 31 || ramGb < 5.5 || cpuCores <= 6 || largeHeapMb < 384) {
      tier = tierBalanced;
    } else {
      tier = tierHigh;
    }
    notifyListeners();
  }
}

/// 3. Network-Aware Resource Loading Advisor matching Kotlin `NetworkAdvisor`.
class NetworkSnapshot {
  final bool online;
  final bool metered;
  final bool dataSaver;
  final bool slow;
  final int downstreamKbps;
  final String transport;
  final String label;
  final int atMs;

  const NetworkSnapshot({
    required this.online,
    required this.metered,
    required this.dataSaver,
    required this.slow,
    this.downstreamKbps = 0,
    this.transport = 'unknown',
    required this.label,
    required this.atMs,
  });

  bool get isSlowOrDataSaver => dataSaver || slow;
  bool get isWifiOrEthernet => transport == 'wifi' || transport == 'ethernet';
}

class NetworkAdvisor {
  static NetworkSnapshot? _snap;

  static NetworkSnapshot? get latestSync => _snap;

  static NetworkSnapshot updateFromNativeEvent(Map<String, dynamic> m) {
    final now = DateTime.now().millisecondsSinceEpoch;
    final prev = _snap;
    final s = NetworkSnapshot(
      online: (m['netOnline'] as bool?) ?? prev?.online ?? true,
      metered: (m['netMetered'] as bool?) ?? prev?.metered ?? false,
      dataSaver: (m['netDataSaver'] as bool?) ?? prev?.dataSaver ?? false,
      slow: (m['netSlow'] as bool?) ?? prev?.slow ?? false,
      downstreamKbps: (m['netDownstreamKbps'] as num?)?.toInt() ?? prev?.downstreamKbps ?? 0,
      transport: (m['netTransport'] as String?) ?? prev?.transport ?? 'unknown',
      label: (m['netLabel'] as String?) ?? prev?.label ?? 'Online',
      atMs: now,
    );
    _snap = s;
    return s;
  }

  static Future<NetworkSnapshot> readSnap({bool force = false}) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final prev = _snap;
    if (!force && prev != null && (now - prev.atMs) < 2500) return prev;
    final m = await NativeBridge.getDeviceTelemetry();
    final s = NetworkSnapshot(
      online: (m['netOnline'] as bool?) ?? true,
      metered: (m['netMetered'] as bool?) ?? false,
      dataSaver: (m['netDataSaver'] as bool?) ?? false,
      slow: (m['netSlow'] as bool?) ?? false,
      downstreamKbps: (m['netDownstreamKbps'] as num?)?.toInt() ?? 0,
      transport: (m['netTransport'] as String?) ?? 'unknown',
      label: (m['netLabel'] as String?) ?? 'Online',
      atMs: now,
    );
    _snap = s;
    return s;
  }

  static Future<bool> isOnline() async => (await readSnap()).online;
  static Future<bool> isMetered() async => (await readSnap()).metered;
  static Future<bool> isDataSaverOn() async => (await readSnap()).dataSaver;
  static Future<bool> isSlowOrDataSaver() async => (await readSnap()).isSlowOrDataSaver;

  static Future<bool> shouldPrefetch({required bool networkAware}) async {
    final s = await readSnap();
    if (!s.online) return false;
    if (!networkAware) return true;
    if (s.isSlowOrDataSaver) return false;
    return !s.metered;
  }

  static Future<String> statusLabel() async => (await readSnap()).label;
}

/// 4. Memory Watchdog matching Kotlin `MemoryWatchdog`.
class MemSnapshot {
  final int totalMb;
  final int availMb;
  final int appMb;
  final bool lowMemory;

  const MemSnapshot({
    required this.totalMb,
    required this.availMb,
    required this.appMb,
    required this.lowMemory,
  });

  double get freeRatio => totalMb > 0 ? availMb / totalMb : 0.5;
  bool get isTight => lowMemory || freeRatio < 0.18 || availMb < 420;
}

class MemoryWatchdog {
  static Future<MemSnapshot> snapshot() async {
    final m = await NativeBridge.getDeviceTelemetry();
    final total = ((m['totalRamMb'] as num?)?.toInt() ?? 4096).clamp(1, 131072);
    final avail = ((m['availRamMb'] as num?)?.toInt() ?? 2048).clamp(0, total);
    final appMb = ((m['appRamMb'] as num?)?.toInt() ?? 64).clamp(1, total);
    final lowMem = (m['lowMemory'] as bool?) ?? false;
    return MemSnapshot(totalMb: total, availMb: avail, appMb: appMb, lowMemory: lowMem);
  }

  static Future<bool> isTightMemory() async => (await snapshot()).isTight;
}

/// 5. Pure-Dart Intelligent LRU Cache Manager matching Kotlin `CacheManager`.
class AurexCacheManager {
  static const String _prefLastTrim = 'cacheLastTrimAt_v1';
  static const int _trimIntervalMs = 12 * 3600 * 1000;

  static int _capBytes() {
    switch (AurexPerfTier.instance.tier) {
      case AurexPerfTier.tierLow:
        return 32 * 1024 * 1024;
      case AurexPerfTier.tierBalanced:
        return 80 * 1024 * 1024;
      default:
        return 140 * 1024 * 1024;
    }
  }

  static Future<int> _dirSize(Directory? dir) async {
    if (dir == null || !await dir.exists()) return 0;
    var sum = 0;
    try {
      await for (final ent in dir.list(recursive: true, followLinks: false)) {
        if (ent is File) {
          try {
            sum += await ent.length();
          } catch (_) {}
        }
      }
    } catch (_) {}
    return sum;
  }

  static Future<int> cacheSizeBytes() async {
    try {
      final tmp = await getTemporaryDirectory();
      final dartSize = await _dirSize(tmp);
      final nativeSize = await NativeBridge.getCacheSizeBytes();
      return nativeSize > dartSize ? nativeSize : dartSize;
    } catch (_) {
      return NativeBridge.getCacheSizeBytes();
    }
  }

  static Future<int> cleanStaleTempDirs({bool aggressive = false}) async {
    var freed = 0;
    try {
      final cache = await getTemporaryDirectory();
      final nowMs = DateTime.now().millisecondsSinceEpoch;

      Future<void> pruneSubdir(String sub, int maxAgeMs, {int keepNewest = 0}) async {
        final dir = Directory('${cache.path}/$sub');
        if (!await dir.exists()) return;
        final files = <MapEntry<File, int>>[];
        await for (final ent in dir.list(followLinks: false)) {
          if (ent is File) {
            try {
              final st = await ent.stat();
              files.add(MapEntry(ent, st.modified.millisecondsSinceEpoch));
            } catch (_) {}
          }
        }
        files.sort((a, b) => b.value.compareTo(a.value));
        for (var i = 0; i < files.length; i++) {
          final f = files[i].key;
          final mtime = files[i].value;
          final expired = aggressive || i >= keepNewest || (maxAgeMs > 0 && (nowMs - mtime) > maxAgeMs);
          if (expired) {
            try {
              final len = await f.length();
              await f.delete();
              freed += len;
            } catch (_) {}
          }
        }
      }

      await pruneSubdir('update', 24 * 3600 * 1000, keepNewest: aggressive ? 0 : 1);
      await pruneSubdir('shots', 2 * 3600 * 1000, keepNewest: aggressive ? 0 : 2);
      await pruneSubdir('clipboard_images', 24 * 3600 * 1000, keepNewest: aggressive ? 0 : 4);
      await pruneSubdir('vault_share', 2 * 3600 * 1000, keepNewest: 0);

      final shotSessions = Directory('${cache.path}/shot_sessions');
      if (await shotSessions.exists()) {
        await for (final ent in shotSessions.list(followLinks: false)) {
          if (ent is Directory) {
            try {
              final st = await ent.stat();
              if (aggressive || (nowMs - st.modified.millisecondsSinceEpoch) > 2 * 3600 * 1000) {
                freed += await _dirSize(ent);
                await ent.delete(recursive: true);
              }
            } catch (_) {}
          }
        }
      }

      final isLow = AurexPerfTier.instance.low;
      final favCap = isLow ? 8 * 1024 * 1024 : 14 * 1024 * 1024;
      final ytCap = aggressive ? 0 : (isLow ? 2 * 1024 * 1024 : 4 * 1024 * 1024);
      freed += await _trimDirectory(Directory('${cache.path}/favicons_v8'), capBytes: favCap, maxAgeMs: 30 * 86400 * 1000);
      freed += await _trimDirectory(Directory('${cache.path}/yt_thumbs'), capBytes: ytCap, maxAgeMs: 7 * 86400 * 1000);
    } catch (_) {}
    return freed;
  }

  static Future<void> autoTrimIfNeeded() async {
    try {
      final sp = await AurexPrefs.get();
      final now = DateTime.now().millisecondsSinceEpoch;
      final last = sp.getInt(_prefLastTrim) ?? 0;
      if ((now - last) < _trimIntervalMs) return;
      await sp.setInt(_prefLastTrim, now);
      final cache = await getTemporaryDirectory();
      final freed = await cleanStaleTempDirs(aggressive: false) +
          await _trimDirectory(cache, capBytes: _capBytes(), maxAgeMs: 7 * 86400 * 1000);
      if (freed > 0) {
        AppLog.info('Cache', 'auto-trimmed ${freed ~/ 1024} KB');
      }
      await NativeBridge.pruneStaleTempCache();
    } catch (_) {}
  }

  static Future<int> cleanOnExit() async {
    var freed = 0;
    try {
      final cache = await getTemporaryDirectory();
      freed += await cleanStaleTempDirs(aggressive: true);
      freed += await _trimDirectory(cache, capBytes: 0, maxAgeMs: 0);
    } catch (_) {}
    return freed;
  }

  static Future<int> cleanSmart() async {
    var freed = 0;
    try {
      final cache = await getTemporaryDirectory();
      freed += await cleanStaleTempDirs(aggressive: true);
      freed += await _trimDirectory(cache, capBytes: 6 * 1024 * 1024, maxAgeMs: 3600 * 1000);
    } catch (_) {}
    AurexHttp.trim();
    return freed;
  }

  static Future<int> _trimDirectory(Directory root, {required int capBytes, required int maxAgeMs}) async {
    if (!await root.exists()) return 0;
    final nowMs = DateTime.now().millisecondsSinceEpoch;
    final rootName = root.path.split(Platform.pathSeparator).last;
    var freed = 0;
    final kept = <MapEntry<File, FileStat>>[];

    try {
      await for (final ent in root.list(recursive: true, followLinks: false)) {
        if (ent is! File) continue;
        final name = ent.path.split(Platform.pathSeparator).last;
        if (name.endsWith('.lock') || name.contains('Cookies')) continue;
        final parentName = ent.parent.path.split(Platform.pathSeparator).last;
        if (rootName != 'favicons_v8' && parentName == 'favicons_v8') continue;
        final isTemp = name.startsWith('ytdlp_cookies_') || name.endsWith('.tmp') || name.startsWith('shot_');
        FileStat st;
        try {
          st = await ent.stat();
        } catch (_) {
          continue;
        }
        final age = nowMs - st.modified.millisecondsSinceEpoch;
        if (isTemp || (maxAgeMs > 0 && age > maxAgeMs && name != 'index')) {
          try {
            await ent.delete();
            freed += st.size;
          } catch (_) {}
        } else {
          kept.add(MapEntry(ent, st));
        }
      }
      var total = 0;
      for (final e in kept) {
        total += e.value.size;
      }
      if (total > capBytes && kept.isNotEmpty) {
        kept.sort((a, b) => a.value.modified.compareTo(b.value.modified));
        for (final e in kept) {
          if (total <= capBytes) break;
          try {
            await e.key.delete();
            total -= e.value.size;
            freed += e.value.size;
          } catch (_) {}
        }
      }
    } catch (_) {}
    return freed;
  }
}
