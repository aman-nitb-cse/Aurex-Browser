import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import '../aurex_prefs.dart';
import '../browser_models.dart';
import '../rust_core_ffi.dart';
import 'fast_transport.dart';
import 'host_policy.dart';
import 'perf_tools.dart';

class WorkerStallException implements Exception {
  final String reason;
  const WorkerStallException(this.reason);
  @override
  String toString() => 'WorkerStallException: $reason';
}

enum NetSpeedTier { ultraSlow, slow, medium, fast, ultra }

class ChunkScheduler {
  static const int minMultiPartBytes = 256 * 1024;
  static const int minSplitRemainingBytes = 256 * 1024;
  static const int minHalfSplitBytes = 128 * 1024;
  static const int maxDynamicChunks = 80;
  static const int writeBufferBytes = 512 * 1024;
  static const int ultraWriteBufferBytes = 1024 * 1024;
  static const int lowRamWriteBufferBytes = 256 * 1024;
  static const int maxPreallocateBytes = 64 * 1024 * 1024 * 1024;
  static const int maxSegmentBytes = 32 * 1024 * 1024;
  static const int maxPoolConnectionsPerDownload = 48;
  static const int _speedPersistTtlMs = 15 * 60 * 1000;
  static const String _kPrefSpeedBps = 'dl_net_ewma_bps_v2';
  static const String _kPrefSpeedAtMs = 'dl_net_ewma_at_v2';
  static const String _kPrefTransport = 'dl_net_transport_v2';

  static final Random _jitterRng = Random();
  static final Map<String, Future<void>> _ckptLocks = <String, Future<void>>{};

  /// Live EWMA measured download throughput (bytes/sec) across active downloads.
  static double _ewmaBps = 0.0;
  static int _lastSpeedAtMs = 0;
  static int _lastPersistAtMs = 0;
  static String _lastTransport = 'unknown';
  static double _probeRttEwmaMs = 0.0;
  static int _lastProbeRttAtMs = 0;

  static double get measuredBps => _ewmaBps;
  static bool get isDataSaverActive => NetworkAdvisor.latestSync?.dataSaver == true;
  static bool get isThermalOrPowerConstrained =>
      AurexPerfTier.instance.thermalWarm || AurexPerfTier.instance.powerSaveMode;

  /// Restores recent network speed profile on app start to eliminate cold-start guesswork.
  static Future<void> initFromPrefs() async {
    try {
      final snap = await NetworkAdvisor.readSnap();
      _lastTransport = snap.transport;
      final sp = await AurexPrefs.get();
      final savedBps = sp.getDouble(_kPrefSpeedBps) ?? 0.0;
      final savedAt = sp.getInt(_kPrefSpeedAtMs) ?? 0;
      final savedTransport = sp.getString(_kPrefTransport) ?? 'unknown';
      final now = DateTime.now().millisecondsSinceEpoch;
      if (savedBps > 0 &&
          (now - savedAt) <= _speedPersistTtlMs &&
          (savedTransport == snap.transport || savedTransport == 'unknown' || snap.transport == 'unknown')) {
        _ewmaBps = savedBps;
        _lastSpeedAtMs = savedAt;
      }
    } catch (_) {}
  }

  /// Called immediately when Android ConnectivityManager reports a network/transport change.
  static void onNetworkProfileChanged(Map<String, dynamic> info) {
    final prevTransport = _lastTransport;
    final snap = NetworkAdvisor.updateFromNativeEvent(info);
    final nextTransport = snap.transport;
    final switched = prevTransport != 'unknown' && nextTransport != 'unknown' && prevTransport != nextTransport;
    if (switched || snap.dataSaver || !snap.online) {
      _ewmaBps = 0.0;
      _lastSpeedAtMs = 0;
      _probeRttEwmaMs = 0.0;
      _lastProbeRttAtMs = 0;
    }
    _lastTransport = nextTransport;
  }

  /// Records probe TTFB/RTT (ms) to guide cold-start concurrency before bulk bytes arrive.
  static void recordProbeRtt(int rttMs) {
    if (rttMs <= 0 || rttMs > 30000) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (_probeRttEwmaMs <= 0 || (now - _lastProbeRttAtMs) > 120000) {
      _probeRttEwmaMs = rttMs.toDouble();
    } else {
      _probeRttEwmaMs = _probeRttEwmaMs * 0.65 + rttMs * 0.35;
    }
    _lastProbeRttAtMs = now;
  }

  static void recordThroughput(double totalBps) {
    if (totalBps <= 0) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (_ewmaBps <= 0 || now - _lastSpeedAtMs > 90000) {
      _ewmaBps = totalBps;
    } else {
      _ewmaBps = _ewmaBps * 0.72 + totalBps * 0.28;
    }
    _lastSpeedAtMs = now;
    if (now - _lastPersistAtMs >= 5000) {
      _lastPersistAtMs = now;
      final snapTransport = NetworkAdvisor.latestSync?.transport ?? _lastTransport;
      final bpsSnapshot = _ewmaBps;
      unawaited(AurexPrefs.get().then((sp) async {
        await sp.setDouble(_kPrefSpeedBps, bpsSnapshot);
        await sp.setInt(_kPrefSpeedAtMs, now);
        await sp.setString(_kPrefTransport, snapTransport);
      }).catchError((_) {}));
    }
  }

