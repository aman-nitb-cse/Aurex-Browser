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

class TabWebViewHost extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final void Function(LinkContextData data)? onLongPressLink;
  final bool pipMode;

  const TabWebViewHost({
    super.key,
    required this.ctrl,
    required this.tab,
    this.onLongPressLink,
    this.pipMode = false,
  });

  @override
  State<TabWebViewHost> createState() => _TabWebViewHostState();
}

class _TabWebViewHostState extends State<TabWebViewHost> {
  bool _lastArmed = false;
  DateTime? _lastRendererReloadAt;
  late final Map<String, Object?> _creationParams;
  late final Set<Factory<OneSequenceGestureRecognizer>> _gestureRecognizers;

  @override
  void initState() {
    super.initState();
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final h = hostOfUrl(tab.url);
    _creationParams = {
      'initialUrl': tab.url, 'adblock': ctrl.isAdblockForHost(h), 'popupGuard': ctrl.popupGuard,
      'stripTrackers': ctrl.stripTrackers, 'adultFilter': ctrl.adultFilter, 'httpsOnly': ctrl.httpsOnly,
      'desktop': ctrl.isDesktopFor(tab), 'uaPreset': ctrl.uaPresetFor(tab), 'customUa': ctrl.customUaFor(tab),
      'darkWeb': ctrl.isDarkWebFor(tab), 'darkConfigJson': ctrl.darkConfigJsonForTab(tab), 'darkBgColor': ctrl.darkBgArgbForTab(tab), 'incognito': tab.incognito,
      'videoDetect': ctrl.videoDetect, 'pullToRefresh': ctrl.pullToRefresh, 'autoHideToolbar': ctrl.overlayToolbar && ctrl.autoHideToolbar,
      'sitePopupAllowed': ctrl.isPopupAllowedForHost(h), 'hiddenSelectors': const <String>[],
      'useAurexPlayer': ctrl.useAurexPlayer, 'backgroundPlay': ctrl.backgroundPlay, 'websiteLang': ctrl.lang.effectiveWebTag, 'textZoom': ctrl.textZoomForTab(tab),
      'gpc': ctrl.gpcEnabled, 'dnt': ctrl.dnt, 'fingerprintShield': ctrl.fingerprintShield,
      'thirdPartyCookies': ctrl.thirdPartyCookies, 'openInApps': ctrl.openInApps, 'openInWebApps': ctrl.openInWebApps,
      'dynamicBootJs': ctrl.buildDynamicBootScriptFor(tab),
      'profileName': 'Default',
    };
    _gestureRecognizers = <Factory<OneSequenceGestureRecognizer>>{
      Factory<EagerGestureRecognizer>(() => EagerGestureRecognizer()),
    };
  }

