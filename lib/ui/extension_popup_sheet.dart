import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import '../core/bridge_contracts.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/extension_engine.dart';
import '../core/engines/perf_tools.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';

/// Shows the unified Liquid Glass Extension Popup Sheet using `showAurexModalSheet`
/// so opening, closing, drag-to-dismiss, and stacked-card depth match every other
/// Aurex modal sheet 1:1 with zero jumps or double-sheet collisions.
Future<void> showExtensionPopupSheet({
  required BuildContext context,
  required BrowserController ctrl,
  required BrowserTab tab,
  required BrowserExtension extension,
  VoidCallback? onManageTap,
}) async {
  final action = await showAurexModalSheet<String>(
    context: context,
    builder: (_) => ExtensionPopupSheet(
      ctrl: ctrl,
      tab: tab,
      extension: extension,
      onManageTap: onManageTap,
    ),
  );
  if (action == 'manage' && context.mounted) {
    onManageTap?.call();
  }
}

/// Laptop-style Chrome Web Store & `.crx` Extension Install Confirmation Dialog.
///
/// Displays the extension icon, title, source badge, and transitions cleanly
/// through Confirm -> Downloading & Unpacking -> Added (with 1-tap "Open
/// Extension") while syncing the Chrome Web Store page button state via
/// `window.__axWebStoreSetState(extId, state)`.
Future<void> showWebStoreInstallDialog({
  required BuildContext context,
  required BrowserController ctrl,
  required BrowserTab tab,
  String extId = '',
  String title = '',
  String iconUrl = '',
  String crxUrl = '',
}) {
  return showAurexDialog<void>(
    context: context,
    barrierDismissible: true,
    builder: (ctx) => _WebStoreInstallDialog(
      ctrl: ctrl,
      tab: tab,
      extId: extId,
      title: title,
      iconUrl: iconUrl,
      crxUrl: crxUrl,
    ),
  );
}

class _WebStoreInstallDialog extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final String extId;
  final String title;
  final String iconUrl;
  final String crxUrl;

  const _WebStoreInstallDialog({
    required this.ctrl,
    required this.tab,
    required this.extId,
    required this.title,
    required this.iconUrl,
    required this.crxUrl,
  });

  @override
  State<_WebStoreInstallDialog> createState() => _WebStoreInstallDialogState();
}

class _WebStoreInstallDialogState extends State<_WebStoreInstallDialog> {
  bool _installing = false;
  String? _error;
  BrowserExtension? _installedExt;

  void _syncStorePageButton(String state) {
    if (widget.extId.isEmpty) return;
    final wv = widget.ctrl.webControllers[widget.tab.id];
    if (wv == null) return;
    final qId = jsonEncode(widget.extId);
    final qState = jsonEncode(state);
    wv.evaluateJs('window.__axWebStoreSetState && window.__axWebStoreSetState($qId, $qState);');
  }

