import 'dart:io';
import 'package:flutter_test/flutter_test.dart';
import 'package:aurex_browser/core/bridge_contracts.dart';

void main() {
  group('AurexBridgeContracts', () {
    test('exposes canonical channel and PlatformView identifiers', () {
      expect(AurexBridgeContracts.nativeChannel, 'com.aurex.browser/native');
      expect(AurexBridgeContracts.webViewType, 'com.aurex.browser/webview');
      expect(AurexBridgeContracts.inlinePlayerViewType, 'com.aurex.browser/inline_player');
      expect(AurexBridgeContracts.extensionPopupViewType, 'com.aurex.browser/extension_popup');

      expect(AurexBridgeContracts.webViewChannel(42), 'com.aurex.browser/webview_42');
      expect(AurexBridgeContracts.inlinePlayerChannel(7), 'com.aurex.browser/inline_player_7');
      expect(AurexBridgeContracts.extensionPopupChannel(99), 'com.aurex.browser/extension_popup_99');
    });

    test('stays in exact lockstep with Kotlin AurexBridgeContracts.kt', () {
      final ktFile = File('android/app/src/main/kotlin/com/aurex/browser/AurexBridgeContracts.kt');
      expect(ktFile.existsSync(), isTrue, reason: 'Kotlin contract file must exist');
      final kt = ktFile.readAsStringSync();

      expect(kt, contains('const val NATIVE_CHANNEL = "${AurexBridgeContracts.nativeChannel}"'));
      expect(kt, contains('const val WEBVIEW_VIEW_TYPE = "${AurexBridgeContracts.webViewType}"'));
      expect(kt, contains('const val INLINE_PLAYER_VIEW_TYPE = "${AurexBridgeContracts.inlinePlayerViewType}"'));
      expect(kt, contains('const val EXTENSION_POPUP_VIEW_TYPE = "${AurexBridgeContracts.extensionPopupViewType}"'));
    });
  });
}
