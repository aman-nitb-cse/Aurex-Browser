import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';
import '../core/adblock_engine.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/page_tools_js.dart';

/// Unified Cross-Platform Web Engine (`flutter_inappwebview` on Android, macOS, Windows & iOS).
class AurexWebEngineView extends StatefulWidget {
  final BrowserTab tab;
  final BrowserController controller;
  final void Function(String msg) onToast;
  final void Function(String url, bool isImage)? onLinkLongPress;

  const AurexWebEngineView({
    super.key,
    required this.tab,
    required this.controller,
    required this.onToast,
    this.onLinkLongPress,
  });

  static Future<void> clearAllWebData() async {
    try {
      await InAppWebViewController.clearAllCache();
    } catch (_) {}
    try {
      await CookieManager.instance().deleteAllCookies();
    } catch (_) {}
  }

  @override
  State<AurexWebEngineView> createState() => _AurexWebEngineViewState();
}

class _AurexWebEngineViewState extends State<AurexWebEngineView> implements TabWebCommands {
  InAppWebViewController? _webCtrl;
  String _lastRequestedUrl = '';

  bool get _supportsNativeWebView =>
      kIsWeb || Platform.isAndroid || Platform.isIOS || Platform.isMacOS || Platform.isWindows;

  @override
  void initState() {
    super.initState();
    _lastRequestedUrl = widget.tab.url;
    widget.controller.attachWebHandle(widget.tab.id, this);
  }

