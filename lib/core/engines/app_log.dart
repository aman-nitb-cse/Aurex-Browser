import 'dart:async';
import 'dart:collection';
import 'dart:io';
import 'dart:ui' show FrameTiming;
import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';
import 'package:path_provider/path_provider.dart';
import '../native_bridge.dart';

/// Pure-Dart compact session event log, frame-jank monitor, 15-min breadcrumb ring buffer & crash vault.
/// Clears automatically on clean app restart so Copy Log stays short and focused;
/// preserves the previous session's tail whenever a crash occurred.
class AppLog {
  static const int _maxFileBytes = 32 * 1024;
  static const int _maxMsgChars = 1800;
  static const int _maxCrumbs = 32;
  static const int _windowMs = 15 * 60 * 1000; // 15-minute rolling window
  static const String _logName = 'aurex_dart_log.txt';
  static const String _crashName = 'aurex_dart_last_crash.txt';
  static const String _prevCrashLogName = 'aurex_dart_prev_crash.txt';

  static File? _logFile;
  static File? _crashFile;
  static File? _prevCrashLogFile;
  static bool _initialized = false;
  static bool _frameMonitorStarted = false;
  static Future<void> _writeChain = Future<void>.value();
  static final List<String> _pendingLines = <String>[];
  static final ListQueue<(int, String)> _crumbs = ListQueue<(int, String)>(_maxCrumbs + 2);

  // Session anomaly & frame-health counters
  static int rendererRecoveries = 0;
  static int flutterErrorCount = 0;
  static int uncaughtErrorCount = 0;
  static int channelErrorCount = 0;
  static int memoryPressureCount = 0;
  static int _totalFrames = 0;
  static int _jankFrames = 0; // >33ms
  static int _severeStalls = 0; // >100ms
  static int _freezeFrames = 0; // >500ms
  static int _worstBuildMs = 0;
  static int _worstRasterMs = 0;
  static int _worstTotalMs = 0;
  static int _lastJankLogMs = 0;
  static String currentRoute = 'BrowserScreen';

  static Future<void> init() async {
    if (_initialized) return;
    _initialized = true;
    try {
      final dir = await getApplicationSupportDirectory();
      final lf = File('${dir.path}/$_logName');
      final cf = File('${dir.path}/$_crashName');
      final pcf = File('${dir.path}/$_prevCrashLogName');
      _logFile = lf;
      _crashFile = cf;
      _prevCrashLogFile = pcf;

      // Preserve previous session Dart log ONLY if a crash was recorded; otherwise clear on clean restart.
      final hasDartCrash = await cf.exists() && (await cf.length()) > 0;
      final hasNativeCrash = hasDartCrash || (await NativeBridge.crashGetLast()).trim().isNotEmpty;
      if (hasNativeCrash) {
        if (await lf.exists()) {
          final prev = (await lf.readAsString()).trim();
          if (prev.isNotEmpty) {
            final clipped = prev.length > 3500 ? prev.substring(prev.length - 3500) : prev;
            await pcf.writeAsString(clipped);
          }
        }
      } else {
        if (await pcf.exists()) await pcf.delete();
      }
      // Fresh log file for the new session
      await lf.writeAsString('');

      if (_pendingLines.isNotEmpty) {
        final flush = List<String>.from(_pendingLines);
        _pendingLines.clear();
        for (final line in flush) {
          _enqueueRaw(line);
        }
      }
      info('App', 'Dart start · ${Platform.operatingSystem} ${Platform.operatingSystemVersion}');
    } catch (_) {}
  }

