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
import '../core/page_translator.dart';
import '../core/table_exporter.dart';
import '../ui/glass_theme.dart';

/// Cross-platform Aurex Web Engine host:
/// - Android  -> Chromium WebView via `flutter_inappwebview` + native O(1) `shouldInterceptRequest` AdBlock
/// - macOS    -> WKWebView via `flutter_inappwebview`
/// - Windows  -> Edge WebView2 via `flutter_inappwebview`
/// - Linux    -> Clean Desktop Engine surface (ready for native WebKitGTK platform view)
class AurexWebEngineView extends StatefulWidget {
  final BrowserTab tab;
  final BrowserController controller;
  final void Function(String message)? onToast;
  final void Function(String url, bool isImage)? onLinkLongPress;

  const AurexWebEngineView({
    super.key,
    required this.tab,
    required this.controller,
    this.onToast,
    this.onLinkLongPress,
  });

  static Future<void> clearAllWebData() => _AurexWebEngineViewState.clearAllWebData();

  @override
  State<AurexWebEngineView> createState() => _AurexWebEngineViewState();
}

class _AurexWebEngineViewState extends State<AurexWebEngineView>
    with AutomaticKeepAliveClientMixin
    implements TabWebCommands {
  InAppWebViewController? _webCtrl;
  String? _pendingLoadUrl;

  static bool get _supportsInAppWebView {
    if (kIsWeb) return true;
    return Platform.isAndroid || Platform.isIOS || Platform.isMacOS || Platform.isWindows;
  }

  static Future<void> clearAllWebData() async {
    if (!_supportsInAppWebView) return;
    try {
      await CookieManager.instance().deleteAllCookies();
      await InAppWebViewController.clearAllCache();
    } catch (_) {}
  }

  @override
  bool get wantKeepAlive => true;

  @override
  void initState() {
    super.initState();
    widget.controller.attachWebHandle(widget.tab.id, this);
  }

  @override
  void dispose() {
    widget.controller.detachWebHandle(widget.tab.id);
    super.dispose();
  }

  @override
  Future<void> loadUrl(String url) async {
    final ctrl = _webCtrl;
    if (ctrl == null) {
      _pendingLoadUrl = url;
      return;
    }
    await ctrl.loadUrl(urlRequest: URLRequest(url: WebUri(url)));
  }

  @override
  Future<void> goBack() async {
    await _webCtrl?.goBack();
  }

  @override
  Future<void> goForward() async {
    await _webCtrl?.goForward();
  }

  @override
  Future<void> reload() async {
    await _webCtrl?.reload();
  }

  @override
  Future<void> stopLoading() async {
    await _webCtrl?.stopLoading();
  }

  @override
  Future<void> setDesktopMode(bool desktop) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    await ctrl.setSettings(
      settings: InAppWebViewSettings(
        preferredContentMode: desktop
            ? UserPreferredContentMode.DESKTOP
            : UserPreferredContentMode.MOBILE,
        userAgent: desktop
            ? 'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
            : '',
      ),
    );
    await ctrl.reload();
  }

  @override
  Future<void> setForceDarkMode(bool enabled) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    if (enabled) {
      await ctrl.injectCSSCode(source: AdBlockEngine.forceDarkModeCss);
    } else {
      await ctrl.reload();
    }
  }

  @override
  Future<void> setElementZapper(bool enabled) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    await ctrl.evaluateJavascript(source: AdBlockEngine.elementZapperJs(enabled));
  }

  FindResult _parseFindPayload(dynamic raw) {
    try {
      final str = raw is String ? raw : jsonEncode(raw);
      final map = jsonDecode(str);
      if (map is Map) {
        return FindResult(
          current: (map['current'] as num?)?.toInt() ?? 0,
          total: (map['total'] as num?)?.toInt() ?? 0,
        );
      }
    } catch (_) {}
    return const FindResult();
  }

  @override
  Future<FindResult> findInPage(String query) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return const FindResult();
    try {
      final res = await ctrl.evaluateJavascript(source: PageToolsJs.findInPage(query));
      return _parseFindPayload(res);
    } catch (_) {
      return const FindResult();
    }
  }

  @override
  Future<FindResult> stepFind(int delta) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return const FindResult();
    try {
      final res = await ctrl.evaluateJavascript(source: PageToolsJs.stepFind(delta));
      return _parseFindPayload(res);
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

  @override
  Future<ReaderArticle?> extractReaderArticle() async {
    final ctrl = _webCtrl;
    if (ctrl == null) return null;
    try {
      final raw = await ctrl.evaluateJavascript(source: PageToolsJs.extractReaderArticleJs);
      if (raw == null) return null;
      final map = jsonDecode(raw is String ? raw : jsonEncode(raw));
      if (map is! Map) return null;
      final rawBlocks = (map['blocks'] as List?) ?? const [];
      final blocks = rawBlocks
          .whereType<Map>()
          .map((b) => ReaderBlock(
                type: (b['type'] as String?) ?? 'p',
                text: (b['text'] as String?) ?? '',
              ))
          .where((b) => b.text.isNotEmpty)
          .toList(growable: false);
      return ReaderArticle(
        title: (map['title'] as String?) ?? widget.tab.title,
        byline: (map['byline'] as String?) ?? '',
        siteName: (map['siteName'] as String?) ?? widget.tab.host,
        url: (map['url'] as String?) ?? widget.tab.url,
        readMinutes: (map['readMinutes'] as num?)?.toInt() ?? 1,
        wordCount: (map['wordCount'] as num?)?.toInt() ?? 0,
        blocks: blocks,
      );
    } catch (_) {
      return null;
    }
  }

  @override
  Future<void> setZoomPercent(int percent) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setPageZoomJs(percent));
    } catch (_) {}
  }

  @override
  Future<void> setAudioMuted(bool muted) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setAudioMutedJs(muted));
    } catch (_) {}
  }

  @override
  Future<String> evalJs(String source) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return '(WebView not ready)';
    try {
      final wrapped = '''
(function() {
  try {
    var __r = (function() { return ($source); })();
    if (__r === undefined) return 'undefined';
    if (typeof __r === 'object') return JSON.stringify(__r, null, 2);
    return String(__r);
  } catch (e1) {
    try {
      $source
      return 'Executed';
    } catch (e2) {
      return 'Error: ' + (e2 && e2.message ? e2.message : String(e2));
    }
  }
})();
''';
      final res = await ctrl.evaluateJavascript(source: wrapped);
      return res == null ? 'null' : res.toString();
    } catch (e) {
      return 'Error: $e';
    }
  }

  @override
  Future<String?> getPageHtml() async {
    final ctrl = _webCtrl;
    if (ctrl == null) return null;
    try {
      return await ctrl.getHtml();
    } catch (_) {
      return null;
    }
  }

  @override
  Future<void> setUserAgentProfile(UserAgentProfile profile) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return;
    final isDesk = profile == UserAgentProfile.macosChrome || profile == UserAgentProfile.windowsChrome;
    await ctrl.setSettings(
      settings: InAppWebViewSettings(
        preferredContentMode: isDesk ? UserPreferredContentMode.DESKTOP : UserPreferredContentMode.MOBILE,
        userAgent: profile.userAgent,
      ),
    );
    await ctrl.reload();
  }

  @override
  Future<void> printPage() async {
    try {
      await _webCtrl?.printCurrentPage();
    } catch (_) {}
  }

  @override
  Future<void> scrollToTop() async {
    try {
      await _webCtrl?.evaluateJavascript(
        source: "window.scrollTo({ top: 0, behavior: 'smooth' });",
      );
    } catch (_) {}
  }

  @override
  Future<String> getSelectedText() async {
    try {
      final res = await _webCtrl?.evaluateJavascript(
        source: '(window.getSelection ? window.getSelection().toString() : "")',
      );
      return res == null ? '' : res.toString().trim();
    } catch (_) {
      return '';
    }
  }

  @override
  Future<List<TranslatableNode>> extractTranslatableNodes() async {
    try {
      final raw = await _webCtrl?.evaluateJavascript(source: PageTranslator.extractNodesJs);
      if (raw == null) return const [];
      final decoded = jsonDecode(raw is String ? raw : jsonEncode(raw));
      if (decoded is! List) return const [];
      return decoded
          .whereType<Map>()
          .map((m) => TranslatableNode(
                (m['id'] as num?)?.toInt() ?? 0,
                (m['text'] as String?) ?? '',
              ))
          .where((n) => n.id > 0 && n.text.isNotEmpty)
          .toList(growable: false);
    } catch (_) {
      return const [];
    }
  }

  @override
  Future<void> applyTranslatedNodes(Map<int, String> translated) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageTranslator.applyTranslationsJs(translated));
    } catch (_) {}
  }

  @override
  Future<void> revertTranslatedNodes() async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageTranslator.revertTranslationsJs);
    } catch (_) {}
  }

  @override
  Future<void> setAutoScroll(int speed) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setAutoScrollJs(speed));
    } catch (_) {}
  }

  @override
  Future<List<GrabbedResource>> extractPageResources() async {
    try {
      final raw = await _webCtrl?.evaluateJavascript(source: PageToolsJs.extractPageResourcesJs);
      if (raw == null) return const [];
      final decoded = jsonDecode(raw is String ? raw : jsonEncode(raw));
      if (decoded is! List) return const [];
      return decoded
          .whereType<Map>()
          .map((m) => GrabbedResource(
                kind: (m['kind'] as String?) ?? 'link',
                url: (m['url'] as String?) ?? '',
                label: (m['label'] as String?) ?? '',
              ))
          .where((r) => r.url.isNotEmpty)
          .toList(growable: false);
    } catch (_) {
      return const [];
    }
  }

  @override
  Future<void> clearCurrentSiteStorage() async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.clearCurrentSiteStorageJs);
      final url = widget.tab.url;
      if (url.startsWith('http')) {
        await CookieManager.instance().deleteCookies(url: WebUri(url));
      }
    } catch (_) {}
  }

  @override
  Future<List<TabHistoryStep>> getTabBackForwardHistory() async {
    try {
      final bf = await _webCtrl?.getCopyBackForwardList();
      final list = bf?.list;
      final curIdx = bf?.currentIndex;
      if (list == null || curIdx == null || list.isEmpty) return const [];
      final steps = <TabHistoryStep>[];
      for (var i = list.length - 1; i >= 0; i--) {
        final item = list[i];
        final u = item.url?.toString() ?? '';
        if (u.isEmpty || u == 'about:blank') continue;
        final t = (item.title ?? '').trim();
        steps.add(TabHistoryStep(
          offset: i - curIdx,
          title: t.isNotEmpty ? t : u,
          url: u,
        ));
      }
      return steps;
    } catch (_) {
      return const [];
    }
  }

  @override
  Future<void> goToHistoryOffset(int steps) async {
    try {
      await _webCtrl?.goBackOrForward(steps: steps);
    } catch (_) {}
  }

  @override
  Future<String> highlightSelection(String colorHex) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.highlightSelectionJs(colorHex));
      return res == null ? '' : res.toString().trim();
    } catch (_) {
      return '';
    }
  }

  @override
  Future<void> applySavedHighlights(List<WebHighlight> highlights) async {
    if (highlights.isEmpty) return;
    try {
      final payload = highlights
          .map((h) => {'text': h.text, 'color': h.colorHex})
          .toList(growable: false);
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.applySavedHighlightsJs(payload));
    } catch (_) {}
  }

  @override
  Future<String> collectPerfMetrics() async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.collectPerfAndNetworkJs);
      return res == null ? '{}' : res.toString();
    } catch (_) {
      return '{}';
    }
  }

  @override
  Future<bool> speakWebSpeech(String text, double rate) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.webSpeechSpeakJs(text, rate));
      return res == true;
    } catch (_) {
      return false;
    }
  }

  @override
  Future<void> stopWebSpeech() async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.webSpeechStopJs);
    } catch (_) {}
  }

  @override
  Future<void> setBionicReading(bool enabled) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setBionicReadingJs(enabled));
    } catch (_) {}
  }

  @override
  Future<int> setVideoSpeed(double speed) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.setVideoSpeedJs(speed));
      return (res is num) ? res.toInt() : 0;
    } catch (_) {
      return 0;
    }
  }

  @override
  Future<int> setVideoLoop(bool loop) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.setVideoLoopJs(loop));
      return (res is num) ? res.toInt() : 0;
    } catch (_) {
      return 0;
    }
  }

  @override
  Future<bool> requestVideoPip() async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.requestVideoPipJs);
      return res == true;
    } catch (_) {
      return false;
    }
  }

  @override
  Future<void> setPageColorFilter(PageColorFilter filter) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setPageColorFilterJs(filter.name));
    } catch (_) {}
  }

  @override
  Future<String> extractDesignPalette() async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.extractDesignPaletteJs);
      return res == null ? '{"colors":[],"fonts":[]}' : res.toString();
    } catch (_) {
      return '{"colors":[],"fonts":[]}';
    }
  }

  @override
  Future<List<ExtractedTable>> extractHtmlTables() async {
    try {
      final raw = await _webCtrl?.evaluateJavascript(source: PageToolsJs.extractHtmlTablesJs);
      if (raw == null) return const [];
      final decoded = jsonDecode(raw is String ? raw : jsonEncode(raw));
      if (decoded is! List) return const [];
      final out = <ExtractedTable>[];
      for (final item in decoded) {
        if (item is! Map) continue;
        final rawRows = (item['rows'] as List?) ?? const [];
        final rows = rawRows
            .whereType<List>()
            .map((r) => r.map((c) => c?.toString() ?? '').toList(growable: false))
            .toList(growable: false);
        if (rows.length >= 2) {
          out.add(ExtractedTable(
            index: (item['index'] as num?)?.toInt() ?? (out.length + 1),
            caption: (item['caption'] as String?) ?? 'Table ${out.length + 1}',
            rows: rows,
          ));
        }
      }
      return out;
    } catch (_) {
      return const [];
    }
  }

  @override
  Future<String> readEditableStorage() async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.readEditableStorageJs);
      return res == null ? '{"localStorage":[],"cookies":[]}' : res.toString();
    } catch (_) {
      return '{"localStorage":[],"cookies":[]}';
    }
  }

  @override
  Future<void> setLocalStorageItem(String key, String value) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setLocalStorageJs(key, value));
    } catch (_) {}
  }

  @override
  Future<void> removeLocalStorageItem(String key) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.removeLocalStorageJs(key));
    } catch (_) {}
  }

  @override
  Future<void> setCookieItem(String key, String value) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setCookieJs(key, value));
    } catch (_) {}
  }

  @override
  Future<void> deleteCookieItem(String key) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.deleteCookieJs(key));
    } catch (_) {}
  }

  @override
  Future<PageSeoMetadata> extractOutlineAndSeo() async {
    try {
      final raw = await _webCtrl?.evaluateJavascript(source: PageToolsJs.extractOutlineAndSeoJs);
      if (raw == null) return const PageSeoMetadata();
      final decoded = jsonDecode(raw is String ? raw : jsonEncode(raw));
      if (decoded is! Map) return const PageSeoMetadata();
      final rawHeadings = (decoded['headings'] as List?) ?? const [];
      final headings = rawHeadings
          .whereType<Map>()
          .map((h) => PageHeading(
                id: (h['id'] as num?)?.toInt() ?? 0,
                level: (h['level'] as num?)?.toInt() ?? 2,
                text: (h['text'] as String?) ?? '',
              ))
          .where((h) => h.id > 0 && h.text.isNotEmpty)
          .toList(growable: false);
      return PageSeoMetadata(
        title: (decoded['title'] as String?) ?? '',
        description: (decoded['description'] as String?) ?? '',
        canonical: (decoded['canonical'] as String?) ?? '',
        ogTitle: (decoded['ogTitle'] as String?) ?? '',
        ogDescription: (decoded['ogDescription'] as String?) ?? '',
        ogImage: (decoded['ogImage'] as String?) ?? '',
        lang: (decoded['lang'] as String?) ?? '',
        wordCount: (decoded['wordCount'] as num?)?.toInt() ?? 0,
        linkCount: (decoded['linkCount'] as num?)?.toInt() ?? 0,
        imageCount: (decoded['imageCount'] as num?)?.toInt() ?? 0,
        headings: headings,
      );
    } catch (_) {
      return const PageSeoMetadata();
    }
  }

  @override
  Future<bool> scrollToHeading(int hid) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.scrollToHeadingJs(hid));
      return res == true;
    } catch (_) {
      return false;
    }
  }

  @override
  Future<bool> injectSnippetText(String text) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(source: PageToolsJs.injectSnippetTextJs(text));
      return res == true;
    } catch (_) {
      return false;
    }
  }

  @override
  Future<void> applyLiveCss(String css) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.applyLiveCssJs(css));
    } catch (_) {}
  }

  @override
  Future<int> applyAudioEq({
    required int gainPercent,
    required double bassDb,
    required double midDb,
    required double trebleDb,
  }) async {
    try {
      final res = await _webCtrl?.evaluateJavascript(
        source: PageToolsJs.applyAudioEqJs(
          gainPercent: gainPercent,
          bassDb: bassDb,
          midDb: midDb,
          trebleDb: trebleDb,
        ),
      );
      return (res is num) ? res.toInt() : 0;
    } catch (_) {
      return 0;
    }
  }

  @override
  Future<void> setLayoutOutline(bool enabled) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setLayoutOutlineJs(enabled));
    } catch (_) {}
  }

  @override
  Future<void> setBoxModelInspector(bool enabled) async {
    try {
      await _webCtrl?.evaluateJavascript(source: PageToolsJs.setBoxModelInspectorJs(enabled));
    } catch (_) {}
  }

  @override
  Future<Uint8List?> captureVideoFramePng() async {
    try {
      final raw = await _webCtrl?.evaluateJavascript(source: PageToolsJs.captureVideoFrameJs);
      final str = raw?.toString() ?? '';
      const prefix = 'data:image/png;base64,';
      if (!str.startsWith(prefix)) return null;
      return base64Decode(str.substring(prefix.length));
    } catch (_) {
      return null;
    }
  }

  @override
  Future<Uint8List?> captureScreenshot({bool fullPage = false}) async {
    final ctrl = _webCtrl;
    if (ctrl == null) return null;
    try {
      if (fullPage) {
        final rawH = await ctrl.evaluateJavascript(
          source: 'Math.max(document.body.scrollHeight || 0, document.documentElement.scrollHeight || 0)',
        );
        final rawW = await ctrl.evaluateJavascript(
          source: 'Math.max(document.body.scrollWidth || 0, document.documentElement.scrollWidth || 0)',
        );
        final h = (rawH is num) ? rawH.toDouble().clamp(600.0, 12000.0) : 0.0;
        final w = (rawW is num) ? rawW.toDouble().clamp(320.0, 2400.0) : 0.0;
        if (h > 0 && w > 0) {
          final fullShot = await ctrl.takeScreenshot(
            screenshotConfiguration: ScreenshotConfiguration(
              compressFormat: CompressFormat.PNG,
              quality: 95,
              rect: InAppWebViewRect(x: 0, y: 0, width: w, height: h),
            ),
          );
          if (fullShot != null && fullShot.isNotEmpty) return fullShot;
        }
      }
      return await ctrl.takeScreenshot(
        screenshotConfiguration: ScreenshotConfiguration(
          compressFormat: CompressFormat.PNG,
          quality: 95,
        ),
      );
    } catch (_) {
      return null;
    }
  }

  Future<void> _syncNavState(InAppWebViewController ctrl) async {
    final back = await ctrl.canGoBack();
    final fwd = await ctrl.canGoForward();
    widget.controller.onTabStateUpdate(
      widget.tab.id,
      canGoBack: back,
      canGoForward: fwd,
    );
  }

  Future<void> _injectPageEnhancements(InAppWebViewController ctrl) async {
    final host = widget.tab.host;
    if (widget.controller.antiFingerprintEnabled) {
      unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.antiFingerprintJs));
    }
    if (widget.controller.isAdBlockEnabledForHost(host)) {
      unawaited(ctrl.injectCSSCode(source: AdBlockEngine.cosmeticAdBlockCss));
      unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.youtubeAdSkipJs));
    }
    if (widget.controller.isForceDarkEnabledForHost(host)) {
      unawaited(ctrl.injectCSSCode(source: AdBlockEngine.forceDarkModeCss));
    }
    unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.mediaSnifferJs));
    if (widget.tab.elementZapperActive) {
      unawaited(ctrl.evaluateJavascript(source: AdBlockEngine.elementZapperJs(true)));
    }
    if (widget.tab.isMuted) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setAudioMutedJs(true)));
    }
    if (widget.tab.zoomPercent != 100) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setPageZoomJs(widget.tab.zoomPercent)));
    }
    if (widget.tab.bionicReading) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setBionicReadingJs(true)));
    }
    if (widget.tab.videoSpeed != 1.0) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setVideoSpeedJs(widget.tab.videoSpeed)));
    }
    if (widget.tab.videoLoop) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setVideoLoopJs(true)));
    }
    if (widget.tab.colorFilter != PageColorFilter.none) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setPageColorFilterJs(widget.tab.colorFilter.name)));
    }
    if (widget.tab.audioGainPercent != 100 ||
        widget.tab.bassDb != 0 ||
        widget.tab.midDb != 0 ||
        widget.tab.trebleDb != 0) {
      unawaited(ctrl.evaluateJavascript(
        source: PageToolsJs.applyAudioEqJs(
          gainPercent: widget.tab.audioGainPercent,
          bassDb: widget.tab.bassDb,
          midDb: widget.tab.midDb,
          trebleDb: widget.tab.trebleDb,
        ),
      ));
    }
    if (widget.tab.layoutOutlineActive) {
      unawaited(ctrl.evaluateJavascript(source: PageToolsJs.setLayoutOutlineJs(true)));
    }
    // Inject enabled matching Aurex Userscripts (CSS & JS)
    for (final script in widget.controller.matchingUserscriptsFor(host)) {
      if (script.code.trim().isEmpty) continue;
      if (script.isCss) {
        unawaited(ctrl.injectCSSCode(source: script.code));
      } else {
        unawaited(ctrl.evaluateJavascript(source: script.code));
      }
    }

    // Re-apply persistent Web Highlights for this URL
    final savedHl = widget.controller.highlightsForUrl(widget.tab.url);
    if (savedHl.isNotEmpty) {
      unawaited(applySavedHighlights(savedHl));
    }

    // Auto-discover RSS / Atom feeds on this webpage
    unawaited(ctrl.evaluateJavascript(source: PageToolsJs.discoverFeedsJs).then((raw) {
      if (raw == null) return;
      try {
        final decoded = jsonDecode(raw is String ? raw : jsonEncode(raw));
        if (decoded is List) {
          final feeds = decoded
              .whereType<Map>()
              .map((m) => DiscoveredFeed(
                    title: (m['title'] as String?) ?? host,
                    url: (m['url'] as String?) ?? '',
                  ))
              .where((f) => f.url.isNotEmpty)
              .toList(growable: false);
          widget.controller.recordDiscoveredFeeds(widget.tab.id, feeds);
        }
      } catch (_) {}
    }).catchError((_) {}));
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    if (!_supportsInAppWebView) {
      return _buildLinuxFallback(context);
    }

    final initialUrl = widget.tab.url.isNotEmpty ? widget.tab.url : 'about:blank';

    return InAppWebView(
      key: ValueKey('webview_${widget.tab.id}'),
      initialUrlRequest: URLRequest(url: WebUri(initialUrl)),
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
        userAgent: widget.tab.userAgentProfile.userAgent,
      ),
      onWebViewCreated: (ctrl) {
        _webCtrl = ctrl;
        ctrl.addJavaScriptHandler(
          handlerName: 'aurexBridge',
          callback: (args) {
            if (args.isNotEmpty && args.first is Map) {
              final m = Map<String, dynamic>.from(args.first as Map);
              if (m['type'] == 'media') {
                final mUrl = (m['url'] as String?) ?? '';
                if (mUrl.isNotEmpty) {
                  widget.controller.recordSniffedMedia(
                    widget.tab.id,
                    SniffedMedia(
                      url: mUrl,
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
        final pending = _pendingLoadUrl;
        if (pending != null && pending.isNotEmpty) {
          _pendingLoadUrl = null;
          unawaited(ctrl.loadUrl(urlRequest: URLRequest(url: WebUri(pending))));
        }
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
      shouldOverrideUrlLoading: (ctrl, action) async {
        final uri = action.request.url;
        if (uri == null) return NavigationActionPolicy.ALLOW;
        final raw = uri.toString();
        if (widget.controller.adBlockEnabled &&
            !action.isForMainFrame &&
            widget.controller.shouldBlockNetworkRequest(raw, widget.tab.id)) {
          return NavigationActionPolicy.CANCEL;
        }
        if (uri.scheme == 'http' || uri.scheme == 'https' || uri.scheme == 'about') {
          return NavigationActionPolicy.ALLOW;
        }
        return NavigationActionPolicy.CANCEL;
      },
      onCreateWindow: (ctrl, action) async {
        final targetUrl = action.request.url?.toString() ?? '';
        if (targetUrl.startsWith('http://') || targetUrl.startsWith('https://')) {
          widget.controller.openNewTab(url: targetUrl, isPrivate: widget.tab.isPrivate);
          return true;
        }
        return false;
      },
      onLoadStart: (ctrl, url) {
        final s = url?.toString() ?? '';
        widget.controller.onTabStateUpdate(
          widget.tab.id,
          url: s.isNotEmpty && s != 'about:blank' ? s : null,
          isLoading: true,
          progress: 0.08,
        );
      },
      onProgressChanged: (ctrl, progress) {
        widget.controller.onTabStateUpdate(
          widget.tab.id,
          progress: (progress / 100.0).clamp(0.0, 1.0),
          isLoading: progress < 100,
        );
      },
      onTitleChanged: (ctrl, title) {
        if (title != null && title.trim().isNotEmpty) {
          widget.controller.onTabStateUpdate(widget.tab.id, title: title);
        }
      },
      onUpdateVisitedHistory: (ctrl, url, isReload) {
        final s = url?.toString() ?? '';
        if (s.startsWith('http')) {
          widget.controller.onTabStateUpdate(widget.tab.id, url: s);
          unawaited(_syncNavState(ctrl));
        }
      },
      onLoadStop: (ctrl, url) async {
        final s = url?.toString() ?? '';
        final pageTitle = (await ctrl.getTitle())?.trim() ?? '';
        widget.controller.onTabStateUpdate(
          widget.tab.id,
          url: s.isNotEmpty && s != 'about:blank' ? s : null,
          title: pageTitle.isNotEmpty ? pageTitle : null,
          isLoading: false,
          progress: 1.0,
        );
        await _syncNavState(ctrl);
        if (s.startsWith('http')) {
          widget.controller.recordVisit(widget.tab.id, s, pageTitle);
          await _injectPageEnhancements(ctrl);
        }
      },
      onConsoleMessage: (ctrl, msg) {
        final rawLvl = msg.messageLevel.toString().toLowerCase();
        final lvl = rawLvl.contains('error')
            ? 'error'
            : (rawLvl.contains('warn') ? 'warn' : 'log');
        if (msg.message.trim().isNotEmpty) {
          widget.controller.recordConsoleLog(widget.tab.id, lvl, msg.message.trim());
        }
      },
      onLongPressHitTestResult: (ctrl, hit) {
        final extra = (hit.extra ?? '').trim();
        if (extra.isEmpty || !(extra.startsWith('http://') || extra.startsWith('https://'))) return;
        final isImg = hit.type == InAppWebViewHitTestResultType.IMAGE_TYPE ||
            hit.type == InAppWebViewHitTestResultType.SRC_IMAGE_ANCHOR_TYPE;
        widget.onLinkLongPress?.call(extra, isImg);
      },
      onDownloadStartRequest: (ctrl, req) {
        final dlUrl = req.url.toString();
        if (dlUrl.startsWith('http')) {
          unawaited(widget.controller.startDownload(
            dlUrl,
            suggestedName: req.suggestedFilename,
            contentLength: req.contentLength,
          ));
          widget.onToast?.call('Chunked download started: ${req.suggestedFilename ?? 'file'}');
        }
      },
    );
  }

  Widget _buildLinuxFallback(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 460),
          child: GlassCard(
            radius: AurexRadii.card,
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                SquircleIcon(icon: Icons.public_rounded, color: p.accent, size: 52),
                const SizedBox(height: 14),
                Text(
                  'Linux WebKitGTK Adapter Slot',
                  style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.bold),
                ),
                const SizedBox(height: 8),
                Text(
                  widget.tab.url.isNotEmpty
                      ? 'Target URL: ${widget.tab.url}\n\nAurex Shell, Tabs, Bookmarks, History, Offline Doc Viewer & Chunked Downloader are active natively on Linux. Follow linux/WEBKIT_SETUP.md to enable inline WebKitGTK rendering.'
                      : 'Ready for Linux WebKitGTK integration (see linux/WEBKIT_SETUP.md).',
                  textAlign: TextAlign.center,
                  style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.45),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