  @override
  void didUpdateWidget(covariant AurexWebEngineView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.tab.id != widget.tab.id) {
      widget.controller.detachWebHandle(oldWidget.tab.id);
      widget.controller.attachWebHandle(widget.tab.id, this);
    }
    if (widget.tab.url.isNotEmpty && widget.tab.url != _lastRequestedUrl) {
      _lastRequestedUrl = widget.tab.url;
      unawaited(loadUrl(widget.tab.url));
    }
  }

  @override
  void dispose() {
    widget.controller.detachWebHandle(widget.tab.id);
    super.dispose();
  }

  @override
  Future<void> loadUrl(String url) async {
    _lastRequestedUrl = url;
    try {
      await _webCtrl?.loadUrl(urlRequest: URLRequest(url: WebUri(url)));
    } catch (_) {}
  }

  @override
  Future<void> goBack() async {
    try {
      if (await _webCtrl?.canGoBack() ?? false) await _webCtrl?.goBack();
    } catch (_) {}
  }

  @override
  Future<void> goForward() async {
    try {
      if (await _webCtrl?.canGoForward() ?? false) await _webCtrl?.goForward();
    } catch (_) {}
  }

  @override
  Future<void> reload() async {
    try {
      await _webCtrl?.reload();
    } catch (_) {}
  }

  @override
  Future<void> stopLoading() async {
    try {
      await _webCtrl?.stopLoading();
    } catch (_) {}
  }

  @override
  Future<void> setDesktopMode(bool desktop) async {
    try {
      await _webCtrl?.setSettings(
        settings: InAppWebViewSettings(
          preferredContentMode: desktop
              ? UserPreferredContentMode.DESKTOP
              : UserPreferredContentMode.MOBILE,
          userAgent: desktop
              ? 'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
              : '',
        ),
      );
      await _webCtrl?.reload();
    } catch (_) {}
  }

  @override
  Future<void> setForceDarkMode(bool enabled) async {
    try {
      if (enabled) {
        await _webCtrl?.injectCSSCode(source: AdBlockEngine.forceDarkModeCss);
      } else {
        await _webCtrl?.reload();
      }
    } catch (_) {}
  }

  @override
  Future<void> setElementZapper(bool enabled) async {
    try {
      await _webCtrl?.evaluateJavascript(source: AdBlockEngine.elementZapperJs(enabled));
    } catch (_) {}
  }

  @override
  Future<Uint8List?> captureScreenshot({bool fullPage = false}) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return null;
    try {
      if (!fullPage) {
        return await ctrl.takeScreenshot(
          screenshotConfiguration: ScreenshotConfiguration(compressFormat: CompressFormat.PNG),
        );
      }
      final rawMetrics = await ctrl.evaluateJavascript(
        source: 'JSON.stringify({w: document.documentElement.scrollWidth || window.innerWidth, h: Math.min(document.documentElement.scrollHeight || window.innerHeight, 12000)})',
      );
      var w = 0.0;
      var h = 0.0;
      if (rawMetrics is String) {
        final m = jsonDecode(rawMetrics) as Map;
        w = (m['w'] as num?)?.toDouble() ?? 0;
        h = (m['h'] as num?)?.toDouble() ?? 0;
      }
      if (w > 0 && h > 0) {
        return await ctrl.takeScreenshot(
          screenshotConfiguration: ScreenshotConfiguration(
            compressFormat: CompressFormat.PNG,
            rect: InAppWebViewRect(x: 0, y: 0, width: w, height: h),
          ),
        );
      }
      return await ctrl.takeScreenshot();
    } catch (_) {
      try {
        return await ctrl.takeScreenshot();
      } catch (_) {
        return null;
      }
    }
  }

  @override
  Future<FindResult> findInPage(String query) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return const FindResult();
    try {
      final raw = await ctrl.evaluateJavascript(source: PageToolsJs.findInPage(query));
      return _parseFindResult(raw);
    } catch (_) {
      return const FindResult();
    }
  }

  @override
  Future<FindResult> stepFind(int delta) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return const FindResult();
    try {
      final raw = await ctrl.evaluateJavascript(source: PageToolsJs.stepFind(delta));
      return _parseFindResult(raw);
    } catch (_) {
      return const FindResult();
    }
  }

  @override
  Future<void> clearFind() async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.clearFindJs);
    } catch (_) {}
  }

  FindResult _parseFindResult(dynamic raw) {
    try {
      if (raw is String && raw.isNotEmpty) {
        final m = jsonDecode(raw) as Map;
        return FindResult(
          current: (m['current'] as num?)?.toInt() ?? 0,
          total: (m['total'] as num?)?.toInt() ?? 0,
        );
      }
    } catch (_) {}
    return const FindResult();
  }

  Future<void> _syncNavMeta() async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    try {
      final back = await ctrl.canGoBack();
      final fwd = await ctrl.canGoForward();
      widget.controller.onTabStateUpdate(widget.tab.id, canGoBack: back, canGoForward: fwd);
    } catch (_) {}
  }

  Future<void> _injectPageEnhancements() async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    if (widget.controller.adBlockEnabled) {
      unawaited(ctrl.injectCSSCode(source: AdBlockEngine.cosmeticAdBlockCss));
      unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.youtubeAdSkipJs));
    }
    if (widget.controller.forceDarkWeb) {
      unawaited(ctrl.injectCSSCode(source: AdBlockEngine.forceDarkModeCss));
    }
    unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.mediaSnifferJs));
    if (widget.tab.elementZapperActive) {
      unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.elementZapperJs(true)));
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_supportsNativeWebView) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Text(
            'WebView requires Android, macOS, Windows, or iOS.',
            textAlign: TextAlign.center,
            style: TextStyle(color: Theme.of(context).colorScheme.onSurface),
          ),
        ),
      );
    }

    final darkBg = Theme.of(context).brightness == Brightness.dark
        ? const Color(0xFF0A0C16)
        : const Color(0xFFEDF0F7);

    return ColoredBox(
      color: darkBg,
      child: InAppWebView(
        initialUrlRequest: URLRequest(url: WebUri(widget.tab.url)),
        initialSettings: InAppWebViewSettings(
          javaScriptEnabled: true,
          javaScriptCanOpenWindowsAutomatically: false,
          supportMultipleWindows: true,
          mediaPlaybackRequiresUserGesture: false,
          allowsInlineMediaPlayback: true,
          useShouldOverrideUrlLoading: true,
          useShouldInterceptRequest: !kIsWeb && Platform.isAndroid,
          useOnDownloadStart: true,
          incognito: widget.tab.isPrivate,
          cacheEnabled: !widget.tab.isPrivate,
          clearCache: widget.tab.isPrivate,
          thirdPartyCookiesEnabled: !widget.tab.isPrivate,
          supportZoom: true,
          builtInZoomControls: true,
          displayZoomControls: false,
          transparentBackground: true,
          preferredContentMode: widget.tab.desktopMode
              ? UserPreferredContentMode.DESKTOP
              : UserPreferredContentMode.MOBILE,
        ),
        onWebViewCreated: (ctrl) {
          _webCtrl = ctrl;
          ctrl.addJavaScriptHandler(
            handlerName: 'aurexBridge',
            callback: (args) {
              if (args.isNotEmpty && args.first is Map) {
                final m = Map<String, dynamic>.from(args.first as Map);
                if (m['type'] == 'media') {
                  final u = (m['url'] as String?) ?? '';
                  if (u.startsWith('http')) {
                    widget.controller.recordSniffedMedia(
                      widget.tab.id,
                      SniffedMedia(
                        url: u,
                        title: (m['title'] as String?) ?? widget.tab.title,
                        kind: (m['kind'] as String?) ?? 'mp4',
                        detectedAtMs: DateTime.now().millisecondsSinceEpoch,
                      ),
                    );
                  }
                }
              }
              return null;
            },
          );
        },
        onLongPressHitTestResult: (ctrl, hit) {
          final extra = hit.extra?.trim() ?? '';
          if (extra.startsWith('http://') || extra.startsWith('https://')) {
            final isImg = hit.type == InAppWebViewHitTestResultType.IMAGE_TYPE ||
                hit.type == InAppWebViewHitTestResultType.SRC_IMAGE_ANCHOR_TYPE;
            widget.onLinkLongPress?.call(extra, isImg);
          }
        },
        shouldOverrideUrlLoading: (ctrl, nav) async {
          final raw = nav.request.url?.toString() ?? '';
          if (raw.isEmpty) return NavigationActionPolicy.ALLOW;
          if (widget.controller.shouldBlockNetworkRequest(raw, widget.tab.id)) {
            return NavigationActionPolicy.CANCEL;
          }
          if (!raw.startsWith('http://') && !raw.startsWith('https://') && !raw.startsWith('about:')) {
            return NavigationActionPolicy.CANCEL;
          }
          return NavigationActionPolicy.ALLOW;
        },
        shouldInterceptRequest: (ctrl, req) async {
          final raw = req.url.toString();
          if (widget.controller.shouldBlockNetworkRequest(raw, widget.tab.id)) {
            return WebResourceResponse(
              contentType: 'text/plain',
              contentEncoding: 'utf-8',
              data: Uint8List(0),
              statusCode: 204,
              reasonPhrase: 'Blocked by Aurex Shield',
            );
          }
          return null;
        },
        onCreateWindow: (ctrl, action) async {
          final target = action.request.url?.toString() ?? '';
          if (target.startsWith('http://') || target.startsWith('https://')) {
            if (!widget.controller.shouldBlockNetworkRequest(target, widget.tab.id)) {
              widget.controller.openNewTab(url: target, isPrivate: widget.tab.isPrivate);
            }
          }
          return false;
        },
        onDownloadStartRequest: (ctrl, req) {
          final dlUrl = req.url.toString();
          if (dlUrl.startsWith('http://') || dlUrl.startsWith('https://')) {
            widget.controller.startDownload(
              dlUrl,
              suggestedName: req.suggestedFilename,
              contentLength: req.contentLength,
            );
            widget.onToast('Download started (${DownloadTask.computeChunksForSize(req.contentLength)}x chunks)');
          }
        },
        onLoadStart: (ctrl, url) {
          final u = url?.toString() ?? '';
          if (u.startsWith('http')) _lastRequestedUrl = u;
          widget.controller.onTabStateUpdate(
            widget.tab.id,
            url: u.startsWith('http') ? u : null,
            isLoading: true,
            progress: 0.12,
          );
          // Zero-flash dark mode: inject immediately at load start too
          if (widget.controller.forceDarkWeb) {
            unawaited(ctrl.injectCSSCode(source: AdBlockEngine.forceDarkModeCss));
          }
        },
        onProgressChanged: (ctrl, prog) {
          widget.controller.onTabStateUpdate(
            widget.tab.id,
            progress: (prog / 100.0).clamp(0.0, 1.0),
            isLoading: prog < 100,
          );
        },
        onTitleChanged: (ctrl, title) {
          if (title != null && title.trim().isNotEmpty) {
            widget.controller.onTabStateUpdate(widget.tab.id, title: title.trim());
          }
        },
        onLoadStop: (ctrl, url) async {
          final u = url?.toString() ?? widget.tab.url;
          final title = (await ctrl.getTitle()) ?? widget.tab.title;
          if (u.startsWith('http')) _lastRequestedUrl = u;
          widget.controller.onTabStateUpdate(
            widget.tab.id,
            url: u.startsWith('http') ? u : null,
            title: title,
            isLoading: false,
            progress: 1.0,
          );
          await _syncNavMeta();
          await _injectPageEnhancements();
          if (u.startsWith('http')) {
            widget.controller.recordVisit(widget.tab.id, u, title);
          }
        },
        onUpdateVisitedHistory: (ctrl, url, _) {
          final u = url?.toString() ?? '';
          if (u.startsWith('http')) {
            _lastRequestedUrl = u;
            widget.controller.onTabStateUpdate(widget.tab.id, url: u);
            unawaited(_syncNavMeta());
          }
        },
      ),
    );
  }
}