  /// Zero-overhead Flutter UI/Raster frame-jank and freeze monitor.
  static void startFrameMonitor() {
    if (_frameMonitorStarted) return;
    _frameMonitorStarted = true;
    SchedulerBinding.instance.addTimingsCallback((List<FrameTiming> timings) {
      for (final t in timings) {
        _totalFrames++;
        final buildMs = t.buildDuration.inMilliseconds;
        final rasterMs = t.rasterDuration.inMilliseconds;
        final totalMs = t.totalSpan.inMilliseconds;
        if (buildMs > _worstBuildMs) _worstBuildMs = buildMs;
        if (rasterMs > _worstRasterMs) _worstRasterMs = rasterMs;
        if (totalMs > _worstTotalMs) _worstTotalMs = totalMs;
        if (totalMs > 33) _jankFrames++;
        if (totalMs > 100) _severeStalls++;
        if (totalMs > 500) _freezeFrames++;
        if (totalMs >= 250) {
          final now = DateTime.now().millisecondsSinceEpoch;
          if (now - _lastJankLogMs >= 5000) {
            _lastJankLogMs = now;
            warn('Jank', 'frame=${totalMs}ms (build=${buildMs}ms raster=${rasterMs}ms) route=$currentRoute');
          }
        }
      }
    });
  }

  static void setRoute(String routeName) {
    final clean = routeName.trim().isEmpty ? 'unnamed' : routeName.trim();
    if (clean == currentRoute) return;
    currentRoute = clean;
    crumb('Route', clean);
  }

  /// Zero-disk-I/O in-memory ring buffer for high-frequency user/lifecycle breadcrumbs (15-min window).
  static void crumb(String tag, String msg) {
    final now = DateTime.now();
    final clipped = msg.length > 160 ? msg.substring(0, 160) : msg;
    final entry = '${_fmtTs(now)} $tag: $clipped';
    if (_crumbs.length >= _maxCrumbs) _crumbs.removeFirst();
    _crumbs.addLast((now.millisecondsSinceEpoch, entry));
  }

  static void info(String tag, String msg) => _append('I', tag, msg);
  static void warn(String tag, String msg) => _append('W', tag, msg);

  static void error(String tag, String msg, [Object? err, StackTrace? st]) {
    final buf = StringBuffer(msg);
    if (err != null) buf.write('\n$err');
    if (st != null) {
      final s = st.toString();
      buf.write('\n${s.length > 2000 ? s.substring(0, 2000) : s}');
    }
    _append('E', tag, buf.toString());
  }

  /// Captures full FlutterError context (library + failing widget/lifecycle + route + stack).
  static void recordFlutterError(FlutterErrorDetails details) {
    flutterErrorCount++;
    final lib = details.library ?? 'flutter';
    final ctx = details.context?.toDescription() ?? '';
    final header = StringBuffer('[$lib] ');
    if (ctx.isNotEmpty) header.write('$ctx · ');
    header.write('route=$currentRoute · ');
    header.write(details.exceptionAsString());
    error('FlutterError', header.toString(), null, details.stack);
  }

  static void recordChannelError(String method, Object err) {
    channelErrorCount++;
    warn('ChannelErr', '$method -> ${err.toString().replaceAll('\n', ' ')}');
  }

  static void recordMemoryPressure() {
    memoryPressureCount++;
    crumb('MemPressure', 'Flutter didHaveMemoryPressure (#$memoryPressureCount) route=$currentRoute');
    warn('MemPressure', 'Flutter memory pressure #$memoryPressureCount on $currentRoute');
  }

  static void recordRendererCrash() {
    rendererRecoveries++;
    crumb('WebView', 'renderer recovery #$rendererRecoveries');
    warn('WebView', 'renderer recovery #$rendererRecoveries');
  }

  static void recordFatalCrash(String source, String detail) {
    uncaughtErrorCount++;
    final clipped = detail.length > 3200 ? detail.substring(0, 3200) : detail;
    final entry = '=== Fatal Crash · ${DateTime.now().toIso8601String()} · $source (route=$currentRoute) ===\n$clipped\n';
    try {
      _crashFile?.writeAsStringSync(entry, flush: true);
    } catch (_) {}
    _append('F', 'Crash/$source', 'route=$currentRoute · $clipped');
    unawaited(NativeBridge.crashLogEvent('F', source, 'route=$currentRoute · $clipped'));
  }