  static NetSpeedTier get currentSpeedTier {
    final snap = NetworkAdvisor.latestSync;
    if (snap != null && snap.dataSaver) return NetSpeedTier.ultraSlow;

    final now = DateTime.now().millisecondsSinceEpoch;
    final hasFreshSpeed = _ewmaBps > 0 && (now - _lastSpeedAtMs) <= _speedPersistTtlMs;
    if (hasFreshSpeed) {
      if (_ewmaBps >= 15 * 1024 * 1024) return NetSpeedTier.ultra;  // >= 15 MB/s (Fiber / 5G mmWave)
      if (_ewmaBps >= 4 * 1024 * 1024) return NetSpeedTier.fast;    // 4–15 MB/s (5G / Fast Broadband)
      if (_ewmaBps >= 600 * 1024) return NetSpeedTier.medium;       // 600 KB/s – 4 MB/s (Normal 4G / Wi-Fi)
      if (_ewmaBps >= 200 * 1024) return NetSpeedTier.slow;         // 200–600 KB/s (Slow / Congested 4G)
      return NetSpeedTier.ultraSlow;                                // < 200 KB/s (2G / Weak 3G)
    }

    // Cold-start tier from Android NetworkCapabilities + probe RTT.
    NetSpeedTier tier = NetSpeedTier.medium;
    if (snap != null) {
      final kbps = snap.downstreamKbps;
      if (snap.slow) {
        tier = (kbps > 0 && kbps <= 600) ? NetSpeedTier.ultraSlow : NetSpeedTier.slow;
      } else if (kbps > 0) {
        if (kbps >= 120000) {
          tier = NetSpeedTier.ultra;
        } else if (kbps >= 35000) {
          tier = NetSpeedTier.fast;
        } else if (kbps >= 6000) {
          tier = NetSpeedTier.medium;
        } else if (kbps >= 1500) {
          tier = NetSpeedTier.slow;
        } else {
          tier = NetSpeedTier.ultraSlow;
        }
      }
    }

    if (_probeRttEwmaMs > 0 && (now - _lastProbeRttAtMs) <= 120000) {
      if (_probeRttEwmaMs >= 1400 && tier.index > NetSpeedTier.ultraSlow.index) {
        tier = NetSpeedTier.ultraSlow;
      } else if (_probeRttEwmaMs >= 650 && tier.index > NetSpeedTier.slow.index) {
        tier = NetSpeedTier.slow;
      }
    }
    return tier;
  }

  /// Scales Rust streaming sub-window dynamically from 128 KB (ultraSlow) up to 10 MB (Ultra Fiber/5G).
  static int rustSubWindowBytes(double chunkSpeedBps) {
    final tier = currentSpeedTier;
    if (tier == NetSpeedTier.ultraSlow) return 128 * 1024;
    final eff = max(chunkSpeedBps, _ewmaBps * 0.25);
    if (eff >= 40 * 1024 * 1024 && !AurexPerfTier.instance.lightGpu) return 10 * 1024 * 1024;
    if (eff >= 25 * 1024 * 1024 && !AurexPerfTier.instance.lightGpu) return 6 * 1024 * 1024;
    if (eff >= 15 * 1024 * 1024) return 4 * 1024 * 1024;
    if (eff >= 6 * 1024 * 1024) return 2 * 1024 * 1024;
    if (eff >= 2 * 1024 * 1024) return 1024 * 1024;
    if (eff >= 600 * 1024) return 512 * 1024;
    if (eff >= 200 * 1024) return 256 * 1024;
    return 128 * 1024;
  }

  /// Dynamic Rust FFI sub-window timeout so slow links never falsely trip the Rust circuit-breaker.
  static int rustWindowTimeoutMs(int windowBytes, double chunkSpeedBps) {
    final effBps = max(max(chunkSpeedBps, _ewmaBps * 0.25), 64 * 1024.0);
    final estMs = ((windowBytes / effBps) * 3.2 * 1000.0).round();
    final minMs = switch (currentSpeedTier) {
      NetSpeedTier.ultraSlow => 26000,
      NetSpeedTier.slow => 20000,
      NetSpeedTier.medium => 16000,
      NetSpeedTier.fast => 14000,
      NetSpeedTier.ultra => 12000,
    };
    return estMs.clamp(minMs, 35000);
  }

  /// Tier-aware stall cutoff for HTTP sockets and stream segments.
  static int stallCutoffMs({bool smallRemaining = false}) {
    final base = switch (currentSpeedTier) {
      NetSpeedTier.ultraSlow => 32000,
      NetSpeedTier.slow => 24000,
      NetSpeedTier.medium => 16000,
      NetSpeedTier.fast => 12000,
      NetSpeedTier.ultra => 10000,
    };
    return smallRemaining ? max(9000, (base * 0.8).round()) : base;
  }

