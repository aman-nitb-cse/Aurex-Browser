import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'browser_models.dart';

class _ActiveJob {
  bool cancelled = false;
  bool paused = false;
  final List<HttpClient> clients = [];
}

/// Cross-platform Aurex Multi-Threaded Chunked Download Engine (Android, macOS, Windows, Linux):
/// - Auto-scales parallel HTTP `Range` connections by file size:
///   `< 1 GB -> 4 chunks`, `1–5 GB -> 16 chunks`, `> 5 GB -> 32 chunks`
/// - Gracefully falls back to single-stream download when server doesn't support `Accept-Ranges: bytes`.
/// - Supports Pause / Resume, Cancel, and throttled live speed updates (zero UI stutter!).
class ChunkedDownloader {
  static const _ch = MethodChannel('com.aurex.browser/native');
  final Map<String, _ActiveJob> _jobs = {};

  static int recommendedChunks(int totalBytes) {
    const gb = 1024 * 1024 * 1024;
    if (totalBytes < 2 * 1024 * 1024) return 1; // < 2 MB -> instant single stream
    if (totalBytes < gb) return 4;
    if (totalBytes <= 5 * gb) return 16;
    return 32;
  }

  Future<String> resolveDownloadsDir() async {
    if (!kIsWeb && Platform.isAndroid) {
      try {
        final d = await _ch.invokeMethod<String>('getDownloadsDir');
        if (d != null && d.isNotEmpty) return d;
      } catch (_) {}
    }
    final home = Platform.environment['HOME'] ?? Platform.environment['USERPROFILE'] ?? Directory.systemTemp.path;
    final dir = Directory('$home${Platform.pathSeparator}Downloads${Platform.pathSeparator}AurexBrowser');
    if (!await dir.exists()) {
      await dir.create(recursive: true);
    }
    return dir.path;
  }

  static String inferFileName(String url, String? suggested) {
    if (suggested != null && suggested.trim().isNotEmpty) {
      return _sanitizeFileName(suggested.trim());
    }
    final uri = Uri.tryParse(url);
    if (uri != null && uri.pathSegments.isNotEmpty) {
      final last = Uri.decodeComponent(uri.pathSegments.last).trim();
      if (last.isNotEmpty && last.contains('.')) {
        return _sanitizeFileName(last);
      }
    }
    return 'aurex_download_${DateTime.now().millisecondsSinceEpoch}.bin';
  }

  static String _sanitizeFileName(String raw) =>
      raw.replaceAll(RegExp(r'[\\/:*?"<>|]'), '_');

  Future<void> start({
    required DownloadTask task,
    required void Function(DownloadTask updated) onUpdate,
  }) async {
    final job = _ActiveJob();
    _jobs[task.id] = job;

    var cur = task.copyWith(status: DownloadStatus.downloading, clearError: true);
    onUpdate(cur);

    try {
      final dirPath = await resolveDownloadsDir();
      final savePath = cur.savePath.isNotEmpty
          ? cur.savePath
          : '$dirPath${Platform.pathSeparator}${cur.fileName}';
      cur = cur.copyWith(savePath: savePath);

      // Probe HEAD for Content-Length & Accept-Ranges
      final probeClient = HttpClient()..connectionTimeout = const Duration(seconds: 12);
      job.clients.add(probeClient);
      int totalBytes = cur.totalBytes;
      bool supportsRanges = false;

      try {
        final req = await probeClient.headUrl(Uri.parse(cur.url));
        req.headers.set(HttpHeaders.userAgentHeader, 'AurexBrowser/1.0');
        final resp = await req.close().timeout(const Duration(seconds: 12));
        if (resp.contentLength > 0) totalBytes = resp.contentLength;
        final ar = (resp.headers.value(HttpHeaders.acceptRangesHeader) ?? '').toLowerCase();
        supportsRanges = ar.contains('bytes') && totalBytes > 0;
        await resp.drain<void>();
      } catch (_) {
        supportsRanges = false;
      } finally {
        probeClient.close(force: true);
      }

      if (job.cancelled || job.paused) return;

      final chunks = supportsRanges ? recommendedChunks(totalBytes) : 1;
      cur = cur.copyWith(totalBytes: totalBytes, chunks: chunks);
      onUpdate(cur);

      if (chunks > 1 && totalBytes > 0) {
        await _downloadMultiPart(cur, job, onUpdate);
      } else {
        await _downloadSingleStream(cur, job, onUpdate);
      }
    } catch (e) {
      if (!job.cancelled && !job.paused) {
        onUpdate(cur.copyWith(
          status: DownloadStatus.failed,
          speedBytesPerSec: 0,
          error: e.toString(),
        ));
      }
    } finally {
      for (final c in job.clients) {
        c.close(force: true);
      }
      _jobs.remove(task.id);
    }
  }

