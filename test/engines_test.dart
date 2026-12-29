import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:aurex_browser/core/engines/ad_blocker_engine.dart';
import 'package:aurex_browser/core/engines/download_tools_engine.dart';
import 'package:aurex_browser/core/engines/find_engine.dart';
import 'package:aurex_browser/core/engines/privacy_engine.dart';
import 'package:aurex_browser/core/engines/video_vault_engine.dart';
import 'package:aurex_browser/core/rust_core_ffi.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('PrivacyUrlSanitizer & PrivacyScripts', () {
    test('strips exact and prefix tracking params while preserving real params and hash', () {
      final base = Uri(
        scheme: 'https',
        host: 'aurex.local',
        path: '/article',
        query: 'id=42&utm_source=social&fbclid=abc123&pf_rd_r=XYZ&page=2',
        fragment: 'comments',
      ).toString();
      final expected = Uri(
        scheme: 'https',
        host: 'aurex.local',
        path: '/article',
        query: 'id=42&page=2',
        fragment: 'comments',
      ).toString();
      expect(PrivacyUrlSanitizer.stripTrackingParams(base), expected);
    });

    test('returns null when URL has no tracking params', () {
      final clean = Uri(
        scheme: 'https',
        host: 'aurex.local',
        path: '/search',
        query: 'q=flutter&sort=top',
      ).toString();
      expect(PrivacyUrlSanitizer.stripTrackingParams(clean), isNull);
    });

    test('privacy scripts expose WebRTC shield and WebGL readPixels guard', () {
      expect(PrivacyScripts.webrtcShieldJs, contains('RTCPeerConnection'));
      expect(PrivacyScripts.webrtcShieldJs, contains('typ host'));
      expect(PrivacyScripts.fingerprintShieldJs, contains('readPixels'));
      expect(PrivacyScripts.gpcJs, contains('globalPrivacyControl'));
    });
  });

  group('FindEngine (findAllMatchRanges)', () {
    test('supports case-insensitive, case-sensitive, whole-word, and safe regex search', () {
      const text = 'Aurex browser builds fast aurex-core and AUREX.';
      expect(findAllMatchRanges(text, 'aurex').length, 3);
      expect(findAllMatchRanges(text, 'Aurex', caseSensitive: true).length, 1);
      expect(findAllMatchRanges(text, 'aurex', wholeWord: true).length, 3);
      expect(findAllMatchRanges('testing test contest', 'test', wholeWord: true).length, 1);
      expect(findAllMatchRanges('v1.2 and v3.45', r'v\d+\.\d+', useRegex: true).length, 2);
      expect(findAllMatchRanges('hello', '[unclosed', useRegex: true), isEmpty);
    });
  });

  group('VideoVaultEngine (.nomedia)', () {
    test('creates .nomedia guard in vault directory', () async {
      final tmp = await Directory.systemTemp.createTemp('aurex_vault_test_');
      try {
        await VideoVaultEngine.ensureNoMediaGuard(tmp);
        expect(await File('${tmp.path}/.nomedia').exists(), isTrue);
      } finally {
        await tmp.delete(recursive: true);
      }
    });
  });

  group('AdBlockerEngine & DownloadTools', () {
    test('AdBlockerEngine blocks added domains via LRU cache and whitelists essential hosts', () {
      final ab = AdBlockerEngine.instance;
      ab.addExtraBlockedDomains(const ['ads.tracker.local']);
      expect(ab.blocksHost('ads.tracker.local'), isTrue);
      expect(ab.blocksHost('ads.tracker.local'), isTrue);
      expect(ab.blocksHost('stripe.com'), isFalse);
    });

    test('DownloadTools computes streaming SHA-256 via native Rust', () async {
      final ffi = AurexRustCoreFfi.instance;
      ffi.init();
      if (!ffi.hasDownloaderAcceleration) return;
      final tmp = await Directory.systemTemp.createTemp('aurex_dl_hash_');
      try {
        final f = File('${tmp.path}/hello.txt');
        await f.writeAsString('aurex-browser');
        final hash = await DownloadTools.computeFileSha256InIsolate(f.path);
        expect(hash, isNotNull);
        expect(DownloadTools.isSha256Hex(hash), isTrue);
      } finally {
        await tmp.delete(recursive: true);
      }
    });
  });
}