  void _onPlatformViewCreated(int viewId) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
        late final AurexWebViewController wv;
        wv = AurexWebViewController(
          viewId,
          onPageStarted: (url, canBack, canForward) {
            tab.navGen++;
            if (url.isNotEmpty) tab.url = url;
            tab.canGoBack = canBack;
            tab.canGoForward = canForward;
            tab.progress = 0.1;
            tab.blockedOnTab = 0;
            tab.pageErrorMessage = null;
            tab.pageErrorCode = 0;
            tab.detectedStreams.clear();
      tab.ytCapturedStreams.clear();
            tab.subtitleUrls.clear();
            tab.skippedSbUuids.clear();
            tab.mediaState = PageMediaState.empty;
            if (ctrl.distractionSession?.tabId == tab.id) {
              ctrl.finishDistractionMode(silent: true);
            }
            ctrl.syncSiteProfileForTab(tab);
            ctrl.prefetchSponsorBlockIfYoutube(tab);
                    ctrl.scheduleMediaPrefetch(tab);
            if (tab.id == ctrl.focusedTab.id) {
              ctrl.syncActiveTabPipState(force: true);
              ctrl.loadProgressNotifier.value = 0.1;
              ctrl.toolbarRevision.value++;
            }
          },
          onPageFinished: (url, title, canBack, canForward) {
            if (url.isNotEmpty) tab.url = url;
            if (title.isNotEmpty && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
              tab.title = title;
            }
            tab.canGoBack = canBack;
            tab.canGoForward = canForward;
            tab.progress = 1.0;
            final finGen = tab.navGen;
            final recordable = !tab.incognito && url.startsWith('http') && tab.pageErrorCode == 0 && tab.pageErrorMessage == null;
            if (recordable) {
              ctrl.recordHistory(url, tab.displayTitle);
            }
            if (url.startsWith('http') && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
              Future<void>.delayed(const Duration(milliseconds: 420), () async {
                if (!mounted || tab.navGen != finGen || tab.isHome) return;
                if (tab.id == ctrl.focusedTab.id && (ModalRoute.of(context)?.isCurrent ?? true)) {
                  await ctrl.captureTabSnapshot(tab, allowSurfaceCopy: false, maxWidth: 540);
                  if (!mounted || tab.navGen != finGen) return;
                  final s = ctrl.tabSnapshotFor(tab.id);
                  if (s != null && s.isNotEmpty) {
                    unawaited(precacheImage(TabsZoomCardPayload.imageProviderFor(s), context).catchError((_) {}));
                  }
                }
              });
            }
            if (url.startsWith('http')) {
              final dCss = ctrl.distractions.cssFor(hostOfUrl(url), tab.incognito);
              if (dCss.isNotEmpty) {
                unawaited(wv.evaluateJs(DistractionJs.applyCssJs(dCss)));
              }
              final isYtVideo = (url.contains('youtube.com/watch') || url.contains('youtube.com/shorts/') || url.contains('youtu.be/'));
              if (isYtVideo) {
                ctrl.prefetchSponsorBlockIfYoutube(tab);
                Future<void>.delayed(const Duration(milliseconds: 650), () {
                  if (!mounted || tab.navGen != finGen || tab.isHome) return;
                  ctrl.prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: true);
                });
                Future<void>.delayed(const Duration(milliseconds: 1800), () {
                  if (!mounted || tab.navGen != finGen || tab.isHome) return;
                  ctrl.prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: true);
                });
              }
            }
            if (url.startsWith('http') && ctrl.autoDismissCookies) {
              Future<void>.delayed(const Duration(milliseconds: 1400), () {
                if (!mounted || tab.navGen != finGen || tab.isHome) return;
                unawaited(wv.evaluateJs(PrivacyScripts.cookieBannerAutoDismissJs));
              });
            }
            if (tab.id == ctrl.focusedTab.id) {
              ctrl.loadProgressNotifier.value = 1.0;
              ctrl.toolbarRevision.value++;
            }
          },
          onProgress: (prog) {
            ctrl.updateTabProgress(tab, prog);
          },
          onTitleChanged: (title) {
            if (tab.title == title) return;
            if (tab.pageErrorCode != 0 || tab.pageErrorMessage != null) return;
            tab.title = title;
            if (!tab.incognito && tab.url.startsWith('http')) {
              ctrl.updateHistoryTitle(tab.url, title);
            }
            if (tab.id == ctrl.focusedTab.id) ctrl.toolbarRevision.value++;
          },
          onBlockedCount: (count, category, domain, events) {
            ctrl.recordBlockedEvent(tab, count, category, domain, events: events);
          },
          onFindMatches: (cur, tot) {
            tab.findCurrent = cur;
            tab.findTotal = tot;
            ctrl.findMatchNotifier.value = (current: cur, total: tot);
          },
          onStreamDetected: (url, kind, sizeBytes, referer, origin, ua, cookie, inlinePlaylist) {
            ctrl.onStreamDetected(
              tab,
              DetectedStream(
                url: url,
                kind: kind,
                sizeBytes: sizeBytes,
                referer: referer,
                origin: origin,
                ua: ua,
                cookie: cookie,
                inlinePlaylist: inlinePlaylist,
              ),
            );
          },
          onDownloadRequested: (url, ua, disposition, mime, size) {
            unawaited(() async {
              var cookie = '';
              try {
                cookie = await NativeBridge.getCookies(url, incognito: tab.incognito);
                if (cookie.isEmpty && tab.url.startsWith('http')) {
                  final uHost = hostOfUrl(url);
                  final tHost = hostOfUrl(tab.url);
                  if (uHost.isNotEmpty && tHost.isNotEmpty && (uHost == tHost || uHost.endsWith('.$tHost') || tHost.endsWith('.$uHost'))) {
                    cookie = await NativeBridge.getCookies(tab.url, incognito: tab.incognito);
                  }
                }
              } catch (_) {}
              if (ctrl.tryConsumeRefreshCapture(url, cookie: cookie, referer: tab.url, userAgent: ua)) {
                return;
              }
              await ctrl.downloads.startDownload(
                url: url,
                disposition: disposition,
                fallbackTitle: tab.displayTitle,
                mime: mime,
                userAgent: ua,
                referer: tab.url,
                sourcePageUrl: tab.url,
                cookie: cookie,
                estBytes: size > 0 ? size : -1,
              );
              ctrl.notify('Download started');
            }());
          },
          onNewTabRequested: (url) {
            ctrl.openNewTab(url: url, incognito: tab.incognito, openerId: tab.id, openerHost: hostOfUrl(tab.url));
          },
          onToolbarVisibility: (visible) {
            ctrl.setToolbarVisibility(visible);
          },
          onScrollIdle: () {
            if (!mounted || tab.isHome) return;
            if (tab.id == ctrl.focusedTab.id &&
                !ctrl.inInlineWebPlayer &&
                !ctrl.inPipMode &&
                (ModalRoute.of(context)?.isCurrent ?? true)) {
              ctrl.scheduleIdleSnapshot(tab);
            }
          },
          onPullRefresh: (progress, armed, triggered) {
            if (triggered) {
              AurexHaptics.success();
            } else if (armed && !_lastArmed) {
              AurexHaptics.threshold();
            }
            _lastArmed = armed;
            ctrl.updatePullRefresh(progress, armed, triggered);
          },
          onLongPressContext: (url, imageUrl, title) {
            widget.onLongPressLink?.call(LinkContextData(
              tabId: tab.id,
              url: url,
              imageUrl: imageUrl,
              title: title,
            ));
          },
          onPopupBlocked: (host, url, kind) {
            if (kind == 'adult' || host == 'Adult content blocked') {
              ctrl.showAdultBlockedScreen(tab, host, url);
              return;
            }
            final isPopup = kind == 'popup';
            final label = host.isNotEmpty
                ? (isPopup ? 'Blocked popup · $host' : 'Blocked redirect · $host')
                : (isPopup ? 'Popup blocked' : 'Redirect blocked');
            final cleanUrl = url.trim();
            if (cleanUrl.startsWith('http://') || cleanUrl.startsWith('https://')) {
              ctrl.notifyBlockedPopup(
                label,
                actionLabel: 'Open',
                onAction: () {
                  unawaited(() async {
                    final nav = ctrl.webControllers[tab.id] ?? wv;
                    if (isPopup) {
                      await nav.allowRedirectUrl(cleanUrl, openHere: false);
                      ctrl.openNewTab(url: cleanUrl, incognito: tab.incognito, openerId: tab.id, openerHost: hostOfUrl(tab.url));
                    } else {
                      await nav.allowRedirectUrl(cleanUrl, openHere: true);
                    }
                  }());
                },
              );
            } else {
              ctrl.notifyBlockedPopup(label);
            }
          },
          onSslError: (host, url, reason) {
            ctrl.showSslWarning(tab, host, url, reason);
          },
          onJsDialog: (kind, title, message, defaultValue) {
            ctrl.showJsDialog(tab, kind, title, message, defaultValue);
          },
          onSitePermissionRequest: (host, kinds) {
            ctrl.handleIncomingSitePermission(tab, host, kinds);
          },
          onMediaState: (playing, hasVideo, currentTime, duration, rate, title, userInitiated, artist, artworkUrl) {
            ctrl.onPageMediaState(
              tab,
              PageMediaState(
                playing: playing,
                hasVideo: hasVideo,
                currentTimeSec: currentTime,
                durationSec: duration,
                rate: rate,
                title: title,
                artist: artist,
                artworkUrl: artworkUrl,
                userInitiated: userInitiated,
              ),
            );
          },
          onSubtitleDetected: (url) {
            ctrl.onSubtitleDetected(tab, url);
          },
          onPageIconDetected: (url, iconUrl) {
            unawaited(FaviconEngine.instance.ingestPageIconUrl(url, iconUrl));
          },
          onShotProgress: (pages, maxPages, coverage) {
            ctrl.onShotProgress(pages, maxPages, coverage);
          },
          onShotModeChanged: (manual) {
            ctrl.onShotModeChanged(manual);
          },
          onShotDone: (res) {
            ctrl.onShotDone(res);
          },
          onRendererRecovered: (crashed) {
            final now = DateTime.now();
            if (_lastRendererReloadAt != null &&
                now.difference(_lastRendererReloadAt!) < const Duration(seconds: 8)) {
              tab.pageErrorMessage = 'Page stopped responding. Tap Retry to reload.';
              tab.progress = 1.0;
              ctrl.notifyChanged();
              return;
            }
            _lastRendererReloadAt = now;
            ctrl.recoverTabRenderer(tab, crashed: crashed);
          },
          onPageError: (url, code, desc) {
            tab.pageErrorCode = code;
            tab.pageErrorMessage = desc.isNotEmpty ? desc : 'Check your internet connection and try again.';
            tab.progress = 1.0;
            ctrl.notifyChanged();
          },
          onUrlChanged: (url, title, canBack, canForward) {
            ctrl.onSpaUrlChanged(tab, url, title, canBack, canForward);
          },
          onFullscreenPlayerRequested: (_) {
            if (ctrl.useAurexPlayer) ctrl.openInlineWebPlayer(tab);
          },
          onPipVideoState: (state, width, height, audible, durationSec) {
            ctrl.onPipVideoState(
              tab,
              state,
              width: width,
              height: height,
              audible: audible,
              durationSec: durationSec,
            );
          },
          onSponsorSkip: (data) {
            ctrl.onJsSponsorSkipped(tab, data);
          },
          onWebStoreInstallRequest: (extId, title, iconUrl) {
            if (!mounted || extId.isEmpty) return;
            showWebStoreInstallDialog(
              context: context,
              ctrl: ctrl,
              tab: tab,
              extId: extId,
              title: title,
              iconUrl: iconUrl,
            );
          },
          onWebStoreRemoveRequest: (extId, title) {
            if (!mounted || extId.isEmpty) return;
            unawaited(() async {
              final label = title.isNotEmpty ? title : 'this extension';
              final ok = await showGlassConfirmDialog(
                context,
                title: 'Remove $label?',
                message: 'This extension and its saved data will be removed from Aurex.',
                confirmLabel: 'Remove',
                cancelLabel: 'Cancel',
                destructive: true,
              );
              if (!ok) return;
              await ctrl.extensions.remove(extId);
              unawaited(wv.evaluateJs('window.__axWebStoreSetState && window.__axWebStoreSetState("$extId", "available");'));
              ctrl.notify('Removed $label');
            }());
          },
          onCrxDownloadDetected: (url, filename, mime) {
            if (!mounted || url.isEmpty) return;
            showWebStoreInstallDialog(
              context: context,
              ctrl: ctrl,
              tab: tab,
              title: filename,
              crxUrl: url,
            );
          },
          onDistractionSelect: (canExpand, canShrink) {
            ctrl.onDistractionElementSelected(tab, canExpand, canShrink);
          },
          onDistractionClear: () {
            ctrl.onDistractionSelectionCleared(tab);
          },
          onDistractionHide: (selector, label, isModal) {
            ctrl.onDistractionElementHidden(tab, selector, label, isModal);
          },
        );
    ctrl.attachWebController(tab, wv);
    if (tab.id == ctrl.focusedTab.id) {
      unawaited(wv.setActive());
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!kIsWeb && Platform.isMacOS) {
      return RepaintBoundary(
        child: AppKitView(
          viewType: 'com.aurex.browser/webview',
          creationParams: _creationParams,
          creationParamsCodec: const StandardMessageCodec(),
          gestureRecognizers: _gestureRecognizers,
          onPlatformViewCreated: _onPlatformViewCreated,
        ),
      );
    }
    return RepaintBoundary(
      child: PlatformViewLink(
        viewType: 'com.aurex.browser/webview',
        surfaceFactory: (context, controller) {
          final isPipHosted = widget.pipMode ||
              widget.ctrl.overlayHostedTabId == widget.tab.id;
          return AndroidViewSurface(
            controller: controller as AndroidViewController,
            gestureRecognizers: isPipHosted
                ? const <Factory<OneSequenceGestureRecognizer>>{}
                : _gestureRecognizers,
            hitTestBehavior: isPipHosted
                ? PlatformViewHitTestBehavior.transparent
                : PlatformViewHitTestBehavior.opaque,
          );
        },
        onCreatePlatformView: (params) {
          final dir = Directionality.maybeOf(context) ?? TextDirection.ltr;
          final perf = AurexPerfTier.instance;
          final AndroidViewController controller;
          if (perf.useHcppForWebView) {
            controller = PlatformViewsService.initHybridAndroidView(
              id: params.id,
              viewType: 'com.aurex.browser/webview',
              layoutDirection: dir,
              creationParams: _creationParams,
              creationParamsCodec: const StandardMessageCodec(),
              onFocus: () => params.onFocusChanged(true),
            );
          } else if (perf.sdkInt >= 29) {
            controller = PlatformViewsService.initSurfaceAndroidView(
              id: params.id,
              viewType: 'com.aurex.browser/webview',
              layoutDirection: dir,
              creationParams: _creationParams,
              creationParamsCodec: const StandardMessageCodec(),
              onFocus: () => params.onFocusChanged(true),
            );
          } else {
            controller = PlatformViewsService.initExpensiveAndroidView(
              id: params.id,
              viewType: 'com.aurex.browser/webview',
              layoutDirection: dir,
              creationParams: _creationParams,
              creationParamsCodec: const StandardMessageCodec(),
              onFocus: () => params.onFocusChanged(true),
            );
          }
          controller
            ..addOnPlatformViewCreatedListener(params.onPlatformViewCreated)
            ..addOnPlatformViewCreatedListener(_onPlatformViewCreated)
            ..create();
          return controller;
        },
      ),
    );
  }
}