  /// Tier-aware HLS/DASH hedged request trigger (null = hedging disabled to save slow/metered data).
  static int? streamHedgeTriggerMs() {
    if (isDataSaverActive) return null;
    return switch (currentSpeedTier) {
      NetSpeedTier.ultraSlow => null,
      NetSpeedTier.slow => 4500,
      NetSpeedTier.medium => 2000,
      NetSpeedTier.fast => 1200,
      NetSpeedTier.ultra => 900,
    };
  }

  static int maxDynamicChunksForTier() => switch (currentSpeedTier) {
        NetSpeedTier.ultraSlow => 12,
        NetSpeedTier.slow => 24,
        NetSpeedTier.medium => 48,
        NetSpeedTier.fast => 64,
        NetSpeedTier.ultra => maxDynamicChunks,
      };

  static int effectiveWriteBufferBytes() {
    if (AurexPerfTier.instance.lightGpu || isThermalOrPowerConstrained || currentSpeedTier == NetSpeedTier.ultraSlow) {
      return lowRamWriteBufferBytes;
    }
    return currentSpeedTier == NetSpeedTier.ultra ? ultraWriteBufferBytes : writeBufferBytes;
  }

  static int effectivePoolCap() {
    if (isDataSaverActive) return 6;
    if (AurexPerfTier.instance.lightGpu || isThermalOrPowerConstrained) return 16;
    return maxPoolConnectionsPerDownload;
  }

  /// Clean 8-grid aligned initial part count (1, 2, 4, 8, 16, 24, 32, 48, 64).
  static int computeInitialPartCount(int totalBytes, int configuredMaxParts, {String url = ''}) {
    if (totalBytes < minMultiPartBytes) return 1;
    if (configuredMaxParts == 1) return 1;
    if (url.isNotEmpty && HostPolicy.isHandsOffHost(url)) {
      return min(2, max(1, totalBytes ~/ minMultiPartBytes));
    }
    const oneMb = 1024 * 1024;
    const twoMb = 2 * 1024 * 1024;
    const eightMb = 8 * 1024 * 1024;
    const thirtyMb = 30 * 1024 * 1024;
    const twoHundredMb = 200 * 1024 * 1024;
    const oneGb = 1024 * 1024 * 1024;
    final low = AurexPerfTier.instance.lightGpu;
    final tier = currentSpeedTier;
    final int autoParts;
    if (totalBytes >= oneGb) {
      autoParts = low
          ? 16
          : switch (tier) {
              NetSpeedTier.ultraSlow => 8,
              NetSpeedTier.slow => 16,
              NetSpeedTier.medium => 32,
              NetSpeedTier.fast => 48,
              NetSpeedTier.ultra => 64,
            };
    } else if (totalBytes >= twoHundredMb) {
      autoParts = low
          ? 16
          : switch (tier) {
              NetSpeedTier.ultraSlow => 8,
              NetSpeedTier.slow => 16,
              NetSpeedTier.medium => 24,
              NetSpeedTier.fast => 32,
              NetSpeedTier.ultra => 48,
            };
    } else if (totalBytes >= thirtyMb) {
      autoParts = low
          ? 16
          : switch (tier) {
              NetSpeedTier.ultraSlow => 8,
              NetSpeedTier.slow => 8,
              NetSpeedTier.medium => 16,
              NetSpeedTier.fast => 16,
              NetSpeedTier.ultra => 24,
            };
    } else if (totalBytes >= eightMb) {
      autoParts = switch (tier) {
        NetSpeedTier.ultraSlow => 4,
        NetSpeedTier.slow => 8,
        NetSpeedTier.medium => 16,
        NetSpeedTier.fast => 16,
        NetSpeedTier.ultra => 16,
      };
    } else if (totalBytes >= twoMb) {
      autoParts = tier == NetSpeedTier.ultraSlow ? 4 : 8;
    } else if (totalBytes >= oneMb) {
      autoParts = tier == NetSpeedTier.ultraSlow ? 2 : 4;
    } else {
      autoParts = tier == NetSpeedTier.ultraSlow ? 1 : 2;
    }
    final maxCap = low ? 16 : 64;
    final target = configuredMaxParts <= 0 ? autoParts : configuredMaxParts.clamp(1, maxCap);
    final maxBySize = max(1, totalBytes ~/ (128 * 1024));
    return min(target, maxBySize);
  }

