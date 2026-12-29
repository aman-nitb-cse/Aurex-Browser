import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import 'package:flutter/physics.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/engines/fast_transport.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/find_engine.dart';
import '../core/engines/screenshot_engine.dart';
import '../core/bridge_contracts.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../core/engines/favicon_engine.dart';
import '../core/search_suggestions.dart';
import '../core/social_extractor.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';
import '../theme/glass_fx.dart';
import '../theme/swipe_action_row.dart';
import 'aurex_toolbar.dart';
import 'home_shortcut_dialog.dart';
import 'inline_web_player_overlay.dart';
import 'link_context_menu.dart';
import 'media_dock_sheet.dart';
import 'media_hub_screen.dart';
import 'screenshot_preview_screen.dart';
import 'panels_sheet.dart';
import 'player_hud_widgets.dart' show AurexSponsorBlockToast;
import 'quick_tab_tray.dart';
import 'settings_screen.dart';
import 'dark_mode_sheet.dart';
import 'distraction_ui.dart';
import 'site_info_sheet.dart';
import '../core/engines/distraction_engine.dart';
import 'extensions_sheet.dart';
import 'extension_popup_sheet.dart';
import '../core/engines/extension_engine.dart';
import '../core/engines/privacy_engine.dart';
import 'start_page.dart';
import 'tab_manager_sheet.dart';
import 'audio_player_screen.dart';
import 'video_player_screen.dart';

part 'browser/tab_webview_host.dart';
part 'browser/browser_tab_swipe_widgets.dart';
part 'browser/browser_address_pill_and_refresh.dart';

class BrowserScreen extends StatefulWidget {
  final BrowserController ctrl;
  const BrowserScreen({super.key, required this.ctrl});

  @override
  State<BrowserScreen> createState() => _BrowserScreenState();
}

class _BrowserScreenState extends State<BrowserScreen> with WidgetsBindingObserver, SingleTickerProviderStateMixin {
  final TextEditingController _urlCtrl = TextEditingController();
  final FocusNode _urlFocus = FocusNode();
  final TextEditingController _findCtrl = TextEditingController();
  final TextEditingController _jsPromptCtrl = TextEditingController();
  final ScrollController _menuScrollCtrl = ScrollController();
  final _TabSwipeBridge _tabSwipe = _TabSwipeBridge();

  bool _editingUrl = false;
  bool _urlKeyboardWasVisible = false;
  bool _findOpen = false;
  bool _menuOpen = false;
  int _menuSheenSeq = 0;
  bool _qualityOpen = false;
  int _qualitySheenSeq = 0;
  bool _openingPlayer = false;
  bool _openingTabs = false;
  bool _permRemember = true;
  final GlobalKey _webViewportKey = GlobalKey();

  List<SearchSuggestion> _suggestions = const [];
  String _copiedUrl = '';
  Timer? _suggestDebounce;
  int _suggestSeq = 0;
  DateTime? _lastBackAt;

  // Single shared toolbar-shift controller (replaces 6 independent TweenAnimationBuilder tickers)
  late final AnimationController _barShiftCtrl = AnimationController(
    vsync: this,
    value: widget.ctrl.barVisibleNotifier.value ? 1.0 : 0.0,
    duration: AurexMotion.fluid,
    reverseDuration: AurexMotion.standard,
  );
  late final CurvedAnimation _barShiftAnim = CurvedAnimation(
    parent: _barShiftCtrl,
    curve: AurexMotion.easeApple,
    reverseCurve: AurexMotion.easeExit,
  );
  bool _barShiftTarget = true;
  bool _lastBarBlocked = false;
  bool _lastForceShowBar = true;

  // Visual-keyboard IME management (Chrome Android / Safari parity):
  // Never resize the native AndroidViewSurface on IME animation frames — resizing causes
  // async Chromium surface reallocation, delayed pops, double-jumps on Gboard strip changes,
  // fixed bottom nav bars jumping above the keyboard, and staircase lag on dismiss.
  // Instead, keep the WebView layout viewport fixed and apply lightweight settled CSS/scroll
  // padding + lift only an active fixed/sticky bottom composer.
  final ValueNotifier<bool> _hideForWebKbNotifier = ValueNotifier<bool>(false);
  double _webKbAppliedDp = 0.0;
  int? _webKbTabId;
  Timer? _kbSettleTimer;

  void _clearWebKeyboardInset(int? tabId) {
    _kbSettleTimer?.cancel();
    _kbSettleTimer = null;
    final prevTab = tabId ?? _webKbTabId;
    final hadApplied = _webKbAppliedDp > 0.0;
    _webKbAppliedDp = 0.0;
    if (tabId == null || tabId == _webKbTabId) _webKbTabId = null;
    if (!hadApplied || prevTab == null) return;
    final wv = widget.ctrl.webControllers[prevTab];
    if (wv == null) return;
    unawaited(wv.evaluateJs(
      "(function(){try{var s=document.getElementById('__axKbPad');if(s)s.remove();var ls=document.querySelectorAll('[data-ax-kb-lift]');for(var i=0;i<ls.length;i++){var el=ls[i];el.style.transform=el.getAttribute('data-ax-kb-prev-t')||'';el.style.transition=el.getAttribute('data-ax-kb-prev-tr')||'';el.removeAttribute('data-ax-kb-lift');el.removeAttribute('data-ax-kb-prev-t');el.removeAttribute('data-ax-kb-prev-tr');}}catch(_){}})();",
    ));
  }

  void _syncWebKeyboardInset(double kbBottom, bool active, BrowserTab tab) {
    if (_webKbTabId != null && _webKbTabId != tab.id) {
      _clearWebKeyboardInset(_webKbTabId);
    }
    if (!active || kbBottom <= 24.0) {
      if (_webKbAppliedDp > 0.0 || _kbSettleTimer != null) {
        _clearWebKeyboardInset(tab.id);
      }
      return;
    }
    if (kbBottom < 100.0) return;
    // Deadband: ignore < 14dp Gboard suggestion/toolbar strip jitter once applied.
    if (_webKbAppliedDp > 0.0 && _webKbTabId == tab.id && (kbBottom - _webKbAppliedDp).abs() < 14.0) {
      return;
    }
    _kbSettleTimer?.cancel();
    final targetDp = kbBottom.roundToDouble();
    final tabId = tab.id;
    _kbSettleTimer = Timer(const Duration(milliseconds: 110), () {
      _kbSettleTimer = null;
      if (!mounted) return;
      final wv = widget.ctrl.webControllers[tabId];
      if (wv == null) return;
      _webKbAppliedDp = targetDp;
      _webKbTabId = tabId;
      final kb = targetDp.round();
      unawaited(wv.evaluateJs(
        "(function(){try{var kb=$kb;var vv=window.visualViewport;var alreadyShrunk=vv?Math.max(0,window.innerHeight-vv.height):0;var effKb=Math.round(Math.max(0,kb-alreadyShrunk));if(effKb<16)return;var s=document.getElementById('__axKbPad');if(!s){s=document.createElement('style');s.id='__axKbPad';(document.head||document.documentElement).appendChild(s);}s.textContent='html{scroll-padding-bottom:'+effKb+'px!important;}body{padding-bottom:calc(env(safe-area-inset-bottom,0px) + '+effKb+'px)!important;}';var e=document.activeElement;if(!e||e===document.body||e===document.documentElement)return;var t=(e.tagName||'').toUpperCase();if(t!=='INPUT'&&t!=='TEXTAREA'&&!e.isContentEditable)return;var vh=vv?Math.min(vv.height,window.innerHeight-effKb):(window.innerHeight-effKb);var r=e.getBoundingClientRect();var fixedAnc=null,cur=e;while(cur&&cur!==document.body&&cur!==document.documentElement){var pos=getComputedStyle(cur).position;if(pos==='fixed'||pos==='sticky'){fixedAnc=cur;break;}cur=cur.parentElement;}if(fixedAnc){var fr=fixedAnc.getBoundingClientRect();if(fr.bottom>vh&&fr.height<window.innerHeight*0.45){if(!fixedAnc.hasAttribute('data-ax-kb-lift')){fixedAnc.setAttribute('data-ax-kb-lift','1');fixedAnc.setAttribute('data-ax-kb-prev-t',fixedAnc.style.transform||'');fixedAnc.setAttribute('data-ax-kb-prev-tr',fixedAnc.style.transition||'');}var prevT=fixedAnc.getAttribute('data-ax-kb-prev-t')||'';fixedAnc.style.transition='transform 160ms cubic-bezier(0.22,1,0.36,1)';fixedAnc.style.transform=(prevT?prevT+' ':'')+'translateY(-'+effKb+'px)';return;}}if(r.bottom>vh-12){e.scrollIntoView({block:'center',inline:'nearest',behavior:'smooth'});}}catch(_){}})();",
      ));
    });
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    widget.ctrl.addListener(_onCtrlChanged);
    widget.ctrl.barVisibleNotifier.addListener(_onBarVisibleChanged);
    _hideForWebKbNotifier.addListener(_onBarVisibleChanged);
    _barShiftTarget = widget.ctrl.barVisibleNotifier.value;
    AurexTabsTransition.webViewportRectResolver = _currentWebViewportRect;
  }

  Rect? _currentWebViewportRect() {
    final ro = _webViewportKey.currentContext?.findRenderObject();
    if (ro is RenderBox && ro.hasSize && ro.attached) {
      final pos = ro.localToGlobal(Offset.zero);
      if (ro.size.width > 20 && ro.size.height > 20) {
        return pos & ro.size;
      }
    }
    return null;
  }

  void _onBarVisibleChanged() {
    if (!mounted) return;
    final want = !_lastBarBlocked && !_hideForWebKbNotifier.value && (_lastForceShowBar || widget.ctrl.barVisibleNotifier.value);
    _syncBarShift(want);
  }

  void _syncBarShift(bool want) {
    if (want == _barShiftTarget) return;
    _barShiftTarget = want;
    final reduced = (MediaQuery.maybeDisableAnimationsOf(context) ?? false) ||
        AurexPerfTier.instance.reducedMotion;
    if (reduced) {
      _barShiftCtrl.value = want ? 1.0 : 0.0;
    } else if (want) {
      _barShiftCtrl.forward();
    } else {
      _barShiftCtrl.reverse();
    }
  }

  Widget _barShift({required bool enabled, required double offset, required Widget child}) {
    if (!enabled) return child;
    return AnimatedBuilder(
      animation: _barShiftAnim,
      child: child,
      builder: (_, c) => Transform.translate(
        offset: Offset(0, -offset * _barShiftAnim.value),
        child: c,
      ),
    );
  }