/// Arena-immune bottom toolbar swipe surface.
/// Uses a raw `Listener` to drive `_TabSwipeBridge` reliably regardless of child button
/// gesture recognizers, paired with a lightweight `_ToolbarDragClaimRecognizer` that
/// claims the arena past 9dp solely to suppress accidental child taps after a swipe.
class _ToolbarSwipeSurface extends StatefulWidget {
  const _ToolbarSwipeSurface({
    required this.enabled,
    required this.bridge,
    required this.child,
  });

  final bool enabled;
  final _TabSwipeBridge bridge;
  final Widget child;

  @override
  State<_ToolbarSwipeSurface> createState() => _ToolbarSwipeSurfaceState();
}

class _ToolbarSwipeSurfaceState extends State<_ToolbarSwipeSurface> {
  static const double _slop = 9.0;

  int? _activePointer;
  Offset _downPos = Offset.zero;
  Offset _lastPos = Offset.zero;
  bool _dragging = false;
  VelocityTracker? _velocityTracker;

  @override
  void didUpdateWidget(covariant _ToolbarSwipeSurface oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.enabled && _activePointer != null) {
      final wasDragging = _dragging;
      _reset();
      if (wasDragging) widget.bridge.handlePanCancel();
    }
  }

  void _reset() {
    _activePointer = null;
    _dragging = false;
    _velocityTracker = null;
  }

  void _onPointerDown(PointerDownEvent event) {
    if (!widget.enabled) return;
    if (_activePointer != null) {
      // Reset any stale pointer state if a prior gesture ended without up/cancel.
      if (_dragging) widget.bridge.handlePanCancel();
      _reset();
    }
    _activePointer = event.pointer;
    _downPos = event.position;
    _lastPos = event.position;
    _dragging = false;
    _velocityTracker = VelocityTracker.withKind(event.kind)
      ..addPosition(event.timeStamp, event.position);
  }

  void _onPointerMove(PointerMoveEvent event) {
    if (!widget.enabled || event.pointer != _activePointer) return;
    _velocityTracker?.addPosition(event.timeStamp, event.position);
    final total = event.position - _downPos;
    final delta = event.position - _lastPos;
    _lastPos = event.position;
    if (!_dragging) {
      if (total.distance >= _slop) {
        _dragging = true;
        widget.bridge.suppressVerticalTray = widget.bridge.isTabCounterPointer(event.pointer);
        widget.bridge.handlePanStart(DragStartDetails(
          sourceTimeStamp: event.timeStamp,
          globalPosition: _downPos,
          localPosition: event.localPosition - total,
        ));
        widget.bridge.handlePanUpdate(DragUpdateDetails(
          sourceTimeStamp: event.timeStamp,
          delta: total,
          globalPosition: event.position,
          localPosition: event.localPosition,
        ));
      }
    } else {
      widget.bridge.handlePanUpdate(DragUpdateDetails(
        sourceTimeStamp: event.timeStamp,
        delta: delta,
        globalPosition: event.position,
        localPosition: event.localPosition,
      ));
    }
  }

  void _onPointerUp(PointerUpEvent event) {
    if (event.pointer != _activePointer) {
      widget.bridge.clearTabCounterPointer(event.pointer);
      return;
    }
    final wasDragging = _dragging;
    final vel = _velocityTracker?.getVelocity() ?? Velocity.zero;
    _reset();
    if (wasDragging) {
      widget.bridge.handlePanEnd(DragEndDetails(velocity: vel));
    }
    widget.bridge.clearTabCounterPointer(event.pointer);
  }

  void _onPointerCancel(PointerCancelEvent event) {
    if (event.pointer != _activePointer) {
      widget.bridge.clearTabCounterPointer(event.pointer);
      return;
    }
    final wasDragging = _dragging;
    _reset();
    if (wasDragging) {
      widget.bridge.handlePanCancel();
    }
    widget.bridge.clearTabCounterPointer(event.pointer);
  }

  @override
  Widget build(BuildContext context) {
    return Listener(
      behavior: HitTestBehavior.opaque,
      onPointerDown: _onPointerDown,
      onPointerMove: _onPointerMove,
      onPointerUp: _onPointerUp,
      onPointerCancel: _onPointerCancel,
      child: RawGestureDetector(
        behavior: HitTestBehavior.opaque,
        gestures: widget.enabled
            ? <Type, GestureRecognizerFactory>{
                _ToolbarDragClaimRecognizer:
                    GestureRecognizerFactoryWithHandlers<_ToolbarDragClaimRecognizer>(
                  () => _ToolbarDragClaimRecognizer(bridge: widget.bridge),
                  (_ToolbarDragClaimRecognizer instance) {
                    instance.bridge = widget.bridge;
                  },
                ),
              }
            : const <Type, GestureRecognizerFactory>{},
        child: widget.child,
      ),
    );
  }
}

/// Lightweight arena claimer: once pointer travel crosses 9dp, accepts the gesture
/// so child toolbar buttons cancel their tap/long-press instead of firing on release.
class _ToolbarDragClaimRecognizer extends OneSequenceGestureRecognizer {
  _ToolbarDragClaimRecognizer({this.bridge});

  static const double _slop = 16.0;

  _TabSwipeBridge? bridge;
  int? _activePointer;
  Offset _downPos = Offset.zero;
  bool _accepted = false;

  @override
  void addAllowedPointer(PointerDownEvent event) {
    if (_activePointer != null) return;
    _activePointer = event.pointer;
    _downPos = event.position;
    _accepted = false;
    super.addAllowedPointer(event);
  }

  @override
  void handleEvent(PointerEvent event) {
    if (event.pointer != _activePointer) return;
    if (event is PointerMoveEvent) {
      final delta = event.position - _downPos;
      if (!_accepted && bridge != null && bridge!.isTabCounterPointer(event.pointer) && delta.distance >= 8.0 && delta.dy.abs() >= delta.dx.abs()) {
        _clear(event.pointer);
        resolve(GestureDisposition.rejected);
        return;
      }
      if (!_accepted && delta.distance >= _slop) {
        _accepted = true;
        resolve(GestureDisposition.accepted);
      }
    } else if (event is PointerUpEvent || event is PointerCancelEvent) {
      final wasAccepted = _accepted;
      _clear(event.pointer);
      if (!wasAccepted) {
        resolve(GestureDisposition.rejected);
      }
    }
  }

  void _clear(int pointer) {
    stopTrackingPointer(pointer);
    _activePointer = null;
    _accepted = false;
  }

  @override
  void acceptGesture(int pointer) {}

  @override
  void rejectGesture(int pointer) {
    if (pointer != _activePointer) return;
    _clear(pointer);
  }

  @override
  void didStopTrackingLastPointer(int pointer) {
    _activePointer = null;
    _accepted = false;
  }

  @override
  String get debugDescription => 'toolbarDragClaim';
}

/// Bridges whole-toolbar pan gestures with the address pill and the live webpage viewport.
class _TabSwipeBridge {
  final ValueNotifier<double> dragPx = ValueNotifier<double>(0.0);
  final ValueNotifier<double> verticalDragPx = ValueNotifier<double>(0.0);
  final ValueNotifier<bool> armed = ValueNotifier<bool>(false);
  final ValueNotifier<({int seq, int dir})> commitEvent =
      ValueNotifier<({int seq, int dir})>((seq: 0, dir: 0));
  double travelWidth = 230.0;
  int _seq = 0;
  bool suppressVerticalTray = false;
  int? _tabCounterPointer;

