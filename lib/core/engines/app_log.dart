import 'dart:async';
import 'dart:collection';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' show FrameTiming, PlatformDispatcher;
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

  // Session anomaly & allocation-free microsecond frame-health monitor.
  // Histogram layout (256 buckets, 1 KB per series, 0 heap allocs per frame):
  //   0..199 : 0..19,999 us   (100 us / 0.1 ms resolution — covers 120/90/60 Hz)
  // 200..239 : 20..99.9 ms    (2,000 us / 2 ms resolution)
  // 240..254 : 100..849 ms    (50,000 us / 50 ms resolution)
  //      255 : >= 850 ms
  static const int _histBuckets = 256;
  static final Uint32List _buildHist = Uint32List(_histBuckets);
  static final Uint32List _rasterHist = Uint32List(_histBuckets);
  static final Uint32List _totalHist = Uint32List(_histBuckets);
  static TimingsCallback? _timingsCallback;

  static int rendererRecoveries = 0;
  static int flutterErrorCount = 0;
  static int uncaughtErrorCount = 0;
  static int channelErrorCount = 0;
  static int memoryPressureCount = 0;
  static double _refreshRateHz = 60.0;
  static int _budgetUs = 16667;
  static int _budget2xUs = 33334;
  static int _totalFrames = 0;
  static int _buildOver1x = 0;
  static int _buildOver2x = 0;
  static int _rasterOver1x = 0;
  static int _rasterOver2x = 0;
  static int _totalOver1x = 0;
  static int _totalOver2x = 0;
  static int _severeStalls = 0; // >100,000 us
  static int _freezeFrames = 0; // >500,000 us
  static int _worstBuildUs = 0;
  static int _worstRasterUs = 0;
  static int _worstTotalUs = 0;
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

  static int _bucketForUs(int us) {
    if (us <= 0) return 0;
    if (us < 20000) return us ~/ 100;
    if (us < 100000) return 200 + ((us - 20000) ~/ 2000);
    if (us < 850000) return 240 + ((us - 100000) ~/ 50000);
    return 255;
  }

  static int _bucketUpperUs(int bucket) {
    if (bucket < 200) return (bucket + 1) * 100;
    if (bucket < 240) return 20000 + ((bucket - 199) * 2000);
    if (bucket < 255) return 100000 + ((bucket - 239) * 50000);
    return 850000;
  }

  static int _percentileUs(Uint32List hist, int count, double p) {
    if (count <= 0) return 0;
    final target = (count * p).ceil().clamp(1, count);
    var acc = 0;
    for (var i = 0; i < _histBuckets; i++) {
      acc += hist[i];
      if (acc >= target) return _bucketUpperUs(i);
    }
    return _bucketUpperUs(_histBuckets - 1);
  }

  /// Refreshes the cached frame budget from the active display refresh rate.
  /// Called outside the per-frame timings callback so frame recording stays allocation-free.
  static void refreshFrameBudget([double? overrideHz]) {
    double hz = overrideHz ?? 0.0;
    if (hz <= 0.0) {
      try {
        final displays = PlatformDispatcher.instance.displays;
        if (displays.isNotEmpty) {
          hz = displays.first.refreshRate;
        }
      } catch (_) {}
    }
    if (hz.isNaN || hz.isInfinite || hz < 24.0 || hz > 480.0) {
      hz = 60.0;
    }
    _refreshRateHz = hz;
    _budgetUs = (1000000.0 / hz).round();
    _budget2xUs = _budgetUs * 2;
  }

  /// Records one frame's build, raster, and total durations in microseconds.
  /// Strictly allocation-free on the hot path.
  @visibleForTesting
  static void recordFrameSampleUs(int buildUs, int rasterUs, int totalUs) {
    final b = buildUs < 0 ? 0 : buildUs;
    final r = rasterUs < 0 ? 0 : rasterUs;
    final tot = totalUs < 0 ? 0 : totalUs;
    _totalFrames++;
    _buildHist[_bucketForUs(b)]++;
    _rasterHist[_bucketForUs(r)]++;
    _totalHist[_bucketForUs(tot)]++;
    if (b > _worstBuildUs) _worstBuildUs = b;
    if (r > _worstRasterUs) _worstRasterUs = r;
    if (tot > _worstTotalUs) _worstTotalUs = tot;
    final b1 = _budgetUs;
    final b2 = _budget2xUs;
    if (b > b1) _buildOver1x++;
    if (b > b2) _buildOver2x++;
    if (r > b1) _rasterOver1x++;
    if (r > b2) _rasterOver2x++;
    if (tot > b1) _totalOver1x++;
    if (tot > b2) _totalOver2x++;
    if (tot > 100000) _severeStalls++;
    if (tot > 500000) _freezeFrames++;
    if (tot >= 250000) {
      final now = DateTime.now().millisecondsSinceEpoch;
      if (now - _lastJankLogMs >= 5000) {
        _lastJankLogMs = now;
        warn(
          'Jank',
          'frame=${(tot / 1000.0).toStringAsFixed(1)}ms (build=${(b / 1000.0).toStringAsFixed(1)}ms raster=${(r / 1000.0).toStringAsFixed(1)}ms budget=${(_budgetUs / 1000.0).toStringAsFixed(2)}ms) route=$currentRoute',
        );
      }
    }
  }

  /// Zero-allocation-per-frame Flutter UI/Raster microsecond frame monitor.
  static void startFrameMonitor() {
    if (_frameMonitorStarted) return;
    _frameMonitorStarted = true;
    refreshFrameBudget();
    void onTimings(List<FrameTiming> timings) {
      for (var i = 0; i < timings.length; i++) {
        final t = timings[i];
        recordFrameSampleUs(
          t.buildDuration.inMicroseconds,
          t.rasterDuration.inMicroseconds,
          t.totalSpan.inMicroseconds,
        );
      }
    }
    _timingsCallback = onTimings;
    SchedulerBinding.instance.addTimingsCallback(onTimings);
  }

  static void stopFrameMonitor() {
    if (!_frameMonitorStarted) return;
    final cb = _timingsCallback;
    if (cb != null) {
      SchedulerBinding.instance.removeTimingsCallback(cb);
      _timingsCallback = null;
    }
    _frameMonitorStarted = false;
  }

  static void resetFrameStats({double? overrideHz}) {
    _totalFrames = 0;
    _buildOver1x = 0;
    _buildOver2x = 0;
    _rasterOver1x = 0;
    _rasterOver2x = 0;
    _totalOver1x = 0;
    _totalOver2x = 0;
    _severeStalls = 0;
    _freezeFrames = 0;
    _worstBuildUs = 0;
    _worstRasterUs = 0;
    _worstTotalUs = 0;
    _buildHist.fillRange(0, _histBuckets, 0);
    _rasterHist.fillRange(0, _histBuckets, 0);
    _totalHist.fillRange(0, _histBuckets, 0);
    refreshFrameBudget(overrideHz);
  }

  static Map<String, Object> frameStatsSnapshot() {
    final n = _totalFrames;
    return <String, Object>{
      'refreshHz': _refreshRateHz,
      'budgetUs': _budgetUs,
      'budget2xUs': _budget2xUs,
      'frames': n,
      'buildP50Us': _percentileUs(_buildHist, n, 0.50),
      'buildP90Us': _percentileUs(_buildHist, n, 0.90),
      'buildP95Us': _percentileUs(_buildHist, n, 0.95),
      'buildP99Us': _percentileUs(_buildHist, n, 0.99),
      'buildWorstUs': _worstBuildUs,
      'buildOver1x': _buildOver1x,
      'buildOver2x': _buildOver2x,
      'rasterP50Us': _percentileUs(_rasterHist, n, 0.50),
      'rasterP90Us': _percentileUs(_rasterHist, n, 0.90),
      'rasterP95Us': _percentileUs(_rasterHist, n, 0.95),
      'rasterP99Us': _percentileUs(_rasterHist, n, 0.99),
      'rasterWorstUs': _worstRasterUs,
      'rasterOver1x': _rasterOver1x,
      'rasterOver2x': _rasterOver2x,
      'totalP50Us': _percentileUs(_totalHist, n, 0.50),
      'totalP90Us': _percentileUs(_totalHist, n, 0.90),
      'totalP95Us': _percentileUs(_totalHist, n, 0.95),
      'totalP99Us': _percentileUs(_totalHist, n, 0.99),
      'totalWorstUs': _worstTotalUs,
      'totalOver1x': _totalOver1x,
      'totalOver2x': _totalOver2x,
      'severeStalls': _severeStalls,
      'freezeFrames': _freezeFrames,
    };
  }

  static String _fmtMsFromUs(int us) => (us / 1000.0).toStringAsFixed(2);
  static String _fmtPct(int part, int total) =>
      total > 0 ? ((part * 100.0) / total).toStringAsFixed(1) : '0.0';

  static String frameStatsSummary() {
    final n = _totalFrames;
    final bp50 = _fmtMsFromUs(_percentileUs(_buildHist, n, 0.50));
    final bp95 = _fmtMsFromUs(_percentileUs(_buildHist, n, 0.95));
    final bp99 = _fmtMsFromUs(_percentileUs(_buildHist, n, 0.99));
    final bMax = _fmtMsFromUs(_worstBuildUs);
    final rp50 = _fmtMsFromUs(_percentileUs(_rasterHist, n, 0.50));
    final rp95 = _fmtMsFromUs(_percentileUs(_rasterHist, n, 0.95));
    final rp99 = _fmtMsFromUs(_percentileUs(_rasterHist, n, 0.99));
    final rMax = _fmtMsFromUs(_worstRasterUs);
    final tp95 = _fmtMsFromUs(_percentileUs(_totalHist, n, 0.95));
    final tMax = _fmtMsFromUs(_worstTotalUs);
    return 'Frames: $n @ ${_refreshRateHz.toStringAsFixed(1)}Hz (budget=${_budgetUs}us / 2x=${_budget2xUs}us)\n'
        '  Build : p50=${bp50}ms p95=${bp95}ms p99=${bp99}ms max=${bMax}ms · >1x=$_buildOver1x (${_fmtPct(_buildOver1x, n)}%) · >2x=$_buildOver2x (${_fmtPct(_buildOver2x, n)}%)\n'
        '  Raster: p50=${rp50}ms p95=${rp95}ms p99=${rp99}ms max=${rMax}ms · >1x=$_rasterOver1x (${_fmtPct(_rasterOver1x, n)}%) · >2x=$_rasterOver2x (${_fmtPct(_rasterOver2x, n)}%)\n'
        '  Total : p95=${tp95}ms max=${tMax}ms · >1x=$_totalOver1x (${_fmtPct(_totalOver1x, n)}%) · >2x=$_totalOver2x (${_fmtPct(_totalOver2x, n)}%) · stalls(>100ms)=$_severeStalls · freezes(>500ms)=$_freezeFrames';
  }

  static void setRoute(String routeName) {
    final clean = routeName.trim().isEmpty ? 'unnamed' : routeName.trim();
    if (clean == currentRoute) return;
    currentRoute = clean;
    refreshFrameBudget();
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
    resetFrameStats();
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
    sb.writeln(frameStatsSummary());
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