  Future<void> _downloadMultiPart(
    DownloadTask task,
    _ActiveJob job,
    void Function(DownloadTask) onUpdate,
  ) async {
    final total = task.totalBytes;
    final parts = task.chunks;
    final partSize = (total / parts).ceil();
    final partFiles = <File>[];
    final partProgress = List<int>.filled(parts, 0);

    var lastTickMs = DateTime.now().millisecondsSinceEpoch;
    var lastBytes = 0;

    void reportProgress() {
      final now = DateTime.now().millisecondsSinceEpoch;
      if (now - lastTickMs < 250) return;
      final sum = partProgress.fold<int>(0, (a, b) => a + b);
      final dtSec = ((now - lastTickMs) / 1000.0).clamp(0.05, 60.0);
      final speed = (sum - lastBytes) / dtSec;
      lastTickMs = now;
      lastBytes = sum;
      onUpdate(task.copyWith(
        downloadedBytes: sum,
        speedBytesPerSec: speed > 0 ? speed : 0,
        status: DownloadStatus.downloading,
      ));
    }

    for (var i = 0; i < parts; i++) {
      partFiles.add(File('${task.savePath}.part$i'));
    }

    await Future.wait(List.generate(parts, (i) async {
      final start = i * partSize;
      if (start >= total) return;
      final end = ((i + 1) * partSize - 1).clamp(start, total - 1);
      final expectedLen = end - start + 1;
      final pf = partFiles[i];

      var existing = 0;
      if (await pf.exists()) {
        existing = await pf.length();
        if (existing > expectedLen) {
          await pf.delete();
          existing = 0;
        }
      }
      partProgress[i] = existing;
      if (existing == expectedLen) return;

      final client = HttpClient()..connectionTimeout = const Duration(seconds: 15);
      job.clients.add(client);
      final req = await client.getUrl(Uri.parse(task.url));
      req.headers.set(HttpHeaders.userAgentHeader, 'AurexBrowser/1.0');
      req.headers.set(HttpHeaders.rangeHeader, 'bytes=${start + existing}-$end');
      final resp = await req.close();

      final sink = pf.openWrite(mode: existing > 0 ? FileMode.append : FileMode.write);
      try {
        await for (final chunk in resp) {
          if (job.cancelled || job.paused) break;
          sink.add(chunk);
          partProgress[i] += chunk.length;
          reportProgress();
        }
      } finally {
        await sink.flush();
        await sink.close();
        client.close();
      }
    }));

    if (job.cancelled) {
      for (final pf in partFiles) {
        if (await pf.exists()) await pf.delete();
      }
      onUpdate(task.copyWith(status: DownloadStatus.cancelled, speedBytesPerSec: 0));
      return;
    }
    if (job.paused) {
      final sum = partProgress.fold<int>(0, (a, b) => a + b);
      onUpdate(task.copyWith(
        downloadedBytes: sum,
        status: DownloadStatus.paused,
        speedBytesPerSec: 0,
      ));
      return;
    }

    // Assemble chunks cleanly in order
    final outFile = File(task.savePath);
    final outSink = outFile.openWrite();
    try {
      for (final pf in partFiles) {
        if (await pf.exists()) {
          await outSink.addStream(pf.openRead());
          await pf.delete();
        }
      }
    } finally {
      await outSink.flush();
      await outSink.close();
    }

    onUpdate(task.copyWith(
      downloadedBytes: total,
      speedBytesPerSec: 0,
      status: DownloadStatus.completed,
    ));
  }

  Future<void> _downloadSingleStream(
    DownloadTask task,
    _ActiveJob job,
    void Function(DownloadTask) onUpdate,
  ) async {
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 15);
    job.clients.add(client);
    final req = await client.getUrl(Uri.parse(task.url));
    req.headers.set(HttpHeaders.userAgentHeader, 'AurexBrowser/1.0');
    final resp = await req.close();

    final total = resp.contentLength > 0 ? resp.contentLength : task.totalBytes;
    final outFile = File(task.savePath);
    final sink = outFile.openWrite();
    var received = 0;
    var lastTickMs = DateTime.now().millisecondsSinceEpoch;
    var lastBytes = 0;

    try {
      await for (final chunk in resp) {
        if (job.cancelled || job.paused) break;
        sink.add(chunk);
        received += chunk.length;
        final now = DateTime.now().millisecondsSinceEpoch;
        if (now - lastTickMs >= 250) {
          final dtSec = ((now - lastTickMs) / 1000.0).clamp(0.05, 60.0);
          final speed = (received - lastBytes) / dtSec;
          lastTickMs = now;
          lastBytes = received;
          onUpdate(task.copyWith(
            totalBytes: total,
            downloadedBytes: received,
            speedBytesPerSec: speed > 0 ? speed : 0,
            status: DownloadStatus.downloading,
          ));
        }
      }
    } finally {
      await sink.flush();
      await sink.close();
      client.close();
    }

    if (job.cancelled) {
      if (await outFile.exists()) await outFile.delete();
      onUpdate(task.copyWith(status: DownloadStatus.cancelled, speedBytesPerSec: 0));
      return;
    }
    if (job.paused) {
      onUpdate(task.copyWith(
        totalBytes: total,
        downloadedBytes: received,
        status: DownloadStatus.paused,
        speedBytesPerSec: 0,
      ));
      return;
    }
    onUpdate(task.copyWith(
      totalBytes: total > 0 ? total : received,
      downloadedBytes: received,
      speedBytesPerSec: 0,
      status: DownloadStatus.completed,
    ));
  }

  void pause(String id) {
    final j = _jobs[id];
    if (j == null) return;
    j.paused = true;
    for (final c in j.clients) {
      c.close(force: true);
    }
  }

  void cancel(String id) {
    final j = _jobs[id];
    if (j == null) return;
    j.cancelled = true;
    for (final c in j.clients) {
      c.close(force: true);
    }
  }
}