  void markTabCounterPointerDown(int pointer) {
    _tabCounterPointer = pointer;
  }

  bool isTabCounterPointer(int pointer) => _tabCounterPointer == pointer;

  void clearTabCounterPointer(int pointer) {
    if (_tabCounterPointer == pointer) {
      _tabCounterPointer = null;
      suppressVerticalTray = false;
    }
  }

  Object? _owner;
  void Function(DragStartDetails)? _onPanStart;
  void Function(DragUpdateDetails)? _onPanUpdate;
  void Function(DragEndDetails)? _onPanEnd;
  VoidCallback? _onPanCancel;

  void attach({
    required Object owner,
    required void Function(DragStartDetails) onPanStart,
    required void Function(DragUpdateDetails) onPanUpdate,
    required void Function(DragEndDetails) onPanEnd,
    required VoidCallback onPanCancel,
  }) {
    _owner = owner;
    _onPanStart = onPanStart;
    _onPanUpdate = onPanUpdate;
    _onPanEnd = onPanEnd;
    _onPanCancel = onPanCancel;
  }

  void detach(Object owner) {
    if (_owner != owner) return;
    _owner = null;
    _onPanStart = null;
    _onPanUpdate = null;
    _onPanEnd = null;
    _onPanCancel = null;
  }

  void handlePanStart(DragStartDetails d) => _onPanStart?.call(d);
  void handlePanUpdate(DragUpdateDetails d) => _onPanUpdate?.call(d);
  void handlePanEnd(DragEndDetails d) => _onPanEnd?.call(d);
  void handlePanCancel() => _onPanCancel?.call();

  void notifyCommit(int dir) {
    commitEvent.value = (seq: ++_seq, dir: dir);
  }

  void dispose() {
    _owner = null;
    _onPanStart = null;
    _onPanUpdate = null;
    _onPanEnd = null;
    _onPanCancel = null;
    dragPx.dispose();
    verticalDragPx.dispose();
    armed.dispose();
    commitEvent.dispose();
  }
}

/// 1:1 finger-tracking Safari-style live horizontal tab carousel viewport.
/// Keeps every TabWebViewHost mounted with its GlobalObjectKey(t) so ZERO WebViews
/// are ever recreated or reparented, while sliding the current tab and incoming
/// neighbor side-by-side across a crisp 14px gap in perfect lockstep with the URL pill.
class _TabSwipeCarouselViewport extends StatelessWidget {
  final BrowserController ctrl;
  final _TabSwipeBridge bridge;
  final AurexPalette palette;
  final Color accent;
  final BrowserTab activeTab;
  final void Function(BrowserTab tab) onFocusAddress;
  final VoidCallback onOpenBookmarks;
  final void Function(BrowserTab tab, LinkContextData data) onLongPressLink;

  const _TabSwipeCarouselViewport({
    required this.ctrl,
    required this.bridge,
    required this.palette,
    required this.accent,
    required this.activeTab,
    required this.onFocusAddress,
    required this.onOpenBookmarks,
    required this.onLongPressLink,
  });

  static const double _pageGap = 14.0;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final viewportW = constraints.maxWidth > 0
            ? constraints.maxWidth
            : MediaQuery.sizeOf(context).width;
        final stride = viewportW + _pageGap;
        final gapBg = palette.dark ? const Color(0xFF0A0C12) : const Color(0xFFE9ECF2);
        return ValueListenableBuilder<double>(
            valueListenable: bridge.dragPx,
            builder: (context, dx, _) {
              final isSwiping = dx.abs() > 0.35;
              final travel = math.max(80.0, bridge.travelWidth);
              final dragFrac = isSwiping ? (dx / travel).clamp(-1.08, 1.08) : 0.0;
              final neighborDir = dragFrac >= 0 ? -1 : 1;
              final neighbor = isSwiping ? ctrl.adjacentModeTab(neighborDir) : null;
              final curTx = dragFrac * stride;
              final neighborTx = curTx + (neighborDir == -1 ? -stride : stride);

              final double? gapLeft = (isSwiping && neighbor != null)
                  ? (neighborDir == -1 ? (curTx - _pageGap) : (curTx + viewportW))
                  : null;

              return Stack(
              fit: StackFit.expand,
              clipBehavior: Clip.hardEdge,
              children: [
                ...ctrl.tabs.map((t) {
                  final isCurrent = t.id == activeTab.id;
                  final isNeighbor = neighbor != null && t.id == neighbor.id;
                  final visible = isCurrent || isNeighbor;

                  Widget pageChild;
                  if (t.isHome) {
                    if (!visible) {
                      pageChild = SizedBox.shrink(key: ValueKey('home_idle_${t.id}'));
                    } else {
                      pageChild = StartPage(
                        key: ValueKey('home_${t.id}'),
                        ctrl: ctrl,
                        tab: t,
                        onFocusAddress: () => onFocusAddress(t),
                        onOpenBookmarks: onOpenBookmarks,
                      );
                    }
                  } else if (t.isSleeping) {
                    pageChild = SizedBox.shrink(key: ValueKey('sleep_${t.id}'));
                  } else if (ctrl.overlayHostedTabId == t.id) {
                    pageChild = isNeighbor
                        ? ColoredBox(
                            key: ValueKey('pip_peek_${t.id}'),
                            color: gapBg,
                            child: Center(
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  FaviconAvatar(
                                    url: t.url,
                                    fallbackLetter: t.displayTitle.isNotEmpty
                                        ? t.displayTitle[0].toUpperCase()
                                        : 'A',
                                    fallbackColor: accent,
                                    size: 46,
                                  ),
                                  const SizedBox(height: 12),
                                  Padding(
                                    padding: const EdgeInsets.symmetric(horizontal: 28),
                                    child: Text(
                                      t.displayTitle,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        color: palette.textPrimary,
                                        fontSize: 15,
                                        fontWeight: FontWeight.w600,
                                        decoration: TextDecoration.none,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          )
                        : SizedBox.shrink(key: ValueKey('pip_hosted_${t.id}'));
                  } else {
                    pageChild = TabWebViewHost(
                      key: GlobalObjectKey(t.rendererKey),
                      ctrl: ctrl,
                      tab: t,
                      onLongPressLink: (data) => onLongPressLink(t, data),
                    );
                  }

                  final double tx = (visible && isSwiping)
                      ? (isCurrent ? curTx : neighborTx)
                      : 0.0;

                  // Keep wrapper topology constant so TabWebViewHost (PlatformView) is never reparented
                  // when drag starts or settles back to 0.
                  return Offstage(
                    key: ValueKey('tab_slot_${t.id}'),
                    offstage: !visible,
                    child: RepaintBoundary(
                      child: IgnorePointer(
                        ignoring: isNeighbor,
                        child: Transform.translate(
                          offset: Offset(tx, 0.0),
                          child: pageChild,
                        ),
                      ),
                    ),
                  );
                }),
                if (gapLeft != null)
                  Positioned(
                    left: gapLeft,
                    top: 0,
                    bottom: 0,
                    width: _pageGap,
                    child: IgnorePointer(child: ColoredBox(color: gapBg)),
                  ),
              ],
              );
            },
          );
      },
    );
  }
}

enum _ToolbarPanAxis { undecided, horizontal, vertical }

/// Two-pill horizontal swipe address bar with right-thumb ergonomic asymmetry,
/// arc-aware axis locking, true 1:1 tracking, EWMA velocity smoothing, and 0ms switch.
class _SwipeableAddressPill extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final AurexPalette palette;
  final Color accent;
  final bool editingUrl;
  final TextEditingController urlCtrl;
  final FocusNode urlFocus;
  final _TabSwipeBridge swipeBridge;
  final VoidCallback onStartEditing;
  final VoidCallback onStopEditing;
  final ValueChanged<String> onUpdateSuggestions;
  final VoidCallback onSubmitUrl;
  final VoidCallback onOpenSiteInfo;
  final void Function({double fromSwipeFrac}) onOpenFullTabs;

  const _SwipeableAddressPill({
    required this.ctrl,
    required this.tab,
    required this.palette,
    required this.accent,
    required this.editingUrl,
    required this.urlCtrl,
    required this.urlFocus,
    required this.swipeBridge,
    required this.onStartEditing,
    required this.onStopEditing,
    required this.onUpdateSuggestions,
    required this.onSubmitUrl,
    required this.onOpenSiteInfo,
    required this.onOpenFullTabs,
  });

  @override
  State<_SwipeableAddressPill> createState() => _SwipeableAddressPillState();
}