  static int computeMaxWorkers(int totalBytes, int partCount, {String url = ''}) {
    if (partCount <= 1) return 1;
    if (url.isNotEmpty && HostPolicy.isHandsOffHost(url)) {
      return min(partCount, 2);
    }
    if (isDataSaverActive) {
      return min(partCount, 3);
    }
    final low = AurexPerfTier.instance.lightGpu;
    final tier = currentSpeedTier;
    int rawCap;
    if (url.isNotEmpty && FastHeaders.isGoogleVideoUrl(url)) {
      rawCap = switch (tier) {
        NetSpeedTier.ultraSlow => 2,
        NetSpeedTier.slow => low ? 2 : 3,
        NetSpeedTier.medium => low ? 3 : 5,
        NetSpeedTier.fast => low ? 4 : 6,
        NetSpeedTier.ultra => low ? 4 : 8,
      };
    } else if (tier == NetSpeedTier.ultraSlow) {
      rawCap = totalBytes < 8 * 1024 * 1024 ? 2 : 3;
    } else if (tier == NetSpeedTier.slow) {
      rawCap = totalBytes < 8 * 1024 * 1024 ? 3 : (low ? 4 : 6);
    } else if (totalBytes < 4 * 1024 * 1024) {
      rawCap = tier == NetSpeedTier.ultra ? 6 : 4;
    } else if (totalBytes < 32 * 1024 * 1024) {
      rawCap = tier == NetSpeedTier.ultra ? 12 : (tier == NetSpeedTier.fast ? 10 : 8);
    } else if (totalBytes < 128 * 1024 * 1024) {
      rawCap = low ? 8 : (tier == NetSpeedTier.ultra ? 20 : (tier == NetSpeedTier.fast ? 16 : 12));
    } else if (totalBytes < 250 * 1024 * 1024) {
      rawCap = low ? 8 : (tier == NetSpeedTier.ultra ? 24 : (tier == NetSpeedTier.fast ? 20 : 14));
    } else if (totalBytes < 1024 * 1024 * 1024) {
      rawCap = low ? 10 : (tier == NetSpeedTier.ultra ? 32 : (tier == NetSpeedTier.fast ? 24 : 16));
    } else {
      rawCap = low
          ? 10
          : (tier == NetSpeedTier.ultra || AurexPerfTier.instance.tier == AurexPerfTier.tierHigh ? 32 : 24);
    }

    if (isThermalOrPowerConstrained && rawCap > 2) {
      rawCap = max(2, (rawCap * 0.6).round());
    }
    return min(partCount, rawCap).clamp(1, partCount);
  }

  static List<DlChunk> buildInitialChunks(int totalBytes, int partCount) {
    final count = partCount.clamp(1, 64);
    final chunkSize = (totalBytes / count).ceil();
    final built = <DlChunk>[];
    for (var i = 0; i < count; i++) {
      final start = i * chunkSize;
      if (start >= totalBytes) break;
      final end = min(totalBytes - 1, start + chunkSize - 1);
      built.add(DlChunk(start: start, end: end));
    }
    return built;
  }

  /// Desktop IDM-grade dynamic work-stealing: splits stragglers down to 256 KB with
  /// 1.2s ETA sensitivity and speed-weighted 70/30 stealing from slow/stalled sockets.
  static DlChunk? stealFromLargest(
    List<DlChunk> chunks, {
    Map<DlChunk, double>? activeSpeeds,
    int? minRemainingBytes,
    int? minHalfBytes,
  }) {
    if (isDataSaverActive) return null;
    if (chunks.length >= maxDynamicChunksForTier()) return null;
    final minRem = minRemainingBytes ?? minSplitRemainingBytes;
    final minHalf = minHalfBytes ?? minHalfSplitBytes;
    var avgSpeed = 0.0;
    if (activeSpeeds != null && activeSpeeds.isNotEmpty) {
      var sum = 0.0;
      var cnt = 0;
      for (final s in activeSpeeds.values) {
        if (s > 1024.0) {
          sum += s;
          cnt++;
        }
      }
      if (cnt > 0) avgSpeed = sum / cnt;
    }
    DlChunk? best;
    var bestScore = -1.0;
    var bestIsSlowStraggler = false;
    for (final c in chunks) {
      if (c.completed) continue;
      final rem = c.remaining;
      if (rem < minRem) continue;
      final isUnhealthy = c.state == DlChunkState.stalled ||
          c.state == DlChunkState.retrying ||
          c.state == DlChunkState.connecting;
      final double score;
      var slowStraggler = isUnhealthy;
      if (activeSpeeds != null) {
        final spd = activeSpeeds[c];
        if (spd != null && spd > 1024.0) {
          final etaSec = rem / max(16384.0, spd);
          if (avgSpeed > 32768.0 && spd < avgSpeed * 0.45) {
            slowStraggler = true;
          }
          // Skip healthy fast chunks that will already finish in < 1.2s.
          if (!slowStraggler && etaSec < 1.2) continue;
          score = slowStraggler ? (etaSec * 1.8) : etaSec;
        } else {
          slowStraggler = true;
          score = rem / 98304.0;
        }
      } else {
        score = rem.toDouble();
      }
      if (score > bestScore) {
        bestScore = score;
        best = c;
        bestIsSlowStraggler = slowStraggler;
      }
    }
    if (best == null) return null;
    final rem = best.remaining;
    // Steal 70% from slow/stalled stragglers so the fast idle worker takes the bulk;
    // use an even 50/50 split for healthy active chunks.
    final rawKeep = bestIsSlowStraggler ? (rem * 3) ~/ 10 : rem ~/ 2;
    final alignedKeep = max(minHalf, (rawKeep ~/ 16384) * 16384);
    final stolenBytes = rem - alignedKeep;
    if (stolenBytes < minHalf) return null;
    final splitAt = best.currentOffset + alignedKeep;
    if (splitAt <= best.currentOffset || splitAt > best.end) return null;
    final stolenEnd = best.end;
    best.end = splitAt - 1;
    final stolen = DlChunk(start: splitAt, end: stolenEnd);
    chunks.add(stolen);
    return stolen;
  }

