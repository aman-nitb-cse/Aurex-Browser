import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';
import '../core/adblock_engine.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Instant Link Preview ("Peek") Sheet — preview any link in a floating Liquid Glass mini-browser
/// without cluttering your tab bar, with 1-tap Expand to Full Tab or Open in Background.
Future<void> showLinkPeekSheet(
  BuildContext context,
  BrowserController controller,
  String rawUrl, {
  required void Function(String msg) onToast,
}) async {
  final cleanUrl = controller.cleanUrlForPrivacy(rawUrl);
  var currentUrl = cleanUrl;
  var pageTitle = Uri.tryParse(cleanUrl)?.host.replaceFirst(RegExp(r'^www\.'), '') ?? cleanUrl;
  var progress = 0.1;
  var loading = true;

  final supportsWebView = kIsWeb || Platform.isAndroid || Platform.isIOS || Platform.isMacOS || Platform.isWindows;

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        final p = AurexPalette.of(ctx);
        final mq = MediaQuery.of(ctx);
        final host = Uri.tryParse(currentUrl)?.host.replaceFirst(RegExp(r'^www\.'), '') ?? currentUrl;

        return Padding(
          padding: const EdgeInsets.fromLTRB(10, 8, 10, 12),
          child: SizedBox(
            height: mq.size.height * 0.80,
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.94 : 0.97,
              padding: EdgeInsets.zero,
              child: Column(
                children: [
                  // Peek Header Bar
                  Padding(
                    padding: const EdgeInsets.fromLTRB(12, 10, 10, 8),
                    child: Column(
                      children: [
                        Center(
                          child: Container(
                            width: 38,
                            height: 4,
                            margin: const EdgeInsets.only(bottom: 10),
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: p.textTertiary.withValues(alpha: 0.4),
                            ),
                          ),
                        ),
                        Row(
                          children: [
                            SiteFaviconAvatar(host: host, title: pageTitle, size: 30, radius: 8),
                            const SizedBox(width: 9),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    pageTitle,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700),
                                  ),
                                  Text(
                                    host,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(color: p.textSecondary, fontSize: 11),
                                  ),
                                ],
                              ),
                            ),
                            GlassIconButton(
                              icon: Icons.open_in_full_rounded,
                              size: 34,
                              iconSize: 16,
                              tint: p.accent,
                              tooltip: 'Expand to Full Tab',
                              onTap: () {
                                Navigator.pop(ctx);
                                controller.openNewTab(url: currentUrl, isPrivate: controller.activeTab.isPrivate);
                              },
                            ),
                            const SizedBox(width: 5),
                            GlassIconButton(
                              icon: Icons.copy_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Copy Clean URL',
                              onTap: () {
                                Clipboard.setData(ClipboardData(text: currentUrl));
                                onToast('URL copied ✓');
                              },
                            ),
                            const SizedBox(width: 5),
                            GlassIconButton(
                              icon: Icons.close_rounded,
                              size: 34,
                              iconSize: 18,
                              onTap: () => Navigator.pop(ctx),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                  if (loading)
                    LinearProgressIndicator(
                      value: progress > 0.05 ? progress : null,
                      minHeight: 2.2,
                      backgroundColor: Colors.transparent,
                      valueColor: AlwaysStoppedAnimation(p.accent),
                    ),
                  Divider(height: 0.6, color: p.separator),
                  Expanded(
                    child: ClipRRect(
                      borderRadius: const BorderRadius.vertical(bottom: Radius.circular(AurexRadii.window)),
                      child: supportsWebView
                          ? InAppWebView(
                              initialUrlRequest: URLRequest(url: WebUri(cleanUrl)),
                              initialSettings: InAppWebViewSettings(
                                javaScriptEnabled: true,
                                incognito: controller.activeTab.isPrivate,
                                useShouldInterceptRequest: !kIsWeb && Platform.isAndroid,
                                transparentBackground: true,
                              ),
                              shouldInterceptRequest: (ctrl, req) async {
                                final raw = req.url.toString();
                                if (controller.adBlockEnabled &&
                                    AdBlockEngine.shouldBlockUrl(raw, customHosts: controller.customBlockHosts)) {
                                  return WebResourceResponse(
                                    contentType: 'text/plain',
                                    contentEncoding: 'utf-8',
                                    data: Uint8List(0),
                                    statusCode: 204,
                                    reasonPhrase: 'Blocked',
                                  );
                                }
                                return null;
                              },
                              onProgressChanged: (_, prog) {
                                if (!ctx.mounted) return;
                                setSheetState(() {
                                  progress = (prog / 100.0).clamp(0.0, 1.0);
                                  loading = prog < 100;
                                });
                              },
                              onTitleChanged: (_, title) {
                                if (title != null && title.trim().isNotEmpty && ctx.mounted) {
                                  setSheetState(() => pageTitle = title.trim());
                                }
                              },
                              onLoadStop: (ctrl, url) async {
                                final u = url?.toString() ?? '';
                                if (u.startsWith('http') && ctx.mounted) {
                                  setSheetState(() {
                                    currentUrl = u;
                                    loading = false;
                                  });
                                }
                                if (controller.adBlockEnabled) {
                                  unawaited(ctrl.injectCSSCode(source: AdBlockEngine.cosmeticAdBlockCss));
                                }
                                if (controller.forceDarkWeb) {
                                  unawaited(ctrl.injectCSSCode(source: AdBlockEngine.forceDarkModeCss));
                                }
                              },
                            )
                          : Center(
                              child: Padding(
                                padding: const EdgeInsets.all(20),
                                child: Text(
                                  'Preview URL: $currentUrl\nTap Expand to open in a full tab.',
                                  textAlign: TextAlign.center,
                                  style: TextStyle(color: p.textSecondary),
                                ),
                              ),
                            ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    ),
  );
}