  /// Strips query strings (which can carry auth tokens), preserving YouTube's `v` parameter.
  static String url(String? raw, {bool incognito = false}) {
    if (incognito) return '<private>';
    if (raw == null || raw.trim().isEmpty) return '-';
    try {
      final uri = Uri.parse(raw.trim());
      final v = uri.queryParameters['v'];
      final host = uri.host.isEmpty ? '?' : uri.host;
      final path = uri.path;
      return v != null && v.isNotEmpty ? '$host$path?v=$v' : '$host$path';
    } catch (_) {
      return '?';
    }
  }

  static String _fmtTs(DateTime dt) {
    String two(int n) => n < 10 ? '0$n' : '$n';
    String three(int n) => n < 10 ? '00$n' : (n < 100 ? '0$n' : '$n');
    return '${two(dt.month)}-${two(dt.day)} ${two(dt.hour)}:${two(dt.minute)}:${two(dt.second)}.${three(dt.millisecond)}';
  }

  static void _append(String level, String tag, String msg) {
    final clipped = msg.length > _maxMsgChars ? msg.substring(0, _maxMsgChars) : msg;
    if (level == 'E' || level == 'F') {
      debugPrint('Aurex/$tag: $clipped');
    }
    final line = '${_fmtTs(DateTime.now())} $level/$tag: $clipped\n';
    if (_logFile == null) {
      if (_pendingLines.length < 60) _pendingLines.add(line);
      return;
    }
    _enqueueRaw(line);
  }

  static void _enqueueRaw(String line) {
    final f = _logFile;
    if (f == null) return;
    _writeChain = _writeChain.then((_) async {
      try {
        await f.writeAsString(line, mode: FileMode.append, flush: false);
        final len = await f.length();
        if (len > _maxFileBytes) {
          final txt = await f.readAsString();
          final cut = txt.indexOf('\n', txt.length ~/ 2);
          await f.writeAsString(cut >= 0 ? txt.substring(cut + 1) : '');
        }
      } catch (_) {}
    });
  }

  static Future<String> readLastCrash() async {
    try {
      final f = _crashFile;
      if (f != null && await f.exists()) {
        final s = (await f.readAsString()).trim();
        if (s.isNotEmpty) return s;
      }
    } catch (_) {}
    return NativeBridge.crashGetLast();
  }

  static Future<String?> consumeLastCrashSummary() async {
    try {
      final f = _crashFile;
      if (f != null && await f.exists()) {
        final txt = (await f.readAsString()).trim();
        await f.delete();
        if (txt.isNotEmpty) {
          return txt.length > 220 ? txt.substring(0, 220) : txt;
        }
      }
    } catch (_) {}
    final nativeCrash = await NativeBridge.crashGetLast();
    return nativeCrash.trim().isEmpty ? null : nativeCrash.trim();
  }

  static Future<void> clear() async {
    _pendingLines.clear();
    _crumbs.clear();
    rendererRecoveries = 0;
    flutterErrorCount = 0;
    uncaughtErrorCount = 0;
    channelErrorCount = 0;
    memoryPressureCount = 0;
    _totalFrames = 0;
    _jankFrames = 0;
    _severeStalls = 0;
    _freezeFrames = 0;
    _worstBuildMs = 0;
    _worstRasterMs = 0;
    _worstTotalMs = 0;
    try {
      final f = _logFile;
      if (f != null && await f.exists()) await f.writeAsString('');
      final cf = _crashFile;
      if (cf != null && await cf.exists()) await cf.delete();
      final pcf = _prevCrashLogFile;
      if (pcf != null && await pcf.exists()) await pcf.delete();
    } catch (_) {}
    await NativeBridge.crashClearLog();
  }

  static Future<String> tail({int maxChars = 6000}) async {
    await _writeChain;
    try {
      final f = _logFile;
      if (f == null || !await f.exists()) return '';
      final txt = await f.readAsString();
      return txt.length > maxChars ? txt.substring(txt.length - maxChars) : txt;
    } catch (_) {
      return '';
    }
  }

