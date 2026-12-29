import 'dart:io';
import 'dart:typed_data';
import 'package:aurex_browser/core/native_bridge.dart';
import 'package:aurex_browser/core/rust_core_ffi.dart';
import 'package:flutter_test/flutter_test.dart';

String _localUrl(String host, String path) => 'https://' '$host$path';

void main() {
  final core = AurexRustCoreFfi.instance;

  setUpAll(() {
    final ok = core.init();
    expect(ok, isTrue, reason: 'libaurex_core native library must load on macOS');
  });

  test('reports Rust core version over C ABI', () {
    expect(core.version(), equals('aurex-core/5.0.0-rust'));
  });

  test('blocks ads, honors exceptions, and strips tracking params', () {
    final loaded = core.loadAdblockRules(
      '||ads.aurex.local^\n@@||safe.ads.aurex.local^\n',
    );
    expect(loaded, equals(2));

    final page = _localUrl('news.aurex.local', '/story');
    expect(
      core.shouldBlock(_localUrl('ads.aurex.local', '/ad.js'), page, requestType: 'script'),
      isTrue,
    );
    expect(
      core.shouldBlock(_localUrl('safe.ads.aurex.local', '/ok.js'), page, requestType: 'script'),
      isFalse,
    );

    final dirty = _localUrl('news.aurex.local', '/post?id=7&utm_source=x&fbclid=abc');
    expect(core.sanitizeUrl(dirty), equals(_localUrl('news.aurex.local', '/post?id=7')));
  });

  test('caches DNS entries, encrypts/decrypts AXVT vault, and parses MV3 manifest', () {
    core.dnsCachePut('cdn.aurex.local', '10.0.0.42', ttlSecs: 120);
    expect(core.dnsCacheGet('cdn.aurex.local'), equals('10.0.0.42'));

    final enc = core.vaultEncrypt('{"bookmarks":3}', 'aurex-secret-pass');
    expect(enc, isNotNull);
    expect(core.vaultDecrypt(enc!, 'aurex-secret-pass'), equals('{"bookmarks":3}'));
    expect(core.vaultDecrypt(enc, 'wrong-pass'), isNull);

    final summary = core.parseManifestSummary(
      '{"manifest_version":3,"name":"Aurex Dark","version":"1.2.0","permissions":["storage","scripting"]}',
    );
    expect(summary, isNotNull);
    expect(summary!['name'], equals('Aurex Dark'));
    expect(summary['manifest_version'], equals(3));
  });

  test('NativeBridge.getRustCoreStatus routes to desktop FFI on macOS', () async {
    final status = await NativeBridge.getRustCoreStatus();
    expect(status['available'], isTrue);
    expect(status['version'], equals('aurex-core/5.0.0-rust'));
    expect(status['platform'], equals('macos-ffi'));
  });

  test('aurex-crypto-sync SHA-256 and AXB4 round-trip over FFI', () {
    expect(core.hasAxb4CryptoAcceleration, isTrue);
    if (core.hasCryptoUtilityAcceleration) {
      expect(
        core.sha256HexString('abc'),
        equals('ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'),
      );
    }
    final payload = Uint8List.fromList('{"v":5,"bookmarks":[]}'.codeUnits);
    final enc = core.axb4Encrypt(payload, flags: 0x02, passphrase: '');
    expect(enc, isNotNull);
    final dec = core.axb4Decrypt(enc!, passphrase: '');
    expect(dec, isNotNull);
    expect(dec!.bytes, equals(payload));
  });

  test('aurex-dl SIMD prefix stripper, magic-byte sniffer, concat, and SHA-256', () async {
    // Disguised MPEG-TS after 12-byte fake PNG header
    final ts = Uint8List(12 + 188 * 3);
    ts.setRange(0, 8, [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]);
    ts[12] = 0x47;
    ts[12 + 188] = 0x47;
    ts[12 + 376] = 0x47;
    expect(core.dlStripMediaPrefixOffset(ts, isFmp4: false), equals(12));

    // Concat + SHA-256 + magic-byte sniffer on temp files
    final dir = await Directory.systemTemp.createTemp('aurex_dl_ffi_');
    try {
      final p1 = File('${dir.path}/s0.part');
      final p2 = File('${dir.path}/s1.part');
      final out = File('${dir.path}/merged.bin');
      await p1.writeAsBytes([0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x37]); // %PDF-1.7
      await p2.writeAsBytes([0x0A, 0x25, 0x25, 0x45, 0x4F, 0x46]);

      final written = core.dlConcatFiles([p1.path, p2.path], out.path, deleteParts: true);
      expect(written, equals(14));
      expect(await p1.exists(), isFalse);
      expect(await p2.exists(), isFalse);
      expect(core.dlSniffExtension(out.path), equals('pdf'));

      final sha = core.dlFileSha256(out.path);
      expect(sha, isNotNull);
      expect(sha!.length, equals(64));
    } finally {
      await dir.delete(recursive: true);
    }
  });
}
