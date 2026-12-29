import 'package:aurex_browser/core/engines/extension_engine.dart';
import 'package:flutter_test/flutter_test.dart';

String _u(String host, String path, [Map<String, String>? q]) =>
    Uri.https(host, path, q).toString();

void main() {
  group('ExtensionMatchUtils & BrowserExtension', () {
    test('extracts Chrome Web Store 32-char extension IDs accurately', () {
      const id = 'cjpalhdlnbpafiamejdnhcphjbkeiagm';
      expect(ExtensionMatchUtils.extractChromeExtensionId(id), equals(id));
      expect(
        ExtensionMatchUtils.extractChromeExtensionId(
          _u('example.com', '/detail/my-ext/$id', {'hl': 'en'}),
        ),
        equals(id),
      );
      expect(
        ExtensionMatchUtils.extractChromeExtensionId(
          _u('example.com', '/webstore/detail/$id'),
        ),
        equals(id),
      );
      expect(ExtensionMatchUtils.extractChromeExtensionId('not-a-valid-id'), isNull);
    });

    test('matches WebExtension & Userscript URL patterns cleanly without false matches', () {
      expect(
        ExtensionMatchUtils.patternMatchesUrl('<all_urls>', _u('example.com', '/watch', {'v': '1'})),
        isTrue,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('<all_urls>', 'about:blank'),
        isFalse,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('*://*.videohost.test/*', _u('www.videohost.test', '/watch')),
        isTrue,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('*://*.videohost.test/*', _u('videohost.test', '/shorts/123')),
        isTrue,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('*://*.videohost.test/*', _u('example.com', '/videohost.test')),
        isFalse,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('https://codehost.test/*', _u('codehost.test', '/repo/app')),
        isTrue,
      );
      expect(
        ExtensionMatchUtils.patternMatchesUrl('https://codehost.test/*', Uri.http('codehost.test', '/repo').toString()),
        isFalse,
      );
    });

    test('parses BrowserExtension metadata, site pause state, and kind labels', () {
      final mv3 = BrowserExtension.fromMap({
        'id': 'ext_1',
        'name': 'Dark Reader',
        'version': '4.9.88',
        'description': 'Dark mode for every website',
        'manifestVersion': 3,
        'kind': 'mv3',
        'enabled': true,
        'pinned': true,
        'iconPath': '',
        'popupPath': 'ui/popup/index.html',
        'hasPopup': true,
        'hasContentScripts': true,
        'matches': ['<all_urls>'],
        'permissions': ['storage', 'tabs'],
        'pausedHosts': ['codehost.test'],
        'installedAtMs': 1700000000,
      });

      expect(mv3.kindLabel, equals('MV3'));
      expect(mv3.hasPopup, isTrue);
      expect(mv3.runsOnAllSites, isTrue);
      expect(mv3.matchesUrl(_u('codehost.test', '/test')), isTrue);
      expect(mv3.isPausedOnHost('www.codehost.test'), isTrue);
      expect(mv3.isPausedOnHost('videohost.test'), isFalse);

      final userscript = BrowserExtension.fromMap({
        'id': 'us_1',
        'name': 'Custom Video Tweaks',
        'version': '3.0',
        'kind': 'userscript',
        'matches': ['*://*.videohost.test/*'],
        'hasPopup': false,
        'hasContentScripts': true,
      });
      expect(userscript.kindLabel, equals('Userscript'));
      expect(userscript.runsOnAllSites, isFalse);
      expect(userscript.matchesUrl(_u('m.videohost.test', '/watch')), isTrue);
      expect(userscript.matchesUrl(_u('example.org', '/page')), isFalse);
    });
  });
}