  static Duration computeRetryDelay({
    required int attempt,
    int? statusCode,
    String? retryAfterHeader,
  }) {
    final jitterMs = _jitterRng.nextInt(180);
    if (retryAfterHeader != null && retryAfterHeader.isNotEmpty) {
      final trimmed = retryAfterHeader.trim();
      final secs = int.tryParse(trimmed);
      if (secs != null && secs > 0) {
        return Duration(milliseconds: secs.clamp(1, 12) * 1000 + jitterMs);
      }
      try {
        final target = HttpDate.parse(trimmed);
        final diffSec = target.difference(DateTime.now().toUtc()).inSeconds;
        if (diffSec > 0) {
          return Duration(milliseconds: diffSec.clamp(1, 12) * 1000 + jitterMs);
        }
      } catch (_) {}
    }
    final baseMs = (statusCode == 429 || statusCode == 503) ? 850 : 280;
    final expMs = baseMs * (1 << attempt.clamp(0, 4)) + jitterMs;
    return Duration(milliseconds: expMs.clamp(220, 10000));
  }

  static bool isLikelyExpiredUrlStatus(int statusCode) => statusCode == 403 || statusCode == 410;

  static String tempDataPath(String finalPath) => '$finalPath.axdl';
  static String checkpointPath(String finalPath) => '$finalPath.axdl.meta';

  static Future<void> writeCheckpoint({
    required String finalPath,
    required String url,
    required int totalBytes,
    required List<DlChunk> chunks,
    String? etag,
    String? resolvedUrl,
  }) {
    final snapshot = chunks.map((c) => [c.start, c.end, c.done]).toList(growable: false);
    final prev = _ckptLocks[finalPath] ?? Future<void>.value();
    final next = prev.catchError((_) {}).then((_) async {
      try {
        final metaPath = checkpointPath(finalPath);
        final tmp = File('$metaPath.tmp');
        final payload = jsonEncode({
          'v': 3,
          'url': url,
          'total': totalBytes,
          if (etag != null && etag.isNotEmpty) 'etag': etag,
          if (resolvedUrl != null && resolvedUrl.isNotEmpty && resolvedUrl != url) 'resolvedUrl': resolvedUrl,
          'chunks': snapshot,
        });
        await tmp.writeAsString(payload, flush: true);
        await tmp.rename(metaPath);
      } catch (_) {}
    });
    _ckptLocks[finalPath] = next;
    next.whenComplete(() {
      if (identical(_ckptLocks[finalPath], next)) {
        _ckptLocks.remove(finalPath);
      }
    });
    return next;
  }

  static Future<({int totalBytes, String? etag, String? resolvedUrl, List<DlChunk> chunks})?> readCheckpoint(
    String finalPath,
  ) async {
    try {
      final dataFile = File(tempDataPath(finalPath));
      final metaFile = File(checkpointPath(finalPath));
      if (!await dataFile.exists() || !await metaFile.exists()) return null;
      final decoded = jsonDecode(await metaFile.readAsString());
      if (decoded is! Map) return null;
      final total = (decoded['total'] as num?)?.toInt() ?? -1;
      if (total <= 0) return null;
      final rawList = decoded['chunks'];
      if (rawList is! List || rawList.isEmpty) return null;
      final chunks = <DlChunk>[];
      for (final entry in rawList) {
        if (entry is List && entry.length >= 3) {
          final s = (entry[0] as num).toInt();
          final e = (entry[1] as num).toInt();
          final d = (entry[2] as num).toInt();
          if (s >= 0 && e >= s && e < total) {
            final len = (e - s) + 1;
            chunks.add(DlChunk(start: s, end: e, done: d.clamp(0, len)));
          }
        }
      }
      if (chunks.isEmpty) return null;
      chunks.sort((a, b) => a.start.compareTo(b.start));
      for (var i = 1; i < chunks.length; i++) {
        if (chunks[i].start <= chunks[i - 1].end) return null;
      }
      return (
        totalBytes: total,
        etag: decoded['etag'] as String?,
        resolvedUrl: decoded['resolvedUrl'] as String?,
        chunks: chunks,
      );
    } catch (_) {
      return null;
    }
  }