  static Future<String> _readPrevCrashSession() async {
    try {
      final pcf = _prevCrashLogFile;
      if (pcf == null || !await pcf.exists()) return '';
      return (await pcf.readAsString()).trim();
    } catch (_) {
      return '';
    }
  }

  static Future<String> collectReport({
    int coldStartMs = 0,
    String perfTierLabel = '',
    String networkLabel = '',
    int cacheBytes = 0,
    Map<String, Object?>? stateSnapshot,
  }) async {
    final results = await Future.wait<String>([
      NativeBridge.crashGetReport(),
      tail(maxChars: 6000),
      _readPrevCrashSession(),
    ]);
    final nativeRep = results[0].trim();
    final dartTail = results[1].trim();
    final prevDartCrash = results[2].trim();

    final sb = StringBuffer();
    if (nativeRep.isNotEmpty) {
      sb.writeln(nativeRep);
    } else {
      sb.writeln('=== Aurex Browser Diagnostic Report · ${DateTime.now().toIso8601String()} ===');
    }
    sb.writeln('\n--- Flutter Runtime & Frame Health ---');
    if (perfTierLabel.isNotEmpty) {
      sb.writeln('Perf: $perfTierLabel · FlutterFirstFrame=${coldStartMs}ms · Net=${networkLabel.isEmpty ? "-" : networkLabel}');
    }
    try {
      final imgCache = PaintingBinding.instance.imageCache;
      final curMb = (imgCache.currentSizeBytes / 1048576).toStringAsFixed(1);
      final maxMb = (imgCache.maximumSizeBytes / 1048576).toStringAsFixed(0);
      sb.writeln('ImageCache: ${imgCache.currentSize}/${imgCache.maximumSize} imgs ($curMb / $maxMb MB)');
    } catch (_) {}
    final jankPct = _totalFrames > 0 ? ((_jankFrames * 100.0) / _totalFrames).toStringAsFixed(1) : '0.0';
    sb.writeln(
      'Frames: $_totalFrames · jank(>33ms)=$_jankFrames ($jankPct%) · stalls(>100ms)=$_severeStalls · freezes(>500ms)=$_freezeFrames · worst(build=${_worstBuildMs}ms raster=${_worstRasterMs}ms total=${_worstTotalMs}ms)',
    );
    sb.writeln(
      'Dart Anomalies: flutterErr=$flutterErrorCount · uncaught=$uncaughtErrorCount · channelErr=$channelErrorCount · memPressure=$memoryPressureCount · rendererRecoveries=$rendererRecoveries · route=$currentRoute',
    );

    if (stateSnapshot != null && stateSnapshot.isNotEmpty) {
      sb.writeln('\n--- Live State ---');
      for (final e in stateSnapshot.entries) {
        sb.writeln('${e.key}: ${e.value}');
      }
    }

    final cutoff = DateTime.now().millisecondsSinceEpoch - _windowMs;
    final recentCrumbs = _crumbs.where((e) => e.$1 >= cutoff).map((e) => e.$2).toList();
    if (recentCrumbs.isNotEmpty) {
      sb.writeln('\n--- Action Breadcrumbs (last 15m · ${recentCrumbs.length}) ---');
      for (final c in recentCrumbs) {
        sb.writeln(c);
      }
    }

    if (prevDartCrash.isNotEmpty) {
      sb.writeln('\n--- Previous Crashed Flutter Session (preserved) ---');
      sb.writeln(prevDartCrash);
    }

    if (dartTail.isNotEmpty) {
      sb.writeln('\n--- Session Flutter Events ---');
      sb.writeln(dartTail);
    }
    return sb.toString();
  }

  static Future<bool> copyToClipboard(String text) async {
    try {
      final clipped = text.length > 200000 ? text.substring(text.length - 200000) : text;
      await Clipboard.setData(ClipboardData(text: clipped));
      return true;
    } catch (_) {
      return false;
    }
  }
}