  Future<void> _startInstall() async {
    if (_installing) return;
    AurexHaptics.tick();
    setState(() {
      _installing = true;
      _error = null;
    });
    _syncStorePageButton('installing');

    Map<String, dynamic> res;
    if (widget.crxUrl.isNotEmpty) {
      res = await widget.ctrl.extensions.installFromCrxUrl(
        widget.crxUrl,
        suggestedName: widget.title,
      );
    } else {
      res = await widget.ctrl.extensions.installFromStore(widget.extId);
    }

    if (!mounted) return;
    if (res['ok'] == true) {
      AurexHaptics.success();
      final extMap = res['extension'];
      BrowserExtension? installed;
      if (extMap is Map) {
        final id = (extMap['id'] ?? '').toString();
        installed = widget.ctrl.extensions.findById(id) ??
            BrowserExtension.fromMap(Map<String, dynamic>.from(extMap));
      }
      _syncStorePageButton('installed');
      if (installed != null && installed.hasContentScripts && installed.matchesUrl(widget.tab.url)) {
        final wv = widget.ctrl.webControllers[widget.tab.id];
        if (wv != null) {
          final script = await NativeBridge.extBuildManualRunScript(installed.id);
          if (script.isNotEmpty) {
            await wv.evaluateJs(script);
          }
        }
      }
      if (!mounted) return;
      setState(() {
        _installing = false;
        _installedExt = installed;
      });
      widget.ctrl.notify('Added ${installed?.name ?? (widget.title.isNotEmpty ? widget.title : "Extension")}');
    } else {
      _syncStorePageButton('available');
      setState(() {
        _installing = false;
        _error = (res['error'] ?? 'Could not install extension').toString();
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.tab.incognito ? const Color(0xFFBF5AF2) : widget.ctrl.accentColor;
    final isCrx = widget.crxUrl.isNotEmpty;
    final displayTitle = _installedExt?.name ??
        (widget.title.isNotEmpty ? widget.title : (isCrx ? 'Extension Package (.crx)' : 'Chrome Extension'));

    return SafeArea(
      child: Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 372),
              child: GlassSurface(
                radius: 26,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(20, 18, 20, 18),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    // Header row: icon + title + source pill
                    Row(
                      children: [
                        _buildIcon(p, accent, displayTitle),
                        const SizedBox(width: 13),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                _installedExt != null
                                    ? 'Added to Aurex'
                                    : 'Add "$displayTitle"?',
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 16.5,
                                  fontWeight: FontWeight.w700,
                                  letterSpacing: -0.3,
                                ),
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                              ),
                              const SizedBox(height: 4),
                              Row(
                                children: [
                                  Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                                    decoration: BoxDecoration(
                                      color: (_installedExt != null ? p.good : accent).withAlpha(p.dark ? 42 : 24),
                                      borderRadius: BorderRadius.circular(99),
                                    ),
                                    child: Text(
                                      _installedExt != null
                                          ? 'v${_installedExt!.version} · ${_installedExt!.kindLabel}'
                                          : (isCrx ? '.CRX Package' : 'Chrome Web Store'),
                                      style: TextStyle(
                                        color: _installedExt != null ? p.goodText : accent,
                                        fontSize: 10.5,
                                        fontWeight: FontWeight.w700,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 14),

                    if (_installing) ...[
                      GlassSurface(
                        radius: 16,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
                        child: Row(
                          children: [
                            SizedBox(
                              width: 20,
                              height: 20,
                              child: CircularProgressIndicator(
                                strokeWidth: 2.3,
                                color: accent,
                              ),
                            ),
                            const SizedBox(width: 12),
                            Expanded(
                              child: Text(
                                'Downloading CRX & unpacking extension...',
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 13.5,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ] else if (_installedExt != null) ...[
                      GlassSurface(
                        radius: 14,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                        child: Row(
                          children: [
                            Container(
                              width: 24,
                              height: 24,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: p.good.withAlpha(p.dark ? 48 : 30),
                              ),
                              alignment: Alignment.center,
                              child: AppleIcon(AppleIcons.check, size: 14, color: p.goodText),
                            ),
                            const SizedBox(width: 9),
                            Expanded(
                              child: Text(
                                'Ready to use',
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ] else ...[
                      if (_error != null) ...[
                        const SizedBox(height: 10),
                        Container(
                          padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 8),
                          decoration: BoxDecoration(
                            color: p.bad.withAlpha(p.dark ? 38 : 22),
                            borderRadius: BorderRadius.circular(12),
                          ),
                          child: Text(
                            _error!,
                            style: TextStyle(
                              color: p.badText,
                              fontSize: 12.5,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ],
                    ],

                    const SizedBox(height: 18),
                    if (_installedExt != null)
                      Row(
                        children: [
                          Expanded(
                            child: GlassPillButton(
                              text: 'Done',
                              onTap: () => Navigator.pop(context),
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: GlassPillButton(
                              text: 'Open',
                              icon: AppleIcons.extension,
                              accent: true,
                              accentColor: accent,
                              onTap: () {
                                final ext = _installedExt!;
                                Navigator.pop(context);
                                showExtensionPopupSheet(
                                  context: context,
                                  ctrl: widget.ctrl,
                                  tab: widget.tab,
                                  extension: ext,
                                );
                              },
                            ),
                          ),
                        ],
                      )
                    else
                      Row(
                        children: [
                          Expanded(
                            child: GlassPillButton(
                              text: 'Cancel',
                              enabled: !_installing,
                              onTap: () => Navigator.pop(context),
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: GlassPillButton(
                              text: _error != null ? 'Retry' : 'Install',
                              icon: AppleIcons.add,
                              accent: true,
                              accentColor: accent,
                              enabled: !_installing,
                              onTap: _startInstall,
                            ),
                          ),
                        ],
                      ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildIcon(AurexPalette p, Color accent, String title) {
    if (_installedExt != null) {
      return ExtensionSquircleIcon(ext: _installedExt!, size: 46, accent: accent);
    }
    if (widget.iconUrl.startsWith('http')) {
      return Container(
        width: 46,
        height: 46,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(13),
          color: p.dark ? const Color(0x22FFFFFF) : const Color(0x14000000),
          border: Border.all(
            color: p.dark ? const Color(0x2AFFFFFF) : const Color(0x1A000000),
            width: 0.75,
          ),
        ),
        clipBehavior: Clip.antiAlias,
        child: Image.network(
          widget.iconUrl,
          key: ValueKey('ws_icon_${widget.extId}_${widget.iconUrl}'),
          width: 46,
          height: 46,
          fit: BoxFit.cover,
          cacheWidth: 144,
          errorBuilder: (_, __, ___) => _fallbackGlyph(accent, title),
        ),
      );
    }
    return _fallbackGlyph(accent, title);
  }

  Widget _fallbackGlyph(Color accent, String title) {
    return Container(
      width: 46,
      height: 46,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(13),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [accent, accent.withAlpha(185)],
        ),
      ),
      alignment: Alignment.center,
      child: AppleIcon(AppleIcons.bolt, size: 22, color: Colors.white),
    );
  }
}

/// Squircle extension icon with real local icon rendering and gradient monogram fallback.
class ExtensionSquircleIcon extends StatelessWidget {
  static final Map<String, bool> _iconExistsCache = <String, bool>{};

  static bool _fileExistsCached(String path) {
    if (path.isEmpty) return false;
    final cached = _iconExistsCache[path];
    if (cached != null) return cached;
    final ok = File(path).existsSync();
    if (_iconExistsCache.length > 256) _iconExistsCache.clear();
    _iconExistsCache[path] = ok;
    return ok;
  }

  final BrowserExtension ext;
  final double size;
  final Color accent;
  final bool frameless;
  const ExtensionSquircleIcon({
    super.key,
    required this.ext,
    this.size = 34,
    required this.accent,
    this.frameless = false,
  });

  Color _fallbackTint() {
    final hash = ext.id.codeUnits.fold<int>(0, (a, b) => (a * 31 + b) & 0x7FFFFFFF);
    const palette = [
      Color(0xFF0A84FF),
      Color(0xFF5E5CE6),
      Color(0xFFBF5AF2),
      Color(0xFF30D158),
      Color(0xFFFF9F0A),
      Color(0xFF12A38F),
    ];
    return palette[hash % palette.length];
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final radius = (size * 0.28).clamp(8.0, 14.0);
    final hasFile = _fileExistsCached(ext.iconPath);
    final tint = _fallbackTint();
    final initial = ext.name.trim().isNotEmpty ? ext.name.trim()[0].toUpperCase() : 'E';
    final dpr = MediaQuery.devicePixelRatioOf(context);
    final decodePx = (size * dpr).round().clamp(48, 192);

    return RepaintBoundary(
      child: Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(radius),
          gradient: hasFile
              ? null
              : LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [tint, tint.withAlpha(195)],
                ),
          color: (hasFile && !frameless)
              ? (p.dark ? const Color(0x22FFFFFF) : const Color(0x14000000))
              : null,
          border: (hasFile && frameless)
              ? null
              : Border.all(
                  color: p.dark ? const Color(0x2AFFFFFF) : const Color(0x1A000000),
                  width: 0.75,
                ),
        ),
        clipBehavior: Clip.antiAlias,
        alignment: Alignment.center,
        child: hasFile
            ? Image.file(
                File(ext.iconPath),
                key: ValueKey('ext_icon_${ext.id}_${ext.version}_${ext.iconPath}'),
                width: size,
                height: size,
                fit: BoxFit.cover,
                cacheWidth: decodePx,
                gaplessPlayback: true,
                filterQuality: FilterQuality.medium,
                errorBuilder: (_, __, ___) => Text(
                  initial,
                  style: TextStyle(
                    color: Colors.white,
                    fontSize: size * 0.46,
                    fontWeight: FontWeight.w800,
                  ),
                ),
              )
            : Text(
                initial,
                style: TextStyle(
                  color: Colors.white,
                  fontSize: size * 0.46,
                  fontWeight: FontWeight.w800,
                  letterSpacing: -0.2,
                ),
              ),
      ),
    );
  }
}

class ExtensionPopupSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final BrowserExtension extension;
  final VoidCallback? onManageTap;

  const ExtensionPopupSheet({
    super.key,
    required this.ctrl,
    required this.tab,
    required this.extension,
    this.onManageTap,
  });

  @override
  State<ExtensionPopupSheet> createState() => _ExtensionPopupSheetState();
}

class _ExtensionPopupSheetState extends State<ExtensionPopupSheet> {
  static final Map<String, double> _cachedHeights = <String, double>{};
  static final Map<String, Color> _cachedBgs = <String, Color>{};
  static const Color _kDarkCanvas = Color(0xFF16181D);

  MethodChannel? _popupChannel;
  Timer? _loadFallbackTimer;
  Timer? _mountTimer;
  bool _mountWebView = false;
  bool _loaded = false;
  String? _loadError;
  double? _lockedHeight;
  bool _cachedInitialHeight = false;
  Color? _canvasBg;

  @override
  void initState() {
    super.initState();
    _lockedHeight = _cachedHeights[widget.extension.id];
    _canvasBg = _cachedBgs[widget.extension.id];
    // Mount after first frame (~16ms) so the sheet opens smoothly without a blank delay.
    if (widget.extension.hasPopup) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && !_mountWebView) {
          setState(() => _mountWebView = true);
          _armLoadFallbackTimer();
        }
      });
    }
  }

  @override
  void dispose() {
    _mountTimer?.cancel();
    _loadFallbackTimer?.cancel();
    _popupChannel?.setMethodCallHandler(null);
    super.dispose();
  }

  void _armLoadFallbackTimer() {
    _loadFallbackTimer?.cancel();
    if (!widget.extension.hasPopup) return;
    _loadFallbackTimer = Timer(const Duration(milliseconds: 2200), () {
      if (mounted && !_loaded && _loadError == null) {
        setState(() => _loaded = true);
      }
    });
  }

  void _applyCanvasBgHex(String hex) {
    final clean = hex.trim();
    if (clean.length != 7 || !clean.startsWith('#')) return;
    final v = int.tryParse('FF${clean.substring(1)}', radix: 16);
    if (v == null) return;
    final next = Color(v);
    _cachedBgs[widget.extension.id] = next;
    if (mounted && next != _canvasBg) {
      setState(() => _canvasBg = next);
    }
  }

  void _applyReportedHeight(num rawHeight) {
    // Never resize an already-open Android PlatformView mid-session (prevents
    // violent sheet jumps/jitters on SPA hydration or accordion toggles).
    // Cache the settled initial natural height strictly for future opens.
    if (_cachedInitialHeight) return;
    final raw = rawHeight.toDouble();
    if (raw < 160.0) return;
    _cachedInitialHeight = true;
    _cachedHeights[widget.extension.id] = raw.clamp(340.0, 680.0);
  }

  void _reloadPopup() {
    AurexHaptics.tick();
    setState(() {
      _loaded = false;
      _loadError = null;
    });
    _armLoadFallbackTimer();
    _popupChannel?.invokeMethod<void>('reload');
  }

  static String? _colorToHex(Color? c) {
    if (c == null) return null;
    final rgb = c.toARGB32() & 0x00FFFFFF;
    return '#${rgb.toRadixString(16).padLeft(6, '0').toUpperCase()}';
  }

  void _onPopupViewCreated(int viewId) {
    final ch = MethodChannel(AurexBridgeContracts.extensionPopupChannel(viewId));
    _popupChannel = ch;
    ch.setMethodCallHandler((call) async {
      final m = (call.arguments as Map?) ?? const {};
      switch (call.method) {
        case 'onLoaded':
          _loadFallbackTimer?.cancel();
          if (mounted && (!_loaded || _loadError != null)) {
            setState(() {
              _loaded = true;
              _loadError = null;
            });
          }
          break;
        case 'onLoadError':
          _loadFallbackTimer?.cancel();
          final err = (m['error'] as String?)?.trim();
          if (mounted) {
            setState(() {
              _loaded = true;
              _loadError = (err != null && err.isNotEmpty)
                  ? err
                  : 'Could not load extension popup';
            });
          }
          break;
        case 'onContentHeight':
          final h = m['height'] as num?;
          if (h != null) _applyReportedHeight(h);
          break;
        case 'onCanvasBg':
          final hex = (m['color'] as String?) ?? '';
          _applyCanvasBgHex(hex);
          break;
        case 'onOpenTab':
          final u = (m['url'] as String?)?.trim() ?? '';
          if (u.isNotEmpty && mounted) {
            Navigator.pop(context);
            widget.ctrl.openNewTab(url: u, incognito: widget.tab.incognito);
          }
          break;
        case 'onReloadActiveTab':
          widget.ctrl.webControllers[widget.tab.id]?.reload();
          break;
        case 'onClosePopup':
          if (mounted) Navigator.pop(context);
          break;
        case 'onOpenOptions':
          final id = (m['extId'] as String?) ?? widget.extension.id;
          final optPage = (m['optionsPage'] as String?)?.trim() ?? widget.extension.optionsPage;
          if (optPage.isNotEmpty && mounted) {
            Navigator.pop(context);
            widget.ctrl.openNewTab(
              url: 'https://aurex-ext.local/$id/$optPage',
              incognito: widget.tab.incognito,
            );
          }
          break;
        case 'onBadgeText':
          final id = (m['extId'] as String?) ?? widget.extension.id;
          final txt = (m['text'] as String?) ?? '';
          widget.ctrl.extensions.setBadge(id, text: txt);
          break;
        case 'onBadgeColor':
          final id = (m['extId'] as String?) ?? widget.extension.id;
          final col = (m['color'] as String?) ?? '';
          widget.ctrl.extensions.setBadge(id, color: col);
          break;
        case 'onTabMessage':
          final reqId = (m['reqId'] as String?) ?? '';
          final extId = (m['extId'] as String?) ?? widget.extension.id;
          final msgJson = (m['msgJson'] as String?) ?? 'null';
          final wv = widget.ctrl.webControllers[widget.tab.id];
          if (wv != null) {
            final qId = jsonEncode(extId);
            final dispatchJs = '''
(function(){
 try{
  var list=(window.__axExtMsgListeners&&window.__axExtMsgListeners[$qId])||[];
  if(!list.length)return '__AX_NO_RECEIVER__';
  var msg=$msgJson;
  var reply=null;
  for(var i=0;i<list.length;i++){
   try{list[i](msg,{id:$qId},function(r){reply=r;});}catch(e){}
  }
  return JSON.stringify(reply);
 }catch(e){return '__AX_NO_RECEIVER__';}
})();
''';
            final raw = await wv.evaluateJs(dispatchJs);
            final clean = raw.trim();
            if (clean.isEmpty || clean == '__AX_NO_RECEIVER__' || clean == '"__AX_NO_RECEIVER__"' || clean == 'null') {
              if (clean.contains('__AX_NO_RECEIVER__')) {
                await ch.invokeMethod<void>('deliverTabMessageReply', {'reqId': reqId, 'noReceiver': true});
              } else {
                await ch.invokeMethod<void>('deliverTabMessageReply', {'reqId': reqId, 'payload': 'null'});
              }
            } else {
              await ch.invokeMethod<void>('deliverTabMessageReply', {'reqId': reqId, 'payload': clean});
            }
          } else {
            await ch.invokeMethod<void>('deliverTabMessageReply', {'reqId': reqId, 'noReceiver': true});
          }
          break;
      }
    });
    // Handshake with Kotlin to replay any onLoaded/height/bg/error state
    // that completed before Dart registered its MethodChannel handler.
    ch.invokeMethod<Map<Object?, Object?>>('dartReady').then((state) {
      if (!mounted || state == null) return;
      final bg = state['canvasBg'];
      if (bg is String) _applyCanvasBgHex(bg);
      final h = state['height'];
      if (h is num) _applyReportedHeight(h);
      final err = state['error'];
      if (err is String && err.isNotEmpty) {
        _loadFallbackTimer?.cancel();
        setState(() {
          _loaded = true;
          _loadError = err;
        });
      } else if (state['loaded'] == true) {
        _loadFallbackTimer?.cancel();
        if (!_loaded) {
          setState(() => _loaded = true);
        }
      }
    }).catchError((_) {});
  }

  Future<void> _runManualScript(BrowserExtension ext) async {
    AurexHaptics.tick();
    final script = await NativeBridge.extBuildManualRunScript(ext.id);
    if (script.isEmpty) {
      widget.ctrl.notify('No runnable content script in ${ext.name}');
      return;
    }
    final wv = widget.ctrl.webControllers[widget.tab.id];
    if (wv == null) {
      widget.ctrl.notify('Open a webpage first');
      return;
    }
    await wv.evaluateJs(script);
    widget.ctrl.notify('${ext.name} ran on ${hostOfUrl(widget.tab.url)}');
    if (mounted) Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.tab.incognito ? const Color(0xFFBF5AF2) : widget.ctrl.accentColor;
    final rawHost = hostOfUrl(widget.tab.url).replaceFirst('www.', '');
    final host = (rawHost == 'aurex-ext.local') ? '' : rawHost;
    final screenSize = MediaQuery.sizeOf(context);
    final safePad = MediaQuery.paddingOf(context);
    final kbBottom = MediaQuery.viewInsetsOf(context).bottom;
    final usableH = (screenSize.height - safePad.top - safePad.bottom - 28).clamp(240.0, 920.0);
    final maxPopupH = (usableH - kbBottom).clamp(220.0, 920.0);
    final minPopupH = maxPopupH < 220.0 ? maxPopupH : 220.0;
    final defaultPopupH = (usableH * 0.74).clamp(480.0, 640.0);
    final lockedH = _lockedHeight ??= defaultPopupH;
    final targetPopupH = lockedH.clamp(minPopupH, maxPopupH);
    final defaultCanvas = p.dark ? _kDarkCanvas : const Color(0xFFFFFFFF);
    final cached = _canvasBg;
    // Avoid flashing a stale light cached background while in dark mode.
    final canvasBg = (cached != null && (!p.dark || cached.computeLuminance() < 0.45)) ? cached : defaultCanvas;
    final isDarkCanvas = canvasBg.computeLuminance() < 0.35;

    return AnimatedBuilder(
      animation: widget.ctrl.extensions,
      builder: (context, _) {
        final ext = widget.ctrl.extensions.items.firstWhere(
          (e) => e.id == widget.extension.id,
          orElse: () => widget.extension,
        );

        // Desktop-style floating extension window: natural content height, all 4 corners
        // rounded, subtle window border & elevation shadow, zero header/footer chrome.
        if (ext.hasPopup) {
          final windowBorderColor = p.dark
              ? Colors.white.withAlpha(46)
              : Colors.black.withAlpha(28);
          return Padding(
            padding: EdgeInsets.fromLTRB(
              12,
              safePad.top + 10,
              12,
              (kbBottom > 0 ? kbBottom + 10 : safePad.bottom + 12),
            ),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 460),
              child: DecoratedBox(
                decoration: BoxDecoration(
                  color: canvasBg,
                  borderRadius: BorderRadius.circular(22),
                  border: Border.all(color: windowBorderColor, width: 1.0),
                  boxShadow: [
                    BoxShadow(
                      color: Colors.black.withAlpha(p.dark ? 145 : 55),
                      blurRadius: 28,
                      spreadRadius: 0,
                      offset: const Offset(0, 10),
                    ),
                  ],
                ),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(21),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                    RepaintBoundary(
                      child: SizedBox(
                        width: double.infinity,
                        height: targetPopupH,
                        child: ColoredBox(
                          color: canvasBg,
                          child: Stack(
                          children: [
                            if (_mountWebView)
                              Positioned.fill(
                                child: PlatformViewLink(
                                    key: ValueKey<String>('${ext.id}_${p.dark ? "d" : "l"}'),
                                    viewType: AurexBridgeContracts.extensionPopupViewType,
                                    surfaceFactory: (context, controller) => AndroidViewSurface(
                                      controller: controller as AndroidViewController,
                                      gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{
                                        Factory<VerticalDragGestureRecognizer>(VerticalDragGestureRecognizer.new),
                                        Factory<HorizontalDragGestureRecognizer>(HorizontalDragGestureRecognizer.new),
                                        Factory<TapGestureRecognizer>(TapGestureRecognizer.new),
                                      },
                                      hitTestBehavior: PlatformViewHitTestBehavior.opaque,
                                    ),
                                    onCreatePlatformView: (params) {
                                      final cachedHex = _colorToHex(canvasBg);
                                      final creationParams = <String, dynamic>{
                                        'extId': ext.id,
                                        'popupPath': ext.popupPath,
                                        'tabUrl': widget.tab.url,
                                        'tabTitle': widget.tab.displayTitle,
                                        'tabId': widget.tab.id.hashCode & 0x7FFFFFFF,
                                        'darkCanvas': p.dark,
                                        if (cachedHex != null) 'cachedBgHex': cachedHex,
                                      };
                                      final AndroidViewController controller =
                                          AurexPerfTier.instance.sdkInt >= 29
                                              ? PlatformViewsService.initSurfaceAndroidView(
                                                  id: params.id,
                                                  viewType: AurexBridgeContracts.extensionPopupViewType,
                                                  layoutDirection: TextDirection.ltr,
                                                  creationParams: creationParams,
                                                  creationParamsCodec: const StandardMessageCodec(),
                                                  onFocus: () => params.onFocusChanged(true),
                                                )
                                              : PlatformViewsService.initExpensiveAndroidView(
                                                  id: params.id,
                                                  viewType: AurexBridgeContracts.extensionPopupViewType,
                                                  layoutDirection: TextDirection.ltr,
                                                  creationParams: creationParams,
                                                  creationParamsCodec: const StandardMessageCodec(),
                                                  onFocus: () => params.onFocusChanged(true),
                                                );
                                      controller.addOnPlatformViewCreatedListener((id) {
                                        params.onPlatformViewCreated(id);
                                        _onPopupViewCreated(id);
                                      });
                                      controller.create();
                                      return controller;
                                    },
                                  ),
                              ),
                            if (_loadError != null)
                              Positioned.fill(
                                child: ColoredBox(
                                  color: canvasBg,
                                  child: Center(
                                    child: Padding(
                                      padding: const EdgeInsets.symmetric(horizontal: 20),
                                      child: Column(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          AppleIcon(
                                            AppleIcons.errorOutline,
                                            size: 26,
                                            color: isDarkCanvas
                                                ? Colors.white.withAlpha(180)
                                                : p.textSecondary,
                                          ),
                                          const SizedBox(height: 8),
                                          Text(
                                            _loadError!,
                                            textAlign: TextAlign.center,
                                            style: TextStyle(
                                              color: isDarkCanvas
                                                  ? Colors.white.withAlpha(220)
                                                  : const Color(0xFF1F2937),
                                              fontSize: 12.5,
                                              fontWeight: FontWeight.w600,
                                            ),
                                          ),
                                          const SizedBox(height: 12),
                                          GlassPillButton(
                                            text: 'Reload',
                                            icon: AppleIcons.refresh,
                                            accent: true,
                                            accentColor: accent,
                                            onTap: _reloadPopup,
                                          ),
                                        ],
                                      ),
                                    ),
                                  ),
                                ),
                              )
                            else
                              Positioned.fill(
                                child: IgnorePointer(
                                  ignoring: _loaded,
                                  child: AnimatedOpacity(
                                    opacity: _loaded ? 0.0 : 1.0,
                                    duration: const Duration(milliseconds: 120),
                                    curve: Curves.easeOut,
                                    child: ColoredBox(
                                      color: canvasBg,
                                      child: Center(
                                        child: SizedBox(
                                          width: 22,
                                          height: 22,
                                          child: CircularProgressIndicator(
                                            strokeWidth: 2.2,
                                            color: isDarkCanvas
                                                ? Colors.white.withAlpha(160)
                                                : accent.withAlpha(180),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                          ],
                        ),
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

        // Script-only extensions without popup HTML keep the compact control card.
        final matchesCurrent = host.isNotEmpty && ext.matchesUrl(widget.tab.url);
        final isPausedHere = host.isNotEmpty && ext.isPausedOnHost(host);
        return Padding(
          padding: EdgeInsets.fromLTRB(10, 0, 10, 10 + safePad.bottom + kbBottom),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 460),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SheetHandle(),
                  _buildControlCard(
                    context: context,
                    p: p,
                    ext: ext,
                    accent: accent,
                    host: host,
                    matchesCurrent: matchesCurrent,
                    isPausedHere: isPausedHere,
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }

  Widget _buildControlCard({
    required BuildContext context,
    required AurexPalette p,
    required BrowserExtension ext,
    required Color accent,
    required String host,
    required bool matchesCurrent,
    required bool isPausedHere,
  }) {
    final activeHere = ext.enabled && matchesCurrent && !isPausedHere;
    final statusCol = activeHere ? p.goodText : (isPausedHere ? p.warnText : p.textSecondary);
    final statusText = !ext.enabled
        ? 'Off'
        : isPausedHere
            ? 'Paused on $host'
            : matchesCurrent
                ? 'Active on ${host.isEmpty ? "page" : host}'
                : (host.isEmpty ? 'Open a site to run' : 'Inactive on $host');

    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        SettingsGroup(
          nested: true,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
              child: Row(
                children: [
                  Container(
                    width: 8,
                    height: 8,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      color: statusCol,
                    ),
                  ),
                  const SizedBox(width: 9),
                  Expanded(
                    child: Text(
                      statusText,
                      style: TextStyle(
                        color: statusCol,
                        fontSize: 13.0,
                        fontWeight: FontWeight.w600,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ],
              ),
            ),
            GlassSwitchRow(
              icon: AppleIcons.extension,
              iconColor: accent,
              title: 'Enabled',
              value: ext.enabled,
              onChanged: (v) async {
                await widget.ctrl.extensions.toggle(ext.id, v);
                widget.ctrl.webControllers[widget.tab.id]?.reload();
              },
            ),
            GlassSwitchRow(
              icon: AppleIcons.pin,
              iconColor: const Color(0xFFFF9F0A),
              title: 'Pin',
              value: ext.pinned,
              onChanged: (v) async {
                final maxPinned = ExtensionController.maxPinnedForWidth(MediaQuery.sizeOf(context).width);
                if (v && !ext.pinned && widget.ctrl.extensions.pinnedCount >= maxPinned) {
                  AurexHaptics.warn();
                  widget.ctrl.notify('Max $maxPinned extensions can be pinned on toolbar');
                  return;
                }
                await widget.ctrl.extensions.setPinned(ext.id, v, maxPinned: maxPinned);
              },
            ),
            if (host.isNotEmpty && ext.hasContentScripts)
              GlassSwitchRow(
                icon: AppleIcons.language,
                iconColor: isPausedHere ? p.warnText : p.goodText,
                title: 'Active on $host',
                value: !isPausedHere,
                onChanged: (v) async {
                  await widget.ctrl.extensions.setSitePaused(ext.id, host, !v);
                  widget.ctrl.webControllers[widget.tab.id]?.reload();
                },
              ),
            GlassSwitchRow(
              icon: AppleIcons.incognito,
              iconColor: const Color(0xFFBF5AF2),
              title: 'Allow in Incognito',
              value: ext.allowInIncognito,
              onChanged: (v) async {
                await widget.ctrl.extensions.setAllowInIncognito(ext.id, v);
              },
            ),
          ],
        ),
        if (ext.permissions.isNotEmpty) ...[
          const SizedBox(height: 10),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: ext.permissions.take(6).map((perm) {
              return Container(
                padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
                decoration: BoxDecoration(
                  color: p.dark ? const Color(0x18FFFFFF) : const Color(0x0E000000),
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  perm,
                  style: TextStyle(
                    color: p.textSecondary,
                    fontSize: 11,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              );
            }).toList(),
          ),
        ],
        if (ext.hasContentScripts && !widget.tab.isHome) ...[
          const SizedBox(height: 12),
          GlassPillButton(
            text: 'Run Script Now',
            icon: AppleIcons.playArrow,
            accent: true,
            accentColor: accent,
            onTap: () => _runManualScript(ext),
          ),
        ],
      ],
    );
  }
}