  static Future<void> cleanupSidecars(String finalPath) async {
    for (final p in [tempDataPath(finalPath), checkpointPath(finalPath), '${checkpointPath(finalPath)}.tmp']) {
      try {
        final f = File(p);
        if (await f.exists()) await f.delete();
      } catch (_) {}
    }
  }
}

/// Throughput-Driven Hill-Climbing Concurrency Auto-Tuner:
/// Ramps workers only while aggregate bandwidth genuinely improves (>= 6%),
/// locks at the optimal plateau to avoid bufferbloat/socket waste, backs off on
/// congestion or 429/503, and periodically probes (+1) if network improves.
class AimdWorkerTuner {
  final int hardMax;
  int ceiling;
  int allowed;
  int rateLimitHits = 0;
  int _cooldownUntilMs = 0;
  int _lastEvalAtMs = DateTime.now().millisecondsSinceEpoch;
  double _baselineBps = 0.0;
  double _peakBps = 0.0;
  int _bestWorkers = 1;
  int _noGainStreak = 0;
  bool _probingRamp = false;
  bool _plateauLocked = false;
  int _nextReprobeAtMs = 0;

  AimdWorkerTuner({required this.hardMax, int? initial})
      : ceiling = hardMax.clamp(1, 32),
        allowed = (initial ?? min(hardMax, hardMax >= 16 ? 10 : 6)).clamp(1, max(1, hardMax)) {
    _bestWorkers = allowed;
  }

  int get bestObservedWorkers => _bestWorkers.clamp(1, hardMax);

  bool canRunWorker(int workerId) => workerId < allowed;

  void onRateLimited() {
    rateLimitHits++;
    final now = DateTime.now().millisecondsSinceEpoch;
    ceiling = max(2, (ceiling * 0.6).floor());
    allowed = min(allowed, ceiling);
    _probingRamp = false;
    _plateauLocked = false;
    _noGainStreak = 0;
    _cooldownUntilMs = now + 6000;
  }

  void onHealthyTick([double? aggregateBps]) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now < _cooldownUntilMs) return;
    if (now - _lastEvalAtMs < 1400) return;
    _lastEvalAtMs = now;

    if (aggregateBps != null && aggregateBps > 0) {
      if (aggregateBps > _peakBps) {
        _peakBps = aggregateBps;
        _bestWorkers = allowed;
      }

      // Detect sudden congestion/bufferbloat (> 24% drop from peak with >= 4 workers)
      if (_peakBps > 128 * 1024 && allowed >= 4 && aggregateBps < _peakBps * 0.76) {
        ceiling = max(2, (allowed * 0.75).floor());
        allowed = min(allowed, ceiling);
        _probingRamp = false;
        _plateauLocked = false;
        _noGainStreak = 0;
        _peakBps = aggregateBps;
        _cooldownUntilMs = now + 5000;
        return;
      }

      // Evaluate whether the previous ramp actually improved total throughput
      if (_probingRamp && _baselineBps > 0) {
        final gainRatio = (aggregateBps - _baselineBps) / _baselineBps;
        if (gainRatio >= 0.06) {
          _noGainStreak = 0;
          _baselineBps = aggregateBps;
        } else {
          _noGainStreak++;
          if (_noGainStreak >= 2) {
            // Plateau reached: step back to avoid wasted sockets & bufferbloat
            final stepBack = allowed >= 6 ? 2 : 1;
            allowed = max(2, allowed - stepBack);
            _bestWorkers = allowed;
            _plateauLocked = true;
            _probingRamp = false;
            _noGainStreak = 0;
            _nextReprobeAtMs = now + 15000;
            return;
          }
        }
      } else if (_baselineBps <= 0) {
        _baselineBps = aggregateBps;
      }

      // If plateau-locked, wait 15s before a gentle +1 re-probe
      if (_plateauLocked) {
        if (now < _nextReprobeAtMs) return;
        _plateauLocked = false;
        if (allowed < ceiling) {
          _baselineBps = aggregateBps;
          allowed = min(ceiling, allowed + 1);
          _probingRamp = true;
          _noGainStreak = 0;
        }
        return;
      }
    }

    final tier = ChunkScheduler.currentSpeedTier;
    final rampStep = (tier == NetSpeedTier.ultraSlow || tier == NetSpeedTier.slow) ? 1 : 2;
    if (allowed < ceiling) {
      if (aggregateBps != null && aggregateBps > 0) {
        _baselineBps = aggregateBps;
        _probingRamp = true;
      }
      allowed = min(ceiling, allowed + rampStep);
    } else if (rateLimitHits > 0 && ceiling < hardMax && (now - _cooldownUntilMs) > 12000) {
      ceiling = min(hardMax, ceiling + 1);
      allowed = ceiling;
    }
  }
}

class _TrackedWorker {
  final int workerId;
  final DlChunk chunk;
  final int startedAtMs;
  int lastByteAtMs;
  double speedBps;
  final void Function(String reason) abort;
  bool aborted = false;

