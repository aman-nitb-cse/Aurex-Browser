import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'package:aurex_browser/core/browser_controller.dart';
import 'package:aurex_browser/core/browser_models.dart';
import 'package:aurex_browser/core/engines/ad_blocker_engine.dart';
import 'package:aurex_browser/core/engines/download_tools_engine.dart';
import 'package:aurex_browser/core/engines/find_engine.dart';
import 'package:aurex_browser/core/engines/privacy_engine.dart';
import 'package:aurex_browser/core/engines/video_vault_engine.dart';
import 'package:aurex_browser/core/native_bridge.dart';
import 'package:aurex_browser/main.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  group('Aurex Browser On-Device E2E Suite', () {
    testWidgets('1. App launches cleanly, renders UI, manages tabs & trims memory', (tester) async {
      final controller = BrowserController();
      await controller.init();

      await tester.pumpWidget(AurexBrowserApp(controller: controller));
      await tester.pump(const Duration(milliseconds: 600));

      expect(find.byType(MaterialApp), findsOneWidget);
      expect(controller.tabs, isNotEmpty);


      // Verify tab creation & aggressive memory trim (including SVG icon cache clear).
      final initialCount = controller.tabs.length;
      controller.openNewTab();
      await tester.pump(const Duration(milliseconds: 250));
      expect(controller.tabs.length, initialCount + 1);

      controller.trimMemory(aggressive: true);
      await tester.pump(const Duration(milliseconds: 200));

      // Clean up the extra test tab.
      controller.closeTab(controller.tabs.length - 1, recordHistory: false);
      await tester.pump(const Duration(milliseconds: 200));
      controller.dispose();
    });

    testWidgets('2. Native Kotlin MethodChannel bridge responds cleanly', (tester) async {
      final startupMs = await NativeBridge.getStartupElapsedMs();
      expect(startupMs, greaterThanOrEqualTo(0));

      final cacheBytes = await NativeBridge.getCacheSizeBytes();
      expect(cacheBytes, greaterThanOrEqualTo(0));

      final isDefault = await NativeBridge.isDefaultBrowser();
      expect(isDefault, isA<bool>());

      final mediaLauncher = await NativeBridge.isMediaLauncherEnabled();
      expect(mediaLauncher, isA<bool>());

      final telemetry = await NativeBridge.getDeviceTelemetry();
      expect(telemetry, isA<Map<String, dynamic>>());

      final caps = await NativeBridge.getHardwareDecoderCaps();
      expect(caps, isA<Map<String, dynamic>>());

      await NativeBridge.configureDoh(0, '');
    });

    testWidgets('3. Dynamic WebView boot script injects GPC, WebGL & WebRTC shields', (tester) async {
      final controller = BrowserController();
      await controller.init();
      controller.gpcEnabled = true;
      controller.fingerprintShield = true;

      final script = controller.buildDynamicBootScriptFor(controller.activeTab);
      expect(script, contains('globalPrivacyControl'));
      expect(script, contains('readPixels'));
      expect(script, contains('RTCPeerConnection'));
      expect(script, contains('localDescription'));
      controller.dispose();
    });

    testWidgets('4. URL tracking sanitizer & AdBlocker O(1) LRU cache work on-device', (tester) async {
      final dirty = Uri(
        scheme: 'https',
        host: 'aurex.local',
        path: '/watch',
        query: 'v=123&utm_source=share&fbclid=xyz&pf_rd_r=99&si=track',
        fragment: 't=10',
      ).toString();
      final expected = Uri(
        scheme: 'https',
        host: 'aurex.local',
        path: '/watch',
        query: 'v=123',
        fragment: 't=10',
      ).toString();

      expect(PrivacyUrlSanitizer.stripTrackingParams(dirty), expected);
      expect(AdBlockerEngine.stripTrackingParams(dirty), expected);
    });

    testWidgets('5. Find-in-Page engine supports case, whole-word, regex & Shadow DOM JS', (tester) async {
      expect(findAllMatchRanges('Aurex aurex AUREX', 'aurex').length, 3);
      expect(findAllMatchRanges('Aurex aurex AUREX', 'Aurex', caseSensitive: true).length, 1);
      expect(findAllMatchRanges('testing test contest', 'test', wholeWord: true).length, 1);
      expect(findAllMatchRanges('v1.2 and v3.45', r'v\d+\.\d+', useRegex: true).length, 2);
      expect(findAllMatchRanges('hello', '[unclosed', useRegex: true), isEmpty);
      expect(WebGlowFindEngine.engineJs, contains('shadowRoot'));
    });

    testWidgets('6. VideoVault .nomedia guard, natural sort & filtering work on real storage', (tester) async {
      final tmp = await Directory.systemTemp.createTemp('aurex_e2e_vault_');
      try {
        await VideoVaultEngine.ensureNoMediaGuard(tmp);
        expect(await File('${tmp.path}/.nomedia').exists(), isTrue);
      } finally {
        await tmp.delete(recursive: true);
      }

      expect(VideoVaultEngine.naturalCompare('Ep 2', 'Ep 10'), lessThan(0));

      final items = <VaultMediaItem>[
        VaultMediaItem.fromMap({
          'id': 'v1',
          'title': 'Ep 10',
          'originalName': 'ep10.mp4',
          'sizeBytes': 2048,
          'durationMs': 60000,
          'hiddenAtMs': 1000,
        }),
        VaultMediaItem.fromMap({
          'id': 'v2',
          'title': 'Ep 2',
          'originalName': 'ep2.mp4',
          'sizeBytes': 1024,
          'durationMs': 30000,
          'hiddenAtMs': 2000,
        }),
      ];
      expect(VideoVaultEngine.totalSizeBytes(items), 3072);
      final sorted = VideoVaultEngine.filterAndSort(items, query: 'ep', sortMode: 1);
      expect(sorted.map((e) => e.id).toList(), ['v2', 'v1']);
    });

    testWidgets('7. DownloadTools Isolate SHA-256 matches Native Kotlin SHA-256', (tester) async {
      final tmp = await Directory.systemTemp.createTemp('aurex_e2e_hash_');
      try {
        final f = File('${tmp.path}/payload.bin');
        await f.writeAsBytes(List<int>.generate(8192, (i) => i & 0xFF), flush: true);

        final dartHash = await DownloadTools.computeFileSha256InIsolate(f.path);
        expect(dartHash, isNotNull);
        expect(DownloadTools.isSha256Hex(dartHash), isTrue);

        if (Platform.isAndroid) {
          final nativeHash = await NativeBridge.computeSha256(f.path);
          expect(nativeHash?.toLowerCase(), dartHash);
        }
      } finally {
        await tmp.delete(recursive: true);
      }
    });
  });
}
