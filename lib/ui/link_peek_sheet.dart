import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import '../core/bridge_contracts.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';

/// Priority 5: Link Peek — Apple Liquid Glass disposable live preview card
/// opened from long-pressing any link without cluttering the user's tab strip.
Future<void> showLinkPeekSheet({
  required BuildContext context,
  required BrowserController ctrl,
  required BrowserTab tab,
  required String url,
  String title = '',
}) {
  AurexHaptics.windowOpen();
  return showAurexModalSheet<void>(
    context: context,
    builder: (_) => LinkPeekSheet(ctrl: ctrl, tab: tab, url: url, title: title),
  );
}

class LinkPeekSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final String url;
  final String title;
  const LinkPeekSheet({
    super.key,
    required this.ctrl,
    required this.tab,
    required this.url,
    this.title = '',
  });

  @override
  State<LinkPeekSheet> createState() => _LinkPeekSheetState();
}

class _LinkPeekSheetState extends State<LinkPeekSheet> {
  double _progress = 0.12;
  String _liveTitle = '';

  @override
  void initState() {
    super.initState();
    _liveTitle = widget.title.isNotEmpty ? widget.title : hostOfUrl(widget.url);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.ctrl.accentColor;
    final host = hostOfUrl(widget.url).replaceFirst('www.', '');
    final h = (MediaQuery.of(context).size.height * 0.72).clamp(360.0, 640.0);

    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
        child: GlassSurface(
          radius: kSheetRadius,
          variant: GlassVariant.liquid,
          padding: const EdgeInsets.fromLTRB(12, 10, 12, 12),
          child: SizedBox(
            height: h,
            child: Column(
              children: [
                const SheetHandle(),
                Row(
                  children: [
                    AppleIcon(
                      widget.url.startsWith('https://') ? AppleIcons.lock : AppleIcons.link,
                      size: 14,
                      color: p.goodText,
                    ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            _liveTitle,
                            style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w700),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                          Text(
                            host,
                            style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ],
                      ),
                    ),
                    GlassPillButton(
                      text: 'Open Tab',
                      icon: AppleIcons.add,
                      accent: true,
                      accentColor: accent,
                      onTap: () {
                        Navigator.pop(context);
                        widget.ctrl.openNewTab(url: widget.url, incognito: widget.tab.incognito, select: true, openerId: widget.tab.id, openerHost: hostOfUrl(widget.tab.url));
                      },
                    ),
                    const SizedBox(width: 6),
                    GlassIconButton(
                      icon: AppleIcons.share,
                      semanticLabel: 'Share',
                      size: 32,
                      iconSize: 15,
                      filled: false,
                      onTap: () => NativeBridge.shareText(widget.url),
                    ),
                    GlassIconButton(
                      icon: AppleIcons.close,
                      semanticLabel: 'Close',
                      size: 32,
                      iconSize: 15,
                      filled: false,
                      onTap: () => Navigator.pop(context),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                if (_progress < 0.99)
                  ClipRRect(
                    borderRadius: BorderRadius.circular(99),
                    child: LinearProgressIndicator(
                      value: _progress,
                      minHeight: 2.5,
                      color: accent,
                      backgroundColor: p.separator,
                    ),
                  ),
                const SizedBox(height: 8),
                Expanded(
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(18),
                    child: (!kIsWeb && Platform.isMacOS)
                        ? AppKitView(
                            viewType: AurexBridgeContracts.webViewType,
                            creationParams: {
                              'initialUrl': widget.url,
                              'adblock': widget.ctrl.adblock,
                              'popupGuard': true,
                              'stripTrackers': true,
                              'darkWeb': widget.ctrl.darkWeb,
                              'incognito': widget.tab.incognito,
                              'pullToRefresh': false,
                              'autoHideToolbar': false,
                              'profileName': 'Default',
                            },
                            creationParamsCodec: const StandardMessageCodec(),
                            onPlatformViewCreated: (id) {
                              MethodChannel(AurexBridgeContracts.webViewChannel(id)).setMethodCallHandler((call) async {
                                final m = (call.arguments as Map?) ?? const {};
                                if (!mounted) return;
                                if (call.method == 'onProgress') {
                                  setState(() => _progress = (m['progress'] as num?)?.toDouble() ?? 1.0);
                                } else if (call.method == 'onTitleChanged') {
                                  final t = (m['title'] as String?)?.trim() ?? '';
                                  if (t.isNotEmpty) setState(() => _liveTitle = t);
                                }
                              });
                            },
                          )
                        : PlatformViewLink(
                            viewType: AurexBridgeContracts.webViewType,
                            surfaceFactory: (context, controller) => AndroidViewSurface(
                              controller: controller as AndroidViewController,
                              gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{
                                Factory<VerticalDragGestureRecognizer>(VerticalDragGestureRecognizer.new),
                                Factory<TapGestureRecognizer>(TapGestureRecognizer.new),
                              },
                              hitTestBehavior: PlatformViewHitTestBehavior.opaque,
                            ),
                            onCreatePlatformView: (params) {
                              final controller = PlatformViewsService.initSurfaceAndroidView(
                                id: params.id,
                                viewType: AurexBridgeContracts.webViewType,
                                layoutDirection: TextDirection.ltr,
                                creationParams: {
                                  'initialUrl': widget.url,
                                  'adblock': widget.ctrl.adblock,
                                  'popupGuard': true,
                                  'stripTrackers': true,
                                  'darkWeb': widget.ctrl.darkWeb,
                                  'incognito': widget.tab.incognito,
                                  'pullToRefresh': false,
                                  'autoHideToolbar': false,
                                  'profileName': 'Default',
                                },
                                creationParamsCodec: const StandardMessageCodec(),
                                onFocus: () => params.onFocusChanged(true),
                              );
                              controller.addOnPlatformViewCreatedListener((id) {
                                params.onPlatformViewCreated(id);
                                MethodChannel(AurexBridgeContracts.webViewChannel(id)).setMethodCallHandler((call) async {
                                  final m = (call.arguments as Map?) ?? const {};
                                  if (!mounted) return;
                                  if (call.method == 'onProgress') {
                                    setState(() => _progress = (m['progress'] as num?)?.toDouble() ?? 1.0);
                                  } else if (call.method == 'onTitleChanged') {
                                    final t = (m['title'] as String?)?.trim() ?? '';
                                    if (t.isNotEmpty) setState(() => _liveTitle = t);
                                  }
                                });
                              });
                              controller.create();
                              return controller;
                            },
                          ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