  _TrackedWorker({
    required this.workerId,
    required this.chunk,
    required this.startedAtMs,
    required this.abort,
  })  : lastByteAtMs = startedAtMs,
        speedBps = 0.0;
}

class StallWatchdog {
  final Map<int, _TrackedWorker> _workers = <int, _TrackedWorker>{};
  final void Function(int totalStalls)? onEdgeStall;
  final bool enableSlowEdgeKill;
  Timer? _timer;
  int stallCount = 0;
  double _peakWorkerBps = 0.0;

  StallWatchdog({this.onEdgeStall, this.enableSlowEdgeKill = true});

  void start() {
    _timer ??= Timer.periodic(const Duration(milliseconds: 900), (_) => _inspect());
  }

  void register(int workerId, DlChunk chunk, void Function(String reason) abort) {
    _workers[workerId] = _TrackedWorker(
      workerId: workerId,
      chunk: chunk,
      startedAtMs: DateTime.now().millisecondsSinceEpoch,
      abort: abort,
    );
  }

  void touch(int workerId, {double? speedBps}) {
    final w = _workers[workerId];
    if (w == null) return;
    w.lastByteAtMs = DateTime.now().millisecondsSinceEpoch;
    if (speedBps != null) {
      w.speedBps = speedBps;
      if (speedBps > _peakWorkerBps) _peakWorkerBps = speedBps;
    }
  }

  void unregister(int workerId) {
    _workers.remove(workerId);
  }

  void _inspect() {
    if (_workers.isEmpty) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final list = _workers.values.where((w) => !w.aborted).toList(growable: false);
    if (list.isEmpty) return;

    double peerSum = 0.0;
    int peerCnt = 0;
    for (final w in list) {
      if (w.speedBps > 8192.0) {
        peerSum += w.speedBps;
        peerCnt++;
      }
    }
    final peerAvg = peerCnt > 0 ? (peerSum / peerCnt) : 0.0;

    for (final w in list) {
      if (w.chunk.completed) continue;
      final silentMs = now - w.lastByteAtMs;
      final cutoffMs = ChunkScheduler.stallCutoffMs(smallRemaining: w.chunk.remaining <= 512 * 1024);
      if (silentMs >= cutoffMs) {
        w.aborted = true;
        w.chunk.state = DlChunkState.stalled;
        w.chunk.speedBps = 0;
        stallCount++;
        onEdgeStall?.call(stallCount);
        w.abort('Socket stalled (${(silentMs / 1000).toStringAsFixed(1)}s silent)');
        continue;
      }
      final warnMs = max(6000, cutoffMs ~/ 2);
      if (silentMs >= warnMs && w.chunk.state == DlChunkState.downloading) {
        w.chunk.state = DlChunkState.stalled;
        w.chunk.speedBps = 0;
      }
      final ageMs = now - w.startedAtMs;
      final slowEdgeAgeMs = max(9000, cutoffMs - 2000);
      if (enableSlowEdgeKill &&
          list.length >= 2 &&
          ageMs >= slowEdgeAgeMs &&
          peerAvg >= 400 * 1024.0 &&
          w.chunk.remaining >= ChunkScheduler.minSplitRemainingBytes) {
        final floor = max(24 * 1024.0, peerAvg * 0.05);
        if (w.speedBps < floor) {
          w.aborted = true;
          w.chunk.state = DlChunkState.stalled;
          w.chunk.speedBps = 0;
          stallCount++;
          onEdgeStall?.call(stallCount);
          w.abort('Slow CDN edge (${(w.speedBps / 1024).round()} KB/s vs ${(peerAvg / 1024).round()} KB/s peers)');
          continue;
        }
      }
      // Tail-end throttled socket recovery: when only 1 worker remains and its
      // speed collapses far below the session's observed peak (e.g. YouTube/CDN
      // per-socket ~30 KB/s tail throttle), recycle the socket cleanly so the
      // remaining bytes finish on a fresh Range connection at full speed.
      if (enableSlowEdgeKill &&
          list.length == 1 &&
          ageMs >= 3000 &&
          w.chunk.remaining >= 128 * 1024 &&
          _peakWorkerBps >= 300 * 1024.0 &&
          w.speedBps > 0 &&
          w.speedBps < max(120 * 1024.0, _peakWorkerBps * 0.10)) {
        w.aborted = true;
        w.chunk.state = DlChunkState.stalled;
        w.chunk.speedBps = 0;
        stallCount++;
        onEdgeStall?.call(stallCount);
        w.abort('Throttled tail socket (${(w.speedBps / 1024).round()} KB/s vs ${( _peakWorkerBps / 1024).round()} KB/s peak)');
      }
    }
  }

  void dispose() {
    _timer?.cancel();
    _timer = null;
    _workers.clear();
  }
}

