part of 'download_manager.dart';

/// Parallel HLS/DVR downloader, Mid-Download URL Hot-Swap, and 1DM Quality/Size Inspector.
extension AurexDownloadManagerStreams on AurexDownloadManager {
  /// Parallel HLS `.m3u8` downloader with AES-128-CBC decryption + lossless native MP4/M4A remux!
  Future<void> _runHlsDownload(DownloadItem item) async {
    final client = _clientFor(item.id, maxConnections: 8);
    Directory? segDir;
    final vidTmp = '${item.filePath}.hlsv.tmp';
    final audTmp = '${item.filePath}.hlsa.tmp';
    try {
      var playlistUrl = item.url;
      var sepAudioPlaylistUrl = item.audioUrl;
      var text = item.inlinePlaylist.trim();
      if (text.isEmpty) {
        final r = await _getManifestWithFallback(client, playlistUrl, item);
        if (r.statusCode >= 400) throw Exception('Playlist HTTP ${r.statusCode}');
        text = r.body;
      }

      if (HlsParser.isMasterPlaylist(text)) {
        final picked = HlsParser.pickBestVariant(
          masterUrl: playlistUrl,
          body: text,
          audioOnly: item.isAudioOnly,
        );
        playlistUrl = picked.videoUrl;
        if (sepAudioPlaylistUrl.isEmpty && picked.audioUrl.isNotEmpty) {
          sepAudioPlaylistUrl = picked.audioUrl;
        }
        final r2 = await _getManifestWithFallback(client, playlistUrl, item);
        if (r2.statusCode >= 400) throw Exception('Variant HTTP ${r2.statusCode}');
        text = r2.body;
      }

      final mainTrack = HlsParser.parseMediaPlaylist(playlistUrl: playlistUrl, body: text);
      if (mainTrack.segments.isEmpty) throw Exception('No HLS media segments found');
      if (mainTrack.isLive) {
        await _runLiveHlsRecorder(item, client, playlistUrl, mainTrack);
        return;
      }

      ParsedMediaTrack? audioTrack;
      if (!item.isAudioOnly && sepAudioPlaylistUrl.startsWith('http') && sepAudioPlaylistUrl != playlistUrl) {
        try {
          final ar = await _getManifestWithFallback(client, sepAudioPlaylistUrl, item, timeout: const Duration(seconds: 10));
          if (ar.statusCode == 200 && ar.body.isNotEmpty) {
            final parsedA = HlsParser.parseMediaPlaylist(playlistUrl: sepAudioPlaylistUrl, body: ar.body);
            if (parsedA.segments.isNotEmpty) audioTrack = parsedA;
          }
        } catch (_) {}
      }

      final mainCount = mainTrack.segments.length;
      final totalSegs = mainCount + (audioTrack?.segments.length ?? 0);
      item.hlsVideoSegments = mainCount;
      item.hlsTotalSegments = totalSegs;
      item.hlsDoneSegments = 0;
      item.segmentStates = List<int>.filled(totalSegs, 0);
      item.activeWorkerCount = 0;
      item.partCount = AurexPerfTier.instance.low ? 12 : 16;
      _notifyThrottled(force: true);

      final tmpRoot = await getTemporaryDirectory();
      segDir = Directory('${tmpRoot.path}/ax_hls_${item.id}');
      final speed = SpeedEstimator();
      final speedHb = _startSpeedHeartbeat(item, speed);

      void onBytes(int n) {
        item.downloadedBytes = max(0, item.downloadedBytes + n);
        if (n <= 0) return;
        if (item.statusNote != null) item.statusNote = null;
        final res = speed.record(n, item.downloadedBytes, 0);
        if (res.ticked) {
          item.speedBytesPerSec = res.speedBps;
          final avg = item.downloadedBytes / max(1, item.hlsDoneSegments);
          final estRem = avg * max(0, totalSegs - item.hlsDoneSegments);
          item.etaSeconds = res.speedBps > 0 ? (estRem / res.speedBps).round() : -1;
          _syncForegroundNotif();
        }
        _notifyThrottled();
      }

      void onSegDone() {
        item.hlsDoneSegments++;
        _notifyThrottled();
      }

      void onSegState(int globalIdx, int st) {
        if (globalIdx >= 0 && globalIdx < item.segmentStates.length) {
          item.segmentStates[globalIdx] = st;
          _notifyThrottled();
        }
      }

      void onWorkerDelta(int delta) {
        item.activeWorkerCount = max(0, item.activeWorkerCount + delta);
        _notifyThrottled();
      }

      final isYtHls = AurexDownloadManager._isGoogleVideoUrl(playlistUrl) || AurexDownloadManager._isGoogleVideoUrl(mainTrack.segments.first.url);
      final highTier = AurexPerfTier.instance.tier == AurexPerfTier.tierHigh;
      final hlsConnCap = isYtHls ? 8 : (highTier ? 26 : 18);
      if (audioTrack != null) {
        try {
          await Future.wait([
            StreamSegmentRunner.downloadTrackToFile(
              track: mainTrack,
              segDir: segDir,
              prefix: 'v',
              outFilePath: vidTmp,
              clientFactory: () => _clientFor(item.id, maxConnections: hlsConnCap),
              headersBuilder: ({String? range}) => _headersFor(item, range: range),
              isRunning: () => item.status == DlStatus.running,
              onBytes: onBytes,
              onSegmentDone: onSegDone,
              onSegmentState: (i, st) => onSegState(i, st),
              onWorkerDelta: onWorkerDelta,
              throttle: _throttleIfNeeded,
              onUrlExpired: () => item.urlExpired = true,
              workerCount: isYtHls ? 6 : (highTier ? 18 : 12),
            ),
            StreamSegmentRunner.downloadTrackToFile(
              track: audioTrack,
              segDir: segDir,
              prefix: 'a',
              outFilePath: audTmp,
              clientFactory: () => _clientFor(item.id, maxConnections: hlsConnCap),
              headersBuilder: ({String? range}) => _headersFor(item, range: range),
              isRunning: () => item.status == DlStatus.running,
              onBytes: onBytes,
              onSegmentDone: onSegDone,
              onSegmentState: (i, st) => onSegState(mainCount + i, st),
              onWorkerDelta: onWorkerDelta,
              throttle: _throttleIfNeeded,
              onUrlExpired: () => item.urlExpired = true,
              workerCount: isYtHls ? 2 : (highTier ? 6 : 4),
            ),
          ]);
        } finally {
          speedHb.cancel();
        }
        if (item.status != DlStatus.running) return;
        item.status = DlStatus.merging;
        item.speedBytesPerSec = 0;
        _notifyThrottled(force: true);
        _syncForegroundNotif(force: true);

        final muxRes = await NativeBridge.muxVideoAndAudio(
          videoPath: vidTmp,
          audioPath: audTmp,
          outPath: item.filePath,
          exportToPublic: fileVisibility,
          displayName: item.fileName,
        );
        if (muxRes['ok'] == true) {
          final np = (muxRes['path'] as String?) ?? item.filePath;
          final newName = (muxRes['fileName'] as String?) ?? '';
          final directUri = (muxRes['publicUri'] as String?) ?? '';
          final muxBytes = (muxRes['bytes'] as num?)?.toInt() ?? 0;
          item.filePath = np;
          item.fileName = newName.isNotEmpty ? newName : np.split('/').last;
          item.mime = (muxRes['mime'] as String?) ?? 'video/mp4';
          if (directUri.isNotEmpty) item.publicUri = directUri;
          if (muxBytes > 0) {
            item.totalBytes = muxBytes;
            item.downloadedBytes = muxBytes;
          }
        } else {
          final okV = await NativeBridge.remuxToMp4(vidTmp, item.filePath);
          if (!okV) await File(vidTmp).rename(item.filePath);
        }
      } else {
        final rawPath = mainTrack.isFmp4 ? item.filePath : '${item.filePath}.ts';
        try {
          await StreamSegmentRunner.downloadTrackToFile(
            track: mainTrack,
            segDir: segDir,
            prefix: 's',
            outFilePath: rawPath,
            clientFactory: () => _clientFor(item.id, maxConnections: hlsConnCap),
            headersBuilder: ({String? range}) => _headersFor(item, range: range),
            isRunning: () => item.status == DlStatus.running,
            onBytes: onBytes,
            onSegmentDone: onSegDone,
            onSegmentState: (i, st) => onSegState(i, st),
            onWorkerDelta: onWorkerDelta,
            throttle: _throttleIfNeeded,
            onUrlExpired: () => item.urlExpired = true,
            workerCount: isYtHls ? 6 : (highTier ? 24 : 16),
          );
        } finally {
          speedHb.cancel();
        }
        if (item.status != DlStatus.running) return;
        item.status = DlStatus.merging;
        item.speedBytesPerSec = 0;
        _notifyThrottled(force: true);

        final baseNoExt = item.filePath.contains('.') ? item.filePath.substring(0, item.filePath.lastIndexOf('.')) : item.filePath;
        if (item.isAudioOnly) {
          final m4aPath = '$baseNoExt.m4a';
          final ok = await NativeBridge.extractAudioToM4a(rawPath, m4aPath);
          if (ok) {
            if (rawPath != m4aPath) { try { await File(rawPath).delete(); } catch (_) {} }
            item.filePath = m4aPath;
            item.fileName = m4aPath.split('/').last;
            item.mime = 'audio/mp4';
          } else if (rawPath != item.filePath) {
            await File(rawPath).rename(item.filePath);
          }
        } else if (rawPath != item.filePath) {
          final mp4Path = '$baseNoExt.mp4';
          final ok = await NativeBridge.remuxToMp4(rawPath, mp4Path);
          if (ok) {
            try { await File(rawPath).delete(); } catch (_) {}
            item.filePath = mp4Path;
            item.fileName = mp4Path.split('/').last;
            item.mime = 'video/mp4';
          } else {
            await File(rawPath).rename(item.filePath);
          }
        }
      }

      await _finalizeCompleted(item);
    } catch (e) {
      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        item.status = DlStatus.failed;
        item.error = item.urlExpired ? e.toString().replaceFirst('Exception: ', '') : DownloadTools.diagnoseFailure(e);
        item.speedBytesPerSec = 0;
        item.etaSeconds = -1;
      }
    } finally {
      _clearLiveWorkerState(item);
      if (item.status == DlStatus.done) {
        if (segDir != null) unawaited(segDir.delete(recursive: true).catchError((_) => segDir!));
        for (final p in [vidTmp, audTmp, '${item.filePath}.ts']) {
          try { final f = File(p); if (await f.exists()) await f.delete(); } catch (_) {}
        }
      }
      _closeClients(item.id);
      unawaited(_persist(immediate: true));
      _notifyThrottled(force: true);
      _syncForegroundNotif(force: true);
    }
  }

  /// Live HLS DVR Recorder: continuously polls sliding-window live playlists,
  /// appends unseen segments, and cleanly remuxes to MP4/M4A when paused or ended.
  Future<void> _runLiveHlsRecorder(
    DownloadItem item,
    http.Client client,
    String playlistUrl,
    ParsedMediaTrack initialTrack,
  ) async {
    final liveExt = initialTrack.isFmp4 ? 'm4s' : 'ts';
    final livePath = '${item.filePath}.live.$liveExt';
    final liveFile = File(livePath);
    if (await liveFile.exists()) {
      try { await liveFile.delete(); } catch (_) {}
    }
    final sink = liveFile.openWrite(mode: FileMode.writeOnly);
    final seenUrls = <String>{};
    final speed = SpeedEstimator();
    final speedHb = _startSpeedHeartbeat(item, speed);
    final startedAtMs = DateTime.now().millisecondsSinceEpoch;
    var emptyPolls = 0;
    var track = initialTrack;

    String fmtElapsed() {
      final secs = max(0, (DateTime.now().millisecondsSinceEpoch - startedAtMs) ~/ 1000);
      final mm = (secs ~/ 60).toString().padLeft(2, '0');
      final ss = (secs % 60).toString().padLeft(2, '0');
      return '$mm:$ss';
    }

    Future<Uint8List?> fetchBytes(String u, {String? range}) async {
      final req = http.Request('GET', Uri.parse(u));
      req.headers.addAll(_headersFor(item, targetUrl: u, range: range));
      final resp = await client.send(req).timeout(const Duration(seconds: 12));
      if (resp.statusCode < 200 || resp.statusCode >= 300) {
        await resp.stream.drain<void>().catchError((_) {});
        return null;
      }
      final bb = BytesBuilder(copy: false);
      await for (final chunk in resp.stream) {
        bb.add(chunk);
      }
      return bb.takeBytes();
    }

    try {
      item.statusNote = 'Recording live · 00:00 · tap Pause to save';
      _notifyThrottled(force: true);

      if (track.initUrl != null && track.initUrl!.startsWith('http')) {
        final initBytes = await fetchBytes(track.initUrl!, range: track.initRangeHeader);
        if (initBytes != null && initBytes.isNotEmpty) {
          sink.add(initBytes);
          item.downloadedBytes += initBytes.length;
        }
      }

      while (!_disposed && item.status == DlStatus.running) {
        var gotNew = false;
        for (final seg in track.segments) {
          if (_disposed || item.status != DlStatus.running) break;
          if (!seenUrls.add(seg.url)) continue;
          gotNew = true;
          try {
            final raw = await fetchBytes(seg.url, range: seg.rangeHeader);
            if (raw == null || raw.isEmpty) continue;
            final stripped = StreamSegmentRunner.stripDisguisedHeader(raw, isFmp4: track.isFmp4);
            sink.add(stripped);
            item.downloadedBytes += stripped.length;
            item.hlsDoneSegments++;
            final res = speed.record(stripped.length, item.downloadedBytes, 0);
            if (res.ticked) {
              item.speedBytesPerSec = res.speedBps;
              _syncForegroundNotif();
            }
            item.statusNote = 'Recording live · ${fmtElapsed()} · tap Pause to save';
            _notifyThrottled();
          } catch (_) {}
        }

        if (!track.isLive) break;
        if (gotNew) {
          emptyPolls = 0;
        } else {
          emptyPolls++;
          if (emptyPolls >= 6) break;
        }
        if (_disposed || item.status != DlStatus.running) break;
        await Future<void>.delayed(const Duration(milliseconds: 2800));
        if (_disposed || item.status != DlStatus.running) break;

        try {
          final r = await _getManifestWithFallback(client, playlistUrl, item, timeout: const Duration(seconds: 10));
          if (r.statusCode == 200 && r.body.isNotEmpty) {
            final nextTrack = HlsParser.parseMediaPlaylist(playlistUrl: playlistUrl, body: r.body);
            if (nextTrack.segments.isNotEmpty) track = nextTrack;
          }
        } catch (_) {
          emptyPolls++;
          if (emptyPolls >= 6) break;
        }
      }
    } finally {
      speedHb.cancel();
      await sink.flush().catchError((_) {});
      await sink.close().catchError((_) {});
    }

    if (!_disposed && (item.status == DlStatus.running || item.status == DlStatus.paused) && item.downloadedBytes > 16384) {
      item.status = DlStatus.merging;
      item.statusNote = 'Saving live recording…';
      item.speedBytesPerSec = 0;
      _notifyThrottled(force: true);
      final baseNoExt = item.filePath.contains('.') ? item.filePath.substring(0, item.filePath.lastIndexOf('.')) : item.filePath;
      if (item.isAudioOnly) {
        final m4aPath = '$baseNoExt.m4a';
        final ok = await NativeBridge.extractAudioToM4a(livePath, m4aPath);
        if (ok) {
          try { await liveFile.delete(); } catch (_) {}
          item.filePath = m4aPath;
          item.fileName = m4aPath.split('/').last;
          item.mime = 'audio/mp4';
        } else {
          await liveFile.rename(item.filePath);
        }
      } else {
        final mp4Path = '$baseNoExt.mp4';
        final ok = await NativeBridge.remuxToMp4(livePath, mp4Path);
        if (ok) {
          try { await liveFile.delete(); } catch (_) {}
          item.filePath = mp4Path;
          item.fileName = mp4Path.split('/').last;
          item.mime = 'video/mp4';
        } else {
          await liveFile.rename(item.filePath);
        }
      }
      item.statusNote = null;
      await _finalizeCompleted(item);
    } else if (await liveFile.exists()) {
      try { await liveFile.delete(); } catch (_) {}
    }
  }

  Future<void> _runDashDownload(DownloadItem item) async {
    final client = _clientFor(item.id, maxConnections: 8);
    Directory? segDir;
    final vidTmp = '${item.filePath}.dashv.tmp';
    final audTmp = '${item.filePath}.dasha.tmp';
    try {
      var xml = item.inlinePlaylist.trim();
      if (xml.isEmpty || !xml.contains('<MPD')) {
        final r = await _getManifestWithFallback(client, item.url, item);
        if (r.statusCode >= 400) throw Exception('DASH manifest HTTP ${r.statusCode}');
        xml = r.body;
      }
      final parsed = DashParser.parseMpd(mpdUrl: item.url, xml: xml);
      if (parsed.hasDrm) {
        throw Exception('DRM-protected DASH stream cannot be downloaded');
      }

      DashRepresentation? pickVid() {
        if (item.isAudioOnly || parsed.videos.isEmpty) return null;
        if (item.dashVideoRepId.isNotEmpty) {
          final exact = parsed.videos.where((v) => v.id == item.dashVideoRepId).toList();
          if (exact.isNotEmpty) return exact.first;
        }
        return parsed.videos.first;
      }

      final vidRep = pickVid();
      DashRepresentation? pickAud() {
        if (parsed.audios.isEmpty) return null;
        if (item.dashAudioRepId.isNotEmpty) {
          final exact = parsed.audios.where((a) => a.id == item.dashAudioRepId).toList();
          if (exact.isNotEmpty) return exact.first;
        }
        if (vidRep != null) {
          final matched = parsed.audios.where((a) => a.isWebm == vidRep.isWebm).toList();
          if (matched.isNotEmpty) return matched.first;
        }
        return parsed.audios.first;
      }

      final audRep = pickAud();
      if (vidRep == null && audRep == null) {
        throw Exception('No downloadable DASH video or audio tracks found');
      }

      final vidCount = vidRep?.track.segments.length ?? 0;
      final totalSegs = vidCount + (audRep?.track.segments.length ?? 0);
      item.hlsVideoSegments = vidCount;
      item.hlsTotalSegments = totalSegs;
      item.hlsDoneSegments = 0;
      item.segmentStates = List<int>.filled(totalSegs, 0);
      item.activeWorkerCount = 0;
      item.partCount = AurexPerfTier.instance.low ? 12 : 16;
      _notifyThrottled(force: true);

      final tmpRoot = await getTemporaryDirectory();
      segDir = Directory('${tmpRoot.path}/ax_dash_${item.id}');
      final speed = SpeedEstimator();
      final speedHb = _startSpeedHeartbeat(item, speed);

      void onBytes(int n) {
        item.downloadedBytes = max(0, item.downloadedBytes + n);
        if (n <= 0) return;
        if (item.statusNote != null) item.statusNote = null;
        final res = speed.record(n, item.downloadedBytes, 0);
        if (res.ticked) {
          item.speedBytesPerSec = res.speedBps;
          final avg = item.downloadedBytes / max(1, item.hlsDoneSegments);
          final estRem = avg * max(0, totalSegs - item.hlsDoneSegments);
          item.etaSeconds = res.speedBps > 0 ? (estRem / res.speedBps).round() : -1;
          _syncForegroundNotif();
        }
        _notifyThrottled();
      }

      void onSegDone() {
        item.hlsDoneSegments++;
        _notifyThrottled();
      }

      void onSegState(int globalIdx, int st) {
        if (globalIdx >= 0 && globalIdx < item.segmentStates.length) {
          item.segmentStates[globalIdx] = st;
          _notifyThrottled();
        }
      }

      void onWorkerDelta(int delta) {
        item.activeWorkerCount = max(0, item.activeWorkerCount + delta);
        _notifyThrottled();
      }

      final dashHighTier = AurexPerfTier.instance.tier == AurexPerfTier.tierHigh;
      final dashConnCap = dashHighTier ? 26 : 18;
      final tasks = <Future<void>>[];
      if (vidRep != null) {
        tasks.add(StreamSegmentRunner.downloadTrackToFile(
          track: vidRep.track,
          segDir: segDir,
          prefix: 'dv',
          outFilePath: vidTmp,
          clientFactory: () => _clientFor(item.id, maxConnections: dashConnCap),
          headersBuilder: ({String? range}) => _headersFor(item, range: range),
          isRunning: () => item.status == DlStatus.running,
          onBytes: onBytes,
          onSegmentDone: onSegDone,
          onSegmentState: (i, st) => onSegState(i, st),
          onWorkerDelta: onWorkerDelta,
          throttle: _throttleIfNeeded,
          onUrlExpired: () => item.urlExpired = true,
          workerCount: audRep != null ? (dashHighTier ? 18 : 12) : (dashHighTier ? 24 : 16),
        ));
      }
      if (audRep != null) {
        tasks.add(StreamSegmentRunner.downloadTrackToFile(
          track: audRep.track,
          segDir: segDir,
          prefix: 'da',
          outFilePath: audTmp,
          clientFactory: () => _clientFor(item.id, maxConnections: dashConnCap),
          headersBuilder: ({String? range}) => _headersFor(item, range: range),
          isRunning: () => item.status == DlStatus.running,
          onBytes: onBytes,
          onSegmentDone: onSegDone,
          onSegmentState: (i, st) => onSegState(vidCount + i, st),
          onWorkerDelta: onWorkerDelta,
          throttle: _throttleIfNeeded,
          onUrlExpired: () => item.urlExpired = true,
          workerCount: vidRep != null ? (dashHighTier ? 6 : 4) : (dashHighTier ? 24 : 16),
        ));
      }
      try {
        await Future.wait(tasks);
      } finally {
        speedHb.cancel();
      }
      if (item.status != DlStatus.running) return;

      item.status = DlStatus.merging;
      item.speedBytesPerSec = 0;
      _notifyThrottled(force: true);
      _syncForegroundNotif(force: true);

      if (vidRep != null && audRep != null) {
        final muxRes = await NativeBridge.muxVideoAndAudio(
          videoPath: vidTmp,
          audioPath: audTmp,
          outPath: item.filePath,
          exportToPublic: fileVisibility,
          displayName: item.fileName,
        );
        if (muxRes['ok'] != true) {
          throw Exception((muxRes['error'] as String?) ?? 'DASH native mux failed');
        }
        final np = (muxRes['path'] as String?) ?? item.filePath;
        final newName = (muxRes['fileName'] as String?) ?? '';
        final directUri = (muxRes['publicUri'] as String?) ?? '';
        final muxBytes = (muxRes['bytes'] as num?)?.toInt() ?? 0;
        item.filePath = np;
        item.fileName = newName.isNotEmpty ? newName : np.split('/').last;
        item.mime = (muxRes['mime'] as String?) ?? 'video/mp4';
        if (directUri.isNotEmpty) item.publicUri = directUri;
        if (muxBytes > 0) {
          item.totalBytes = muxBytes;
          item.downloadedBytes = muxBytes;
        }
      } else if (audRep != null) {
        final baseNoExt = item.filePath.contains('.') ? item.filePath.substring(0, item.filePath.lastIndexOf('.')) : item.filePath;
        final m4aPath = '$baseNoExt.m4a';
        final ok = await NativeBridge.extractAudioToM4a(audTmp, m4aPath);
        if (ok) {
          item.filePath = m4aPath;
          item.fileName = m4aPath.split('/').last;
          item.mime = 'audio/mp4';
        } else {
          await File(audTmp).rename(item.filePath);
        }
      } else if (vidRep != null) {
        final ok = await NativeBridge.remuxToMp4(vidTmp, item.filePath);
        if (!ok) await File(vidTmp).rename(item.filePath);
      }

      await _finalizeCompleted(item);
    } catch (e) {
      if (item.status == DlStatus.running || item.status == DlStatus.merging) {
        item.status = DlStatus.failed;
        item.error = item.urlExpired ? e.toString().replaceFirst('Exception: ', '') : DownloadTools.diagnoseFailure(e);
        item.speedBytesPerSec = 0;
        item.etaSeconds = -1;
      }
    } finally {
      _clearLiveWorkerState(item);
      if (item.status == DlStatus.done) {
        if (segDir != null) unawaited(segDir.delete(recursive: true).catchError((_) => segDir!));
        for (final p in [vidTmp, audTmp]) {
          try { final f = File(p); if (await f.exists()) await f.delete(); } catch (_) {}
        }
      }
      _closeClients(item.id);
      unawaited(_persist(immediate: true));
      _notifyThrottled(force: true);
      _syncForegroundNotif(force: true);
    }
  }

  Future<void> _finalizeCompleted(DownloadItem item) async {
    item.status = DlStatus.done;
    item.speedBytesPerSec = 0;
    item.etaSeconds = 0;
    for (final c in item.chunks) {
      c.done = c.length;
      c.flushedDone = c.length;
      c.active = false;
      c.speedBps = 0;
      c.state = DlChunkState.done;
    }
    for (final c in item.audioChunks) {
      c.done = c.length;
      c.flushedDone = c.length;
      c.active = false;
      c.speedBps = 0;
      c.state = DlChunkState.done;
    }
    for (var i = 0; i < item.segmentStates.length; i++) {
      item.segmentStates[i] = 2;
    }
    var f = File(item.filePath);
    final hasPrivateFile = await f.exists();
    if (hasPrivateFile) {
      // 1. Strip accidental trailing `.bin` when stem already carries a real extension (e.g. `app.apk.bin`).
      var lowerName = item.fileName.toLowerCase();
      if (lowerName.endsWith('.bin')) {
        final stripped = item.fileName.substring(0, item.fileName.length - 4);
        final strippedExt = AurexDownloadManager._validExtOf(stripped);
        if (strippedExt != null) {
          try {
            final newPath = await _uniquePath(f.parent, stripped);
            f = await f.rename(newPath);
            item.filePath = f.path;
            item.fileName = f.path.split('/').last;
            item.mime = AurexDownloadManager._mimeForSniffedExt(strippedExt, item.mime);
            lowerName = item.fileName.toLowerCase();
          } catch (_) {}
        }
      }
      // 2. Magic-byte + ZIP-entry sniffer (Rust FFI + pure-Dart fallback): fixes `.bin` or extensionless files.
      if (lowerName.endsWith('.bin') || AurexDownloadManager._validExtOf(item.fileName) == null) {
        var sniffed = AurexRustCoreFfi.instance.dlSniffExtension(item.filePath);
        if (sniffed == null || sniffed.isEmpty || sniffed == 'bin') {
          sniffed = await AurexDownloadManager._sniffExtensionDart(f);
        }
        if (sniffed != null && sniffed.isNotEmpty && sniffed != 'bin') {
          try {
            final base = lowerName.endsWith('.bin')
                ? item.fileName.substring(0, item.fileName.length - 4)
                : item.fileName;
            final newPath = await _uniquePath(f.parent, '$base.$sniffed');
            f = await f.rename(newPath);
            item.filePath = f.path;
            item.fileName = f.path.split('/').last;
            item.mime = AurexDownloadManager._mimeForSniffedExt(sniffed, item.mime);
          } catch (_) {}
        }
      }
      // 3. Upgrade generic MIME from final file extension so MediaStore & Open-With never misclassify it.
      final finalExt = AurexDownloadManager._validExtOf(item.fileName);
      if (finalExt != null && AurexDownloadManager._isGenericMime(item.mime)) {
        item.mime = AurexDownloadManager._mimeForSniffedExt(finalExt, item.mime);
      }
      item.totalBytes = await f.length();
      item.downloadedBytes = item.totalBytes;
    }
    unawaited(_persist());
    _notifyStateChanged();
    final notifTarget = item.publicUri.isNotEmpty ? item.publicUri : item.filePath;
    unawaited(NativeBridge.showDownloadCompleteNotif(
      id: item.id,
      fileName: item.fileName,
      filePath: notifTarget,
      mime: item.mime,
      sizeLabel: formatBytes(item.totalBytes),
      thumbUrl: item.thumbnailUrl,
    ));
    Future<void> shaFuture = Future<void>.value();
    if (hasPrivateFile && item.totalBytes <= DownloadTools.autoHashMaxBytes) {
      shaFuture = () async {
        String? hex;
        if (AurexRustCoreFfi.instance.hasDownloaderAcceleration) {
          hex = await AurexRustCoreFfi.instance.dlFileSha256Async(item.filePath);
        }
        hex ??= await NativeBridge.computeSha256(item.filePath);
        if (hex != null && hex.isNotEmpty) {
          item.sha256 = hex;
          unawaited(_persist());
          _notifyStateChanged();
        }
      }();
      if (item.expectedSha256 == null && DownloadTools.isHashableFile(item.fileName)) {
        unawaited(DownloadTools.fetchGithubReleaseSha256(
          item.url,
          item.fileName,
          fileSize: item.totalBytes,
        ).then((exp) {
          if (exp != null && exp.isNotEmpty) {
            item.expectedSha256 = exp;
            unawaited(_persist());
            _notifyStateChanged();
          }
        }));
      }
    }
    if (fileVisibility && item.publicUri.isEmpty && hasPrivateFile) {
      unawaited(NativeBridge.exportFileToDownloads(
        path: item.filePath,
        name: item.fileName,
        mime: item.mime,
      ).then((res) async {
        final ok = res['ok'] == true;
        var uri = (res['uri'] as String?) ?? '';
        if (!ok || uri.isEmpty) {
          if (showInGallery) {
            final cat = DlCategoryClassifier.of(item);
            final galleryKind = switch (cat) {
              DlCategory.video => 'video',
              DlCategory.audio => 'audio',
              DlCategory.image => 'image',
              _ => '',
            };
            if (galleryKind.isNotEmpty) {
              final gRes = await NativeBridge.exportMediaToGallery(
                path: item.filePath,
                name: item.fileName,
                mime: item.mime,
                kind: galleryKind,
              );
              if (gRes['ok'] == true) {
                uri = (gRes['uri'] as String?) ?? '';
              }
            }
          }
        }
        if (uri.isNotEmpty) {
          item.publicUri = uri;
          if (uri != item.filePath) {
            // Wait for SHA-256 (if running) before removing duplicate private copy so we avoid 2x storage on all files.
            try { await shaFuture; } catch (_) {}
            try {
              final priv = File(item.filePath);
              if (await priv.exists()) await priv.delete();
            } catch (_) {}
            unawaited(NativeBridge.showDownloadCompleteNotif(
              id: item.id,
              fileName: item.fileName,
              filePath: uri,
              mime: item.mime,
              sizeLabel: formatBytes(item.totalBytes),
              thumbUrl: item.thumbnailUrl,
            ));
          }
          unawaited(_persist());
        }
      }));
    }
  }

  String _compactItemDetail(DownloadItem d) {
    if (d.status == DlStatus.merging) return 'Merging into MP4…';
    if (d.status == DlStatus.queuedWifi) return 'Waiting for Wi-Fi…';
    final isPaused = d.status == DlStatus.paused;
    final sizePart = d.totalBytes > 0
        ? '${formatBytes(d.downloadedBytes)} / ${formatBytes(d.totalBytes)}'
        : (d.hasParts && d.totalPartCount > 1
            ? '${d.donePartCount}/${d.totalPartCount} ${(d.isHls || d.isDash) ? "segs" : "parts"}'
            : (d.downloadedBytes > 0 ? formatBytes(d.downloadedBytes) : ''));
    if (isPaused) {
      return sizePart.isNotEmpty ? 'Paused · $sizePart' : 'Paused · tap Resume';
    }
    final segs = <String>[];
    if (sizePart.isNotEmpty) segs.add(sizePart);
    if (d.speedBytesPerSec > 0) segs.add('${formatBytes(d.speedBytesPerSec)}/s');
    if (d.etaSeconds > 0 && d.etaSeconds <= 86400) {
      segs.add(formatEta(d.etaSeconds).replaceAll(' left', ''));
    }
    return segs.isEmpty ? 'Starting…' : segs.join(' · ');
  }

  void _syncForegroundNotif({bool force = false}) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force && now - _lastNotifMs < 500) return;
    _lastNotifMs = now;

    final running = items.where((i) => i.status == DlStatus.running || i.status == DlStatus.merging).toList();
    final paused = items.where((i) => i.status == DlStatus.paused || i.status == DlStatus.queuedWifi).toList();
    if (running.isEmpty && paused.isEmpty) {
      unawaited(NativeBridge.updateDownloadNotif(active: false));
      return;
    }

    final visible = <DownloadItem>[...running, ...paused];
    final notifItems = visible.take(6).map((d) {
      final isP = d.status == DlStatus.paused || d.status == DlStatus.queuedWifi;
      final indet = !isP && d.totalBytes <= 0 && d.hlsTotalSegments <= 0 && d.status != DlStatus.merging;
      return <String, dynamic>{
        'id': d.id,
        'title': d.fileName,
        'detail': _compactItemDetail(d),
        'progress': d.progressPercent,
        'indeterminate': indet,
        'paused': isP,
        'thumbUrl': d.thumbnailUrl,
      };
    }).toList();

    if (running.isEmpty) {
      final first = paused.first;
      final avgP = (paused.fold(0.0, (s, i) => s + i.progress) / paused.length * 100).floor().clamp(0, 99);
      unawaited(NativeBridge.updateDownloadNotif(
        active: true,
        title: paused.length == 1 ? first.fileName : '${paused.length} downloads paused',
        detail: paused.length == 1 ? _compactItemDetail(first) : 'Expand to manage individual files',
        progress: paused.length == 1 ? first.progressPercent : avgP,
        paused: true,
        thumbUrl: first.thumbnailUrl,
        items: notifItems,
      ));
      return;
    }

    final totalSpd = running.fold(0, (s, i) => s + i.speedBytesPerSec);
    if (totalSpd > 0) ChunkScheduler.recordThroughput(totalSpd.toDouble());
    final avgProg = running.fold(0.0, (s, i) => s + i.progress) / running.length;
    final first = running.first;
    final pct = running.length == 1 ? first.progressPercent : (avgProg * 100).floor().clamp(0, 99);
    final title = visible.length == 1
        ? first.fileName
        : (paused.isEmpty
            ? 'Downloading ${running.length} files'
            : 'Downloading ${running.length} · ${paused.length} paused');
    final maxEta = running.fold(0, (m, i) => i.etaSeconds > m && i.etaSeconds <= 86400 ? i.etaSeconds : m);
    final summaryParts = <String>[];
    if (totalSpd > 0) summaryParts.add('${formatBytes(totalSpd)}/s');
    if (maxEta > 0) summaryParts.add(formatEta(maxEta));
    final detail = visible.length == 1
        ? _compactItemDetail(first)
        : (summaryParts.isEmpty ? 'Expand to manage individual files' : summaryParts.join(' · '));
    unawaited(NativeBridge.updateDownloadNotif(
      active: true,
      title: title,
      detail: detail,
      progress: pct,
      indeterminate: running.every((i) => i.totalBytes <= 0 && i.hlsTotalSegments <= 0),
      paused: false,
      thumbUrl: first.thumbnailUrl,
      items: notifItems,
    ));
  }

  void pause(DownloadItem item) {
    if (item.status != DlStatus.running && item.status != DlStatus.queued) return;
    item.status = DlStatus.paused;
    item.statusNote = null;
    item.speedBytesPerSec = 0;
    item.etaSeconds = -1;
    _runningIds.remove(item.id);
    _dispatchGen.remove(item.id);
    _cancelWriters(item.id);
    _closeClients(item.id);
    _clearLiveWorkerState(item);
    unawaited(_persist(immediate: true));
    _notifyThrottled(force: true);
    _syncForegroundNotif(force: true);
    _pumpQueue();
  }

  void _onNetworkStateChanged(bool onWifi) {
    if (_disposed || !onWifi) return;
    final waiting = items.where((i) => i.status == DlStatus.queuedWifi).toList();
    if (waiting.isEmpty) return;
    for (final item in waiting) {
      resume(item);
    }
  }

  void _onNetworkProfileChanged(Map<String, dynamic> info) {
    if (_disposed) return;
    ChunkScheduler.onNetworkProfileChanged(info);
    if ((info['netOnline'] as bool?) == true) {
      onNetworkRestored();
    }
  }

  Future<void> _writeHostCdnPref(String key, String value) async {
    try {
      final sp = await AurexPrefs.get();
      await sp.setString(key, value);
    } catch (_) {}
  }

  void _onPowerStateChanged(bool charging) {
    if (_disposed || !charging) return;
    if (items.any((i) => i.status == DlStatus.scheduled)) {
      unawaited(checkScheduledNow());
    }
  }


  void _ensureSchedulerTimer() {
    final scheduled = items.where((i) => i.status == DlStatus.scheduled).toList();
    if (scheduled.isEmpty) {
      _schedulerTimer?.cancel();
      _schedulerTimer = null;
      _schedulerFastMode = false;
      return;
    }
    // Timed / Night schedules check every 15s; Charger-only waits rely on instant OS push
    // with a gentle 60s fallback so battery drain stays near zero.
    final needsFast = scheduled.any((i) => i.scheduledAtMs > 0);
    if (_schedulerTimer != null && _schedulerFastMode == needsFast) return;
    _schedulerTimer?.cancel();
    _schedulerFastMode = needsFast;
    _schedulerTimer = Timer.periodic(
      Duration(seconds: needsFast ? 15 : 60),
      (_) => checkScheduledNow(),
    );
  }

  Future<void> checkScheduledNow() async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final scheduledItems = items.where((i) => i.status == DlStatus.scheduled).toList();
    if (scheduledItems.isEmpty) {
      _ensureSchedulerTimer();
      return;
    }
    bool? chargingNow;
    var startedAny = false;
    for (final item in scheduledItems) {
      var ready = false;
      if (item.scheduledAtMs > 0 && item.scheduledAtMs <= now) {
        ready = true;
      } else if (item.scheduledAtMs == 0) {
        if (scheduleMode != DlScheduleMode.charging) {
          ready = true;
        } else {
          chargingNow ??= await NativeBridge.isCharging();
          ready = chargingNow;
        }
      }
      if (ready) {
        item.scheduledAtMs = 0;
        item.error = null;
        _reconcileRunningSlots();
        if (_runningIds.length >= maxConcurrent.clamp(1, 5)) {
          item.status = DlStatus.queued;
        } else {
          item.status = DlStatus.running;
          unawaited(_dispatch(item));
        }
        startedAny = true;
      }
    }
    if (startedAny) {
      unawaited(_persist());
      _notifyStateChanged();
      _syncForegroundNotif(force: true);
    }
    _ensureSchedulerTimer();
  }

  void resume(DownloadItem item) {
    if (item.status == DlStatus.running || item.status == DlStatus.done || item.status == DlStatus.merging) return;
    item.scheduledAtMs = 0;
    item.urlExpired = false;
    item.error = null;
    item.statusNote = null;
    _reconcileRunningSlots();
    if (_runningIds.length >= maxConcurrent.clamp(1, 5)) {
      item.status = DlStatus.queued;
    } else {
      item.status = DlStatus.running;
      unawaited(_dispatch(item));
    }
    _ensureSchedulerTimer();
    unawaited(_persist());
    _notifyStateChanged();
    _syncForegroundNotif(force: true);
  }

  /// Ghost-Downloader-3 Mid-Download URL/Header Hot-Swap:
  /// Replaces an expired signed CDN URL without losing already-downloaded `.axdl` bytes.
  void updateDownloadUrl(
    DownloadItem item,
    String newUrl, {
    String? cookie,
    String? referer,
    String? userAgent,
    bool autoResume = true,
  }) {
    final clean = newUrl.trim();
    if (!clean.startsWith('http://') && !clean.startsWith('https://')) return;
    if (item.status == DlStatus.running) pause(item);
    item.url = clean;
    if (cookie != null) item.cookie = cookie;
    if (referer != null) item.referer = referer;
    if (userAgent != null && userAgent.isNotEmpty) item.userAgent = userAgent;
    item.urlExpired = false;
    item.error = null;
    unawaited(_persist(immediate: true));
    _notifyStateChanged();
    if (autoResume) resume(item);
  }

  void pauseAll() {
    for (final i in items) {
      if (i.status == DlStatus.running) pause(i);
    }
  }

  void resumeAll() {
    for (final i in items) {
      if (i.status == DlStatus.paused || i.status == DlStatus.queuedWifi || i.status == DlStatus.queued || i.status == DlStatus.failed) {
        resume(i);
      }
    }
  }

  void cancelAllActive() {
    for (final i in items.toList()) {
      if (i.status != DlStatus.done) {
        unawaited(deleteItem(i));
      }
    }
  }

  Future<void> deleteItem(DownloadItem item) async {
    _runningIds.remove(item.id);
    _dispatchGen.remove(item.id);
    _cancelWriters(item.id);
    _closeClients(item.id);
    items.remove(item);
    final removeFiles = deleteLocalFiles || item.status != DlStatus.done;
    if (removeFiles) {
      if (deleteLocalFiles && item.publicUri.isNotEmpty) {
        unawaited(NativeBridge.deleteExportedFile(item.publicUri));
      }
      try {
        final f = File(item.filePath);
        if (await f.exists()) await f.delete();
        for (final suffix in const ['.merging', '.vid.tmp', '.aud.tmp', '.hlsv.tmp', '.hlsa.tmp', '.dashv.tmp', '.dasha.tmp', '.ts']) {
          final tf = File('${item.filePath}$suffix');
          if (await tf.exists()) await tf.delete();
          if (suffix == '.vid.tmp' || suffix == '.aud.tmp') {
            await ChunkScheduler.cleanupSidecars('${item.filePath}$suffix');
          }
        }
        await ChunkScheduler.cleanupSidecars(item.filePath);
        for (var i = 0; i < max(6, item.partCount); i++) {
          final pf = File('${item.filePath}.part_$i');
          if (await pf.exists()) await pf.delete();
        }
        if (item.isHls || item.isDash) {
          final tmpRoot = await getTemporaryDirectory();
          for (final sub in ['ax_hls_${item.id}', 'ax_dash_${item.id}']) {
            final segDir = Directory('${tmpRoot.path}/$sub');
            if (await segDir.exists()) await segDir.delete(recursive: true);
          }
        }
      } catch (_) {}
    }
    _ensureSchedulerTimer();
    unawaited(_persist(immediate: true));
    _notifyStateChanged();
    _syncForegroundNotif(force: true);
    _pumpQueue();
  }

  Future<DownloadItem> _startDataUriDownload({
    required String url,
    String? title,
    String? mime,
    String? referer,
  }) async {
    final dir = await _downloadsDir();
    final comma = url.indexOf(',');
    final header = comma > 5 ? url.substring(5, comma) : '';
    final isBase64 = header.toLowerCase().contains(';base64');
    final headerMime = header.split(';').first.trim();
    final effMime = headerMime.isNotEmpty ? headerMime : ((mime != null && mime.trim().isNotEmpty) ? mime.trim() : 'application/octet-stream');
    final ext = _guessExt(title ?? '', effMime);
    final cleanName = _sanitizeName((title != null && title.trim().isNotEmpty) ? title.trim() : '', ext);
    final filePath = await _uniquePath(dir, cleanName);
    final item = DownloadItem(
      id: _nextId++,
      url: 'data:$effMime',
      fileName: filePath.split('/').last,
      filePath: filePath,
      mime: effMime,
      referer: referer ?? '',
      status: DlStatus.running,
    );
    items.insert(0, item);
    _notifyStateChanged();
    try {
      if (comma < 0) throw Exception('Malformed data URI');
      final rawPayload = url.substring(comma + 1);
      final Uint8List bytes = isBase64
          ? base64Decode(rawPayload.replaceAll(RegExp(r'\s+'), ''))
          : Uint8List.fromList(utf8.encode(Uri.decodeComponent(rawPayload)));
      item.totalBytes = bytes.length;
      await _ensureEnoughStorage(item, bytes.length);
      await File(filePath).writeAsBytes(bytes, flush: true);
      item.downloadedBytes = bytes.length;
      await _finalizeCompleted(item);
    } catch (e) {
      item.status = DlStatus.failed;
      item.error = e.toString().replaceFirst('Exception: ', '');
      unawaited(_persist());
      _notifyStateChanged();
    }
    return item;
  }

  void _onBlobDownloadEvent(String event, Map<String, dynamic> data) {
    if (_disposed) return;
    final sid = (data['sessionId'] as String?) ?? '';
    if (sid.isEmpty) return;
    switch (event) {
      case 'onBlobDownloadStart':
        unawaited(_beginBlobDownload(sid, data));
        break;
      case 'onBlobDownloadChunk':
        _appendBlobChunk(sid, (data['b64'] as String?) ?? '');
        break;
      case 'onBlobDownloadEnd':
        _finishBlobDownload(sid);
        break;
      case 'onBlobDownloadError':
        _failBlobDownload(sid, (data['error'] as String?) ?? 'Blob download failed');
        break;
    }
  }

  Future<void> _beginBlobDownload(String sid, Map<String, dynamic> data) async {
    try {
      if (!_notifPermAsked) {
        _notifPermAsked = true;
        unawaited(NativeBridge.ensureNotificationPermission());
      }
      final dir = await _downloadsDir();
      final mime = AurexDownloadManager._normalizeMime((data['mime'] as String?) ?? 'application/octet-stream');
      final totalBytes = (data['totalBytes'] as num?)?.toInt() ?? -1;
      final suggested = ((data['suggestedName'] as String?) ?? '').trim();
      final disp = ((data['disposition'] as String?) ?? '').trim();
      final pageTitle = ((data['pageTitle'] as String?) ?? '').trim();
      final pageUrl = ((data['pageUrl'] as String?) ?? '').trim();
      final cleanName = _resolveInitialFileName(
        url: ((data['url'] as String?) ?? 'blob:').trim(),
        disposition: disp,
        title: suggested.isNotEmpty ? suggested : null,
        fallbackTitle: pageTitle.isNotEmpty ? pageTitle : null,
        mime: mime,
      );
      final filePath = await _uniquePath(dir, cleanName);
      final finalName = filePath.split('/').last;
      final blobExt = AurexDownloadManager._validExtOf(finalName);
      final effMime = !AurexDownloadManager._isGenericMime(mime)
          ? mime
          : (blobExt != null ? AurexDownloadManager._mimeForSniffedExt(blobExt, 'application/octet-stream') : 'application/octet-stream');

      final item = DownloadItem(
        id: _nextId++,
        url: ((data['url'] as String?) ?? 'blob:').trim(),
        fileName: finalName,
        filePath: filePath,
        mime: effMime,
        referer: pageUrl,
        sourcePageUrl: pageUrl,
        totalBytes: totalBytes,
        status: DlStatus.running,
      );
      if (totalBytes > 0) {
        await _ensureEnoughStorage(item, totalBytes);
      }
      final sink = File(filePath).openWrite();
      _blobSessions[sid] = _BlobSession(item, sink);
      items.insert(0, item);
      _notifyStateChanged();
      unawaited(_persist());
      _syncForegroundNotif(force: true);
    } catch (e) {
      _failBlobDownload(sid, e.toString().replaceFirst('Exception: ', ''));
    }
  }

  void _appendBlobChunk(String sid, String b64) {
    final session = _blobSessions[sid];
    if (session == null || session.closed || b64.isEmpty) return;
    session.chain = session.chain.then((_) async {
      if (session.closed || session.item.status != DlStatus.running) return;
      final bytes = base64Decode(b64);
      if (bytes.isEmpty) return;
      session.sink.add(bytes);
      session.item.downloadedBytes += bytes.length;
      final res = session.speed.record(bytes.length, session.item.downloadedBytes, session.item.totalBytes);
      if (res.ticked) {
        session.item.speedBytesPerSec = res.speedBps;
        session.item.etaSeconds = res.etaSec;
        _notifyThrottled();
        _syncForegroundNotif();
      }
    }).catchError((Object e) {
      _failBlobDownload(sid, e.toString());
    });
  }

  void _finishBlobDownload(String sid) {
    final session = _blobSessions.remove(sid);
    if (session == null || session.closed) return;
    session.chain = session.chain.then((_) async {
      if (session.closed) return;
      session.closed = true;
      await session.sink.flush();
      await session.sink.close();
      if (session.item.status == DlStatus.running) {
        await _finalizeCompleted(session.item);
      }
      _syncForegroundNotif(force: true);
    }).catchError((Object e) {
      session.closed = true;
      session.item.status = DlStatus.failed;
      session.item.error = e.toString();
      unawaited(_persist());
      _notifyStateChanged();
      _syncForegroundNotif(force: true);
    });
  }

  void _failBlobDownload(String sid, String error) {
    final session = _blobSessions.remove(sid);
    if (session == null || session.closed) return;
    session.closed = true;
    unawaited(session.sink.close().catchError((_) {}));
    session.item.status = DlStatus.failed;
    session.item.error = error;
    session.item.speedBytesPerSec = 0;
    session.item.etaSeconds = -1;
    unawaited(_persist());
    _notifyStateChanged();
    _syncForegroundNotif(force: true);
  }


  /// 1DM-Grade Quality & Size Inspector: parses HLS `.m3u8` (video + M4A audio), DASH `.mpd` (video + M4A audio),
  /// and probes exact byte sizes for direct MP4/WebM/audio streams!
  Future<List<MediaQualityChoice>> inspectStreamQualities(
    DetectedStream stream, {
    double durationSec = 0,
  }) async {
    final choices = <MediaQualityChoice>[];
    var effReferer = stream.referer;
    var effOrigin = stream.origin.isNotEmpty
        ? stream.origin
        : (effReferer.isNotEmpty ? FastHeaders.deriveOrigin(effReferer) : '');
    final hdrs = <String, String>{
      if (stream.ua.isNotEmpty) 'User-Agent': stream.ua,
      if (effReferer.isNotEmpty) 'Referer': effReferer,
      if (effOrigin.isNotEmpty) 'Origin': effOrigin,
      if (stream.cookie.isNotEmpty) 'Cookie': stream.cookie,
    };
    final probeClient = AurexHttp.shared;
    Future<http.Response> getWithFallback(String url, {Duration timeout = const Duration(seconds: 6)}) async {
      final uri = Uri.parse(url);
      var r = await probeClient.get(uri, headers: hdrs).timeout(timeout);
      if (r.statusCode == 403 && hdrs.containsKey('Origin')) {
        final noOrig = Map<String, String>.from(hdrs)..remove('Origin');
        r = await probeClient.get(uri, headers: noOrig).timeout(timeout);
        if (r.statusCode == 200) {
          hdrs.remove('Origin');
          effOrigin = '';
        }
      }
      if (r.statusCode == 403 && hdrs.containsKey('Referer')) {
        final noRef = Map<String, String>.from(hdrs)
          ..remove('Origin')
          ..remove('Referer');
        r = await probeClient.get(uri, headers: noRef).timeout(timeout);
        if (r.statusCode == 200) {
          hdrs.remove('Origin');
          hdrs.remove('Referer');
          effOrigin = '';
          effReferer = '';
        }
      }
      return r;
    }

    var effKind = stream.kind;
    var effBody = stream.inlinePlaylist.trim();
    var effDur = durationSec;
    try {
      if (effKind == 'HLS') {
        if (effBody.isEmpty) {
          final res = await getWithFallback(stream.url);
          if (res.statusCode == 200) effBody = res.body;
        }
        if (effBody.isNotEmpty && HlsParser.isMasterPlaylist(effBody)) {
          var parsed = HlsParser.inspectMaster(
            masterUrl: stream.url,
            body: effBody,
            referer: effReferer,
            origin: effOrigin,
            ua: stream.ua,
            cookie: stream.cookie,
            durationSec: effDur,
          );
          if (effDur <= 0 && parsed.isNotEmpty) {
            final probeTarget = parsed.firstWhere((c) => !c.isAudioOnly, orElse: () => parsed.first);
            try {
              final vr = await getWithFallback(probeTarget.url, timeout: const Duration(seconds: 3));
              if (vr.statusCode == 200 && vr.body.contains('#EXTINF:')) {
                final d = HlsParser.parseMediaDurationSec(vr.body);
                if (d > 1.0) {
                  effDur = d;
                  parsed = HlsParser.inspectMaster(
                    masterUrl: stream.url,
                    body: effBody,
                    referer: effReferer,
                    origin: effOrigin,
                    ua: stream.ua,
                    cookie: stream.cookie,
                    durationSec: effDur,
                  );
                }
              }
            } catch (_) {}
          }
          choices.addAll(parsed);
        } else if (effBody.contains('#EXTINF:')) {
          final parsed = HlsParser.parseMediaPlaylist(playlistUrl: stream.url, body: effBody);
          final dur = HlsParser.parseMediaDurationSec(effBody);
          var estBytes = -1;
          if (parsed.segments.isNotEmpty) {
            final midSeg = parsed.segments[parsed.segments.length ~/ 2];
            try {
              final req = http.Request('GET', Uri.parse(midSeg.url))..headers.addAll({...hdrs, 'Range': 'bytes=0-0'});
              final r = await probeClient.send(req).timeout(const Duration(seconds: 3));
              await r.stream.drain<void>();
              final segLen = r.statusCode == 206
                  ? (int.tryParse((r.headers['content-range'] ?? '').split('/').last) ?? -1)
                  : (r.statusCode == 200 ? (r.contentLength ?? -1) : -1);
              if (segLen > 0) estBytes = segLen * parsed.segments.length;
            } catch (_) {}
          }
          final h = inferHeightFromUrl(stream.url);
          final lbl = h >= 144 ? (h >= 2160 ? '4K' : (h >= 1440 ? '2K' : '${h}p')) : 'HLS';
          final durStr = dur >= 60 ? '${(dur / 60).floor()}m ${(dur % 60).round()}s' : (dur > 0 ? '${dur.round()}s' : '');
          final det = [
            if (estBytes > 0) '~${formatBytes(estBytes)}',
            if (durStr.isNotEmpty) durStr,
            'HLS',
          ].join(' · ');
          choices.add(MediaQualityChoice(
            label: lbl,
            detail: det,
            url: stream.url,
            height: h,
            estBytes: estBytes,
            isHls: true,
            referer: effReferer,
            origin: effOrigin,
            ua: stream.ua,
            cookie: stream.cookie,
            inlinePlaylist: effBody.length <= 260000 ? effBody : '',
          ));
        }
      } else if (effKind == 'DASH') {
        var xml = effBody;
        if (xml.isEmpty || !xml.contains('<MPD')) {
          final res = await getWithFallback(stream.url);
          if (res.statusCode == 200) xml = res.body;
        }
        if (xml.contains('<MPD')) {
          choices.addAll(DashParser.inspectMpd(
            mpdUrl: stream.url,
            xml: xml,
            inlineXml: xml.length <= 260000 ? xml : '',
            referer: effReferer,
            origin: effOrigin,
            ua: stream.ua,
            cookie: stream.cookie,
          ));
        }
      }
    } catch (_) {}

    if (choices.isEmpty) {
      var sz = stream.sizeBytes;
      if (sz <= 0 && effKind != 'HLS' && effKind != 'DASH') {
        try {
          Future<http.StreamedResponse> sendRange(Map<String, String> h) async {
            final req = http.Request('GET', Uri.parse(stream.url))..headers.addAll({...h, 'Range': 'bytes=0-0'});
            return probeClient.send(req).timeout(const Duration(seconds: 4));
          }
          var r = await sendRange(hdrs);
          if (r.statusCode == 403 && hdrs.containsKey('Origin')) {
            await r.stream.drain<void>();
            final noOrig = Map<String, String>.from(hdrs)..remove('Origin');
            r = await sendRange(noOrig);
            if (r.statusCode == 206 || r.statusCode == 200) {
              hdrs.remove('Origin');
              effOrigin = '';
            }
          }
          if (r.statusCode == 403 && hdrs.containsKey('Referer')) {
            await r.stream.drain<void>();
            final noRef = Map<String, String>.from(hdrs)..remove('Origin')..remove('Referer');
            r = await sendRange(noRef);
            if (r.statusCode == 206 || r.statusCode == 200) {
              hdrs.remove('Origin');
              hdrs.remove('Referer');
              effOrigin = '';
              effReferer = '';
            }
          }
          final ct = (r.headers['content-type'] ?? '').toLowerCase();
          await r.stream.drain<void>();
          if (ct.contains('mpegurl')) {
            return await inspectStreamQualities(
              DetectedStream(
                url: stream.url,
                kind: 'HLS',
                sizeBytes: -1,
                referer: effReferer,
                origin: effOrigin,
                ua: stream.ua,
                cookie: stream.cookie,
              ),
              durationSec: effDur,
            );
          } else if (ct.contains('dash+xml')) {
            return await inspectStreamQualities(
              DetectedStream(
                url: stream.url,
                kind: 'DASH',
                sizeBytes: -1,
                referer: effReferer,
                origin: effOrigin,
                ua: stream.ua,
                cookie: stream.cookie,
              ),
              durationSec: effDur,
            );
          }
          if (r.statusCode == 206) {
            sz = int.tryParse((r.headers['content-range'] ?? '').split('/').last) ?? -1;
          } else if (r.statusCode == 200) {
            sz = r.contentLength ?? (int.tryParse(r.headers['content-length'] ?? '') ?? -1);
          }
          if (sz <= 0) {
            final hr = await probeClient.head(Uri.parse(stream.url), headers: hdrs).timeout(const Duration(seconds: 3));
            if (hr.statusCode == 200 || hr.statusCode == 206) {
              sz = int.tryParse(hr.headers['content-length'] ?? '') ?? -1;
            }
          }
        } catch (_) {}
      }
      final h = inferHeightFromUrl(stream.url);
      final isAud = effKind == 'AUDIO';
      final lbl = isAud ? 'M4A' : (h >= 144 ? (h >= 2160 ? '4K' : (h >= 1440 ? '2K' : '${h}p')) : effKind);
      final det = sz > 0 ? '$effKind · ${formatBytes(sz)}' : '$effKind stream';
      choices.add(MediaQualityChoice(
        label: lbl,
        detail: det,
        url: stream.url,
        height: h,
        estBytes: sz,
        isAudioOnly: isAud,
        isHls: effKind == 'HLS',
        isDash: effKind == 'DASH',
        referer: effReferer,
        origin: effOrigin,
        ua: stream.ua,
        cookie: stream.cookie,
        inlinePlaylist: stream.inlinePlaylist,
      ));
    }
    return choices;
  }

  /// Fast pre-download file-size probe (`Range: bytes=0-0` + `HEAD` fallback) for direct MP4/WebM/audio choices
  /// whose `estBytes` is unknown (<= 0), so the quality sheet can display file size before downloading.
  Future<int> probeChoiceSize(MediaQualityChoice c) async {
    if (c.estBytes > 0) return c.estBytes;
    if (c.isHls || c.isDash || !c.url.startsWith('http')) return -1;
    final uri = Uri.tryParse(c.url);
    if (uri == null) return -1;
    final clen = int.tryParse(uri.queryParameters['clen'] ?? '');
    if (clen != null && clen > 0) return clen;
    final hdrs = <String, String>{
      if (c.ua.isNotEmpty) 'User-Agent': c.ua,
      if (c.referer.isNotEmpty) 'Referer': c.referer,
      if (c.origin.isNotEmpty) 'Origin': c.origin,
      if (c.cookie.isNotEmpty) 'Cookie': c.cookie,
    };
    final client = AurexHttp.shared;
    try {
      Future<http.StreamedResponse> tryRange(Map<String, String> h) async {
        final req = http.Request('GET', uri)..headers.addAll({...h, 'Range': 'bytes=0-0'});
        return client.send(req).timeout(const Duration(seconds: 3));
      }
      var r = await tryRange(hdrs);
      if (r.statusCode == 403 && (hdrs.containsKey('Origin') || hdrs.containsKey('Referer'))) {
        await r.stream.drain<void>();
        final clean = Map<String, String>.from(hdrs)..remove('Origin')..remove('Referer');
        r = await tryRange(clean);
      }
      await r.stream.drain<void>();
      if (r.statusCode == 206) {
        final sz = int.tryParse((r.headers['content-range'] ?? '').split('/').last) ?? -1;
        if (sz > 0) return sz;
      } else if (r.statusCode == 200) {
        final sz = r.contentLength ?? (int.tryParse(r.headers['content-length'] ?? '') ?? -1);
        if (sz > 0) return sz;
      }
      final hr = await client.head(uri, headers: hdrs).timeout(const Duration(seconds: 3));
      if (hr.statusCode == 200 || hr.statusCode == 206) {
        return int.tryParse(hr.headers['content-length'] ?? '') ?? -1;
      }
    } catch (_) {}
    return -1;
  }

}
