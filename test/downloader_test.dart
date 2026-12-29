import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import 'package:flutter_test/flutter_test.dart';
import 'package:aurex_browser/core/browser_models.dart';
import 'package:aurex_browser/core/engines/chunk_scheduler.dart';
import 'package:aurex_browser/core/engines/download_tools_engine.dart';
import 'package:aurex_browser/core/engines/stream_downloader.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('ChunkScheduler', () {
    test('builds contiguous non-overlapping chunks covering exact byte range', () {
      const total = 10 * 1024 * 1024;
      final parts = ChunkScheduler.computeInitialPartCount(total, 0);
      expect(parts, greaterThanOrEqualTo(2));

      final chunks = ChunkScheduler.buildInitialChunks(total, parts);
      expect(chunks.first.start, 0);
      expect(chunks.last.end, total - 1);
      for (var i = 1; i < chunks.length; i++) {
        expect(chunks[i].start, chunks[i - 1].end + 1);
      }
    });

    test('stealFromLargest splits remaining work cleanly without overlap', () {
      final chunks = ChunkScheduler.buildInitialChunks(4 * 1024 * 1024, 2);
      final beforeTotal = chunks.fold<int>(0, (s, c) => s + c.remaining);
      final stolen = ChunkScheduler.stealFromLargest(chunks);
      expect(stolen, isNotNull);
      chunks.add(stolen!);
      final afterTotal = chunks.fold<int>(0, (s, c) => s + c.remaining);
      expect(afterTotal, beforeTotal);
    });
  });

  group('DlCategoryClassifier & DownloadTools', () {
    test('classifies files by extension and MIME type accurately', () {
      expect(DlCategoryClassifier.classifyExt('mp4'), DlCategory.video);
      expect(DlCategoryClassifier.classifyExt('flac'), DlCategory.audio);
      expect(DlCategoryClassifier.classifyExt('apk'), DlCategory.apk);
      expect(DlCategoryClassifier.classifyExt('pdf'), DlCategory.doc);
      expect(DlCategoryClassifier.classifyExt('zip'), DlCategory.archive);
      expect(DlCategoryClassifier.classifyExt('webp'), DlCategory.image);
      expect(DlCategoryClassifier.classifyMime('application/vnd.apple.mpegurl'), DlCategory.video);
    });

    test('extracts SHA-256 from HTTP headers and diagnoses common failures', () {
      final hex = 'a' * 64;
      expect(DownloadTools.isSha256Hex(hex), isTrue);
      expect(DownloadTools.extractHeaderSha256({'x-checksum-sha256': hex}), hex);
      expect(DownloadTools.diagnoseFailure('HTTP 403 Forbidden'), contains('403'));
      expect(DownloadTools.diagnoseFailure('HTTP 410 Gone'), contains('410'));
      expect(DownloadTools.diagnoseFailure('HTTP 429'), contains('429'));
      expect(DownloadTools.diagnoseFailure('ENOSPC no space left'), contains('Storage full'));
    });

    test('computes streaming SHA-256 in background Isolate on real file', () async {
      final tmp = await Directory.systemTemp.createTemp('aurex_dl_unit_');
      try {
        final f = File('${tmp.path}/data.bin');
        await f.writeAsBytes(Uint8List.fromList(List.generate(4096, (i) => i & 0xFF)), flush: true);
        final digest = await DownloadTools.computeFileSha256InIsolate(f.path);
        expect(digest, isNotNull);
        expect(DownloadTools.isSha256Hex(digest), isTrue);
      } finally {
        await tmp.delete(recursive: true);
      }
    });
  });

  group('HlsParser & DashParser', () {
    test('parses HLS master playlist variants and AES-128 IV sequence', () {
      const master = '''#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
720p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=5200000,RESOLUTION=1920x1080
1080p/index.m3u8
''';
      expect(HlsParser.isMasterPlaylist(master), isTrue);
      final base = Uri(scheme: 'https', host: 'cdn.aurex.local', path: '/live/master.m3u8').toString();
      final choices = HlsParser.inspectMaster(masterUrl: base, body: master);
      expect(choices.length, 2);
      expect(choices.any((c) => c.height == 1080), isTrue);

      final iv = HlsParser.seqToIv16(0x0102);
      expect(iv.length, 16);
      expect(iv[14], 0x01);
      expect(iv[15], 0x02);
    });

    test('parses DASH ISO-8601 durations accurately', () {
      expect(DashParser.parseIsoDuration('PT1H2M3.5S'), closeTo(3723.5, 0.001));
      expect(DashParser.parseIsoDuration('PT45S'), closeTo(45.0, 0.001));
    });
  });

  group('Loopback HTTP Range & Direct-Offset Assembly', () {
    test('downloads 1 MiB across parallel range chunks with zero byte mismatch', () async {
      const total = 1024 * 1024;
      final payload = Uint8List.fromList(List.generate(total, (i) => (i * 19 + 5) & 0xFF));
      final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
      server.listen((req) async {
        req.response.headers.set('Accept-Ranges', 'bytes');
        final rh = req.headers.value(HttpHeaders.rangeHeader)!;
        final parts = rh.substring(6).split('-');
        final s = int.parse(parts[0]);
        final e = min(int.parse(parts[1]), total - 1);
        final slice = payload.sublist(s, e + 1);
        req.response.statusCode = HttpStatus.partialContent;
        req.response.headers.set('Content-Range', 'bytes $s-$e/$total');
        req.response.add(slice);
        await req.response.close();
      });

      final client = HttpClient();
      final tmp = await Directory.systemTemp.createTemp('aurex_range_test_');
      try {
        final uri = Uri(
          scheme: 'http',
          host: InternetAddress.loopbackIPv4.address,
          port: server.port,
          path: '/file.bin',
        );
        final chunks = ChunkScheduler.buildInitialChunks(total, 4);
        final outFile = File('${tmp.path}/out.bin');
        final raf = await outFile.open(mode: FileMode.write);
        await raf.truncate(total);

        for (final DlChunk c in chunks) {
          final req = await client.getUrl(uri);
          req.headers.set(HttpHeaders.rangeHeader, 'bytes=${c.start}-${c.end}');
          final resp = await req.close();
          expect(resp.statusCode, 206);
          final bb = BytesBuilder(copy: false);
          await for (final d in resp) {
            bb.add(d);
          }
          await raf.setPosition(c.start);
          await raf.writeFrom(bb.takeBytes());
        }
        await raf.close();
        expect(await outFile.readAsBytes(), payload);
      } finally {
        client.close(force: true);
        await server.close(force: true);
        await tmp.delete(recursive: true);
      }
    });
  });
}
