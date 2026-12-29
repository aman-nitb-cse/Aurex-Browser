package com.aurex.browser

/**
 * Single-source-of-truth Kotlin <-> Dart MethodChannel & PlatformView contracts.
 *
 * Any change here MUST stay in exact lockstep with `lib/core/bridge_contracts.dart`
 * (verified automatically by `test/bridge_contracts_test.dart`).
 */
object AurexBridgeContracts {
    const val NATIVE_CHANNEL = "com.aurex.browser/native"

    const val WEBVIEW_VIEW_TYPE = "com.aurex.browser/webview"
    const val INLINE_PLAYER_VIEW_TYPE = "com.aurex.browser/inline_player"
    const val EXTENSION_POPUP_VIEW_TYPE = "com.aurex.browser/extension_popup"

    fun webViewChannel(viewId: Int): String = "${WEBVIEW_VIEW_TYPE}_$viewId"
    fun inlinePlayerChannel(viewId: Int): String = "${INLINE_PLAYER_VIEW_TYPE}_$viewId"
    fun extensionPopupChannel(viewId: Int): String = "${EXTENSION_POPUP_VIEW_TYPE}_$viewId"
}
