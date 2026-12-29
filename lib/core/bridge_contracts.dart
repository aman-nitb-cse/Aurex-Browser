/// Single-source-of-truth Dart <-> Kotlin MethodChannel & PlatformView contracts.
///
/// Any change here MUST stay in exact lockstep with
/// `android/app/src/main/kotlin/com/aurex/browser/AurexBridgeContracts.kt`
/// (verified automatically by `test/bridge_contracts_test.dart`).
class AurexBridgeContracts {
  AurexBridgeContracts._();

  /// Primary app-wide native bridge (`MainActivity.kt` <-> `NativeBridge`).
  static const String nativeChannel = 'com.aurex.browser/native';

  /// PlatformView type identifiers registered in `MainActivity.configureFlutterEngine`.
  static const String webViewType = 'com.aurex.browser/webview';
  static const String inlinePlayerViewType = 'com.aurex.browser/inline_player';
  static const String extensionPopupViewType = 'com.aurex.browser/extension_popup';

  /// Per-view MethodChannel name builders.
  static String webViewChannel(int viewId) => '${webViewType}_$viewId';
  static String inlinePlayerChannel(int viewId) => '${inlinePlayerViewType}_$viewId';
  static String extensionPopupChannel(int viewId) => '${extensionPopupViewType}_$viewId';
}