class _SwipeableAddressPillState extends State<_SwipeableAddressPill>
    with TickerProviderStateMixin {
  late final AnimationController _dragCtrl;
  late final AnimationController _vDragCtrl;
  Timer? _vResetTimer;
  double _pillWidth = 220.0;
  _ToolbarPanAxis _panAxis = _ToolbarPanAxis.undecided;
  double _rawDx = 0.0;
  double _rawDy = 0.0;
  double _smoothVx = 0.0;
  int _lastUpdateUs = 0;
  bool _crossedThreshold = false;
  bool _isSettlingCommit = false;

  static const double _cardGap = 10.0;
  static const _settleSpring = SpringDescription(mass: 1.0, stiffness: 360.0, damping: 34.0);
  static const _cancelSpring = SpringDescription(mass: 1.0, stiffness: 400.0, damping: 34.0);

  @override
  void initState() {
    super.initState();
    _dragCtrl = AnimationController.unbounded(vsync: this, value: 0.0)
      ..addListener(_syncBridgeDrag);
    _vDragCtrl = AnimationController.unbounded(vsync: this, value: 0.0)
      ..addListener(_syncBridgeVerticalDrag);
    _attachBridge();
  }

  void _syncBridgeVerticalDrag() {
    widget.swipeBridge.verticalDragPx.value = _vDragCtrl.value;
  }

  void _attachBridge() {
    widget.swipeBridge.attach(
      owner: this,
      onPanStart: _handlePanStart,
      onPanUpdate: _handlePanUpdate,
      onPanEnd: _handlePanEnd,
      onPanCancel: _handlePanCancel,
    );
  }

  void _syncBridgeDrag() {
    widget.swipeBridge.dragPx.value = _dragCtrl.value;
  }

  @override
  void didUpdateWidget(covariant _SwipeableAddressPill oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.swipeBridge != widget.swipeBridge) {
      oldWidget.swipeBridge.detach(this);
      _attachBridge();
    }
    if (widget.editingUrl && !oldWidget.editingUrl) {
      _dragCtrl.stop();
      _isSettlingCommit = false;
      _dragCtrl.value = 0.0;
      widget.swipeBridge.dragPx.value = 0.0;
      widget.swipeBridge.armed.value = false;
    }
  }

  @override
  void dispose() {
    _vResetTimer?.cancel();
    widget.swipeBridge.detach(this);
    _dragCtrl.removeListener(_syncBridgeDrag);
    _dragCtrl.dispose();
    _vDragCtrl.removeListener(_syncBridgeVerticalDrag);
    _vDragCtrl.dispose();
    super.dispose();
  }

  double get _travel => math.max(80.0, _pillWidth) + _cardGap;

  double _rubberBand(double offset, double limit) {
    final abs = offset.abs();
    if (abs == 0.0 || limit <= 0.0) return 0.0;
    final damped = (abs * limit) / (abs + limit);
    return offset < 0 ? -damped : damped;
  }

  void _handlePanStart(DragStartDetails d) {
    if (widget.editingUrl) return;
    _vResetTimer?.cancel();
    _dragCtrl.stop();
    _vDragCtrl.stop();
    if (_isSettlingCommit || _dragCtrl.value != 0.0) {
      _isSettlingCommit = false;
      _dragCtrl.value = 0.0;
      widget.swipeBridge.dragPx.value = 0.0;
    }
    if (_vDragCtrl.value != 0.0) {
      _vDragCtrl.value = 0.0;
      widget.swipeBridge.verticalDragPx.value = 0.0;
    }
    _panAxis = _ToolbarPanAxis.undecided;
    _rawDx = 0.0;
    _rawDy = 0.0;
    _smoothVx = 0.0;
    _lastUpdateUs = d.sourceTimeStamp?.inMicroseconds ?? 0;
    _crossedThreshold = false;
    widget.swipeBridge.armed.value = false;
  }

  void _handlePanUpdate(DragUpdateDetails d) {
    if (widget.editingUrl) return;
    _rawDx += d.delta.dx;
    _rawDy += d.delta.dy;

    final nowUs = d.sourceTimeStamp?.inMicroseconds ?? DateTime.now().microsecondsSinceEpoch;
    if (_lastUpdateUs > 0 && nowUs > _lastUpdateUs) {
      final dtSec = (nowUs - _lastUpdateUs) / 1000000.0;
      if (dtSec > 0.001 && dtSec < 0.12) {
        final instVx = d.delta.dx / dtSec;
        _smoothVx = _smoothVx == 0.0 ? instVx : (_smoothVx * 0.45 + instVx * 0.55);
      }
    }
    _lastUpdateUs = nowUs;

    if (_panAxis == _ToolbarPanAxis.undecided) {
      final absX = _rawDx.abs();
      final absY = _rawDy.abs();
      // Right-thumb arc-aware lock: tolerates up to ~57° diagonal swipe before rejecting horizontal.
      if (widget.ctrl.swipeLinkTabSwitch && absX >= 7.0 && absX >= absY * 0.65) {
        _panAxis = _ToolbarPanAxis.horizontal;
      } else if (!widget.swipeBridge.suppressVerticalTray && absY >= 10.0 && absY > absX * 1.25) {
        final validTrayDir = (!widget.ctrl.barTop && _rawDy < 0) || (widget.ctrl.barTop && _rawDy > 0);
        if (validTrayDir) {
          _panAxis = _ToolbarPanAxis.vertical;
        }
      }
    }

    if (_panAxis == _ToolbarPanAxis.vertical) {
      final validDir = (!widget.ctrl.barTop && _rawDy < 0) || (widget.ctrl.barTop && _rawDy > 0);
      final clampedY = validDir ? _rubberBand(_rawDy, 145.0) : 0.0;
      _vDragCtrl.value = clampedY;
      widget.swipeBridge.verticalDragPx.value = clampedY;
      if (validDir && !_crossedThreshold && _rawDy.abs() >= 28.0) {
        _crossedThreshold = true;
        AurexHaptics.threshold();
      } else if (_crossedThreshold && _rawDy.abs() < 20.0) {
        _crossedThreshold = false;
      }
      return;
    }

    if (_panAxis != _ToolbarPanAxis.horizontal) return;

    final travel = _travel;
    widget.swipeBridge.travelWidth = travel;
    final switchDir = _rawDx >= 0 ? -1 : 1;
    final hasNeighbor = widget.ctrl.adjacentModeTab(switchDir) != null;

    // Right-thumb asymmetric arming threshold:
    // Rightward retraction (prev tab) is naturally shorter than leftward extension (next tab).
    final thresh = _rawDx >= 0
        ? math.min(travel * 0.14, 20.0)
        : math.min(travel * 0.19, 28.0);

    if (hasNeighbor && !_crossedThreshold && _rawDx.abs() >= thresh) {
      _crossedThreshold = true;
      widget.swipeBridge.armed.value = true;
      AurexHaptics.threshold();
    } else if (_crossedThreshold && _rawDx.abs() < thresh * 0.72) {
      _crossedThreshold = false;
      widget.swipeBridge.armed.value = false;
    }

    // True 1:1 tracking up to 85% of pill width, then gentle rubber-band (no erratic mid-drag wrap).
    final double vis;
    if (hasNeighbor) {
      final maxLinear = travel * 0.85;
      if (_rawDx.abs() <= maxLinear) {
        vis = _rawDx;
      } else {
        final sign = _rawDx > 0 ? 1.0 : -1.0;
        vis = sign * (maxLinear + _rubberBand(_rawDx.abs() - maxLinear, travel * 0.22));
      }
    } else {
      vis = _rubberBand(_rawDx, 34.0);
    }

    _dragCtrl.value = vis;
  }

  void _handlePanEnd(DragEndDetails d) {
    if (widget.editingUrl) return;
    final releaseVx = d.velocity.pixelsPerSecond.dx;
    final releaseVy = d.velocity.pixelsPerSecond.dy;

    if (_panAxis == _ToolbarPanAxis.vertical) {
      _crossedThreshold = false;
      final openUp = !widget.ctrl.barTop && (_rawDy < -24 || releaseVy < -240);
      final openDown = widget.ctrl.barTop && (_rawDy > 24 || releaseVy > 240);
      _panAxis = _ToolbarPanAxis.undecided;
      if (openUp || openDown) {
        _vResetTimer?.cancel();
        _vDragCtrl.value = 0.0;
        widget.swipeBridge.verticalDragPx.value = 0.0;
        widget.onOpenFullTabs(fromSwipeFrac: 0.0);
      } else {
        final sim = SpringSimulation(
          _cancelSpring,
          _vDragCtrl.value,
          0.0,
          (releaseVy * 0.35).clamp(-1000.0, 1000.0),
        );
        _vDragCtrl.animateWith(sim);
      }
      return;
    }

    // Catch ultra-short, fast vertical or horizontal flicks that released right at the axis-lock boundary.
    if (_panAxis == _ToolbarPanAxis.undecided) {
      final fastVerticalUp = !widget.swipeBridge.suppressVerticalTray &&
          !widget.ctrl.barTop &&
          _rawDy <= -10.0 &&
          releaseVy <= -240.0 &&
          _rawDy.abs() >= _rawDx.abs();
      final fastVerticalDown = !widget.swipeBridge.suppressVerticalTray &&
          widget.ctrl.barTop &&
          _rawDy >= 10.0 &&
          releaseVy >= 240.0 &&
          _rawDy.abs() >= _rawDx.abs();
      if (fastVerticalUp || fastVerticalDown) {
        _panAxis = _ToolbarPanAxis.undecided;
        widget.onOpenFullTabs(fromSwipeFrac: 0.0);
        return;
      }
      if (widget.ctrl.swipeLinkTabSwitch &&
          _rawDx.abs() >= 6.0 &&
          _rawDx.abs() >= _rawDy.abs() * 0.75 &&
          releaseVx.abs() >= 240.0) {
        _panAxis = _ToolbarPanAxis.horizontal;
      } else {
        _panAxis = _ToolbarPanAxis.undecided;
        return;
      }
    }

    final travel = _travel;
    widget.swipeBridge.travelWidth = travel;

    // Deliberate reversal check: only cancel when the user hasn't already dragged
    // past 35% of the pill travel and flicks back in the opposite direction.
    final reversed = _rawDx.abs() < travel * 0.35 &&
        ((_rawDx > 0 && releaseVx < -150.0) || (_rawDx < 0 && releaseVx > 150.0));

    // Fuse EWMA drag velocity with release velocity so thumb lift-off deceleration never drops quick flicks.
    double effectiveVx = releaseVx;
    if (!reversed) {
      if (_rawDx >= 0) {
        effectiveVx = math.max(releaseVx, _smoothVx);
      } else {
        effectiveVx = math.min(releaseVx, _smoothVx);
      }
    }

    int? switchDir;
    if (!reversed) {
      if (_rawDx > 0) {
        // Right swipe -> previous tab (-1): shorter distance & lower velocity for right-thumb retraction.
        final rightDist = _rawDx >= math.min(travel * 0.14, 20.0);
        final rightFlick = _rawDx >= 8.0 && effectiveVx >= 110.0;
        if (rightDist || rightFlick) switchDir = -1;
      } else if (_rawDx < 0) {
        // Left swipe -> next tab (+1): slightly firmer to avoid accidental triggers during leftward reach.
        final leftDist = -_rawDx >= math.min(travel * 0.19, 28.0);
        final leftFlick = -_rawDx >= 10.0 && effectiveVx <= -155.0;
        if (leftDist || leftFlick) switchDir = 1;
      }
    }

    final canSwitch = switchDir != null && widget.ctrl.adjacentModeTab(switchDir) != null;
    widget.swipeBridge.armed.value = false;
    _panAxis = _ToolbarPanAxis.undecided;

    if (canSwitch) {
      final curVis = _dragCtrl.value;
      AurexHaptics.pageSnap();
      widget.ctrl.switchAdjacentModeTab(switchDir);
      widget.swipeBridge.notifyCommit(switchDir);

      if (MediaQuery.disableAnimationsOf(context)) {
        _isSettlingCommit = false;
        _dragCtrl.value = 0.0;
        widget.swipeBridge.dragPx.value = 0.0;
        return;
      }

      // 0ms immediate tab switch: seamlessly continue BOTH the pill and the live page carousel
      // on one critically-damped spring from the exact release offset into 0.0.
      _isSettlingCommit = true;
      final startOffset = curVis + (switchDir == -1 ? -travel : travel);
      _dragCtrl.value = startOffset;
      widget.swipeBridge.dragPx.value = startOffset;
      final settleVel = (effectiveVx * 0.55).clamp(-1600.0, 1600.0);
      final sim = SpringSimulation(_settleSpring, startOffset, 0.0, settleVel);
      _dragCtrl.animateWith(sim).whenComplete(() {
        if (!mounted) return;
        _isSettlingCommit = false;
        if (_dragCtrl.value.abs() < 0.5) {
          _dragCtrl.value = 0.0;
          widget.swipeBridge.dragPx.value = 0.0;
        }
      });
    } else {
      _isSettlingCommit = false;
      if (MediaQuery.disableAnimationsOf(context)) {
        _dragCtrl.value = 0.0;
        widget.swipeBridge.dragPx.value = 0.0;
        return;
      }
      final sim = SpringSimulation(_cancelSpring, _dragCtrl.value, 0.0, (releaseVx * 0.4).clamp(-1100.0, 1100.0));
      _dragCtrl.animateWith(sim);
    }
  }

  void _handlePanCancel() {
    widget.swipeBridge.armed.value = false;
    _vResetTimer?.cancel();
    _crossedThreshold = false;
    _panAxis = _ToolbarPanAxis.undecided;
    _isSettlingCommit = false;
    if (_vDragCtrl.value != 0.0) {
      final sim = SpringSimulation(_cancelSpring, _vDragCtrl.value, 0.0, 0.0);
      _vDragCtrl.animateWith(sim);
    } else {
      widget.swipeBridge.verticalDragPx.value = 0.0;
    }
    if (_dragCtrl.value != 0.0) {
      final sim = SpringSimulation(_cancelSpring, _dragCtrl.value, 0.0, 0.0);
      _dragCtrl.animateWith(sim);
    } else {
      widget.swipeBridge.dragPx.value = 0.0;
    }
  }

  Widget _buildPillCard(BrowserTab t, {required bool isCurrent, required double addrHeight}) {
    final ctrl = widget.ctrl;
    final p = widget.palette;
    final accent = t.incognito ? const Color(0xFFBF5AF2) : widget.accent;
    final loading = !t.isHome && t.progress < 0.99;
    final host = hostOfUrl(t.url);
    final isInternal = t.url.startsWith('https://aurex-ext.local/') ||
        t.url.startsWith('file://') ||
        t.url.startsWith('about:') ||
        t.url.startsWith('data:');
    final security = isInternal
        ? _SiteSecurityLevel.internal
        : (t.url.startsWith('https://') ? _SiteSecurityLevel.secure : _SiteSecurityLevel.insecure);
    final isEditing = isCurrent && widget.editingUrl;

    return Container(
      height: addrHeight,
      decoration: aurexInnerAddressDecoration(
        p,
        incognito: t.incognito,
        focused: isEditing,
        accent: accent,
      ),
      clipBehavior: Clip.antiAlias,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (isCurrent)
            AnimatedBuilder(
              animation: ctrl.downloads,
              builder: (_, __) {
                final active = ctrl.downloads.items.where((d) => d.status == DlStatus.running).toList();
                if (active.isEmpty) return const SizedBox.shrink();
                final avg = (active.fold<double>(0, (s, d) => s + d.progress.clamp(0.0, 1.0)) / active.length).clamp(0.02, 1.0);
                return TweenAnimationBuilder<double>(
                  tween: Tween<double>(end: avg),
                  duration: const Duration(milliseconds: 220),
                  curve: AurexMotion.easeApple,
                  builder: (_, val, __) => FractionallySizedBox(
                    alignment: Alignment.centerLeft,
                    widthFactor: val.clamp(0.02, 1.0),
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          stops: const [0.0, 0.85, 1.0],
                          colors: [
                            accent.withValues(alpha: p.dark ? 0.24 : 0.16),
                            accent.withValues(alpha: p.dark ? 0.36 : 0.26),
                            accent.withValues(alpha: p.dark ? 0.50 : 0.36),
                          ],
                        ),
                        border: Border(
                          right: BorderSide(
                            color: accent.withValues(alpha: p.dark ? 0.72 : 0.58),
                            width: 2.0,
                          ),
                        ),
                      ),
                    ),
                  ),
                );
              },
            ),
          if (t.isHome && !isEditing)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 13),
              child: Row(
                children: [
                  AppleIcon(AppleIcons.search, size: 16, color: p.textSecondary),
                  const SizedBox(width: 9),
                  Expanded(
                    child: Text(
                      ctrl.t('Search or enter website'),
                      style: TextStyle(
                        color: p.textSecondary,
                        fontSize: 14.5,
                        fontWeight: FontWeight.w500,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ],
              ),
            )
          else
            Padding(
              padding: EdgeInsets.only(left: isEditing ? 14 : 6, right: 4),
              child: Row(
                children: [
                  if (!isEditing && !t.isHome) ...[
                    Semantics(
                      label: 'Site info and security',
                      button: true,
                      child: GlowPress(
                        radius: 10,
                        haptic: false,
                        onTap: isCurrent
                            ? () {
                                AurexHaptics.tick();
                                widget.onOpenSiteInfo();
                              }
                            : null,
                        child: SizedBox(
                          width: 32,
                          height: 32,
                          child: Center(child: SiteBadge(host: host, size: 19, letter: '')),
                        ),
                      ),
                    ),
                    const SizedBox(width: 4),
                  ],
                  Expanded(
                    child: isEditing
                        ? TextField(
                            controller: widget.urlCtrl,
                            focusNode: widget.urlFocus,
                            autofocus: true,
                            keyboardType: TextInputType.url,
                            textInputAction: TextInputAction.go,
                            autocorrect: false,
                            enableSuggestions: false,
                            style: TextStyle(color: p.textPrimary, fontSize: 15),
                            decoration: InputDecoration(
                              hintText: ctrl.t('Search or enter website'),
                              hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                              border: InputBorder.none,
                              isDense: true,
                            ),
                            onTap: () {
                              unawaited(SystemChannels.textInput.invokeMethod<void>('TextInput.show').catchError((_) {}));
                            },
                            onChanged: widget.onUpdateSuggestions,
                            onSubmitted: (_) => widget.onSubmitUrl(),
                            onEditingComplete: widget.onSubmitUrl,
                          )
                        : Text(
                            host.isNotEmpty ? host : ctrl.t('New tab'),
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 14.5,
                              fontWeight: FontWeight.w500,
                            ),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                  ),
                  if (isEditing)
                    GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        if (widget.urlCtrl.text.isEmpty) {
                          widget.onStopEditing();
                        } else {
                          widget.urlCtrl.clear();
                          widget.onUpdateSuggestions('');
                        }
                      },
                      child: SizedBox(
                        width: 30,
                        height: 30,
                        child: Center(child: AppleIcon(AppleIcons.close, size: 15, color: p.textTertiary)),
                      ),
                    )
                  else if (!t.isHome)
                    Semantics(
                      label: loading ? 'Stop loading' : 'Reload page',
                      button: true,
                      child: GlowPress(
                        radius: 12,
                        haptic: false,
                        onTap: isCurrent
                            ? () {
                                AurexHaptics.tick();
                                if (loading) {
                                  ctrl.webControllers[t.id]?.stopLoading();
                                } else {
                                  ctrl.webControllers[t.id]?.reload();
                                }
                              }
                            : null,
                        child: SizedBox(
                          width: 34,
                          height: 34,
                          child: Center(
                            child: AnimatedSwitcher(
                              duration: const Duration(milliseconds: 140),
                              switchInCurve: AurexMotion.easeApple,
                              switchOutCurve: AurexMotion.easeExit,
                              child: loading
                                  ? AppleIcon(
                                      AppleIcons.close,
                                      key: const ValueKey('stop_load'),
                                      size: 16,
                                      color: p.textPrimary,
                                    )
                                  : _SecurityReloadGlyph(
                                      key: ValueKey('reload_${security.name}'),
                                      security: security,
                                      ringColor: p.textPrimary.withValues(alpha: 0.88),
                                      lockColor: switch (security) {
                                        _SiteSecurityLevel.secure => p.dark
                                            ? const Color(0xFF34D399)
                                            : const Color(0xFF16A34A),
                                        _SiteSecurityLevel.insecure => p.badText,
                                        _SiteSecurityLevel.internal => accent,
                                      },
                                      size: 21,
                                    ),
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            ),
          if (isCurrent && !t.isHome)
            Positioned(
              left: 16,
              right: 16,
              bottom: 2,
              child: ValueListenableBuilder<double>(
                valueListenable: ctrl.loadProgressNotifier,
                builder: (_, prog, __) {
                  final activeProg = t.progress < 0.99 ? t.progress : prog;
                  if (activeProg >= 0.99) return const SizedBox.shrink();
                  return ClipRRect(
                    borderRadius: BorderRadius.circular(99),
                    child: LinearProgressIndicator(
                      value: activeProg.clamp(0.06, 1.0),
                      minHeight: 2.0,
                      color: accent,
                      backgroundColor: Colors.transparent,
                    ),
                  );
                },
              ),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final addrHeight = AurexToolbarSpec.addressHeightFor(screenWidth: MediaQuery.sizeOf(context).width);

    return SizedBox(
      height: addrHeight,
      child: LayoutBuilder(
        builder: (context, constraints) {
          if (constraints.maxWidth.isFinite && constraints.maxWidth > 20) {
            _pillWidth = constraints.maxWidth;
            widget.swipeBridge.travelWidth = _travel;
          }
          return RawGestureDetector(
            behavior: HitTestBehavior.opaque,
            gestures: widget.editingUrl
                ? const <Type, GestureRecognizerFactory>{}
                : <Type, GestureRecognizerFactory>{
                    TapGestureRecognizer: GestureRecognizerFactoryWithHandlers<TapGestureRecognizer>(
                      () => TapGestureRecognizer(),
                      (TapGestureRecognizer instance) {
                        instance.onTap = widget.onStartEditing;
                      },
                    ),
                    LongPressGestureRecognizer: GestureRecognizerFactoryWithHandlers<LongPressGestureRecognizer>(
                      () => LongPressGestureRecognizer(duration: kAurexHoldDuration),
                      (LongPressGestureRecognizer instance) {
                        instance.onLongPress = () {
                          if (!tab.isHome && tab.url.isNotEmpty) {
                            AurexHaptics.hold();
                            Clipboard.setData(ClipboardData(text: tab.url));
                            ctrl.notify(ctrl.t('Link copied'));
                          }
                        };
                      },
                    ),
                  },
            child: ClipRRect(
              borderRadius: BorderRadius.circular(AurexToolbarSpec.innerRadius),
              child: AnimatedBuilder(
                animation: _dragCtrl,
                child: _buildPillCard(tab, isCurrent: true, addrHeight: addrHeight),
                builder: (_, currentCard) {
                  final dx = _dragCtrl.value;
                  if (dx.abs() < 0.5 || widget.editingUrl) {
                    return currentCard!;
                  }
                  final travel = _travel;
                  final f = (dx.abs() / travel).clamp(0.0, 1.0);
                  final dir = dx > 0 ? 1.0 : -1.0;
                  final neighbor = ctrl.adjacentModeTab(dx > 0 ? -1 : 1);

                  return Stack(
                    fit: StackFit.expand,
                    children: [
                      Transform.translate(
                        offset: Offset(dx, 0),
                        child: Opacity(
                          opacity: (1.0 - 0.40 * f).clamp(0.40, 1.0),
                          child: currentCard!,
                        ),
                      ),
                      if (neighbor != null)
                        Transform.translate(
                          offset: Offset(dx - dir * travel, 0),
                          child: Opacity(
                            opacity: (0.60 + 0.40 * f).clamp(0.0, 1.0),
                            child: IgnorePointer(
                              child: _buildPillCard(neighbor, isCurrent: false, addrHeight: addrHeight),
                            ),
                          ),
                        ),
                    ],
                  );
                },
              ),
            ),
          );
        },
      ),
    );
  }
}

enum _SiteSecurityLevel { secure, insecure, internal }

/// Merged Reload + Connection Security Lock glyph:
/// Outer clockwise reload arrow with a centered mini padlock indicating HTTPS / HTTP / internal security.
class _SecurityReloadGlyph extends StatelessWidget {
  final _SiteSecurityLevel security;
  final Color ringColor;
  final Color lockColor;
  final double size;

  const _SecurityReloadGlyph({
    super.key,
    required this.security,
    required this.ringColor,
    required this.lockColor,
    this.size = 22,
  });

  @override
  Widget build(BuildContext context) {
    return CustomPaint(
      size: Size.square(size),
      painter: _SecurityReloadPainter(
        security: security,
        ringColor: ringColor,
        lockColor: lockColor,
      ),
    );
  }
}

class _SecurityReloadPainter extends CustomPainter {
  final _SiteSecurityLevel security;
  final Color ringColor;
  final Color lockColor;

  const _SecurityReloadPainter({
    required this.security,
    required this.ringColor,
    required this.lockColor,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final s = math.min(size.width, size.height);
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;

    // 1. Outer clockwise reload arc + crisp SF-Symbol-style arrowhead without
    //    offscreen saveLayer allocation so toolbar repaints stay GPU-cheap.
    final ringRadius = s * 0.415;
    final ringStroke = (s * 0.084).clamp(1.5, 2.0);

    final ringPaint = Paint()
      ..color = ringColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = ringStroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..isAntiAlias = true;

    const startAngle = 0.16 * math.pi;
    const sweepAngle = 1.54 * math.pi;
    const endAngle = startAngle + sweepAngle;
    final arcRect = Rect.fromCircle(center: Offset(cx, cy), radius: ringRadius);
    canvas.drawArc(arcRect, startAngle, sweepAngle, false, ringPaint);

    // Smooth filled arrowhead aligned with the arc's clockwise tangent
    final endX = cx + ringRadius * math.cos(endAngle);
    final endY = cy + ringRadius * math.sin(endAngle);
    final dir = endAngle + math.pi * 0.5 + 0.14;
    final perp = dir + math.pi * 0.5;
    final tipFwd = s * 0.13;
    final baseBack = s * 0.08;
    final halfW = s * 0.135;

    final tip = Offset(endX + tipFwd * math.cos(dir), endY + tipFwd * math.sin(dir));
    final baseCenter = Offset(endX - baseBack * math.cos(dir), endY - baseBack * math.sin(dir));
    final leftWing = Offset(baseCenter.dx + halfW * math.cos(perp), baseCenter.dy + halfW * math.sin(perp));
    final rightWing = Offset(baseCenter.dx - halfW * math.cos(perp), baseCenter.dy - halfW * math.sin(perp));

    final headPath = Path()
      ..moveTo(tip.dx, tip.dy)
      ..lineTo(leftWing.dx, leftWing.dy)
      ..lineTo(rightWing.dx, rightWing.dy)
      ..close();
    final headFill = Paint()
      ..color = ringColor
      ..style = PaintingStyle.fill
      ..isAntiAlias = true;
    final headRound = Paint()
      ..color = ringColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = (s * 0.045).clamp(0.75, 1.1)
      ..strokeJoin = StrokeJoin.round
      ..isAntiAlias = true;
    canvas.drawPath(headPath, headFill);
    canvas.drawPath(headPath, headRound);

    // 2. Optically centered, slender Apple-style mini padlock inside the ring
    final bodyW = s * 0.295;
    final bodyH = s * 0.22;
    final shackleR = bodyW * 0.29;
    final shackleStroke = (s * 0.060).clamp(1.1, 1.5);
    final shackleDrop = s * 0.052;
    final totalLockH = bodyH + shackleR + shackleDrop;
    final bodyTop = cy - totalLockH * 0.5 + shackleR + shackleDrop + s * 0.015;

    final bodyRect = RRect.fromRectAndRadius(
      Rect.fromLTWH(cx - bodyW * 0.5, bodyTop, bodyW, bodyH),
      Radius.circular(s * 0.064),
    );
    final bodyPaint = Paint()
      ..color = lockColor
      ..style = PaintingStyle.fill
      ..isAntiAlias = true;
    canvas.drawRRect(bodyRect, bodyPaint);

    final shacklePaint = Paint()
      ..color = lockColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = shackleStroke
      ..strokeCap = StrokeCap.round
      ..isAntiAlias = true;

    if (security == _SiteSecurityLevel.insecure) {
      // Unlatched shackle lifted slightly up-left for HTTP / insecure sites
      final openCenter = Offset(cx - shackleR * 0.20, bodyTop - shackleDrop);
      final shacklePath = Path()
        ..moveTo(openCenter.dx - shackleR, bodyTop + shackleStroke * 0.15)
        ..lineTo(openCenter.dx - shackleR, openCenter.dy)
        ..arcTo(
          Rect.fromCircle(center: openCenter, radius: shackleR),
          math.pi,
          0.74 * math.pi,
          false,
        );
      canvas.drawPath(shacklePath, shacklePaint);
    } else {
      final shackleCenter = Offset(cx, bodyTop - shackleDrop);
      final shacklePath = Path()
        ..moveTo(cx - shackleR, bodyTop + shackleStroke * 0.15)
        ..lineTo(cx - shackleR, shackleCenter.dy)
        ..arcTo(
          Rect.fromCircle(center: shackleCenter, radius: shackleR),
          math.pi,
          math.pi,
          false,
        )
        ..lineTo(cx + shackleR, bodyTop + shackleStroke * 0.15);
      canvas.drawPath(shacklePath, shacklePaint);
    }
  }

  @override
  bool shouldRepaint(covariant _SecurityReloadPainter oldDelegate) =>
      oldDelegate.security != security ||
      oldDelegate.ringColor != ringColor ||
      oldDelegate.lockColor != lockColor;
}

/// Compact icon-only Liquid Glass pull-to-refresh orb with rubber-band drop,
/// spring arm pop, and smooth spin-out animation on release.
class _PullRefreshOrb extends StatefulWidget {
  final ValueListenable<({double progress, bool armed, bool triggered})> listenable;
  final Color accent;
  const _PullRefreshOrb({required this.listenable, required this.accent});

  @override
  State<_PullRefreshOrb> createState() => _PullRefreshOrbState();
}

class _PullRefreshOrbState extends State<_PullRefreshOrb> with SingleTickerProviderStateMixin {
  late final AnimationController _spinCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 620),
  );
  Timer? _hideTimer;
  bool _refreshing = false;
  double _lastAngle = 0.0;

  @override
  void initState() {
    super.initState();
    widget.listenable.addListener(_onPtrChanged);
  }

  @override
  void didUpdateWidget(covariant _PullRefreshOrb oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.listenable != widget.listenable) {
      oldWidget.listenable.removeListener(_onPtrChanged);
      widget.listenable.addListener(_onPtrChanged);
    }
  }

  void _onPtrChanged() {
    final v = widget.listenable.value;
    if (v.triggered) {
      _hideTimer?.cancel();
      setState(() => _refreshing = true);
      _spinCtrl.repeat();
      _hideTimer = Timer(const Duration(milliseconds: 560), () {
        if (!mounted) return;
        _spinCtrl.stop();
        setState(() => _refreshing = false);
      });
    } else if (v.progress > 0.04) {
      if (_refreshing) {
        _hideTimer?.cancel();
        _spinCtrl.stop();
        setState(() => _refreshing = false);
      }
      _lastAngle = v.progress * 5.6;
    }
  }

  @override
  void dispose() {
    widget.listenable.removeListener(_onPtrChanged);
    _hideTimer?.cancel();
    _spinCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<({double progress, bool armed, bool triggered})>(
      valueListenable: widget.listenable,
      builder: (_, ptr, __) {
        final active = _refreshing || ptr.progress > 0.04;
        if (!active) return const SizedBox.shrink();
        final rawP = _refreshing ? 1.0 : ptr.progress.clamp(0.0, 1.3);
        // Rubber-band damping past threshold for physical iOS feel
        final damped = rawP <= 1.0 ? rawP : 1.0 + (rawP - 1.0) * 0.35;
        final opacity = _refreshing ? 1.0 : (rawP * 1.5).clamp(0.0, 1.0);
        final armedOrSpin = _refreshing || ptr.armed;
        final scale = _refreshing
            ? 1.0
            : (0.72 + 0.28 * rawP.clamp(0.0, 1.0)) + (ptr.armed ? 0.10 : 0.0);

        return AnimatedPadding(
          duration: _refreshing ? const Duration(milliseconds: 180) : Duration.zero,
          curve: AurexMotion.easeSpring,
          padding: EdgeInsets.only(top: damped * 34),
          child: Center(
            child: AnimatedOpacity(
              duration: const Duration(milliseconds: 150),
              opacity: opacity,
              child: AnimatedScale(
                duration: const Duration(milliseconds: 170),
                curve: AurexMotion.easeSpring,
                scale: scale,
                child: SizedBox(
                  width: 42,
                  height: 42,
                  child: GlassSurface(
                    radius: 999,
                    variant: armedOrSpin ? GlassVariant.tinted : GlassVariant.bar,
                    tint: armedOrSpin ? widget.accent : null,
                    padding: EdgeInsets.zero,
                    child: Center(
                      child: _refreshing
                          ? AnimatedBuilder(
                              animation: _spinCtrl,
                              builder: (_, child) => Transform.rotate(
                                angle: _lastAngle + _spinCtrl.value * 2 * math.pi,
                                child: child,
                              ),
                              child: const AppleIcon(AppleIcons.refresh, size: 19, color: Colors.white),
                            )
                          : Transform.rotate(
                              angle: ptr.progress * 5.6,
                              child: AppleIcon(
                                AppleIcons.refresh,
                                size: 19,
                                color: ptr.armed ? Colors.white : widget.accent,
                              ),
                            ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}