  void _onCtrlChanged() {
    if (!mounted) return;
    final ctrl = widget.ctrl;
    if (ctrl.pendingOpenMediaHub) {
      ctrl.pendingOpenMediaHub = false;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        NativeBridge.openAurexPlayerWindow();
      });
    }
    if (ctrl.pendingVideoPlayer != null) {
      final vReq = ctrl.pendingVideoPlayer!;
      ctrl.pendingVideoPlayer = null;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        if (_menuOpen || _qualityOpen || _editingUrl || _findOpen) {
          setState(() {
            _menuOpen = false;
            _qualityOpen = false;
            _editingUrl = false;
            _findOpen = false;
          });
        }
        FocusManager.instance.primaryFocus?.unfocus();
        Navigator.push<void>(
          context,
          AurexPageRoute.player<void>(
            VideoPlayerScreen(ctrl: ctrl, request: vReq),
          ),
        );
      });
    }
    if (ctrl.pendingOpenAudioPlayer) {
      ctrl.pendingOpenAudioPlayer = false;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        if (_menuOpen || _qualityOpen || _editingUrl || _findOpen) {
          setState(() {
            _menuOpen = false;
            _qualityOpen = false;
            _editingUrl = false;
            _findOpen = false;
          });
        }
        FocusManager.instance.primaryFocus?.unfocus();
        Navigator.push<void>(
          context,
          AurexPageRoute.push<void>(
            AudioPlayerScreen(ctrl: ctrl),
          ),
        );
      });
    }
    if (ctrl.completedShot != null) {
      final shot = ctrl.completedShot!;
      ctrl.consumeCompletedShot();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) {
          Navigator.push(context, AurexPageRoute.push(ScreenshotPreviewScreen(ctrl: ctrl, shot: shot)));
        }
      });
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused) {
      widget.ctrl.onAppPaused();
    } else if (state == AppLifecycleState.resumed) {
      widget.ctrl.onAppResumed();
    }
  }

  @override
  void didHaveMemoryPressure() {
    widget.ctrl.trimMemory(aggressive: true);
  }

  @override
  void dispose() {
    if (AurexTabsTransition.webViewportRectResolver == _currentWebViewportRect) {
      AurexTabsTransition.webViewportRectResolver = null;
    }
    widget.ctrl.barVisibleNotifier.removeListener(_onBarVisibleChanged);
    _hideForWebKbNotifier.removeListener(_onBarVisibleChanged);
    _hideForWebKbNotifier.dispose();
    _barShiftAnim.dispose();
    _barShiftCtrl.dispose();
    widget.ctrl.setRouteTransitionPaused(false);
    widget.ctrl.removeListener(_onCtrlChanged);
    WidgetsBinding.instance.removeObserver(this);
    _kbSettleTimer?.cancel();
    _suggestDebounce?.cancel();
    _urlCtrl.dispose();
    _urlFocus.dispose();
    _findCtrl.dispose();
    _jsPromptCtrl.dispose();
    _menuScrollCtrl.dispose();
    _tabSwipe.dispose();
    super.dispose();
  }

  void _startEditing(BrowserTab tab) {
    unawaited(widget.ctrl.webControllers[tab.id]?.clearFocus());
    widget.ctrl.setToolbarVisibility(true);
    setState(() {
      _menuOpen = false;
      _qualityOpen = false;
      _editingUrl = true;
      _urlKeyboardWasVisible = false;
      _urlCtrl.text = tab.url;
      _urlCtrl.selection = TextSelection(baseOffset: 0, extentOffset: _urlCtrl.text.length);
    });
    _updateSuggestions(tab.url, tab.incognito);
    unawaited(_checkClipboardUrl(tab.url));
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _editingUrl) {
        _urlFocus.requestFocus();
        unawaited(SystemChannels.textInput.invokeMethod<void>('TextInput.show').catchError((_) {}));
      }
    });
  }

  Future<void> _checkClipboardUrl(String currentTabUrl) async {
    try {
      final clip = await Clipboard.getData('text/plain');
      final raw = (clip?.text ?? '').trim();
      final isHttp = (raw.startsWith('http://') || raw.startsWith('https://')) && !raw.contains(' ');
      final next = (isHttp && raw != currentTabUrl.trim()) ? raw : '';
      if (mounted && _editingUrl && next != _copiedUrl) {
        setState(() => _copiedUrl = next);
      }
    } catch (_) {}
  }

  void _stopEditing() {
    _suggestDebounce?.cancel();
    _urlKeyboardWasVisible = false;
    if (_editingUrl) {
      setState(() {
        _editingUrl = false;
        _suggestions = const [];
        _copiedUrl = '';
      });
    }
    _urlFocus.unfocus();
  }

  void _updateSuggestions(String raw, bool isPrivate) {
    final ctrl = widget.ctrl;
    final local = SearchSuggestionEngine.localSuggestions(
      query: raw,
      recentSearches: ctrl.recentSearches,
      bookmarks: ctrl.bookmarks,
      history: ctrl.history,
      isPrivate: isPrivate,
    );
    final cachedWeb = isPrivate
        ? const <String>[]
        : SearchSuggestionEngine.peekCached(raw, ctrl.searchEngine.name);
    final merged = <SearchSuggestion>[
      ...local,
      ...cachedWeb.take(4).map((w) => SearchSuggestion(text: w, kind: SuggestionKind.web)),
    ];
    if (!isPrivate && ctrl.networkAware) {
      final trimmed = raw.trim();
      if (SearchSuggestionEngine.looksLikeDirectUrl(trimmed)) {
        FastDns.prewarm(trimmed.contains('://') ? trimmed : 'https://$trimmed');
      } else if (local.isNotEmpty && local.first.url != null && local.first.url!.startsWith('http')) {
        FastDns.prewarm(local.first.url!);
      }
    }
    setState(() => _suggestions = merged);

    _suggestDebounce?.cancel();
    if (isPrivate || raw.trim().length < 2 || SearchSuggestionEngine.looksLikeDirectUrl(raw)) return;
    final seq = ++_suggestSeq;
    _suggestDebounce = Timer(const Duration(milliseconds: 160), () async {
      final web = await SearchSuggestionEngine.fetchWeb(raw, ctrl.searchEngine.name);
      if (!mounted || !_editingUrl || seq != _suggestSeq) return;
      final freshLocal = SearchSuggestionEngine.localSuggestions(
        query: _urlCtrl.text,
        recentSearches: ctrl.recentSearches,
        bookmarks: ctrl.bookmarks,
        history: ctrl.history,
        isPrivate: isPrivate,
      );
      final combined = SearchSuggestionEngine.merge(freshLocal, web, maxItems: 6);
      setState(() => _suggestions = combined);
    });
  }

  void _submitUrl(BrowserTab tab, [String? overrideText]) {
    final text = (overrideText ?? _urlCtrl.text).trim();
    _stopEditing();
    if (text.isNotEmpty) {
      widget.ctrl.loadInTab(tab, text);
    }
  }

  void _openPanel(PanelKind kind) {
    if (ModalRoute.of(context)?.isCurrent != true) return;
    if (_editingUrl) _stopEditing();
    // Keep active WebView mounted in-place behind the pushed route instead of
    // reparenting AndroidViewSurface into a hidden InlineMiniPlayerOverlay mid-transition.
    if (_menuOpen || _qualityOpen) {
      setState(() {
        _menuOpen = false;
        _qualityOpen = false;
      });
    }
    Navigator.push<void>(context, AurexPageRoute.push(LibraryPanelSheet(ctrl: widget.ctrl, initialKind: kind)));
  }

  Future<void> _openTabs({double fromSwipeFrac = 0.0}) async {
    if (_openingTabs || ModalRoute.of(context)?.isCurrent != true) return;
    _openingTabs = true;
    ImageInfo? decodedInfo;
    var pushed = false;
    try {
      final sw = Stopwatch()..start();
      if (_editingUrl) _stopEditing();
      if (_menuOpen || _qualityOpen) {
        setState(() {
          _menuOpen = false;
          _qualityOpen = false;
        });
      }
      final focused = widget.ctrl.focusedTab;
      final viewportRect = _currentWebViewportRect();
      final isDark = Theme.of(context).brightness == Brightness.dark;
      final cachedBefore = focused.isHome ? null : widget.ctrl.tabSnapshotFor(focused.id);
      Uint8List? snap = cachedBefore;
      if (!focused.isHome) {
        if (snap != null && snap.isNotEmpty) {
          // Start motion within 1-2 frames using the already-cached snapshot (decoded via
          // the shared 540px provider) and refresh in the background without blocking tap.
          decodedInfo = await TabsZoomCardPayload.decodeSnapshot(snap, context);
          if (!mounted) return;
          debugPrint(
            '[AurexTiming][WebToTabs] fast_cached_decode=${sw.elapsedMilliseconds}ms bytes=${snap.length} ok=${decodedInfo != null}',
          );
          unawaited(widget.ctrl.captureTabSnapshot(
            focused,
            force: true,
            allowSurfaceCopy: false,
            maxWidth: 540,
          ));
        } else {
          // Cold tab with no cached snapshot yet: kick off background capture and use
          // a clean fade instead of blocking tap or flashing a blank card.
          debugPrint('[AurexTiming][WebToTabs] cold_no_cache_bg_capture tab=${focused.id}');
          unawaited(widget.ctrl.captureTabSnapshot(
            focused,
            force: true,
            allowSurfaceCopy: false,
            maxWidth: 540,
          ));
        }
      }
      if (!mounted || ModalRoute.of(context)?.isCurrent != true) return;
      final clampedFrac = fromSwipeFrac.clamp(0.0, 1.0);
      debugPrint('[AurexTiming][WebToTabs] route_push=${sw.elapsedMilliseconds}ms hasDecoded=${decodedInfo != null}');
      pushed = true;
      unawaited(Navigator.push<void>(
        context,
        AurexPageRoute.tabsZoom(
          TabManagerSheet(ctrl: widget.ctrl),
          enterPayload: TabsZoomCardPayload(
            snapshot: decodedInfo != null ? snap : null,
            decodedImage: decodedInfo,
            viewportRect: viewportRect,
            startScale: 1.0 - 0.16 * clampedFrac,
            startTranslateY: -26.0 * clampedFrac,
            cardRadius: 13.0,
            fallbackBg: isDark ? const Color(0xFF0E121E) : const Color(0xFFF2F5FB),
            timingWatch: sw,
          ),
        ),
      ));
    } finally {
      if (!pushed) decodedInfo?.dispose();
      _openingTabs = false;
    }
  }

  void _openQuickTabTray() {
    if (_editingUrl) _stopEditing();
    setState(() {
      _menuOpen = false;
      _qualityOpen = false;
    });
    unawaited(widget.ctrl.captureTabSnapshot(widget.ctrl.focusedTab, force: true, allowSurfaceCopy: true));
    AurexHaptics.windowOpen();
    showAurexModalSheet<void>(
      context: context,
      builder: (_) => QuickTabTraySheet(ctrl: widget.ctrl, onExpandFullTabs: _openTabs),
    );
  }

  void _openSiteInfo(BrowserTab tab) {
    if (tab.isHome) return;
    if (_editingUrl) _stopEditing();
    setState(() {
      _menuOpen = false;
      _qualityOpen = false;
    });
    AurexHaptics.windowOpen();
    showAurexModalSheet<void>(
      context: context,
      builder: (_) => SiteInfoSheet(ctrl: widget.ctrl, tab: tab),
    );
  }

  void _openMediaQuality(BrowserTab tab) {
    if (_editingUrl) _stopEditing();
    unawaited(widget.ctrl.webControllers[tab.id]?.clearFocus());
    setState(() {
      _menuOpen = false;
      _qualityOpen = true;
      _qualitySheenSeq++;
    });
  }

  void _showUpdateDialog(UpdateInfo upd, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final notes = ctrl.translatedUpdateNotes.isNotEmpty ? ctrl.translatedUpdateNotes : upd.notes;
    AurexHaptics.windowOpen();
    showAurexDialog<void>(
      context: context,
      builder: (ctx) => Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 344),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(20),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Aurex ${upd.version} Available', style: TextStyle(color: p.textPrimary, fontSize: 17.5, fontWeight: FontWeight.w700)),
                    const SizedBox(height: 10),
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxHeight: 260),
                      child: SingleChildScrollView(
                        child: Text(
                          notes.isEmpty ? 'Bug fixes and performance improvements.' : notes,
                          style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.45),
                        ),
                      ),
                    ),
                    const SizedBox(height: 16),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        GlassPillButton(text: 'Later', onTap: () => Navigator.pop(ctx)),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: 'Install update',
                          icon: AppleIcons.download,
                          accent: true,
                          accentColor: accent,
                          onTap: () async {
                            Navigator.pop(ctx);
                            ctrl.availableUpdate = null;
                            ctrl.notify('Downloading update ${upd.version}…');
                            final dl = await ctrl.downloads.startDownload(
                              url: upd.apkUrl,
                              title: 'aurex-browser-${upd.version}',
                              mime: 'application/vnd.android.package-archive',
                            );
                            void waitInstall() {
                              if (dl.status == DlStatus.done) {
                                ctrl.downloads.removeListener(waitInstall);
                                NativeBridge.installApk(dl.filePath);
                              } else if (dl.status == DlStatus.failed) {
                                ctrl.downloads.removeListener(waitInstall);
                              }
                            }
                            ctrl.downloads.addListener(waitInstall);
                          },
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

  void _openMediaDock(BrowserTab tab) {
    if (ModalRoute.of(context)?.isCurrent != true) return;
    if (_editingUrl) _stopEditing();
    if (_menuOpen || _qualityOpen) {
      setState(() {
        _menuOpen = false;
        _qualityOpen = false;
      });
    }
    widget.ctrl.mediaDockOpen = true;
    Navigator.push<void>(
      context,
      AurexPageRoute.push<void>(MediaDockSheet(ctrl: widget.ctrl, tab: tab)),
    ).whenComplete(() {
      widget.ctrl.mediaDockOpen = false;
    });
  }

  void _openLinkContext(BrowserTab tab, LinkContextData data) {
    AurexHaptics.hold();
    showAurexDialog<void>(
      context: context,
      builder: (_) => LinkContextMenuSheet(ctrl: widget.ctrl, tab: tab, data: data),
    );
  }

  bool _handlingBack = false;

  Future<void> _handleTabBack(BrowserTab tab) async {
    if (_handlingBack) return;
    _handlingBack = true;
    try {
      final ctrl = widget.ctrl;
      if (tab.isHome) return;
      if (await NativeBridge.exitWebFullscreenIfActive()) return;
      final wv = ctrl.webControllers[tab.id];
      if (wv != null && tab.readerModeActive) {
        tab.readerModeActive = false;
        final readerClosed = (await wv.evaluateJs(
          "(function(){var r=document.getElementById('__axReaderRoot');if(r){r.remove();var sb=document.getElementById('__axReaderBar');if(sb)sb.remove();var pb=document.getElementById('__axReaderProg');if(pb)pb.remove();var st0=document.getElementById('__axReaderSt');if(st0)st0.remove();return '1';}return '0';})()",
        )).replaceAll('"', '').trim();
        if (readerClosed == '1') {
          AurexHaptics.back();
          ctrl.notify('Reader mode closed');
          return;
        }
      }
      if (tab.pageErrorMessage != null) {
        tab.pageErrorMessage = null;
        tab.pageErrorCode = 0;
        ctrl.notifyChanged();
      }
      // Always ask live native WebView goBack() directly instead of trusting stale Dart tab.canGoBack.
      if (wv != null) {
        final didGoBack = await wv.goBack();
        if (didGoBack) {
          AurexHaptics.back();
          return;
        }
      }
      AurexHaptics.back();
      if (ctrl.hasLiveOpener(tab)) {
        final idx = ctrl.tabs.indexWhere((t) => t.id == tab.id);
        if (idx >= 0) {
          ctrl.closeTab(idx, recordHistory: true, silent: true);
          return;
        }
      }
      ctrl.goHome(tab);
    } finally {
      _handlingBack = false;
    }
  }

  void _runToolbarAction(String id, BrowserTab tab) {
    if (_editingUrl) _stopEditing();
    final ctrl = widget.ctrl;
    switch (id) {
      case 'newtab':
        ctrl.openNewTab(incognito: tab.incognito);
        break;
      case 'tabs':
        _openQuickTabTray();
        break;
      case 'back':
        unawaited(_handleTabBack(tab));
        break;
      case 'forward':
        if (!tab.isHome && tab.canGoForward) ctrl.webControllers[tab.id]?.goForward();
        break;
      case 'home':
        ctrl.goHome(tab);
        break;
      case 'download':
        _openPanel(PanelKind.downloads);
        break;
      case 'bookmark':
        if (tab.isHome) {
          _openPanel(PanelKind.bookmarks);
        } else {
          ctrl.toggleBookmark(tab);
        }
        break;
      case 'history':
        _openPanel(PanelKind.history);
        break;
      case 'private':
        ctrl.openPrivateTabGuarded();
        break;
      case 'close_tab':
        ctrl.closeTab(ctrl.currentIndex);
        break;
      case 'share':
        if (!tab.isHome) NativeBridge.shareText(tab.url);
        break;
      case 'find':
        if (!tab.isHome) setState(() => _findOpen = true);
        break;
      case 'darksite':
        ctrl.toggleDarkForTab(tab);
        break;
      case 'desktop':
        ctrl.toggleDesktopForTab(tab);
        break;
      case 'reader':
        _performMenuAction(MenuAction.reader, tab);
        break;
      case 'tts':
        ctrl.toggleReadAloud(tab);
        break;
      case 'split':
        ctrl.openSplitScreen();
        break;
      case 'media_hub':
        NativeBridge.openAurexPlayerWindow();
        break;
      case 'screenshot':
        ctrl.startLongScreenshot(tab, fullPage: true, maxPages: 35);
        break;
    }
  }

  void _performMenuAction(MenuAction action, BrowserTab tab) async {
    if (_editingUrl) _stopEditing();
    setState(() {
      _menuOpen = false;
      _qualityOpen = false;
    });
    final ctrl = widget.ctrl;
    switch (action) {
      case MenuAction.newTab:
        ctrl.openNewTab();
        break;
      case MenuAction.privateTab:
        await ctrl.openPrivateTabGuarded();
        break;
      case MenuAction.history:
        _openPanel(PanelKind.history);
        break;
      case MenuAction.bookmark:
        ctrl.toggleBookmark(tab);
        break;
      case MenuAction.mediaHub:
        NativeBridge.openAurexPlayerWindow();
        break;
      case MenuAction.downloads:
        _openPanel(PanelKind.downloads);
        break;
      case MenuAction.find:
        if (!tab.isHome) setState(() => _findOpen = true);
        break;
      case MenuAction.desktop:
        ctrl.toggleDesktopForTab(tab);
        break;
      case MenuAction.darkSite:
        if (!tab.isHome && mounted) {
          AurexHaptics.windowOpen();
          showAurexModalSheet<void>(
            context: context,
            builder: (_) => QuickDarkModeSheet(ctrl: ctrl, tab: tab),
          );
        } else {
          ctrl.toggleDarkForTab(tab);
        }
        break;
      case MenuAction.distraction:
        if (tab.isHome) {
          ctrl.notify('Open a webpage first');
        } else {
          ctrl.startDistractionMode(tab);
        }
        break;
      case MenuAction.share:
        if (!tab.isHome) await NativeBridge.shareText(tab.url);
        break;
      case MenuAction.reader:
        await ctrl.toggleReaderMode(tab);
        break;
      case MenuAction.tts:
        await ctrl.toggleReadAloud(tab);
        break;
      case MenuAction.splitScreen:
        ctrl.openSplitScreen();
        break;
      case MenuAction.screenshot:
        ctrl.startLongScreenshot(tab, fullPage: true, maxPages: 35);
        break;
      case MenuAction.printPdf:
        if (!tab.isHome) await ctrl.webControllers[tab.id]?.printPage();
        break;
      case MenuAction.addHome:
        if (mounted) {
          await showHomeShortcutDialog(context, ctrl, tab);
        }
        break;
      case MenuAction.extensions:
        if (mounted) {
          await showExtensionsSheet(context: context, ctrl: ctrl, tab: tab);
        }
        break;
      case MenuAction.settings:
        if (mounted) {
          Navigator.push(context, AurexPageRoute.push(SettingsScreen(ctrl: ctrl)));
        }
        break;
    }
  }

  Widget? _cachedHiddenBrowserTree;
  int _browserRebuildCount = 0;
  int _skippedHiddenRebuilds = 0;

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final isCurrentRoute = ModalRoute.of(context)?.isCurrent ?? true;
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        // When BrowserScreen is covered by a pushed route (Settings, Tabs, Library)
        // and not in PiP, reuse the last built tree so background controller
        // notifications never hitch the foreground route transition.
        if (!isCurrentRoute && !ctrl.inPipMode && _cachedHiddenBrowserTree != null) {
          _skippedHiddenRebuilds++;
          return _cachedHiddenBrowserTree!;
        }
        _browserRebuildCount++;
        if (_browserRebuildCount % 25 == 0) {
          debugPrint(
            '[AurexTiming][Rebuilds] BrowserScreen builds=$_browserRebuildCount skippedHidden=$_skippedHiddenRebuilds coalescedDrops=${ctrl.coalescedNotifyDrops}',
          );
        }
        final tab = ctrl.focusedTab;
        final p = AurexPalette.of(context);
        final dark = Theme.of(context).brightness == Brightness.dark;
        final accent = tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
        final rawNavBottom = MediaQuery.viewPaddingOf(context).bottom;
        final screenW = MediaQuery.sizeOf(context).width;
        final toolbarBottom = AurexToolbarSpec.bottomMarginFor(context);
        final toolbarSide = AurexToolbarSpec.horizontalMarginFor(context);
        final capsuleH = AurexToolbarSpec.capsuleHeight(ctrl.toolbarRows, screenWidth: screenW);
        final webKbActive = !_editingUrl && !tab.isHome && !ctrl.inInlineWebPlayer && !ctrl.inPipMode;
        final toolbarClearance = capsuleH + 8.0;
        final bool barBlocked = ctrl.isPipChromeHidden || ctrl.inInlineWebPlayer || ctrl.shotCapturing || ctrl.distractionSession != null;
        final bool forceShowBar = tab.isHome || _editingUrl || _menuOpen || _qualityOpen || _findOpen || !ctrl.overlayToolbar || !ctrl.autoHideToolbar;
        final bool mediaFabVisible = ctrl.mediaFab &&
            !ctrl.inPipMode &&
            !ctrl.inInlineWebPlayer &&
            !tab.isHome &&
            (tab.detectedStreams.isNotEmpty || tab.ytCapturedStreams.isNotEmpty || tab.mediaState.hasActiveMedia || SocialMediaExtractor.isSupportedVideoPage(tab.url)) &&
            !_menuOpen &&
            !_qualityOpen &&
            !_editingUrl;
        final double mediaFabClearance = mediaFabVisible ? 60.0 : 0.0;
        final bool floatingAudioPillVisible = !ctrl.hideFloatingMediaOverlay &&
            !ctrl.inInlineWebPlayer &&
            !ctrl.ttsState.active &&
            ((ctrl.inlinePip == null && ctrl.webAudioPillTab != null) ||
                ctrl.audioState.active);
        final double audioPillClearance = floatingAudioPillVisible ? 76.0 : 0.0;
        bool showBarFor(bool bv) => !barBlocked && !_hideForWebKbNotifier.value && (forceShowBar || bv);
        _lastBarBlocked = barBlocked;
        _lastForceShowBar = forceShowBar;
        final bool wantBarShift = showBarFor(ctrl.barVisibleNotifier.value);
        if (wantBarShift != _barShiftTarget) {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            if (mounted) _syncBarShift(wantBarShift);
          });
        }

        AurexRouteTransitionGuard.homeHasActiveWebView = !tab.isHome || ctrl.splitActive || ctrl.inlinePip != null;

        final built = PopScope(
          canPop: false,
          onPopInvokedWithResult: (didPop, _) async {
            if (didPop) return;
            if (ctrl.shotCapturing) {
              AurexHaptics.back();
              ctrl.cancelLongScreenshot(tab);
            } else if (ctrl.sslWarning != null) {
              AurexHaptics.back();
              ctrl.resolveSslWarning(false);
            } else if (ctrl.jsDialog != null) {
              AurexHaptics.back();
              ctrl.resolveJsDialog(false);
            } else if (ctrl.sitePermRequest != null) {
              AurexHaptics.back();
              ctrl.resolveSitePermPrompt(allow: false, remember: false);
            } else if (ctrl.distractionSession != null) {
              AurexHaptics.back();
              ctrl.finishDistractionMode();
            } else if (ctrl.inlineWebPlayerTabId != null) {
              AurexHaptics.back();
              ctrl.closeInlineWebPlayer();
            } else if (_qualityOpen) {
              AurexHaptics.back();
              setState(() => _qualityOpen = false);
            } else if (_menuOpen) {
              AurexHaptics.back();
              setState(() => _menuOpen = false);
            } else if (_findOpen) {
              AurexHaptics.back();
              setState(() => _findOpen = false);
              _findCtrl.clear();
              tab.findCurrent = 0;
              tab.findTotal = 0;
              ctrl.findMatchNotifier.value = (current: 0, total: 0);
              final wv = ctrl.webControllers[tab.id];
              if (wv != null) unawaited(WebGlowFindEngine.clear(wv));
            } else if (_editingUrl) {
              AurexHaptics.back();
              _stopEditing();
            } else if (!tab.isHome) {
              await _handleTabBack(tab);
            } else if (ctrl.splitActive) {
              AurexHaptics.back();
              ctrl.closeSplitScreen();
            } else if (ctrl.inlinePip != null) {
              AurexHaptics.back();
              ctrl.closeInlineMiniPip(resumePage: false);
            } else {
              if (ctrl.canAutoMiniPip(tab) && await NativeBridge.exitWithPip()) {
                return;
              }
              final now = DateTime.now();
              if (_lastBackAt != null && now.difference(_lastBackAt!) < const Duration(seconds: 2)) {
                if (ctrl.canEnterSystemPipNow && await NativeBridge.exitWithPip()) return;
                AurexHaptics.back();
                await SystemNavigator.pop();
              } else {
                _lastBackAt = now;
                AurexHaptics.warn();
                ctrl.notify('Press back again to exit');
              }
            }
          },
          child: DaybreakBackdrop(
            dark: dark,
            pureOled: ctrl.pureOled,
            privateMode: tab.incognito,
            animate: tab.isHome || (tab.incognito && ctrl.lockPrivateTabs && !ctrl.privateUnlocked),
            wallpaperId: ctrl.wallpaperId,
            customImagePath: ctrl.customWallpaperPath,
            customDim: ctrl.wallpaperDim,
            customBlur: ctrl.wallpaperBlur,
            wallpaperRev: ctrl.wallpaperRev,
            child: Scaffold(
              backgroundColor: (ctrl.inInlineWebPlayer || ctrl.inPipMode || ctrl.fullscreenCoverVisible) ? Colors.black : Colors.transparent,
              resizeToAvoidBottomInset: false,
              body: Stack(
                fit: StackFit.expand,
                children: [
                SafeArea(
                left: !(ctrl.inInlineWebPlayer || ctrl.inPipMode),
                top: !(ctrl.inInlineWebPlayer || ctrl.inPipMode),
                right: !(ctrl.inInlineWebPlayer || ctrl.inPipMode),
                bottom: false,
                child: AurexGlassScope(
                  glassStrength: ctrl.glassStrength,
                  compactUi: ctrl.compactUi,
                  accent: accent,
                  // On Android 10+ (API 29+), WebView uses Texture Layer Hybrid Composition
                  // (initSurfaceAndroidView), so real frosted Liquid Glass BackdropFilter
                  // works natively over live websites and streaming video.
                  suppressBackdropBlur: !tab.isHome && AurexPerfTier.instance.sdkInt < 29,
                  child: lgw.GlassBackdropGroup(
                    child: Stack(
                      fit: StackFit.expand,
                  children: [
                    // 0. Zero-size IME observer: tracks soft keyboard without rebuilding the WebView or Scaffold.
                    Positioned(
                      left: 0,
                      top: 0,
                      width: 0,
                      height: 0,
                      child: AurexKeyboardInsetBuilder(
                        active: isCurrentRoute,
                        builder: (context, kbBottom, _) {
                          final keyboardOpen = kbBottom > 100;
                          if (_editingUrl) {
                            if (keyboardOpen) {
                              _urlKeyboardWasVisible = true;
                            } else if (_urlKeyboardWasVisible && kbBottom < 20) {
                              _urlKeyboardWasVisible = false;
                              WidgetsBinding.instance.addPostFrameCallback((_) {
                                if (mounted && _editingUrl) _stopEditing();
                              });
                            }
                          }
                          _syncWebKeyboardInset(kbBottom, webKbActive, tab);
                          final nextHide = kbBottom > 24 && !_editingUrl && !_findOpen && !ctrl.barTop && !tab.isHome;
                          if (nextHide != _hideForWebKbNotifier.value) {
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              if (mounted) _hideForWebKbNotifier.value = nextHide;
                            });
                          }
                          return const SizedBox.shrink();
                        },
                      ),
                    ),

                    // 1. Live WebView tabs + Split Screen + Sleeping-tab aware host + EdgeSwipeBack
                    // Keep WebView layout viewport completely stable during IME open/close (visual-keyboard mode).
                    Positioned.fill(
                      child: IgnorePointer(
                        ignoring: _editingUrl || _menuOpen || _qualityOpen,
                        child: Padding(
                          padding: EdgeInsets.only(
                            top: (ctrl.inInlineWebPlayer || ctrl.inPipMode)
                                ? 0
                                : ((!ctrl.overlayToolbar && !tab.isHome && ctrl.barTop) ? toolbarClearance : 0),
                            bottom: (ctrl.inInlineWebPlayer || ctrl.inPipMode)
                                ? 0
                                : ((!ctrl.overlayToolbar && !tab.isHome && !ctrl.barTop) ? (toolbarClearance + toolbarBottom) : 0),
                          ),
                          child: EdgeSwipeBack(
                            key: _webViewportKey,
                            // Disable custom left-edge swipe when Android System Gesture Navigation is active
                            // so it never conflicts with OS back gestures or WebView horizontal sliders/scrubbers.
                            enabled: MediaQuery.systemGestureInsetsOf(context).left <= 0 && !tab.isHome && (tab.canGoBack || ctrl.hasLiveOpener(tab)) && !_editingUrl && !_menuOpen && !_qualityOpen && !_findOpen,
                            onBack: () => unawaited(_handleTabBack(tab)),
                            child: ctrl.splitActive
                                ? RepaintBoundary(child: _buildSplitView(ctrl, p, accent))
                                : _TabSwipeCarouselViewport(
                                    ctrl: ctrl,
                                    bridge: _tabSwipe,
                                    palette: p,
                                    accent: accent,
                                    activeTab: tab,
                                    onFocusAddress: _startEditing,
                                    onOpenBookmarks: () => _openPanel(PanelKind.bookmarks),
                                    onLongPressLink: _openLinkContext,
                                  ),
                          ),
                        ),
                      ),
                    ),

                    // 1a0. True 0ms One-Tap Aurex Inline Web Player HUD over live WebView
                    if (!ctrl.inPipMode && ctrl.inlineWebPlayerTabId != null)
                      Positioned.fill(
                        child: Builder(builder: (context) {
                          final pid = ctrl.inlineWebPlayerTabId!;
                          final pIdx = ctrl.tabs.indexWhere((t) => t.id == pid);
                          final pTab = pIdx >= 0 ? ctrl.tabs[pIdx] : null;
                          final pWeb = pTab != null ? ctrl.webControllers[pTab.id] : null;
                          if (pTab == null || pWeb == null) return const SizedBox.shrink();
                          return InlineWebPlayerOverlay(
                            key: ValueKey('inline_web_hud_${pTab.id}'),
                            ctrl: ctrl,
                            tab: pTab,
                            web: pWeb,
                            onClose: () => ctrl.closeInlineWebPlayer(keepCoverForExit: true),
                            onMinimizeToMiniPip: () => ctrl.openLiveWebMiniPip(pTab),
                            onEnterSystemPip: () => unawaited(NativeBridge.enterBrowserPip()),
                            onHandoffToExo: () {
                              ctrl.closeInlineWebPlayer();
                              unawaited(ctrl.openPageInAurexPlayer(pTab));
                            },
                          );
                        }),
                      ),


                    // 1b. Floating TTS Read Aloud Pill
                    if (ctrl.ttsState.active)
                      Positioned(
                        left: 14,
                        right: 14,
                        bottom: ctrl.barTop ? (18.0 + rawNavBottom) : toolbarBottom,
                        child: _barShift(
                          enabled: !ctrl.barTop,
                          offset: capsuleH + 10.0,
                          child: GlassSurface(
                          radius: 26,
                          variant: GlassVariant.liquid,
                          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                          child: Row(
                            children: [
                              Container(
                                width: 32,
                                height: 32,
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(10),
                                  color: accent.withAlpha(p.dark ? 44 : 28),
                                ),
                                alignment: Alignment.center,
                                child: AppleIcon(AppleIcons.audiotrack, color: accent, size: 17),
                              ),
                              const SizedBox(width: 9),
                              Expanded(
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Text(
                                      ctrl.ttsState.title,
                                      style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600),
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                    ),
                                    Text(
                                      'Part ${ctrl.ttsState.index + 1} of ${ctrl.ttsState.total}',
                                      style: TextStyle(color: p.textSecondary, fontSize: 11),
                                    ),
                                  ],
                                ),
                              ),
                              GlassIconButton(
                                icon: AppleIcons.skipPrevious,
                                semanticLabel: 'Previous paragraph',
                                size: 32,
                                iconSize: 16,
                                filled: false,
                                onTap: () => NativeBridge.ttsSkip(-1),
                              ),
                              const SizedBox(width: 2),
                              GlassIconButton(
                                icon: ctrl.ttsState.playing ? AppleIcons.pause : AppleIcons.playArrow,
                                semanticLabel: ctrl.ttsState.playing ? 'Pause reading' : 'Resume reading',
                                size: 36,
                                iconSize: 17,
                                accentFill: accent,
                                onTap: NativeBridge.ttsToggle,
                              ),
                              const SizedBox(width: 2),
                              GlassIconButton(
                                icon: AppleIcons.skipNext,
                                semanticLabel: 'Next paragraph',
                                size: 32,
                                iconSize: 16,
                                filled: false,
                                onTap: () => NativeBridge.ttsSkip(1),
                              ),
                              const SizedBox(width: 4),
                              GlowPress(
                                radius: 99,
                                onTap: () {
                                  AurexHaptics.tick();
                                  ctrl.cycleTtsSpeed();
                                },
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                  decoration: BoxDecoration(
                                    color: accent.withAlpha(36),
                                    borderRadius: BorderRadius.circular(99),
                                  ),
                                  child: Text(
                                    '${ctrl.ttsState.speed}x',
                                    style: TextStyle(
                                      color: accent,
                                      fontSize: 11,
                                      fontWeight: FontWeight.w700,
                                      fontFeatures: const [FontFeature.tabularFigures()],
                                    ),
                                  ),
                                ),
                              ),
                              const SizedBox(width: 4),
                              GlassIconButton(
                                icon: AppleIcons.close,
                                semanticLabel: 'Stop reading',
                                size: 30,
                                iconSize: 14,
                                filled: false,
                                tint: p.textTertiary,
                                onTap: NativeBridge.ttsStop,
                              ),
                            ],
                          ),
                        ),
                        ),
                      ),

                    // 1c. Liquid Glass Offline / Page Load Error Overlay
                    if (!tab.isHome && tab.pageErrorMessage != null && !ctrl.inPipMode)
                      Positioned.fill(
                        child: Container(
                          color: dark ? const Color(0xFF0A0C16) : const Color(0xFFEDF0F7),
                          alignment: Alignment.center,
                          padding: const EdgeInsets.all(24),
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 344),
                            child: GlassSurface(
                              radius: kSheetRadius,
                              variant: GlassVariant.liquid,
                              padding: const EdgeInsets.all(22),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Container(
                                    width: 56,
                                    height: 56,
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      color: p.warn.withAlpha(p.dark ? 42 : 28),
                                    ),
                                    alignment: Alignment.center,
                                    child: AppleIcon(AppleIcons.errorOutline, color: p.warnText, size: 28),
                                  ),
                                  const SizedBox(height: 14),
                                  Text(
                                    'Page couldn’t load',
                                    style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.w700, letterSpacing: -0.3),
                                  ),
                                  const SizedBox(height: 6),
                                  Text(
                                    hostOfUrl(tab.url).isNotEmpty ? hostOfUrl(tab.url) : tab.url,
                                    style: TextStyle(color: accent, fontSize: 13, fontWeight: FontWeight.w600),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  const SizedBox(height: 6),
                                  Text(
                                    tab.pageErrorMessage!,
                                    style: TextStyle(color: p.textSecondary, fontSize: 13, height: 1.4),
                                    textAlign: TextAlign.center,
                                  ),
                                  const SizedBox(height: 20),
                                  Row(
                                    children: [
                                      Expanded(
                                        child: GlassPillButton(
                                          text: widget.ctrl.t('Home'),
                                          icon: AppleIcons.home,
                                          onTap: () {
                                            tab.pageErrorMessage = null;
                                            ctrl.goHome(tab);
                                          },
                                        ),
                                      ),
                                      const SizedBox(width: 10),
                                      Expanded(
                                        child: GlassPillButton(
                                          text: widget.ctrl.t('Retry'),
                                          icon: AppleIcons.refresh,
                                          accent: true,
                                          accentColor: accent,
                                          onTap: () {
                                            tab.pageErrorMessage = null;
                                            ctrl.notifyChanged();
                                            ctrl.webControllers[tab.id]?.reload();
                                          },
                                        ),
                                      ),
                                    ],
                                  ),
                                  if (hostOfUrl(tab.url).isNotEmpty && ctrl.isAdblockForHost(hostOfUrl(tab.url))) ...[
                                    const SizedBox(height: 10),
                                    SizedBox(width: double.infinity, child: GlassPillButton(
                                      text: widget.ctrl.t('Reload without Shield'),
                                      icon: AppleIcons.shield,
                                      onTap: () {
                                        tab.pageErrorMessage = null;
                                        ctrl.toggleSiteAdblock(tab, false);
                                        ctrl.notifyChanged();
                                        ctrl.webControllers[tab.id]?.reload();
                                      },
                                    )),
                                  ],
                                ],
                              ),
                            ),
                          ),
                        ),
                      ),

                    // 1d. Liquid Glass Adult Content Blocked Shield (with Biometric / PIN Unlock)
                    if (tab.adultBlockedUrl != null && !ctrl.inPipMode)
                      Positioned.fill(
                        child: Container(
                          color: (dark ? const Color(0xFF0A0C16) : const Color(0xFFEDF0F7)).withAlpha(246),
                          alignment: Alignment.center,
                          padding: const EdgeInsets.all(24),
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 348),
                            child: GlassSurface(
                              radius: kSheetRadius,
                              variant: GlassVariant.liquid,
                              padding: const EdgeInsets.fromLTRB(22, 26, 22, 22),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  SizedBox(
                                    width: 68,
                                    height: 68,
                                    child: Stack(
                                      alignment: Alignment.center,
                                      clipBehavior: Clip.none,
                                      children: [
                                        Container(
                                          width: 62,
                                          height: 62,
                                          decoration: BoxDecoration(
                                            shape: BoxShape.circle,
                                            color: p.bad.withAlpha(p.dark ? 46 : 30),
                                            border: Border.all(color: p.bad.withAlpha(90), width: 1.0),
                                          ),
                                          alignment: Alignment.center,
                                          child: AppleIcon(AppleIcons.shield, color: p.bad, size: 30),
                                        ),
                                        Positioned(
                                          right: 2,
                                          bottom: 2,
                                          child: Container(
                                            width: 24,
                                            height: 24,
                                            decoration: BoxDecoration(
                                              shape: BoxShape.circle,
                                              color: accent,
                                              border: Border.all(color: p.dark ? const Color(0xFF141824) : Colors.white, width: 2.0),
                                            ),
                                            alignment: Alignment.center,
                                            child: const AppleIcon(AppleIcons.lock, color: Colors.white, size: 12),
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                  const SizedBox(height: 16),
                                  Text(
                                    'Adult Content Blocked',
                                    style: TextStyle(color: p.textPrimary, fontSize: 19, fontWeight: FontWeight.w700, letterSpacing: -0.35),
                                    textAlign: TextAlign.center,
                                  ),
                                  const SizedBox(height: 8),
                                  if ((tab.adultBlockedHost ?? '').isNotEmpty)
                                    Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 4),
                                      decoration: BoxDecoration(
                                        color: p.bad.withAlpha(p.dark ? 36 : 22),
                                        borderRadius: BorderRadius.circular(99),
                                      ),
                                      child: Text(
                                        tab.adultBlockedHost!,
                                        style: TextStyle(color: p.bad, fontSize: 12.5, fontWeight: FontWeight.w600),
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    ),
                                  const SizedBox(height: 10),
                                  Text(
                                    'Adult Filter is active. Verify with fingerprint, face, or device PIN to open this site.',
                                    style: TextStyle(color: p.textSecondary, fontSize: 13, height: 1.42),
                                    textAlign: TextAlign.center,
                                  ),
                                  const SizedBox(height: 20),
                                  GlassPrimaryButton(
                                    text: 'Unlock with Biometrics / PIN',
                                    icon: AppleIcons.lock,
                                    accentColor: accent,
                                    onTap: () async {
                                      final unlocked = await ctrl.unlockAdultSiteForSession(tab);
                                      if (unlocked) AurexHaptics.success();
                                    },
                                  ),
                                  const SizedBox(height: 10),
                                  Row(
                                    children: [
                                      if (tab.canGoBack) ...[
                                        Expanded(
                                          child: GlassPillButton(
                                            text: widget.ctrl.t('Go Back'),
                                            icon: AppleIcons.arrowBack,
                                            onTap: () {
                                              tab.adultBlockedUrl = null;
                                              tab.adultBlockedHost = null;
                                              ctrl.notifyChanged();
                                              unawaited(_handleTabBack(tab));
                                            },
                                          ),
                                        ),
                                        const SizedBox(width: 10),
                                      ],
                                      Expanded(
                                        child: GlassPillButton(
                                          text: widget.ctrl.t('Home'),
                                          icon: AppleIcons.home,
                                          onTap: () => ctrl.goHome(tab),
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

                    // 2. Pull-to-Refresh Icon Orb (hidden during inline player & PiP)
                    if (!ctrl.inInlineWebPlayer && !ctrl.inPipMode)
                      Positioned(
                        top: ctrl.barTop ? 72 : 14,
                        left: 0,
                        right: 0,
                        child: IgnorePointer(
                          child: _PullRefreshOrb(
                            listenable: ctrl.ptrStateNotifier,
                            accent: accent,
                          ),
                        ),
                      ),

                    // 2b. Scrolling Long Screenshot Progress HUD (Kotlin ShotHud parity)
                    if (ctrl.shotCapturing)
                      Positioned.fill(
                        child: ShotHudOverlay(
                          pages: ctrl.shotPages,
                          maxPages: ctrl.shotMaxPages,
                          coverage: ctrl.shotCoverage,
                          manualMode: ctrl.shotManualMode,
                          accent: accent,
                          onToggleMode: () => ctrl.setLongScreenshotManual(tab, !ctrl.shotManualMode),
                          onCancel: () => ctrl.cancelLongScreenshot(tab),
                          onDone: () => ctrl.stopLongScreenshot(tab),
                        ),
                      ),


                    // 4. 120 FPS Crisp Frosted `MediaFab` (`useBlur: false`, docked right above toolbar & hides in lockstep)
                    if (ctrl.mediaFab && !ctrl.inPipMode && !ctrl.inInlineWebPlayer && !tab.isHome && !_menuOpen && !_qualityOpen && !_editingUrl)
                      AnimatedPositioned(
                        duration: AurexMotion.fast,
                        curve: Curves.easeOutCubic,
                        right: 14,
                        bottom: (ctrl.barTop ? (14.0 + rawNavBottom) : (toolbarBottom + capsuleH + 10.0)) + audioPillClearance,
                        child: ValueListenableBuilder<double>(
                          valueListenable: AurexTabsTransition.chromeOpacity,
                          builder: (_, chromeOp, c) => IgnorePointer(
                            ignoring: chromeOp < 0.05,
                            child: Opacity(opacity: chromeOp, child: c),
                          ),
                          child: AnimatedBuilder(
                            animation: Listenable.merge([ctrl.barVisibleNotifier, _hideForWebKbNotifier]),
                            builder: (_, child) => AurexBarReveal(
                              visible: showBarFor(ctrl.barVisibleNotifier.value),
                              slideOffset: Offset(0, ctrl.barTop ? 1.45 : 1.85),
                              scaleBegin: 0.90,
                              scaleAlignment: Alignment.bottomRight,
                              child: child!,
                            ),
                          child: ValueListenableBuilder<int>(
                            valueListenable: ctrl.mediaRevision,
                            builder: (_, __, ___) {
                              final canDownload = tab.detectedStreams.isNotEmpty || tab.ytCapturedStreams.isNotEmpty || tab.mediaState.hasActiveMedia || SocialMediaExtractor.isSupportedVideoPage(tab.url);
                              if (!canDownload) return const SizedBox.shrink();
                              final streamCount = tab.detectedStreams.length + (tab.ytCapturedStreams.isNotEmpty ? 1 : 0);
                              return GlassSurface(
                                radius: 99,
                                variant: GlassVariant.bar,
                                padding: const EdgeInsets.all(4),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    if (canDownload) ...[
                                      GlassIconButton(
                                        icon: AppleIcons.download,
                                        semanticLabel: 'Download video',
                                        size: 44,
                                        iconSize: 19,
                                        filled: false,
                                        badge: streamCount > 0 ? '$streamCount' : null,
                                        onTap: () => _openMediaQuality(tab),
                                      ),
                                      const SizedBox(width: 2),
                                    ],
                                    _openingPlayer
                                        ? SizedBox(
                                            width: 44,
                                            height: 44,
                                            child: Center(
                                              child: SizedBox(
                                                width: 18,
                                                height: 18,
                                                child: CircularProgressIndicator(strokeWidth: 2.2, color: accent),
                                              ),
                                            ),
                                          )
                                        : GlassIconButton(
                                      icon: (!tab.mediaState.hasVideo && (tab.mediaState.playing || tab.mediaState.hasActiveMedia))
                                          ? AppleIcons.headphones
                                          : AppleIcons.playArrow,
                                      semanticLabel: (!tab.mediaState.hasVideo && (tab.mediaState.playing || tab.mediaState.hasActiveMedia))
                                          ? 'Open in Audio Player'
                                          : 'Open in player',
                                      size: 44,
                                      iconSize: 22,
                                      accentFill: accent,
                                      onTap: () async {
                                        if (_openingPlayer) return;
                                        final wv = ctrl.webControllers[tab.id];
                                        final isAudioOnly = !tab.mediaState.hasVideo &&
                                            (tab.mediaState.playing || tab.mediaState.hasActiveMedia || tab.mediaState.durationSec >= 3.0);
                                        if (wv != null && isAudioOnly) {
                                          ctrl.openConnectedWebAudioPlayer(tab);
                                          return;
                                        }
                                        if (wv != null &&
                                            !isAudioOnly &&
                                            tab.mediaState.hasVideo &&
                                            (tab.mediaState.playing || tab.mediaState.durationSec >= 3.0)) {
                                          ctrl.openInlineWebPlayer(tab);
                                          return;
                                        }
                                        setState(() => _openingPlayer = true);
                                        try {
                                          final ok = await ctrl.openPageInAurexPlayer(tab);
                                          if (!ok && mounted) _openMediaDock(tab);
                                        } finally {
                                          if (mounted) setState(() => _openingPlayer = false);
                                        }
                                      },
                                      onLongPress: () => _openMediaDock(tab),
                                    ),
                                  ],
                                ),
                              );
                            },
                          ),
                        ),
                        ),
                      ),

                    // 4b. Floating SponsorBlock Skip / Undo Pill (clears Media FAB cleanly)
                    if (!ctrl.inPipMode && !ctrl.inInlineWebPlayer)
                      AnimatedPositioned(
                        duration: AurexMotion.fast,
                        curve: Curves.easeOutCubic,
                        left: 14,
                        right: 14,
                        bottom: ctrl.barTop ? (22.0 + rawNavBottom + mediaFabClearance + audioPillClearance) : toolbarBottom,
                        child: _barShift(
                          enabled: !ctrl.barTop,
                          offset: capsuleH + 10.0 + mediaFabClearance + audioPillClearance,
                          child: IgnorePointer(
                            ignoring: ctrl.sbSkipNotice == null,
                            child: Align(
                              alignment: Alignment.bottomLeft,
                              child: AurexSponsorBlockToast(
                                notice: ctrl.sbSkipNotice,
                                darkPlayer: false,
                                onAction: ctrl.handleSbNoticeAction,
                                onDismiss: ctrl.dismissSbNotice,
                              ),
                            ),
                          ),
                        ),
                      ),

                    // 4b1. Compact 1-Tap Pinned Extensions Quick-Access Pill (left side)
                    if (!ctrl.inPipMode && !ctrl.inInlineWebPlayer && !tab.isHome && !_menuOpen && !_editingUrl && !ctrl.shotCapturing && ctrl.distractionSession == null && ctrl.sbSkipNotice == null)
                      AnimatedPositioned(
                        duration: AurexMotion.fast,
                        curve: Curves.easeOutCubic,
                        left: 14,
                        bottom: ctrl.barTop ? (20.0 + rawNavBottom + audioPillClearance) : toolbarBottom,
                        child: _barShift(
                          enabled: !ctrl.barTop,
                          offset: capsuleH + 10.0 + audioPillClearance,
                          child: AnimatedBuilder(
                            animation: ctrl.extensions,
                            builder: (_, __) {
                              final pinned = ctrl.extensions.pinnedItems;
                              if (pinned.isEmpty) return const SizedBox.shrink();
                              Color parseBadgeColor(String raw, Color fallback) {
                                final s = raw.trim();
                                if (s.startsWith('#')) {
                                  final hex = s.substring(1);
                                  if (hex.length == 6) {
                                    final v = int.tryParse('FF$hex', radix: 16);
                                    if (v != null) return Color(v);
                                  } else if (hex.length == 8) {
                                    final v = int.tryParse(hex, radix: 16);
                                    if (v != null) return Color(v);
                                  }
                                }
                                return fallback;
                              }
                              final maxPinned = ExtensionController.maxPinnedForWidth(screenW);
                              final visible = pinned.take(maxPinned).toList(growable: false);
                              return RepaintBoundary(
                                child: GlassSurface(
                                  radius: 99,
                                  variant: GlassVariant.bar,
                                  padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 5),
                                  child: Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      for (var i = 0; i < visible.length; i++) ...[
                                        if (i > 0) const SizedBox(width: 8),
                                        GlowPress(
                                          radius: 99,
                                          onTap: () {
                                            AurexHaptics.tick();
                                            showExtensionPopupSheet(
                                              context: context,
                                              ctrl: ctrl,
                                              tab: tab,
                                              extension: visible[i],
                                              onManageTap: () => showExtensionsSheet(context: context, ctrl: ctrl, tab: tab),
                                            );
                                          },
                                          onLongPress: () => showExtensionDetailsSheet(
                                            context: context,
                                            ctrl: ctrl,
                                            tab: tab,
                                            extension: visible[i],
                                          ),
                                          child: Stack(
                                            clipBehavior: Clip.none,
                                            children: [
                                              ExtensionSquircleIcon(
                                                ext: visible[i],
                                                size: 30,
                                                accent: accent,
                                                frameless: true,
                                              ),
                                              if (visible[i].badgeText.isNotEmpty)
                                                Positioned(
                                                  right: -4,
                                                  top: -4,
                                                  child: Container(
                                                    padding: const EdgeInsets.symmetric(horizontal: 4.5, vertical: 1),
                                                    decoration: BoxDecoration(
                                                      color: parseBadgeColor(visible[i].badgeColor, accent),
                                                      borderRadius: BorderRadius.circular(99),
                                                    ),
                                                    child: Text(
                                                      visible[i].badgeText,
                                                      style: const TextStyle(
                                                        color: Colors.white,
                                                        fontSize: 9,
                                                        fontWeight: FontWeight.w800,
                                                      ),
                                                    ),
                                                  ),
                                                ),
                                            ],
                                          ),
                                        ),
                                      ],
                                    ],
                                  ),
                                ),
                              );
                            },
                          ),
                        ),
                      ),

                    // 4c. Tap-outside dismiss scrim for URL edit mode (smooth fade + opaque when active)
                    Positioned.fill(
                      child: IgnorePointer(
                        ignoring: !_editingUrl,
                        child: Listener(
                          behavior: HitTestBehavior.opaque,
                          onPointerDown: (_) => _stopEditing(),
                          child: AnimatedOpacity(
                            duration: (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) ? Duration.zero : const Duration(milliseconds: 150),
                            curve: AurexMotion.easeSpring,
                            opacity: _editingUrl ? 1.0 : 0.0,
                            child: ColoredBox(
                              color: Colors.black.withAlpha(p.dark ? 56 : 26),
                            ),
                          ),
                        ),
                      ),
                    ),

                    // 5. Exact iOS 27 `OmniboxSuggestionsCard` (1:1 OS-IME locked lift + pop)
                    Positioned(
                      left: toolbarSide,
                      right: toolbarSide,
                      top: ctrl.barTop ? (ctrl.toolbarRows == 2 ? 114 : 68) : null,
                      bottom: ctrl.barTop ? null : 0,
                      child: AurexKeyboardInsetBuilder(
                        active: isCurrentRoute && _editingUrl,
                        builder: (context, kbBottom, child) => AnimatedPadding(
                          duration: (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion || (_editingUrl && kbBottom > 0)) ? Duration.zero : const Duration(milliseconds: 95),
                          curve: AurexMotion.easeSpring,
                          padding: EdgeInsets.only(
                            bottom: ctrl.barTop ? 0 : ((capsuleH + 10.0) + (_editingUrl && kbBottom > 0 ? (kbBottom + 10.0) : toolbarBottom)),
                          ),
                          child: child,
                        ),
                        child: AurexPopOverlay(
                          visible: _editingUrl && (_suggestions.isNotEmpty || _copiedUrl.isNotEmpty),
                          slideBegin: Offset(0, ctrl.barTop ? -0.05 : 0.05),
                          scaleAlignment: ctrl.barTop ? Alignment.topCenter : Alignment.bottomCenter,
                          scaleBegin: 0.96,
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            if (_copiedUrl.isNotEmpty && ctrl.barTop)
                              Padding(
                                padding: const EdgeInsets.only(bottom: 8),
                                child: GlassSurface(
                                  radius: 22,
                                  variant: GlassVariant.liquid,
                                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                  onTap: () => _submitUrl(tab, _copiedUrl),
                                  child: Row(
                                    children: [
                                      AppleIcon(AppleIcons.copy, size: 15, color: accent),
                                      const SizedBox(width: 8),
                                      Text('Link you copied', style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600)),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: Text(_copiedUrl, style: TextStyle(color: p.textSecondary, fontSize: 12), maxLines: 1, overflow: TextOverflow.ellipsis),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            if (_suggestions.isNotEmpty)
                              GlassSurface(
                                key: const ValueKey('omnibox_suggestions'),
                          radius: kCardRadius,
                          variant: GlassVariant.liquid,
                          padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 4),
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxHeight: 272),
                            child: ListView.separated(
                              shrinkWrap: true,
                              itemCount: _suggestions.length,
                              separatorBuilder: (_, __) => const GlassDivider(indent: 36),
                              itemBuilder: (_, idx) {
                                final orderedIdx = ctrl.barTop ? idx : (_suggestions.length - 1 - idx);
                                final s = _suggestions[orderedIdx];
                                final rowIcon = switch (s.kind) {
                                  SuggestionKind.bookmark => AppleIcons.bookmark,
                                  SuggestionKind.history => AppleIcons.language,
                                  SuggestionKind.recent => AppleIcons.history,
                                  SuggestionKind.web => AppleIcons.search,
                                };
                                final rowTint = switch (s.kind) {
                                  SuggestionKind.bookmark => accent,
                                  SuggestionKind.recent => p.textSecondary,
                                  _ => p.textTertiary,
                                };
                                final qTrim = _urlCtrl.text.trim();
                                final matchZero = qTrim.isNotEmpty &&
                                    s.text.toLowerCase().startsWith(qTrim.toLowerCase()) &&
                                    qTrim.length < s.text.length;
                                return GlowPress(
                                  radius: 14,
                                  haptic: false,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    _submitUrl(tab, s.url ?? s.text);
                                  },
                                  child: Padding(
                                    padding: const EdgeInsets.fromLTRB(10, 8, 6, 8),
                                    child: Row(
                                      children: [
                                        AppleIcon(rowIcon, size: 17, color: rowTint),
                                        const SizedBox(width: 10),
                                        Expanded(
                                          child: Column(
                                            crossAxisAlignment: CrossAxisAlignment.start,
                                            children: [
                                              matchZero
                                                  ? Text.rich(
                                                      TextSpan(children: [
                                                        TextSpan(
                                                          text: s.text.substring(0, qTrim.length),
                                                          style: TextStyle(color: p.textSecondary, fontSize: 15.5, fontWeight: FontWeight.w400),
                                                        ),
                                                        TextSpan(
                                                          text: s.text.substring(qTrim.length),
                                                          style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w600),
                                                        ),
                                                      ]),
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                    )
                                                  : Text(
                                                      s.text,
                                                      style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w500),
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                    ),
                                              if (s.subtitle.isNotEmpty)
                                                Text(
                                                  s.subtitle,
                                                  style: TextStyle(color: p.textTertiary, fontSize: 12.5),
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                ),
                                            ],
                                          ),
                                        ),
                                        const SizedBox(width: 6),
                                        if (s.kind == SuggestionKind.recent)
                                          GlowPress(
                                            onTap: () {
                                              AurexHaptics.tick();
                                              ctrl.removeRecentSearch(s.text);
                                              _updateSuggestions(_urlCtrl.text, tab.incognito);
                                            },
                                            radius: 16,
                                            child: SizedBox(
                                              width: 30,
                                              height: 32,
                                              child: Center(child: AppleIcon(AppleIcons.close, size: 14, color: p.textTertiary)),
                                            ),
                                          ),
                                        GlowPress(
                                          onTap: () {
                                            _urlCtrl.text = s.url ?? s.text;
                                            _urlCtrl.selection = TextSelection.collapsed(offset: _urlCtrl.text.length);
                                            _updateSuggestions(_urlCtrl.text, tab.incognito);
                                          },
                                          radius: 16,
                                          child: SizedBox(
                                            width: 32,
                                            height: 32,
                                            child: Center(child: AppleIcon(AppleIcons.arrowUpLeft, size: 16, color: p.textTertiary)),
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                );
                              },
                            ),
                          ),
                        ),
                            if (_copiedUrl.isNotEmpty && !ctrl.barTop)
                              Padding(
                                padding: const EdgeInsets.only(top: 8),
                                child: GlassSurface(
                                  radius: 22,
                                  variant: GlassVariant.liquid,
                                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                                  onTap: () => _submitUrl(tab, _copiedUrl),
                                  child: Row(
                                    children: [
                                      AppleIcon(AppleIcons.copy, size: 15, color: accent),
                                      const SizedBox(width: 8),
                                      Text('Link you copied', style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600)),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: Text(_copiedUrl, style: TextStyle(color: p.textSecondary, fontSize: 12), maxLines: 1, overflow: TextOverflow.ellipsis),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                          ],
                        ),
                        ),
                      ),
                    ),

                    // 6. Unified Find-in-Page Floating Bar (Kotlin FindEngine parity)
                    Positioned(
                      left: toolbarSide,
                      right: toolbarSide,
                      top: ctrl.barTop ? 70 : 12,
                      child: AurexPopOverlay(
                        visible: _findOpen,
                        slideBegin: const Offset(0, -0.08),
                        scaleAlignment: Alignment.topCenter,
                        scaleBegin: 0.96,
                        child: _findOpen
                            ? ValueListenableBuilder<({int current, int total})>(
                                valueListenable: ctrl.findMatchNotifier,
                                builder: (_, fm, __) {
                                  final tot = fm.total > 0 ? fm.total : tab.findTotal;
                                  final cur = fm.total > 0 ? fm.current : tab.findCurrent;
                                  return UnifiedFindBar(
                                    key: const ValueKey('find_in_page_bar'),
                                    controller: _findCtrl,
                                    query: _findCtrl.text,
                                    placeholder: ctrl.t('Find in page'),
                                    current: cur,
                                    total: tot,
                                    onQueryChange: (q) async {
                                      final wv = ctrl.webControllers[tab.id];
                                      if (wv == null) return;
                                      final res = await WebGlowFindEngine.find(
                                        wv,
                                        q,
                                        dark: ctrl.isDarkWebFor(tab),
                                      );
                                      tab.findCurrent = res.current;
                                      tab.findTotal = res.total;
                                      ctrl.findMatchNotifier.value = res;
                                    },
                                    onPrev: () async {
                                      final wv = ctrl.webControllers[tab.id];
                                      if (wv == null) return;
                                      final res = await WebGlowFindEngine.step(wv, forward: false);
                                      tab.findCurrent = res.current;
                                      tab.findTotal = res.total;
                                      ctrl.findMatchNotifier.value = res;
                                    },
                                    onNext: () async {
                                      final wv = ctrl.webControllers[tab.id];
                                      if (wv == null) return;
                                      final res = await WebGlowFindEngine.step(wv, forward: true);
                                      tab.findCurrent = res.current;
                                      tab.findTotal = res.total;
                                      ctrl.findMatchNotifier.value = res;
                                    },
                                    onClose: () {
                                      setState(() => _findOpen = false);
                                      _findCtrl.clear();
                                      tab.findCurrent = 0;
                                      tab.findTotal = 0;
                                      ctrl.findMatchNotifier.value = (current: 0, total: 0);
                                      final wv = ctrl.webControllers[tab.id];
                                      if (wv != null) unawaited(WebGlowFindEngine.clear(wv));
                                    },
                                  );
                                },
                              )
                            : const SizedBox.shrink(),
                      ),
                    ),

                    // 7. GPU-Composited Scroll-Linked Floating Capsule Toolbar (1:1 OS-IME locked when editing)
                    Positioned(
                      left: toolbarSide,
                      right: toolbarSide,
                      top: ctrl.barTop ? 8 : null,
                      bottom: ctrl.barTop ? null : 0,
                      child: AurexKeyboardInsetBuilder(
                        active: isCurrentRoute && _editingUrl,
                        builder: (context, kbBottom, child) => AnimatedPadding(
                          duration: (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion || (_editingUrl && kbBottom > 0)) ? Duration.zero : const Duration(milliseconds: 95),
                          curve: AurexMotion.easeSpring,
                          padding: EdgeInsets.only(
                            bottom: ctrl.barTop ? 0 : (_editingUrl && kbBottom > 0 ? (kbBottom + 10.0) : toolbarBottom),
                          ),
                          child: child,
                        ),
                        child: ValueListenableBuilder<double>(
                          valueListenable: AurexTabsTransition.chromeOpacity,
                          builder: (_, chromeOp, c) => IgnorePointer(
                            ignoring: chromeOp < 0.05,
                            child: Opacity(opacity: chromeOp, child: c),
                          ),
                          child: AnimatedBuilder(
                            animation: Listenable.merge([ctrl.barVisibleNotifier, _hideForWebKbNotifier]),
                            builder: (_, child) => AurexBarReveal(
                              visible: showBarFor(ctrl.barVisibleNotifier.value),
                              slideOffset: Offset(0, ctrl.barTop ? -1.45 : 1.45),
                              scaleBegin: 0.95,
                              scaleAlignment: ctrl.barTop ? Alignment.topCenter : Alignment.bottomCenter,
                              child: child!,
                            ),
                            child: RepaintBoundary(
                              child: ValueListenableBuilder<int>(
                                valueListenable: ctrl.toolbarRevision,
                                builder: (_, __, ___) => _buildToolbar(tab, p, accent),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),


                    if (ctrl.distractionSession != null && !ctrl.inPipMode)
                      Positioned(
                        left: 14,
                        right: 14,
                        bottom: toolbarBottom,
                        child: DistractionHud(
                          ctrl: ctrl,
                          session: ctrl.distractionSession!,
                        ),
                      ),

                    // 8. Exact aurex old LiquidFloatingWindow 3-Dot Menu (spring bloom + drag-to-dismiss + entrance sheen)
                    Positioned.fill(
                      child: LiquidFloatingWindow(
                        visible: _menuOpen,
                        fromTop: ctrl.barTop,
                        anchorOffset: ctrl.barTop ? (ctrl.toolbarRows == 2 ? 116.0 : 66.0) : (toolbarBottom + capsuleH + 8.0),
                        maxWidth: kPopoverWidth,
                        maxHeight: kPopoverMaxHeight,
                        sheenKey: _menuSheenSeq,
                        onDismiss: () => setState(() => _menuOpen = false),
                        child: _buildFloatingMenu(tab, p, accent),
                      ),
                    ),

                    // 8b. Exact aurex old LiquidFloatingWindow Download Quality Popover
                    Positioned.fill(
                      child: LiquidFloatingWindow(
                        visible: _qualityOpen,
                        fromTop: ctrl.barTop,
                        anchorOffset: ctrl.barTop ? (ctrl.toolbarRows == 2 ? 116.0 : 66.0) : (toolbarBottom + capsuleH + 8.0),
                        maxWidth: kPopoverWidth,
                        maxHeight: 370.0,
                        sheenKey: _qualitySheenSeq,
                        onDismiss: () => setState(() => _qualityOpen = false),
                        child: _qualitySheenSeq > 0
                            ? MediaQualitySheet(
                                key: ValueKey('mq_${tab.id}_$_qualitySheenSeq'),
                                ctrl: ctrl,
                                tab: tab,
                                asPopover: true,
                                onDismiss: () => setState(() => _qualityOpen = false),
                              )
                            : const SizedBox.shrink(),
                      ),
                    ),

                    // 9. Site Permission Prompt Overlay (Camera / Mic / Location)
                    if (ctrl.sitePermRequest != null)
                      _buildSitePermOverlay(ctrl.sitePermRequest!, p, accent),

                    // 10. JS Dialog Overlay (Alert / Confirm / Prompt)
                    if (ctrl.jsDialog != null)
                      _buildJsDialogOverlay(ctrl.jsDialog!, p, accent),

                    // 11. Full-Screen SSL Certificate Warning Overlay
                    if (ctrl.sslWarning != null)
                      _buildSslWarningOverlay(ctrl.sslWarning!, p),

                    // 11b. Exact iOS 27 Liquid Glass Private Lock Cover (matches Aurex-browser-old PrivateLockCover)
                    if (tab.incognito && ctrl.lockPrivateTabs && !ctrl.privateUnlocked)
                      Positioned.fill(
                        child: DaybreakBackdrop(
                          dark: true,
                          pureOled: ctrl.pureOled,
                          privateMode: true,
                          wallpaperId: ctrl.wallpaperId,
                          child: Center(
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 28),
                              child: ConstrainedBox(
                                constraints: const BoxConstraints(maxWidth: 360),
                                child: LiquidWindowDrag(
                                  child: GlassSurface(
                                    radius: kHeroRadius,
                                    variant: GlassVariant.liquid,
                                    useBlur: true,
                                    padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 30),
                                    child: Column(
                                      mainAxisSize: MainAxisSize.min,
                                      children: [
                                        GlassSurface(
                                          radius: 38,
                                          variant: GlassVariant.bar,
                                          useBlur: false,
                                          child: SizedBox(
                                            width: 76,
                                            height: 76,
                                            child: Center(
                                              child: AppleIcon(AppleIcons.incognito, color: const Color(0xFFBF5AF2), size: 38),
                                            ),
                                          ),
                                        ),
                                        const SizedBox(height: 16),
                                        const Text(
                                          'Private tabs are locked',
                                          style: TextStyle(
                                            color: Color(0xFFF4F6FC),
                                            fontSize: 19,
                                            fontWeight: FontWeight.w700,
                                            letterSpacing: -0.45,
                                          ),
                                          textAlign: TextAlign.center,
                                        ),
                                        const SizedBox(height: 6),
                                        const Text(
                                          'Use your phone lock to continue',
                                          style: TextStyle(color: Color(0xC7E2E6F8), fontSize: 13),
                                          textAlign: TextAlign.center,
                                        ),
                                        const SizedBox(height: 22),
                                        GlassPillButton(
                                          text: 'Unlock',
                                          icon: AppleIcons.lock,
                                          accent: true,
                                          onTap: () => ctrl.requirePrivateUnlock(),
                                        ),
                                        const SizedBox(height: 10),
                                        GlassPillButton(
                                          text: 'Back to normal tabs',
                                          onTap: ctrl.switchToNormalTab,
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),

                    // 12. Update Banner (tap to view translated changelog + Update)
                    if (ctrl.availableUpdate != null)
                      Positioned(
                        left: 14,
                        right: 14,
                        top: ctrl.barTop ? 74 : 14,
                        child: GlassSurface(
                          radius: 20,
                          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                          onTap: () => _showUpdateDialog(ctrl.availableUpdate!, p, accent),
                          child: Row(
                            children: [
                              AppleIcon(AppleIcons.download, color: accent, size: 18),
                              const SizedBox(width: 10),
                              Expanded(
                                child: Text(
                                  'Aurex ${ctrl.availableUpdate!.version} available',
                                  style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600),
                                ),
                              ),
                              AurexSectionActionPill(
                                label: 'Update',
                                showChevron: false,
                                accent: accent,
                                onTap: () async {
                                  final upd = ctrl.availableUpdate!;
                                  ctrl.availableUpdate = null;
                                  ctrl.notify('Downloading update ${upd.version}…');
                                  final dl = await ctrl.downloads.startDownload(
                                    url: upd.apkUrl,
                                    title: 'aurex-browser-${upd.version}',
                                    mime: 'application/vnd.android.package-archive',
                                  );
                                  void waitInstall() {
                                    if (dl.status == DlStatus.done) {
                                      ctrl.downloads.removeListener(waitInstall);
                                      NativeBridge.installApk(dl.filePath);
                                    } else if (dl.status == DlStatus.failed) {
                                      ctrl.downloads.removeListener(waitInstall);
                                    }
                                  }
                                  ctrl.downloads.addListener(waitInstall);
                                },
                              ),
                              const SizedBox(width: 6),
                              GlassIconButton(
                                icon: AppleIcons.close,
                                semanticLabel: 'Dismiss update',
                                size: 28,
                                iconSize: 14,
                                filled: false,
                                tint: p.textTertiary,
                                onTap: () {
                                  ctrl.availableUpdate = null;
                                  ctrl.notifyChanged();
                                },
                              ),
                            ],
                          ),
                        ),
                      ),

                    // 13. Compact Interactive Liquid Glass Toast (clears all floating pills & swipe-to-dismiss)
                    AnimatedPositioned(
                      duration: AurexMotion.fast,
                      curve: Curves.easeOutCubic,
                      left: 16,
                      right: 16,
                      bottom: () {
                        final ttsClear = ctrl.ttsState.active ? 72.0 : 0.0;
                        final extVisible = !ctrl.inPipMode &&
                            !ctrl.inInlineWebPlayer &&
                            !tab.isHome &&
                            !_menuOpen &&
                            !_editingUrl &&
                            !ctrl.shotCapturing &&
                            ctrl.distractionSession == null &&
                            ctrl.sbSkipNotice == null &&
                            ctrl.extensions.pinnedItems.isNotEmpty;
                        final sideClear = math.max(mediaFabClearance, extVisible ? 54.0 : 0.0);
                        final sbClear = ctrl.sbSkipNotice != null ? 50.0 : 0.0;
                        return ctrl.barTop
                            ? (18.0 + rawNavBottom + audioPillClearance + ttsClear + sideClear + sbClear)
                            : (toolbarBottom + audioPillClearance + ttsClear);
                      }(),
                      child: _barShift(
                        enabled: !ctrl.barTop,
                        offset: () {
                          final extVisible = !ctrl.inPipMode &&
                              !ctrl.inInlineWebPlayer &&
                              !tab.isHome &&
                              !_menuOpen &&
                              !_editingUrl &&
                              !ctrl.shotCapturing &&
                              ctrl.distractionSession == null &&
                              ctrl.sbSkipNotice == null &&
                              ctrl.extensions.pinnedItems.isNotEmpty;
                          final sideClear = math.max(mediaFabClearance, extVisible ? 54.0 : 0.0);
                          final sbClear = ctrl.sbSkipNotice != null ? 50.0 : 0.0;
                          return capsuleH + 10.0 + sideClear + sbClear;
                        }(),
                        child: ValueListenableBuilder<SnackMessage?>(
                          valueListenable: ctrl.snackNotifier,
                          builder: (ctx, snack, __) {
                            final reduce = MediaQuery.disableAnimationsOf(ctx) || AurexPerfTier.instance.reducedMotion;
                            final hasAction = snack?.actionLabel != null && snack?.onAction != null;
                            return IgnorePointer(
                              ignoring: snack == null,
                              child: AnimatedSwitcher(
                                duration: reduce ? Duration.zero : AurexMotion.fast,
                                reverseDuration: reduce ? Duration.zero : const Duration(milliseconds: 140),
                                switchInCurve: AurexMotion.easeApple,
                                switchOutCurve: AurexMotion.easeExit,
                                transitionBuilder: (c, anim) => SlideTransition(
                                  position: Tween<Offset>(begin: const Offset(0, 0.25), end: Offset.zero).animate(anim),
                                  child: FadeTransition(
                                    opacity: anim,
                                    child: reduce
                                        ? c
                                        : ScaleTransition(
                                            scale: Tween<double>(begin: 0.96, end: 1.0).animate(anim),
                                            child: c,
                                          ),
                                  ),
                                ),
                                child: snack == null
                                    ? const SizedBox.shrink(key: ValueKey('toast_none'))
                                    : Center(
                                        key: ValueKey('snack_${snack.id}'),
                                        child: AurexSwipeDismissToast(
                                          onDismiss: ctrl.dismissToast,
                                          child: AurexToastPill(
                                            message: snack.text,
                                            accent: accent,
                                            actionLabel: hasAction ? snack.actionLabel : null,
                                            onAction: hasAction
                                                ? () {
                                                    AurexHaptics.tap();
                                                    final fn = snack.onAction;
                                                    ctrl.dismissToast();
                                                    fn?.call();
                                                  }
                                                : null,
                                          ),
                                        ),
                                      ),
                              ),
                            );
                          },
                        ),
                      ),
                    ),
                    ],
                  ),
                ),
                ),
              ),
              // Persistent full-bleed black fade cover above SafeArea & WebView.
              // Survives InlineWebPlayerOverlay mount/unmount so enter, rotation, and exit
              // never flash a page jump, black gap, or stretched/cropped WebView frame.
              Positioned.fill(
                child: ValueListenableBuilder<FullscreenPhase>(
                  valueListenable: ctrl.fullscreenPhaseNotifier,
                  builder: (_, phase, __) {
                    final cover = phase == FullscreenPhase.entering ||
                        phase == FullscreenPhase.rotating ||
                        phase == FullscreenPhase.exiting;
                    return IgnorePointer(
                      ignoring: !cover,
                      child: AnimatedOpacity(
                        opacity: cover ? 1.0 : 0.0,
                        duration: cover ? Duration.zero : const Duration(milliseconds: 160),
                        curve: Curves.easeOut,
                        child: const ColoredBox(color: Colors.black),
                      ),
                    );
                  },
                ),
              ),
              ],
              ),
            ),
          ),
        );
        _cachedHiddenBrowserTree = built;
        return built;
      },
    );
  }

  Widget _buildSitePermOverlay(SitePermRequestData req, AurexPalette p, Color accent) {
    final labels = req.kinds.map((k) => k[0].toUpperCase() + k.substring(1)).join(' & ');
    return Positioned.fill(
      child: Container(
        color: p.scrim(0.42),
        alignment: Alignment.center,
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 344),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.all(20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Container(
                      width: 36,
                      height: 36,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(11),
                        color: accent.withAlpha(p.dark ? 44 : 26),
                      ),
                      alignment: Alignment.center,
                      child: AppleIcon(AppleIcons.shield, color: accent, size: 18),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        '${req.host} wants to use $labels',
                        style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700, letterSpacing: -0.25),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Text(
                  'You can change this anytime by tapping the site icon in the address bar.',
                  style: TextStyle(color: p.textSecondary, fontSize: 13, height: 1.4),
                ),
                const SizedBox(height: 12),
                GlassSurface(
                  radius: kNestedRadius,
                  variant: GlassVariant.nested,
                  useBlur: false,
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                  child: GlassSwitchRow(
                    title: 'Remember for ${req.host}',
                    value: _permRemember,
                    onChanged: (v) => setState(() => _permRemember = v),
                  ),
                ),
                const SizedBox(height: 16),
                Row(
                  children: [
                    Expanded(
                      child: GlassPillButton(
                        text: 'Block',
                        onTap: () => widget.ctrl.resolveSitePermPrompt(allow: false, remember: _permRemember),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: GlassPillButton(
                        text: 'Allow',
                        accent: true,
                        accentColor: accent,
                        onTap: () => widget.ctrl.resolveSitePermPrompt(allow: true, remember: _permRemember),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildJsDialogOverlay(JsDialogData d, AurexPalette p, Color accent) {
    if (d.kind == 'prompt' && _jsPromptCtrl.text.isEmpty && d.defaultValue.isNotEmpty) {
      _jsPromptCtrl.text = d.defaultValue;
    }
    return Positioned.fill(
      child: Container(
        color: p.scrim(0.42),
        alignment: Alignment.center,
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 344),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.all(20),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  d.title,
                  style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700, letterSpacing: -0.25),
                ),
                const SizedBox(height: 8),
                Text(d.message, style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.4)),
                if (d.kind == 'prompt') ...[
                  const SizedBox(height: 12),
                  GlassSurface(
                    radius: kControlRadius,
                    variant: GlassVariant.nested,
                    useBlur: false,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                    child: TextField(
                      controller: _jsPromptCtrl,
                      style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                      decoration: const InputDecoration(border: InputBorder.none, isDense: true),
                    ),
                  ),
                ],
                const SizedBox(height: 18),
                Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    if (d.kind != 'alert') ...[
                      GlassPillButton(
                        text: widget.ctrl.t('Cancel'),
                        onTap: () {
                          _jsPromptCtrl.clear();
                          widget.ctrl.resolveJsDialog(false);
                        },
                      ),
                      const SizedBox(width: 8),
                    ],
                    GlassPillButton(
                      text: widget.ctrl.t('OK'),
                      accent: true,
                      accentColor: accent,
                      onTap: () {
                        final txt = _jsPromptCtrl.text;
                        _jsPromptCtrl.clear();
                        widget.ctrl.resolveJsDialog(true, text: txt);
                      },
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildSslWarningOverlay(SslWarningData w, AurexPalette p) {
    return Positioned.fill(
      child: Container(
        color: const Color(0xFF140A0E).withAlpha(245),
        alignment: Alignment.center,
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 344),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.all(22),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Container(
                  width: 56,
                  height: 56,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: p.bad.withAlpha(40),
                  ),
                  alignment: Alignment.center,
                  child: AppleIcon(AppleIcons.security, color: p.badText, size: 28),
                ),
                const SizedBox(height: 14),
                Text(
                  'Connection is not private',
                  style: TextStyle(color: p.textPrimary, fontSize: 18.5, fontWeight: FontWeight.w700, letterSpacing: -0.3),
                ),
                const SizedBox(height: 8),
                Text(w.host, style: TextStyle(color: p.badText, fontSize: 13.5, fontWeight: FontWeight.w600)),
                const SizedBox(height: 8),
                Text(w.reason, style: TextStyle(color: p.textSecondary, fontSize: 13, height: 1.4), textAlign: TextAlign.center),
                const SizedBox(height: 20),
                GlassPrimaryButton(
                  text: 'Back to safety',
                  accentColor: p.good,
                  onTap: () => widget.ctrl.resolveSslWarning(false),
                ),
                const SizedBox(height: 10),
                GlowPress(
                  radius: 12,
                  onTap: () => widget.ctrl.resolveSslWarning(true),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                    child: Text('Proceed anyway (unsafe)', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w600)),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildToolbarControl(String id, BrowserTab tab, double slotSize, int runningDl, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final iconSz = AurexToolbarSpec.iconSizeFor(slotSize);

    if (id == 'menu') {
      return AurexToolbarCircleButton(
        icon: AppleIcons.moreVert,
        semanticLabel: ctrl.t('Menu'),
        size: slotSize,
        iconSize: iconSz,
        solidAccent: accent,
        onTap: () {
          if (_editingUrl) _stopEditing();
          unawaited(ctrl.webControllers[tab.id]?.clearFocus());
          final opening = !_menuOpen;
          if (opening && _menuScrollCtrl.hasClients) {
            _menuScrollCtrl.jumpTo(0.0);
          }
          setState(() {
            _qualityOpen = false;
            _menuOpen = opening;
            if (opening) _menuSheenSeq++;
          });
        },
        onLongPress: ctrl.holdMenuSettings
            ? () {
                if (_editingUrl) _stopEditing();
                if (_menuOpen || _qualityOpen || _findOpen) {
                  setState(() {
                    _menuOpen = false;
                    _qualityOpen = false;
                    _findOpen = false;
                  });
                }
                unawaited(ctrl.webControllers[tab.id]?.clearFocus());
                FocusManager.instance.primaryFocus?.unfocus();
                Navigator.push(context, AurexPageRoute.push(SettingsScreen(ctrl: ctrl)));
              }
            : null,
      );
    }

    if (id == 'tabs') {
      final modeCount = ctrl.tabs.where((t) => t.incognito == tab.incognito).length;
      final btn = AurexTabCounterButton(
        count: modeCount,
        size: slotSize,
        onTap: _openQuickTabTray,
        onLongPress: () {
          if (ctrl.holdTabsNewTab) {
            _openTabs();
          } else {
            ctrl.openNewTab(incognito: tab.incognito);
          }
        },
        onSwipeUp: ctrl.swipeTabClose
            ? () {
                AurexHaptics.warn();
                ctrl.closeTab(ctrl.currentIndex);
              }
            : null,
      );
      if (!ctrl.swipeTabClose) return btn;
      return Listener(
        behavior: HitTestBehavior.translucent,
        onPointerDown: (e) => _tabSwipe.markTabCounterPointerDown(e.pointer),
        child: btn,
      );
    }

    switch (id) {
      case 'back':
        return AurexToolbarCircleButton(
          icon: AppleIcons.arrowBack,
          semanticLabel: ctrl.t('Back'),
          size: slotSize,
          iconSize: iconSz,
          enabled: tab.canGoBack || !tab.isHome || ctrl.hasLiveOpener(tab),
          onTap: () => _runToolbarAction(id, tab),
        );
      case 'forward':
        return AurexToolbarCircleButton(
          icon: AppleIcons.arrowForward,
          semanticLabel: ctrl.t('Forward'),
          size: slotSize,
          iconSize: iconSz,
          enabled: tab.canGoForward,
          onTap: () => _runToolbarAction(id, tab),
        );
      case 'home':
        return AurexToolbarCircleButton(
          icon: AppleIcons.home,
          semanticLabel: ctrl.t('Home'),
          size: slotSize,
          iconSize: iconSz,
          onTap: () => _runToolbarAction(id, tab),
        );
      case 'download':
        return AurexToolbarCircleButton(
          icon: AppleIcons.download,
          semanticLabel: ctrl.t('Downloads'),
          size: slotSize,
          iconSize: iconSz,
          badge: runningDl > 0 ? '$runningDl' : null,
          onTap: () => _runToolbarAction(id, tab),
        );
      case 'bookmark':
        final saved = ctrl.isBookmarked(tab.url, incognito: tab.incognito);
        return AurexToolbarCircleButton(
          icon: saved ? AppleIcons.bookmarkFilled : AppleIcons.bookmark,
          semanticLabel: ctrl.t('Bookmark'),
          size: slotSize,
          iconSize: iconSz,
          tint: saved ? accent : p.textPrimary,
          onTap: () => _runToolbarAction(id, tab),
          onLongPress: ctrl.holdBookmarkList ? () => _openPanel(PanelKind.bookmarks) : null,
        );
      case 'share':
        return AurexToolbarCircleButton(
          icon: AppleIcons.share,
          semanticLabel: ctrl.t('Share'),
          size: slotSize,
          iconSize: iconSz,
          onTap: () => _runToolbarAction(id, tab),
        );
      default:
        return AurexToolbarCircleButton(
          icon: AurexToolbarSpec.iconFor(id),
          semanticLabel: id,
          size: slotSize,
          iconSize: iconSz,
          onTap: () => _runToolbarAction(id, tab),
          onLongPress: (id == 'newtab' && ctrl.holdNewTabPrivate) ? () => ctrl.openPrivateTabGuarded() : null,
        );
    }
  }

  /// Floating capsule toolbar matching the bordered dark glass pill + circular buttons + solid accent `•••` menu.
  Widget _buildToolbar(BrowserTab tab, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final runningDl = ctrl.downloads.items.where((d) => d.status == DlStatus.running).length;

    final addressPill = _SwipeableAddressPill(
      ctrl: ctrl,
      tab: tab,
      palette: p,
      accent: accent,
      editingUrl: _editingUrl,
      urlCtrl: _urlCtrl,
      urlFocus: _urlFocus,
      swipeBridge: _tabSwipe,
      onStartEditing: () => _startEditing(tab),
      onStopEditing: _stopEditing,
      onUpdateSuggestions: (v) => _updateSuggestions(v, tab.incognito),
      onSubmitUrl: () => _submitUrl(tab),
      onOpenSiteInfo: () => _openSiteInfo(tab),
      onOpenFullTabs: ({double fromSwipeFrac = 0.0}) => _openTabs(fromSwipeFrac: fromSwipeFrac),
    );

    final screenW = MediaQuery.sizeOf(context).width;
    final items = ctrl.toolbarItems.contains('menu') ? ctrl.toolbarItems : [...ctrl.toolbarItems, 'menu'];
    final itemCount = items.length;
    final double slotSize = AurexToolbarSpec.slotSizeFor(itemCount, ctrl.toolbarRows, screenWidth: screenW);
    final double slotGap = AurexToolbarSpec.slotGapFor(itemCount, screenWidth: screenW);

    final leftCount = ctrl.toolbarLeft.clamp(0, itemCount);
    final leftIds = items.take(leftCount).toList();
    final rightIds = items.skip(leftCount).toList();

    final Widget shell = ctrl.toolbarRows == 2
        ? AurexToolbarShell(
            incognito: tab.incognito,
            useBlur: true,
            twoRow: true,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                addressPill,
                const SizedBox(height: 8),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                  children: items
                      .map((id) => _buildToolbarControl(id, tab, slotSize, runningDl, p, accent))
                      .toList(),
                ),
              ],
            ),
          )
        : AurexToolbarShell(
            incognito: tab.incognito,
            useBlur: true,
            twoRow: false,
            child: Row(
              children: [
                ...leftIds.map((id) => Padding(
                      padding: EdgeInsets.only(right: slotGap),
                      child: _buildToolbarControl(id, tab, slotSize, runningDl, p, accent),
                    )),
                Expanded(child: addressPill),
                ...rightIds.map((id) => Padding(
                      padding: EdgeInsets.only(left: slotGap),
                      child: _buildToolbarControl(id, tab, slotSize, runningDl, p, accent),
                    )),
              ],
            ),
          );

    return _ToolbarSwipeSurface(
      enabled: !_editingUrl,
      bridge: _tabSwipe,
      child: shell,
    );
  }

  /// Exact iOS 27 Bottom Menu Sheet (`.g.sheet`: 34dp outer glass + 2×2 quick tiles + reorderable nested action list).
  ({AppleIconData icon, Color color, String title, String? value, Color? valueColor}) _menuActionMeta(
    MenuAction action,
    BrowserTab tab,
    Color accent,
    bool deskOn,
    bool darkSiteOn,
    int runningDl,
    bool bookmarked,
  ) {
    final ctrl = widget.ctrl;
    return switch (action) {
      MenuAction.mediaHub => (
          icon: AppleIcons.playArrow,
          color: kMusicRed,
          title: 'Aurex Player',
          value: null,
          valueColor: null,
        ),
      MenuAction.downloads => (
          icon: AppleIcons.download,
          color: const Color(0xFF0A84FF),
          title: ctrl.t('Downloads'),
          value: runningDl > 0 ? '$runningDl' : null,
          valueColor: runningDl > 0 ? accent : null,
        ),
      MenuAction.bookmark => (
          icon: bookmarked ? AppleIcons.star : AppleIcons.bookmark,
          color: const Color(0xFFFF9F0A),
          title: bookmarked ? 'Bookmarked' : ctrl.t('Bookmarks'),
          value: bookmarked ? 'Saved' : null,
          valueColor: bookmarked ? accent : null,
        ),
      MenuAction.history => (
          icon: AppleIcons.history,
          color: const Color(0xFF32ADE6),
          title: ctrl.t('History'),
          value: null,
          valueColor: null,
        ),
      MenuAction.tts => (
          icon: AppleIcons.readAloud,
          color: const Color(0xFFFF6A1A),
          title: ctrl.ttsState.active ? 'Stop reading' : ctrl.t('Read aloud'),
          value: ctrl.ttsState.active ? ctrl.t('Playing') : null,
          valueColor: ctrl.ttsState.active ? accent : null,
        ),
      MenuAction.desktop => (
          icon: AppleIcons.desktopWindows,
          color: const Color(0xFF636366),
          title: ctrl.t('Desktop site'),
          value: deskOn ? ctrl.t('On') : ctrl.t('Off'),
          valueColor: deskOn ? accent : null,
        ),
      MenuAction.darkSite => (
          icon: AppleIcons.darkMode,
          color: const Color(0xFF5E5CE6),
          title: 'Dark mode',
          value: darkSiteOn ? ctrl.effectiveDarkPresetFor(tab).label : ctrl.t('Off'),
          valueColor: darkSiteOn ? accent : null,
        ),
      MenuAction.distraction => (() {
          final cnt = tab.isHome ? 0 : ctrl.distractions.countFor(hostOfUrl(tab.url), tab.incognito);
          return (
            icon: AppleIcons.visibilityOff,
            color: const Color(0xFF0A84FF),
            title: cnt > 0 ? 'Hide distractions' : 'Hide distracting items',
            value: cnt > 0 ? '$cnt' : null,
            valueColor: cnt > 0 ? accent : null,
          );
        })(),
      MenuAction.find => (
          icon: AppleIcons.findInPage,
          color: const Color(0xFF12A38F),
          title: ctrl.t('Find in page'),
          value: null,
          valueColor: null,
        ),
      MenuAction.splitScreen => (
          icon: AppleIcons.splitScreen,
          color: const Color(0xFF7D5CFF),
          title: ctrl.splitActive ? ctrl.t('Exit split screen') : 'Split view',
          value: ctrl.splitActive ? ctrl.t('On') : null,
          valueColor: ctrl.splitActive ? accent : null,
        ),
      MenuAction.extensions => (
          icon: AppleIcons.extension,
          color: const Color(0xFF5E5CE6),
          title: 'Extensions',
          value: ctrl.extensions.enabledItems.isNotEmpty ? '${ctrl.extensions.enabledItems.length}' : null,
          valueColor: ctrl.extensions.enabledItems.isNotEmpty ? accent : null,
        ),
      MenuAction.settings => (
          icon: AppleIcons.settings,
          color: const Color(0xFF8E8E93),
          title: ctrl.t('Settings'),
          value: null,
          valueColor: null,
        ),
      MenuAction.newTab => (
          icon: AppleIcons.add,
          color: const Color(0xFF0A84FF),
          title: ctrl.t('New tab'),
          value: null,
          valueColor: null,
        ),
      MenuAction.privateTab => (
          icon: AppleIcons.incognito,
          color: const Color(0xFFBF5AF2),
          title: ctrl.t('Private tab'),
          value: null,
          valueColor: null,
        ),
      MenuAction.share => (
          icon: AppleIcons.share,
          color: const Color(0xFFFF6A1A),
          title: ctrl.t('Share'),
          value: null,
          valueColor: null,
        ),
      MenuAction.reader => (
          icon: AppleIcons.book,
          color: const Color(0xFF12A38F),
          title: ctrl.t('Reader'),
          value: null,
          valueColor: null,
        ),
      MenuAction.screenshot => (
          icon: AppleIcons.screenshot,
          color: const Color(0xFF32ADE6),
          title: ctrl.t('Long screenshot'),
          value: null,
          valueColor: null,
        ),
      MenuAction.printPdf => (
          icon: AppleIcons.print,
          color: const Color(0xFF8E8E93),
          title: ctrl.t('Print / PDF'),
          value: null,
          valueColor: null,
        ),
      MenuAction.addHome => (
          icon: AppleIcons.addHome,
          color: const Color(0xFF30B050),
          title: ctrl.t('Install as app'),
          value: null,
          valueColor: null,
        ),
    };
  }

  Widget _buildFloatingMenu(BrowserTab tab, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final detectedCount = tab.detectedStreams.length + (tab.ytCapturedStreams.isNotEmpty ? 1 : 0);
    final hasMedia = !tab.isHome && (detectedCount > 0 || tab.mediaState.hasActiveMedia || SocialMediaExtractor.isSupportedVideoPage(tab.url));
    final runningDl = ctrl.downloads.items.where((d) => d.status == DlStatus.running).length;
    final bookmarked = !tab.isHome && ctrl.isBookmarked(tab.url, incognito: tab.incognito);
    final deskOn = ctrl.isDesktopFor(tab);
    final darkSiteOn = ctrl.isDarkWebFor(tab);
    final orderedActions = ctrl.menuListOrder;

    final entries = <({AppleIconData icon, Color color, String title, String? badge, Color? badgeColor, VoidCallback onTap, VoidCallback? onLongPress})>[
      if (hasMedia)
        (
          icon: AppleIcons.download,
          color: const Color(0xFF0A84FF),
          title: 'Download media',
          badge: detectedCount > 0 ? '$detectedCount' : 'Video',
          badgeColor: accent,
          onTap: () => _openMediaQuality(tab),
          onLongPress: null,
        ),
      for (final action in orderedActions)
        (() {
          final m = _menuActionMeta(action, tab, accent, deskOn, darkSiteOn, runningDl, bookmarked);
          return (
            icon: m.icon,
            color: m.color,
            title: m.title,
            badge: m.value,
            badgeColor: m.valueColor,
            onTap: () {
              if (action == MenuAction.bookmark && tab.isHome) {
                _openPanel(PanelKind.bookmarks);
              } else {
                _performMenuAction(action, tab);
              }
            },
            onLongPress: action == MenuAction.bookmark ? () => _openPanel(PanelKind.bookmarks) : null,
          );
        })(),
    ];

    return SingleChildScrollView(
      controller: _menuScrollCtrl,
      physics: const ClampingScrollPhysics(),
      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (entries.isEmpty)
            _LiquidMenuRow(
              key: ValueKey('lmenu_empty_$_menuSheenSeq'),
              index: 0,
              icon: AppleIcons.settings,
              iconBg: accent,
              label: 'Customize menu',
              badge: 'Settings',
              badgeColor: accent,
              active: false,
              onTap: () {
                AurexHaptics.tick();
                setState(() => _menuOpen = false);
                Navigator.push(context, AurexPageRoute.push(MenuCustomizerScreen(ctrl: ctrl)));
              },
            )
          else
            for (var i = 0; i < entries.length; i++)
              _LiquidMenuRow(
                key: ValueKey('lmenu_${_menuSheenSeq}_$i'),
                index: i,
                icon: entries[i].icon,
                iconBg: entries[i].color,
                label: entries[i].title,
                badge: entries[i].badge,
                badgeColor: entries[i].badgeColor,
                active: entries[i].badgeColor != null,
                onTap: entries[i].onTap,
                onLongPress: entries[i].onLongPress,
              ),
        ],
      ),
    );
  }

  Widget _buildSplitView(BrowserController ctrl, AurexPalette p, Color accent) {
    final primary = ctrl.activeTab;
    final secondary = ctrl.splitSecondaryTab!;
    final topFocused = !ctrl.splitFocusSecondary;

    Widget pane(BrowserTab t, bool isSecondary, bool focused) {
      return GestureDetector(
        behavior: HitTestBehavior.translucent,
        onTapDown: (_) => ctrl.focusSplitPane(isSecondary),
        child: Container(
          decoration: BoxDecoration(
            border: Border.all(
              color: focused ? accent : Colors.transparent,
              width: focused ? 1.8 : 0,
            ),
          ),
          child: t.isHome
              ? StartPage(
                  key: ValueKey('sp_home_${t.id}'),
                  ctrl: ctrl,
                  tab: t,
                  onFocusAddress: () {
                    ctrl.focusSplitPane(isSecondary);
                    _startEditing(t);
                  },
                  onOpenBookmarks: () => _openPanel(PanelKind.bookmarks),
                )
              : (ctrl.overlayHostedTabId == t.id)
                  ? SizedBox.shrink(key: ValueKey('sp_pip_hosted_${t.id}'))
                  : TabWebViewHost(
                      key: GlobalObjectKey(t.rendererKey),
                      ctrl: ctrl,
                      tab: t,
                      onLongPressLink: (data) => _openLinkContext(t, data),
                    ),
        ),
      );
    }

    return LayoutBuilder(
      builder: (context, box) {
        final totalH = (box.maxHeight - 36).clamp(200.0, 2000.0);
        final topH = totalH * ctrl.splitRatio;
        return Column(
          children: [
            SizedBox(height: topH, child: pane(primary, false, topFocused)),
            GestureDetector(
              onVerticalDragUpdate: (d) {
                ctrl.setSplitRatio(ctrl.splitRatio + d.delta.dy / totalH);
              },
              child: Container(
                height: 36,
                padding: const EdgeInsets.symmetric(horizontal: 14),
                decoration: BoxDecoration(
                  color: p.dark ? const Color(0xEB151824) : const Color(0xEBF2F5FB),
                  border: Border.symmetric(
                    horizontal: BorderSide(
                      color: p.dark ? Colors.white.withAlpha(24) : Colors.black.withAlpha(18),
                      width: 0.6,
                    ),
                  ),
                ),
                child: Row(
                  children: [
                    Text(
                      topFocused ? 'Top active' : 'Bottom active',
                      style: TextStyle(color: accent, fontSize: 11.5, fontWeight: FontWeight.w700),
                    ),
                    const Spacer(),
                    Container(
                      width: 36,
                      height: 4,
                      decoration: BoxDecoration(
                        color: p.textTertiary.withAlpha(140),
                        borderRadius: BorderRadius.circular(99),
                      ),
                    ),
                    const Spacer(),
                    GlassIconButton(
                      icon: AppleIcons.swapVert,
                      semanticLabel: 'Swap panes',
                      size: 30,
                      iconSize: 16,
                      filled: false,
                      onTap: () {
                        if (_editingUrl) _stopEditing();
                        ctrl.swapSplitPanes();
                      },
                    ),
                    const SizedBox(width: 4),
                    GlassIconButton(
                      icon: AppleIcons.close,
                      semanticLabel: 'Close split',
                      size: 30,
                      iconSize: 16,
                      filled: false,
                      tint: p.badText,
                      onTap: () {
                        if (_editingUrl) _stopEditing();
                        ctrl.closeSplitScreen();
                      },
                    ),
                  ],
                ),
              ),
            ),
            Expanded(child: pane(secondary, true, !topFocused)),
          ],
        );
      },
    );
  }

}

/// Exact aurex old MenuRow: unified glossy accent-blue circular icon badge (`32dp`, `17dp` white icon), active row tint highlight pill, `14sp` label, pill value badge, staggered entrance wave.
class _LiquidMenuRow extends StatelessWidget {
  final int index;
  final AppleIconData icon;
  final Color iconBg;
  final String label;
  final String? badge;
  final Color? badgeColor;
  final bool active;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;

  const _LiquidMenuRow({
    super.key,
    required this.index,
    required this.icon,
    required this.iconBg,
    required this.label,
    this.badge,
    this.badgeColor,
    this.active = false,
    required this.onTap,
    this.onLongPress,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final lit = Color.lerp(iconBg, Colors.white, 0.22)!;
    final activeCol = badgeColor ?? iconBg;

    final row = GlowPress(
      onTap: onTap,
      onLongPress: onLongPress,
      radius: 16,
      child: Container(
        decoration: active
            ? BoxDecoration(
                color: activeCol.withAlpha(p.dark ? 40 : 24),
                borderRadius: BorderRadius.circular(16),
                border: Border.all(color: activeCol.withAlpha(p.dark ? 78 : 54), width: 0.7),
              )
            : null,
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6.0),
        child: Row(
          children: [
            Container(
              width: 28,
              height: 28,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [lit, iconBg],
                ),
                border: Border.all(color: Colors.white.withAlpha(90), width: 0.6),
              ),
              alignment: Alignment.center,
              child: AppleIcon(icon, size: 15.5, color: Colors.white),
            ),
            const SizedBox(width: 9.5),
            Expanded(
              child: Text(
                label,
                style: TextStyle(
                  color: active ? (p.dark ? Colors.white : activeCol) : p.textPrimary,
                  fontSize: 13.0,
                  fontWeight: active ? FontWeight.w600 : FontWeight.w500,
                  letterSpacing: -0.15,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            if (badge != null && badge!.isNotEmpty) ...[
              const SizedBox(width: 6),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2.0),
                decoration: BoxDecoration(
                  color: active
                      ? activeCol.withAlpha(p.dark ? 72 : 40)
                      : p.textTertiary.withAlpha(p.dark ? 38 : 24),
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  badge!,
                  style: TextStyle(
                    color: active ? (p.dark ? Color.lerp(activeCol, Colors.white, 0.35)! : activeCol) : p.textSecondary,
                    fontSize: 10.0,
                    fontWeight: FontWeight.w700,
                  ),
                  maxLines: 1,
                ),
              ),
            ],
          ],
        ),
      ),
    );

    return row;
  }
}