class DirectOffsetWriter {
  final RandomAccessFile? _raf;
  final int _rustHandle;
  Future<void> _chain = Future<void>.value();
  int _lastPos = -1;
  bool _closed = false;

  DirectOffsetWriter._({RandomAccessFile? raf, int rustHandle = -1})
      : _raf = raf,
        _rustHandle = rustHandle;

  bool get isNativePwrite => _rustHandle > 0;
  int get rustHandle => _rustHandle;

  static Future<DirectOffsetWriter> open(String path, {int preallocateBytes = 0}) async {
    final boundedPrealloc =
        (preallocateBytes > 0 && preallocateBytes <= ChunkScheduler.maxPreallocateBytes)
            ? preallocateBytes
            : 0;
    final ffi = AurexRustCoreFfi.instance;
    if (!ffi.isAvailable) ffi.init();
    if (ffi.hasWriterAcceleration) {
      final handle = ffi.dlOpenWriter(path, preallocateBytes: boundedPrealloc);
      if (handle > 0) {
        return DirectOffsetWriter._(rustHandle: handle);
      }
    }
    final f = File(path);
    if (!await f.parent.exists()) await f.parent.create(recursive: true);
    final existed = await f.exists();
    final raf = await f.open(mode: existed ? FileMode.append : FileMode.write);
    if (!existed && boundedPrealloc > 0) {
      var preallocated = false;
      try {
        await raf.truncate(boundedPrealloc);
        await raf.setPosition(0);
        preallocated = true;
      } catch (_) {}
      if (!preallocated) {
        try {
          await raf.setPosition(boundedPrealloc - 1);
          await raf.writeByte(0);
          await raf.setPosition(0);
        } catch (_) {}
      }
    }
    return DirectOffsetWriter._(raf: raf);
  }

  Future<void> writeAt(int offset, Uint8List bytes) {
    if (_closed || bytes.isEmpty) return Future<void>.value();
    if (_rustHandle > 0) {
      final ok = AurexRustCoreFfi.instance.dlPwriteAt(_rustHandle, offset, bytes);
      if (!ok) {
        return Future<void>.error(const FileSystemException('Native pwrite failed'));
      }
      return Future<void>.value();
    }
    final raf = _raf;
    if (raf == null) return Future<void>.value();
    final next = _chain.then((_) async {
      if (_closed) return;
      if (_lastPos != offset) {
        await raf.setPosition(offset);
      }
      await raf.writeFrom(bytes);
      _lastPos = offset + bytes.length;
    });
    _chain = next.catchError((_) {});
    return next;
  }

  Future<void> flush() {
    if (_closed) return Future<void>.value();
    if (_rustHandle > 0) {
      AurexRustCoreFfi.instance.dlFlushWriter(_rustHandle);
      return Future<void>.value();
    }
    final raf = _raf;
    if (raf == null) return Future<void>.value();
    final next = _chain.then((_) async {
      if (_closed) return;
      await raf.flush();
    });
    _chain = next.catchError((_) {});
    return next;
  }

  void cancel() {
    if (_rustHandle > 0) {
      AurexRustCoreFfi.instance.dlCancelWriter(_rustHandle);
    }
  }

  Future<void> close() async {
    if (_closed) return;
    _closed = true;
    if (_rustHandle > 0) {
      AurexRustCoreFfi.instance.dlCloseWriter(_rustHandle);
      return;
    }
    try {
      await _chain;
    } catch (_) {}
    try {
      await _raf?.flush();
    } catch (_) {}
    try {
      await _raf?.close();
    } catch (_) {}
  }
}

class SpeedEstimator {
  double _ewmaBps = 0.0;
  int _windowStartMs = DateTime.now().millisecondsSinceEpoch;
  int _windowBytes = 0;
  int _lastByteAtMs = 0;

  ({bool ticked, int speedBps, int etaSec}) record(int bytes, int downloaded, int total) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (bytes > 0) _lastByteAtMs = now;
    _windowBytes += bytes;
    final elapsed = now - _windowStartMs;
    if (elapsed < 350) {
      return (ticked: false, speedBps: _ewmaBps.round(), etaSec: -1);
    }
    final instant = (_windowBytes * 1000.0) / elapsed;
    _ewmaBps = _ewmaBps <= 1.0 ? instant : (_ewmaBps * 0.65 + instant * 0.35);
    _windowStartMs = now;
    _windowBytes = 0;
    final spd = _ewmaBps.round();
    final rem = total > 0 ? (total - downloaded).clamp(0, total) : -1;
    final eta = (rem >= 0 && spd > 0) ? (rem / spd).round() : -1;
    return (ticked: true, speedBps: spd, etaSec: eta);
  }

  bool isStale(int nowMs, {int thresholdMs = 2500}) =>
      _lastByteAtMs > 0 && (nowMs - _lastByteAtMs) >= thresholdMs;

  void reset() {
    _ewmaBps = 0.0;
    _windowBytes = 0;
    _windowStartMs = DateTime.now().millisecondsSinceEpoch;
  }
}
