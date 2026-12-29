import 'package:flutter_test/flutter_test.dart';
import 'package:aurex_browser/core/engines/app_log.dart';

void main() {
  group('AppLog microsecond frame monitor (Issue 10)', () {
    test('counts build, raster, and total separately against 120 Hz budget', () {
      AppLog.resetFrameStats(overrideHz: 120.0);
      // 120 Hz => 1x = 8333 us, 2x = 16666 us.
      // 1) Healthy frame: build 3.0 ms, raster 4.0 ms, total 7.0 ms
      AppLog.recordFrameSampleUs(3000, 4000, 7000);
      // 2) Build-only >1x: build 9.5 ms, raster 3.0 ms, total 12.5 ms
      AppLog.recordFrameSampleUs(9500, 3000, 12500);
      // 3) Raster-only >2x: build 4.0 ms, raster 18.0 ms, total 22.0 ms
      AppLog.recordFrameSampleUs(4000, 18000, 22000);
      // 4) Both >2x and severe stall: build 20.0 ms, raster 90.0 ms, total 110.0 ms
      AppLog.recordFrameSampleUs(20000, 90000, 110000);

      final snap = AppLog.frameStatsSnapshot();
      expect(snap['refreshHz'], 120.0);
      expect(snap['budgetUs'], 8333);
      expect(snap['budget2xUs'], 16666);
      expect(snap['frames'], 4);

      expect(snap['buildOver1x'], 2);
      expect(snap['buildOver2x'], 1);
      expect(snap['buildWorstUs'], 20000);

      expect(snap['rasterOver1x'], 2);
      expect(snap['rasterOver2x'], 2);
      expect(snap['rasterWorstUs'], 90000);

      expect(snap['totalOver1x'], 3);
      expect(snap['totalOver2x'], 2);
      expect(snap['totalWorstUs'], 110000);
      expect(snap['severeStalls'], 1);
      expect(snap['freezeFrames'], 0);

      final summary = AppLog.frameStatsSummary();
      expect(summary, contains('120.0Hz'));
      expect(summary, contains('budget=8333us'));
      expect(summary, contains('Build :'));
      expect(summary, contains('Raster:'));
    });

    test('computes accurate p50/p95/p99 from allocation-free histogram', () {
      AppLog.resetFrameStats(overrideHz: 120.0);
      // 95 frames at 4.0 ms build / 5.0 ms raster, 4 frames at 12.0 ms, 1 frame at 30.0 ms
      for (var i = 0; i < 95; i++) {
        AppLog.recordFrameSampleUs(4000, 5000, 9000);
      }
      for (var i = 0; i < 4; i++) {
        AppLog.recordFrameSampleUs(12000, 12000, 24000);
      }
      AppLog.recordFrameSampleUs(30000, 30000, 60000);

      final snap = AppLog.frameStatsSnapshot();
      expect(snap['frames'], 100);
      // Bucket upper bound for 4000 us (bucket 40) is 4100 us
      expect(snap['buildP50Us'], 4100);
      expect(snap['buildP95Us'], 4100);
      // 99th frame is 12000 us (bucket 120 -> 12100 us)
      expect(snap['buildP99Us'], 12100);
      expect(snap['buildOver1x'], 5);
      expect(snap['buildOver2x'], 1);
    });

    test('adapts budget cleanly to 60 Hz display', () {
      AppLog.resetFrameStats(overrideHz: 60.0);
      // 60 Hz => 1x = 16667 us, 2x = 33334 us.
      AppLog.recordFrameSampleUs(10000, 12000, 15000);
      AppLog.recordFrameSampleUs(18000, 10000, 28000);

      final snap = AppLog.frameStatsSnapshot();
      expect(snap['budgetUs'], 16667);
      expect(snap['buildOver1x'], 1);
      expect(snap['buildOver2x'], 0);
      expect(snap['rasterOver1x'], 0);
      expect(snap['totalOver1x'], 1);
      expect(snap['totalOver2x'], 0);
    });
  });
}
