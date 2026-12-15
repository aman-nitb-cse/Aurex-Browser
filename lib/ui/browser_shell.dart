import 'dart:async';
import 'dart:io';
import 'dart:ui';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/doc_parser.dart';
import '../core/native_bridge.dart';
import '../core/omnibar_suggestions.dart';
import '../engine/aurex_web_engine.dart';
import 'ai_assistant_sheet.dart';
import 'audio_studio_sheet.dart';
import 'aurex_player_screen.dart';
import 'command_palette_sheet.dart';
import 'devtools_sheet.dart';
import 'doc_viewer_screen.dart';
import 'feeds_sheet.dart';
import 'focus_timer_sheet.dart';
import 'glass_theme.dart';
import 'library_sheets.dart';
import 'link_peek_sheet.dart';
import 'page_grabber_sheet.dart';
import 'page_notes_sheet.dart';
import 'page_outline_seo_sheet.dart';
import 'page_watcher_sheet.dart';
import 'privacy_dashboard_sheet.dart';
import 'private_pin_overlay.dart';
import 'qr_handoff_sheet.dart';
import 'sessions_sheet.dart';
import 'reader_view_screen.dart';
import 'security_audit_sheet.dart';
import 'shortcuts_sheet.dart';
import 'site_shield_sheet.dart';
import 'snippets_sheet.dart';
import 'start_page.dart';
import 'table_exporter_sheet.dart';
import 'translate_sheet.dart';
import 'userscripts_sheet.dart';

class BrowserShell extends StatefulWidget {
  final BrowserController controller;
  const BrowserShell({super.key, required this.controller});

  @override
  State<BrowserShell> createState() => _BrowserShellState();
}

class _BrowserShellState extends State<BrowserShell> {
  final _omnibarCtrl = TextEditingController();
  final _omnibarFocus = FocusNode();
  final _findCtrl = TextEditingController();
  final _findFocus = FocusNode();

  bool _mobileOmnibarOpen = false;
  bool _desktopSuggestionsOpen = false;
  List<OmnibarSuggestion> _suggestions = const [];
  Timer? _suggestDebounce;

  bool _findBarOpen = false;
  FindResult _findResult = const FindResult();
  Timer? _findDebounce;

  bool _sidebarOpen = true;
  double _splitRatio = 0.5;
  String _lastSyncedUrl = '';
  double _pillSwipeDx = 0.0;

  @override
  void initState() {
    super.initState();
    _omnibarFocus.addListener(_onOmnibarFocusChanged);
  }

  @override
  void dispose() {
    _omnibarFocus.removeListener(_onOmnibarFocusChanged);
    _suggestDebounce?.cancel();
    _findDebounce?.cancel();
    _omnibarCtrl.dispose();
    _omnibarFocus.dispose();
    _findCtrl.dispose();
    _findFocus.dispose();
    super.dispose();
  }

  void _onOmnibarFocusChanged() {
    if (!_omnibarFocus.hasFocus && _desktopSuggestionsOpen) {
      Future<void>.delayed(const Duration(milliseconds: 140), () {
        if (mounted && !_omnibarFocus.hasFocus) {
          setState(() {
            _desktopSuggestionsOpen = false;
            _suggestions = const [];
          });
        }
      });
    }
  }

  void _toast(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).hideCurrentSnackBar();
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(msg),
        behavior: SnackBarBehavior.floating,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        duration: const Duration(seconds: 2),
      ),
    );
  }

  // ── Smart Omnibar & Auto-Suggestions ───────────────────────────────────────
  void _onOmnibarChanged(String raw, {required bool isDesktop}) {
    final c = widget.controller;
    final local = OmnibarSuggestionsEngine.buildLocalSuggestions(
      query: raw,
      bookmarks: c.bookmarks,
      history: c.history,
      engine: c.searchEngine,
      customBangs: c.customBangs,
    );
    setState(() {
      _suggestions = local;
      if (isDesktop) _desktopSuggestionsOpen = raw.trim().isNotEmpty;
    });

    _suggestDebounce?.cancel();
    if (!c.searchSuggestionsEnabled || c.activeTab.isPrivate || raw.trim().length < 2) return;
    final captured = raw;
    _suggestDebounce = Timer(const Duration(milliseconds: 180), () async {
      final remote = await OmnibarSuggestionsEngine.fetchSearchAutocomplete(
        query: captured,
        engine: c.searchEngine,
      );
      if (!mounted || _omnibarCtrl.text != captured) return;
      final merged = <OmnibarSuggestion>[...local];
      final seen = local.map((e) => e.title.toLowerCase()).toSet();
      for (final r in remote) {
        if (seen.add(r.title.toLowerCase())) merged.add(r);
      }
      setState(() => _suggestions = merged.take(7).toList(growable: false));
    });
  }

  void _openMobileOmnibar() {
    if (_findBarOpen) _closeFindBar();
    final tab = widget.controller.activeTab;
    _omnibarCtrl.text = tab.url;
    _omnibarCtrl.selection = TextSelection(baseOffset: 0, extentOffset: _omnibarCtrl.text.length);
    setState(() {
      _mobileOmnibarOpen = true;
      _suggestions = const [];
    });
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _mobileOmnibarOpen) _omnibarFocus.requestFocus();
    });
  }

  void _closeMobileOmnibar() {
    _omnibarFocus.unfocus();
    setState(() {
      _mobileOmnibarOpen = false;
      _suggestions = const [];
    });
  }

  void _submitOmnibar(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return;
    _omnibarFocus.unfocus();
    setState(() {
      _mobileOmnibarOpen = false;
      _desktopSuggestionsOpen = false;
      _suggestions = const [];
    });
    widget.controller.navigateActive(trimmed);
  }

  void _pickSuggestion(OmnibarSuggestion s) {
    _omnibarFocus.unfocus();
    setState(() {
      _mobileOmnibarOpen = false;
      _desktopSuggestionsOpen = false;
      _suggestions = const [];
    });
    if (s.kind == SuggestionKind.calc) {
      Clipboard.setData(ClipboardData(text: s.targetUrl));
      _toast('Copied "${s.targetUrl}" ✓');
      return;
    }
    widget.controller.navigateActive(s.targetUrl);
  }

  void _focusDesktopOmnibar() {
    final tab = widget.controller.activeTab;
    _omnibarCtrl.text = tab.url;
    _omnibarCtrl.selection = TextSelection(baseOffset: 0, extentOffset: _omnibarCtrl.text.length);
    _omnibarFocus.requestFocus();
  }

  void _startQuickBangInput(String prefix, {required bool isDesktop}) {
    _omnibarCtrl.text = prefix;
    _omnibarCtrl.selection = TextSelection.collapsed(offset: prefix.length);
    if (isDesktop) {
      _omnibarFocus.requestFocus();
      _onOmnibarChanged(prefix, isDesktop: true);
    } else {
      setState(() => _mobileOmnibarOpen = true);
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _mobileOmnibarOpen) {
          _omnibarFocus.requestFocus();
          _onOmnibarChanged(prefix, isDesktop: false);
        }
      });
    }
  }

  Widget _buildSuggestionsCard(AurexPalette p) {
    if (_suggestions.isEmpty) return const SizedBox.shrink();
    return GlassCard(
      radius: 20,
      optical: true,
      opacityOverride: p.dark ? 0.92 : 0.96,
      padding: const EdgeInsets.symmetric(vertical: 6, horizontal: 6),
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxHeight: 270),
        child: ListView.separated(
          shrinkWrap: true,
          padding: EdgeInsets.zero,
          itemCount: _suggestions.length,
          separatorBuilder: (_, __) => Divider(height: 0.6, indent: 46, color: p.separator),
          itemBuilder: (_, idx) {
            final s = _suggestions[idx];
            final IconData ic;
            final Color icCol;
            switch (s.kind) {
              case SuggestionKind.calc:
                ic = Icons.calculate_rounded;
                icCol = p.good;
                break;
              case SuggestionKind.bang:
                ic = Icons.bolt_rounded;
                icCol = p.warn;
                break;
              case SuggestionKind.bookmark:
                ic = Icons.star_rounded;
                icCol = p.warn;
                break;
              case SuggestionKind.history:
                ic = Icons.history_rounded;
                icCol = p.indigo;
                break;
              case SuggestionKind.directUrl:
                ic = Icons.public_rounded;
                icCol = p.teal;
                break;
              case SuggestionKind.search:
                ic = Icons.search_rounded;
                icCol = p.accent;
                break;
            }
            return InkWell(
              borderRadius: BorderRadius.circular(14),
              onTap: () => _pickSuggestion(s),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                child: Row(
                  children: [
                    if (s.host.isNotEmpty && s.kind != SuggestionKind.search)
                      SiteFaviconAvatar(host: s.host, title: s.title, size: 28, radius: 8)
                    else
                      SquircleIcon(icon: ic, color: icCol, size: 28),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            s.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600),
                          ),
                          Text(
                            s.subtitle,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(color: p.textSecondary, fontSize: 11.2),
                          ),
                        ],
                      ),
                    ),
                    Icon(Icons.north_west_rounded, size: 15, color: p.textTertiary),
                  ],
                ),
              ),
            );
          },
        ),
      ),
    );
  }

  // ── Long-Press Link / Image Context Sheet ──────────────────────────────────
  Future<void> _showLinkContextMenu(String url, bool isImage) async {
    final p = AurexPalette.of(context);
    final c = widget.controller;
    HapticFeedback.mediumImpact();

    await showModalBottomSheet<void>(
      context: context,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
        child: GlassCard(
          radius: AurexRadii.window,
          optical: true,
          opacityOverride: p.dark ? 0.92 : 0.96,
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Center(
                child: Container(
                  width: 38,
                  height: 4.5,
                  margin: const EdgeInsets.only(bottom: 12),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: p.textTertiary.withValues(alpha: 0.4),
                  ),
                ),
              ),
              Text(
                isImage ? 'Image Link' : 'Link Options',
                style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w800),
              ),
              const SizedBox(height: 3),
              Text(
                url,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(color: p.textSecondary, fontSize: 11.8),
              ),
              const SizedBox(height: 12),
              _ContextActionRow(
                icon: Icons.visibility_rounded,
                color: p.indigo,
                label: 'Peek Preview (Mini-Browser)',
                onTap: () {
                  Navigator.pop(ctx);
                  showLinkPeekSheet(context, c, url, onToast: _toast);
                },
              ),
              _ContextActionRow(
                icon: Icons.open_in_new_rounded,
                color: p.accent,
                label: 'Open in New Tab',
                onTap: () {
                  Navigator.pop(ctx);
                  c.openNewTab(url: url, isPrivate: c.activeTab.isPrivate);
                },
              ),
              _ContextActionRow(
                icon: Icons.visibility_off_rounded,
                color: p.purple,
                label: 'Open in Private Tab',
                onTap: () {
                  Navigator.pop(ctx);
                  c.openNewTab(url: url, isPrivate: true);
                },
              ),
              _ContextActionRow(
                icon: Icons.download_rounded,
                color: p.good,
                label: isImage ? 'Download Image (Chunked)' : 'Download Link (Chunked)',
                onTap: () {
                  Navigator.pop(ctx);
                  c.startDownload(url);
                  _toast('Chunked download started ✓');
                },
              ),
              _ContextActionRow(
                icon: Icons.copy_rounded,
                color: p.teal,
                label: 'Copy Link Address',
                onTap: () {
                  Clipboard.setData(ClipboardData(text: url));
                  Navigator.pop(ctx);
                  _toast('Link copied ✓');
                },
              ),
              _ContextActionRow(
                icon: Icons.ios_share_rounded,
                color: p.indigo,
                label: 'Share Link',
                onTap: () async {
                  Navigator.pop(ctx);
                  final ok = await NativeBridge.shareText(url);
                  if (!ok) _toast('Link copied ✓');
                },
              ),
            ],
          ),
        ),
      ),
    );
  }

  // ── Find in Page ───────────────────────────────────────────────────────────
  void _openFindBar() {
    if (widget.controller.activeTab.isStartPage) {
      _toast('Open a webpage first to Find in Page');
      return;
    }
    if (_mobileOmnibarOpen) _closeMobileOmnibar();
    setState(() => _findBarOpen = true);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _findBarOpen) _findFocus.requestFocus();
    });
  }

  void _closeFindBar() {
    _findDebounce?.cancel();
    _findFocus.unfocus();
    _findCtrl.clear();
    unawaited(widget.controller.clearFindActive());
    if (mounted) {
      setState(() {
        _findBarOpen = false;
        _findResult = const FindResult();
      });
    }
  }

  void _onFindQueryChanged(String q) {
    _findDebounce?.cancel();
    _findDebounce = Timer(const Duration(milliseconds: 140), () async {
      final res = await widget.controller.findInPageActive(q);
      if (mounted) setState(() => _findResult = res);
    });
  }

  Future<void> _stepFind(int delta) async {
    HapticFeedback.selectionClick();
    final res = await widget.controller.stepFindActive(delta);
    if (mounted) setState(() => _findResult = res);
  }

  // ── Reader Mode, Docs, Screenshots, Share, Vault, DevTools ─────────────────
  Future<void> _openReaderMode() async {
    if (widget.controller.activeTab.isStartPage) {
      _toast('Open an article first for Reader Mode');
      return;
    }
    _toast('Extracting clean article…');
    final article = await widget.controller.extractReaderArticleActive();
    if (!mounted) return;
    if (article == null || article.blocks.isEmpty) {
      _toast('No readable article detected on this page');
      return;
    }
    await Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => ReaderViewScreen(
          article: article,
          glowStrength: widget.controller.bgGlow,
        ),
      ),
    );
  }

  Future<void> _openOfflineDocument() async {
    final picked = await NativeBridge.pickFile(mime: '*/*');
    if (picked == null || !mounted) return;
    final parsed = OfflineDocParser.parse(picked.name, picked.bytes);
    await Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => OfflineDocViewerScreen(
          document: parsed,
          glowStrength: widget.controller.bgGlow,
        ),
      ),
    );
  }

  Future<void> _takeScreenshot({required bool fullPage}) async {
    _toast(fullPage ? 'Capturing scrolling full-page screenshot…' : 'Capturing screenshot…');
    final saved = await widget.controller.captureActiveScreenshot(fullPage: fullPage);
    _toast(saved != null ? 'Saved screenshot: $saved ✓' : 'Could not capture screenshot on this page');
  }

  Future<void> _shareActiveLink() async {
    final tab = widget.controller.activeTab;
    if (tab.isStartPage) {
      _toast('Nothing to share on Start Page');
      return;
    }
    final cleanUrl = widget.controller.cleanUrlForPrivacy(tab.url);
    final shared = await NativeBridge.shareText(cleanUrl, subject: tab.title);
    if (!shared) _toast('Clean link copied to clipboard ✓');
  }

  Future<void> _saveToReadingList() async {
    if (widget.controller.activeTab.isStartPage) {
      _toast('Open an article first to save offline');
      return;
    }
    _toast('Saving article offline…');
    final saved = await widget.controller.saveActiveToReadingList();
    _toast(saved != null ? 'Saved "${saved.title}" to Reading List ✓' : 'Could not extract article text');
  }

  Future<void> _clipSelectionToNotes() async {
    final clipped = await widget.controller.clipSelectionToNoteActive();
    _toast(clipped != null ? 'Clipped selection to Page Notes ✓' : 'Select some text on the webpage first');
  }

  Future<void> _highlightSelectionYellow() async {
    final hl = await widget.controller.highlightSelectionActive('#FACC15');
    _toast(hl != null ? 'Highlighted & saved permanently ✓' : 'Select text on the webpage first');
  }

  Future<void> _toggleListenActivePage() async {
    final c = widget.controller;
    if (c.isSpeaking) {
      await c.stopSpeaking();
      _toast('Stopped reading aloud');
      return;
    }
    if (c.activeTab.isStartPage) {
      _toast('Open an article first to listen');
      return;
    }
    _toast('Preparing audio narration…');
    final article = await c.extractReaderArticleActive();
    if (!mounted) return;
    if (article == null || article.blocks.isEmpty) {
      _toast('No readable article text found on this page');
      return;
    }
    final spoken = '${article.title}. ${article.blocks.map((b) => b.text).join(' ')}';
    final ok = await c.speakText(spoken);
    _toast(ok ? 'Reading article aloud…' : 'TTS unavailable on this device');
  }

  Future<void> _cycleAutoScroll() async {
    final spd = await widget.controller.cycleAutoScrollActive();
    if (spd == 0) {
      _toast('Auto-Scroll stopped');
    } else {
      final lbl = spd == 1 ? 'Slow (1x)' : (spd == 2 ? 'Medium (2x)' : 'Fast (3x)');
      _toast('Auto-Scroll: $lbl · Touch screen to pause');
    }
  }

  Future<void> _showTabHistoryPicker() async {
    final steps = await widget.controller.getTabHistoryActive();
    if (!mounted) return;
    if (steps.length <= 1) {
      _toast('No back/forward history in this tab yet');
      return;
    }
    final p = AurexPalette.of(context);
    await showModalBottomSheet<void>(
      context: context,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
        child: GlassCard(
          radius: AurexRadii.window,
          optical: true,
          opacityOverride: p.dark ? 0.92 : 0.96,
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Center(
                child: Container(
                  width: 38,
                  height: 4.5,
                  margin: const EdgeInsets.only(bottom: 12),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: p.textTertiary.withValues(alpha: 0.4),
                  ),
                ),
              ),
              Text('Tab History', style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w800)),
              const SizedBox(height: 10),
              ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 320),
                child: ListView.separated(
                  shrinkWrap: true,
                  itemCount: steps.length,
                  separatorBuilder: (_, __) => Divider(height: 0.6, color: p.separator),
                  itemBuilder: (_, idx) {
                    final s = steps[idx];
                    final isCurrent = s.offset == 0;
                    return InkWell(
                      borderRadius: BorderRadius.circular(12),
                      onTap: () {
                        Navigator.pop(ctx);
                        if (!isCurrent) widget.controller.goHistoryStepsActive(s.offset);
                      },
                      child: Padding(
                        padding: const EdgeInsets.symmetric(vertical: 9, horizontal: 6),
                        child: Row(
                          children: [
                            Icon(
                              isCurrent
                                  ? Icons.radio_button_checked_rounded
                                  : (s.offset < 0 ? Icons.history_rounded : Icons.redo_rounded),
                              size: 18,
                              color: isCurrent ? p.accent : p.textSecondary,
                            ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    s.title,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: isCurrent ? p.accent : p.textPrimary,
                                      fontSize: 13.5,
                                      fontWeight: isCurrent ? FontWeight.w700 : FontWeight.w500,
                                    ),
                                  ),
                                  Text(
                                    s.url,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(color: p.textSecondary, fontSize: 11),
                                  ),
                                ],
                              ),
                            ),
                          ],
                        ),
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
  }

  void _openCommandPalette() {
    final c = widget.controller;
    showCommandPalette(
      context,
      c,
      onOpenReader: _openReaderMode,
      onSaveReadingList: _saveToReadingList,
      onOpenFind: _openFindBar,
      onOpenDevTools: () => showDevToolsSheet(context, c),
      onOpenUserscripts: () => showUserscriptsSheet(context, c),
      onTakeScrollShot: () => _takeScreenshot(fullPage: true),
      onOpenDoc: _openOfflineDocument,
      onOpenSettings: () => Navigator.push(
        context,
        MaterialPageRoute(builder: (_) => BrowserSettingsScreen(controller: c)),
      ),
      onPrintPage: () => c.printActivePage(),
      onToggleSplit: () => c.splitTab != null ? c.closeSplitTab() : c.openSplitTab(),
      onOpenTranslate: () => showTranslateSheet(context, c, onToast: _toast),
      onOpenQrHandoff: () => showQrHandoffSheet(context, c, onToast: _toast),
      onOpenPageNotes: () => showPageNotesSheet(context, c, onToast: _toast),
      onClipSelection: _clipSelectionToNotes,
      onOpenSessions: () => showSavedSessionsSheet(context, c, onToast: _toast),
      onOpenGrabber: () => showPageGrabberSheet(context, c, onToast: _toast),
      onCycleAutoScroll: _cycleAutoScroll,
      onOpenFeeds: () => showFeedsSheet(context, c, onToast: _toast),
      onOpenFocus: () => showFocusTimerSheet(context, c, onToast: _toast),
      onHighlightYellow: _highlightSelectionYellow,
      onListenPage: _toggleListenActivePage,
      onToggleBionic: () async {
        final on = await c.toggleBionicReadingActive();
        _toast(on ? 'Bionic Reading ON ✓' : 'Bionic Reading OFF');
      },
      onRequestPip: () async {
        final ok = await c.requestVideoPipActive();
        _toast(ok ? 'Video PiP toggled ✓' : 'Play an HTML5 video first');
      },
      onCaptureVideoFrame: () async {
        final saved = await c.captureVideoFrameActive();
        _toast(saved != null ? 'Video frame saved: $saved ✓' : 'No active video frame found');
      },
      onOpenShortcuts: () => showShortcutsSheet(context),
      onOpenPrivacyDash: () => showPrivacyDashboardSheet(context, c, onToast: _toast),
      onOpenAiAssistant: () => showAiAssistantSheet(context, c, onToast: _toast),
      onOpenTableExporter: () => showTableExporterSheet(context, c, onToast: _toast),
      onOpenOutlineSeo: () => showPageOutlineSeoSheet(context, c, onToast: _toast),
      onOpenPageWatcher: () => showPageWatcherSheet(context, c, onToast: _toast),
      onOpenSnippets: () => showSnippetsSheet(context, c, onToast: _toast),
      onOpenAudioStudio: () => showAudioStudioSheet(context, c, onToast: _toast),
      onOpenSecurityAudit: () => showSecurityAuditSheet(context, c, onToast: _toast),
      onPanicBurn: () async {
        await c.panicBurnPrivateSession();
        _toast('Private session burned & cleared ✓');
      },
      onToast: _toast,
    );
  }

  Future<void> _openVaultBridge() async {
    final launched = await widget.controller.openAurexVault();
    if (!launched) {
      _toast('Install Aurex Vault (or use the Aurex Vault Browser Extension on desktop)');
    }
  }

  Future<void> _showBrowserMenuSheet(BuildContext context) async {
    final c = widget.controller;
    final p = AurexPalette.of(context);

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => AnimatedBuilder(
        animation: c,
        builder: (ctx, _) {
          final tab = c.activeTab;
          final bookmarked = !tab.isStartPage && c.isBookmarked(tab.url);

          return Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.90 : 0.95,
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Center(
                      child: Container(
                        width: 38,
                        height: 4.5,
                        margin: const EdgeInsets.only(bottom: 14),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.textTertiary.withValues(alpha: 0.4),
                        ),
                      ),
                    ),
                    GridView.count(
                      shrinkWrap: true,
                      physics: const NeverScrollableScrollPhysics(),
                      crossAxisCount: 4,
                      crossAxisSpacing: 8,
                      mainAxisSpacing: 12,
                      childAspectRatio: 0.88,
                      children: [
                        _MenuTile(
                          icon: Icons.add_rounded,
                          color: p.accent,
                          label: 'New Tab',
                          onTap: () {
                            Navigator.pop(ctx);
                            c.openNewTab();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.visibility_off_rounded,
                          color: p.purple,
                          label: 'Private',
                          onTap: () {
                            Navigator.pop(ctx);
                            c.openNewTab(isPrivate: true);
                          },
                        ),
                        _MenuTile(
                          icon: bookmarked ? Icons.star_rounded : Icons.star_outline_rounded,
                          color: p.warn,
                          label: bookmarked ? 'Saved' : 'Bookmark',
                          onTap: () {
                            Navigator.pop(ctx);
                            c.toggleBookmarkForActive();
                            _toast(bookmarked ? 'Bookmark removed' : 'Bookmarked ✓');
                          },
                        ),
                        _MenuTile(
                          icon: Icons.ios_share_rounded,
                          color: p.teal,
                          label: 'Share',
                          onTap: () {
                            Navigator.pop(ctx);
                            _shareActiveLink();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.bookmarks_rounded,
                          color: p.accent,
                          label: 'Bookmarks',
                          onTap: () {
                            Navigator.pop(ctx);
                            showLibrarySheet(context, c, initialTab: 0);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.history_rounded,
                          color: p.indigo,
                          label: 'History',
                          onTap: () {
                            Navigator.pop(ctx);
                            showLibrarySheet(context, c, initialTab: 1);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.download_rounded,
                          color: p.good,
                          label: 'Downloads',
                          onTap: () {
                            Navigator.pop(ctx);
                            showLibrarySheet(context, c, initialTab: 2);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.play_circle_fill_rounded,
                          color: p.purple,
                          label: tab.media.isNotEmpty ? 'Media (${tab.media.length})' : 'Player',
                          onTap: () {
                            Navigator.pop(ctx);
                            if (tab.media.length == 1 && c.builtInPlayerEnabled) {
                              final m = tab.media.first;
                              Navigator.push(
                                context,
                                MaterialPageRoute(
                                  builder: (_) => AurexPlayerScreen(
                                    controller: c,
                                    mediaUrl: m.url,
                                    title: m.title,
                                    kind: m.kind,
                                    isPrivate: tab.isPrivate,
                                  ),
                                ),
                              );
                            } else {
                              showLibrarySheet(context, c, initialTab: 3);
                            }
                          },
                        ),
                        _MenuTile(
                          icon: Icons.find_in_page_rounded,
                          color: p.accent,
                          label: 'Find',
                          onTap: () {
                            Navigator.pop(ctx);
                            _openFindBar();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.article_rounded,
                          color: p.good,
                          label: 'Reader',
                          onTap: () {
                            Navigator.pop(ctx);
                            _openReaderMode();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.screenshot_rounded,
                          color: p.teal,
                          label: 'Scroll Shot',
                          onTap: () {
                            Navigator.pop(ctx);
                            _takeScreenshot(fullPage: true);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.description_rounded,
                          color: p.warn,
                          label: 'Open Doc',
                          onTap: () {
                            Navigator.pop(ctx);
                            _openOfflineDocument();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.terminal_rounded,
                          color: p.good,
                          label: 'DevTools',
                          onTap: () {
                            Navigator.pop(ctx);
                            showDevToolsSheet(context, c);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.key_rounded,
                          color: p.indigo,
                          label: 'Vault',
                          onTap: () {
                            Navigator.pop(ctx);
                            _openVaultBridge();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.bookmark_add_rounded,
                          color: p.teal,
                          label: 'Read Later',
                          onTap: () {
                            Navigator.pop(ctx);
                            _saveToReadingList();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.extension_rounded,
                          color: p.purple,
                          label: 'Scripts',
                          onTap: () {
                            Navigator.pop(ctx);
                            showUserscriptsSheet(context, c);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.translate_rounded,
                          color: p.accent,
                          label: tab.translatedLang.isNotEmpty ? 'Translated' : 'Translate',
                          onTap: () {
                            Navigator.pop(ctx);
                            showTranslateSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.sticky_note_2_rounded,
                          color: p.warn,
                          label: 'Notes',
                          onTap: () {
                            Navigator.pop(ctx);
                            showPageNotesSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.radar_rounded,
                          color: p.teal,
                          label: 'Grabber',
                          onTap: () {
                            Navigator.pop(ctx);
                            showPageGrabberSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.rss_feed_rounded,
                          color: p.warn,
                          label: tab.discoveredFeeds.isNotEmpty ? 'Feed •' : 'Feeds',
                          onTap: () {
                            Navigator.pop(ctx);
                            showFeedsSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.self_improvement_rounded,
                          color: c.focusActive ? p.good : p.indigo,
                          label: c.focusActive ? c.focusTimeFormatted : 'Focus',
                          onTap: () {
                            Navigator.pop(ctx);
                            showFocusTimerSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: c.isSpeaking ? Icons.stop_circle_rounded : Icons.record_voice_over_rounded,
                          color: c.isSpeaking ? p.bad : p.teal,
                          label: c.isSpeaking ? 'Stop TTS' : 'Listen',
                          onTap: () {
                            Navigator.pop(ctx);
                            _toggleListenActivePage();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.layers_rounded,
                          color: p.indigo,
                          label: 'Sessions',
                          onTap: () {
                            Navigator.pop(ctx);
                            showSavedSessionsSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.swap_vert_circle_rounded,
                          color: p.purple,
                          label: tab.autoScrollSpeed > 0 ? 'Scroll ${tab.autoScrollSpeed}x' : 'AutoScroll',
                          onTap: () {
                            Navigator.pop(ctx);
                            _cycleAutoScroll();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.qr_code_2_rounded,
                          color: p.teal,
                          label: 'QR Share',
                          onTap: () {
                            Navigator.pop(ctx);
                            showQrHandoffSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.auto_awesome_rounded,
                          color: p.purple,
                          label: 'Aurex AI',
                          onTap: () {
                            Navigator.pop(ctx);
                            showAiAssistantSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.toc_rounded,
                          color: p.accent,
                          label: 'Outline',
                          onTap: () {
                            Navigator.pop(ctx);
                            showPageOutlineSeoSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.track_changes_rounded,
                          color: c.changedWatchedCount > 0 ? p.good : p.teal,
                          label: c.changedWatchedCount > 0 ? 'Watch •' : 'Watcher',
                          onTap: () {
                            Navigator.pop(ctx);
                            showPageWatcherSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.content_paste_rounded,
                          color: p.indigo,
                          label: 'Snippets',
                          onTap: () {
                            Navigator.pop(ctx);
                            showSnippetsSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.table_chart_rounded,
                          color: p.good,
                          label: 'Tables',
                          onTap: () {
                            Navigator.pop(ctx);
                            showTableExporterSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.graphic_eq_rounded,
                          color: p.purple,
                          label: tab.audioGainPercent > 100 ? 'EQ ${tab.audioGainPercent}%' : 'Audio EQ',
                          onTap: () {
                            Navigator.pop(ctx);
                            showAudioStudioSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.security_rounded,
                          color: p.good,
                          label: 'Audit',
                          onTap: () {
                            Navigator.pop(ctx);
                            showSecurityAuditSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.verified_user_rounded,
                          color: p.good,
                          label: 'Privacy',
                          onTap: () {
                            Navigator.pop(ctx);
                            showPrivacyDashboardSheet(context, c, onToast: _toast);
                          },
                        ),
                        _MenuTile(
                          icon: Icons.bolt_rounded,
                          color: p.warn,
                          label: 'Commands',
                          onTap: () {
                            Navigator.pop(ctx);
                            _openCommandPalette();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.print_rounded,
                          color: p.indigo,
                          label: 'Print PDF',
                          onTap: () {
                            Navigator.pop(ctx);
                            c.printActivePage();
                          },
                        ),
                        _MenuTile(
                          icon: Icons.apps_rounded,
                          color: p.purple,
                          label: tab.webAppMode ? 'Exit App' : 'Web App',
                          onTap: () async {
                            Navigator.pop(ctx);
                            if (tab.isStartPage) {
                              _toast('Open a website first for Web App mode');
                              return;
                            }
                            c.toggleWebAppModeActive();
                            if (!tab.webAppMode && !kIsWeb && Platform.isAndroid) {
                              await NativeBridge.pinWebAppShortcut(
                                url: tab.url,
                                title: tab.title.isNotEmpty ? tab.title : tab.host,
                              );
                            }
                          },
                        ),
                        _MenuTile(
                          icon: Icons.settings_rounded,
                          color: p.accent,
                          label: 'Settings',
                          onTap: () {
                            Navigator.pop(ctx);
                            Navigator.push(
                              context,
                              MaterialPageRoute(builder: (_) => BrowserSettingsScreen(controller: c)),
                            );
                          },
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    Divider(height: 0.8, color: p.separator),
                    const SizedBox(height: 10),
                    if (!tab.isStartPage) ...[
                      Row(
                        children: [
                          Icon(Icons.zoom_in_rounded, size: 17, color: p.textSecondary),
                          const SizedBox(width: 8),
                          Text('Page Zoom', style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600)),
                          const Spacer(),
                          GlassIconButton(
                            icon: Icons.remove_rounded,
                            size: 34,
                            iconSize: 17,
                            onTap: () => c.setZoomActive(tab.zoomPercent - 10),
                          ),
                          GestureDetector(
                            onTap: () => c.setZoomActive(100),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 12),
                              child: Text(
                                '${tab.zoomPercent}%',
                                style: TextStyle(color: p.accent, fontSize: 13, fontWeight: FontWeight.w800),
                              ),
                            ),
                          ),
                          GlassIconButton(
                            icon: Icons.add_rounded,
                            size: 34,
                            iconSize: 17,
                            onTap: () => c.setZoomActive(tab.zoomPercent + 10),
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                    ],
                    Row(
                      children: [
                        Expanded(
                          child: _ToggleChip(
                            icon: Icons.desktop_mac_rounded,
                            label: 'Desktop Site',
                            active: tab.desktopMode,
                            onTap: () {
                              Navigator.pop(ctx);
                              c.toggleDesktopModeActive();
                            },
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: _ToggleChip(
                            icon: Icons.auto_fix_high_rounded,
                            label: tab.elementZapperActive ? 'Zapper ON' : 'Hide Items',
                            active: tab.elementZapperActive,
                            onTap: () {
                              Navigator.pop(ctx);
                              c.toggleElementZapperActive();
                              _toast(tab.elementZapperActive
                                  ? 'Element Zapper off'
                                  : 'Tap any annoying ad or banner to remove it');
                            },
                          ),
                        ),
                      ],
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

  Widget _buildFindOverlayBar(AurexPalette p) {
    final hasQuery = _findCtrl.text.trim().isNotEmpty;
    final countLabel = hasQuery ? '${_findResult.current}/${_findResult.total}' : '';
    return ClipRRect(
      borderRadius: BorderRadius.circular(AurexRadii.capsule),
      child: BackdropFilter(
        filter: ImageFilter.blur(sigmaX: 18, sigmaY: 18),
        child: Container(
          height: 48,
          padding: const EdgeInsets.symmetric(horizontal: 10),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(AurexRadii.capsule),
            color: p.glass.withValues(alpha: p.dark ? 0.88 : 0.94),
            border: Border.all(color: p.accent.withValues(alpha: 0.50), width: 1.05),
            boxShadow: [
              BoxShadow(color: Colors.black.withValues(alpha: p.dark ? 0.32 : 0.10), blurRadius: 16, offset: const Offset(0, 6)),
            ],
          ),
          child: Row(
            children: [
              Icon(Icons.find_in_page_rounded, color: p.accent, size: 19),
              const SizedBox(width: 8),
              Expanded(
                child: TextField(
                  controller: _findCtrl,
                  focusNode: _findFocus,
                  onChanged: _onFindQueryChanged,
                  onSubmitted: (_) => _stepFind(1),
                  textInputAction: TextInputAction.search,
                  style: TextStyle(color: p.textPrimary, fontSize: 14),
                  decoration: InputDecoration(
                    hintText: 'Find in page…',
                    hintStyle: TextStyle(color: p.textTertiary, fontSize: 14),
                    border: InputBorder.none,
                    isDense: true,
                  ),
                ),
              ),
              if (countLabel.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 6),
                  child: Text(
                    countLabel,
                    style: TextStyle(
                      color: _findResult.total > 0 ? p.accent : p.badText,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              IconButton(
                icon: Icon(Icons.keyboard_arrow_up_rounded, color: p.textPrimary, size: 22),
                constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                padding: EdgeInsets.zero,
                onPressed: _findResult.total > 0 ? () => _stepFind(-1) : null,
              ),
              IconButton(
                icon: Icon(Icons.keyboard_arrow_down_rounded, color: p.textPrimary, size: 22),
                constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                padding: EdgeInsets.zero,
                onPressed: _findResult.total > 0 ? () => _stepFind(1) : null,
              ),
              IconButton(
                icon: Icon(Icons.close_rounded, color: p.textSecondary, size: 19),
                constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                padding: EdgeInsets.zero,
                onPressed: _closeFindBar,
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildSingleTabSurface(BrowserTab t, BrowserController c, {required bool isDesktop}) {
    // Private Tabs PIN Lock gate
    if (t.isPrivate && c.isPrivateLocked) {
      return PrivatePinGateOverlay(key: ValueKey('priv_lock_${t.id}'), controller: c);
    }
    if (t.isStartPage) {
      return AurexStartPage(
        key: ValueKey('start_${t.id}'),
        controller: c,
        isPrivate: t.isPrivate,
        onFocusSearch: isDesktop ? _focusDesktopOmnibar : _openMobileOmnibar,
        onOpenUrl: (u) => c.navigateActive(u),
        onQuickBangTap: (prefix) => _startQuickBangInput(prefix, isDesktop: isDesktop),
        onOpenFeeds: () => showFeedsSheet(context, c, onToast: _toast),
        onOpenFocus: () => showFocusTimerSheet(context, c, onToast: _toast),
        onOpenDoc: _openOfflineDocument,
      );
    }
    // Focus Mode Distraction Blocker interstitial
    if (c.isHostBlockedByFocus(t.host)) {
      return FocusBlockedOverlay(
        key: ValueKey('focus_block_${t.id}_${t.host}'),
        controller: c,
        blockedHost: t.host,
      );
    }
    // Tab Memory Saver: sleeping tabs unmount their OS WebView to free RAM!
    if (t.isSleeping) {
      return SizedBox.expand(key: ValueKey('sleeping_${t.id}'));
    }
    return AurexWebEngineView(
      key: ValueKey('engine_${t.id}'),
      tab: t,
      controller: c,
      onToast: _toast,
      onLinkLongPress: (url, isImg) => _showLinkContextMenu(url, isImg),
    );
  }

  @override
  Widget build(BuildContext context) {
    final c = widget.controller;

    return AnimatedBuilder(
      animation: c,
      builder: (context, _) {
        final p = AurexPalette.of(context);
        final tab = c.activeTab;
        final width = MediaQuery.sizeOf(context).width;
        final isDesktop = width >= 840;

        if (!_omnibarFocus.hasFocus && _lastSyncedUrl != tab.url) {
          _lastSyncedUrl = tab.url;
          _omnibarCtrl.text = tab.url;
        }

        final isApple = !kIsWeb && Platform.isMacOS;
        final shortcuts = <ShortcutActivator, Intent>{
          SingleActivator(LogicalKeyboardKey.keyT, meta: isApple, control: !isApple): const _NewTabIntent(),
          SingleActivator(LogicalKeyboardKey.keyT, meta: isApple, control: !isApple, shift: true): const _ReopenTabIntent(),
          SingleActivator(LogicalKeyboardKey.keyN, meta: isApple, control: !isApple, shift: true): const _NewPrivateTabIntent(),
          SingleActivator(LogicalKeyboardKey.keyW, meta: isApple, control: !isApple): const _CloseTabIntent(),
          SingleActivator(LogicalKeyboardKey.keyL, meta: isApple, control: !isApple): const _FocusOmnibarIntent(),
          SingleActivator(LogicalKeyboardKey.keyR, meta: isApple, control: !isApple): const _ReloadIntent(),
          SingleActivator(LogicalKeyboardKey.keyK, meta: isApple, control: !isApple): const _CommandPaletteIntent(),
          SingleActivator(LogicalKeyboardKey.keyD, meta: isApple, control: !isApple): const _BookmarkIntent(),
          SingleActivator(LogicalKeyboardKey.keyP, meta: isApple, control: !isApple): const _PrintIntent(),
          SingleActivator(LogicalKeyboardKey.keyS, meta: isApple, control: !isApple, shift: true): const _SaveReadingIntent(),
          SingleActivator(LogicalKeyboardKey.keyM, meta: isApple, control: !isApple, shift: true): const _NotesIntent(),
          SingleActivator(LogicalKeyboardKey.keyQ, meta: isApple, control: !isApple, shift: true): const _QrIntent(),
          SingleActivator(LogicalKeyboardKey.keyG, meta: isApple, control: !isApple, shift: true): const _GrabberIntent(),
          SingleActivator(LogicalKeyboardKey.keyL, meta: isApple, control: !isApple, shift: true): const _SessionsIntent(),
          SingleActivator(LogicalKeyboardKey.keyR, meta: isApple, control: !isApple, shift: true): const _FeedsIntent(),
          SingleActivator(LogicalKeyboardKey.keyF, meta: isApple, control: !isApple, shift: true): const _FocusIntent(),
          SingleActivator(LogicalKeyboardKey.slash, meta: isApple, control: !isApple): const _ShortcutsHelpIntent(),
          SingleActivator(LogicalKeyboardKey.keyP, meta: isApple, control: !isApple, shift: true): const _PrivacyDashIntent(),
          SingleActivator(LogicalKeyboardKey.keyJ, meta: isApple, control: !isApple): const _AiAssistantIntent(),
          SingleActivator(LogicalKeyboardKey.keyE, meta: isApple, control: !isApple, shift: true): const _TableExportIntent(),
          SingleActivator(LogicalKeyboardKey.keyO, meta: isApple, control: !isApple, shift: true): const _OutlineSeoIntent(),
          SingleActivator(LogicalKeyboardKey.keyW, meta: isApple, control: !isApple, shift: true): const _PageWatcherIntent(),
          SingleActivator(LogicalKeyboardKey.keyV, meta: isApple, control: !isApple, shift: true): const _SnippetsIntent(),
          SingleActivator(LogicalKeyboardKey.digit1, meta: isApple, control: !isApple): const _JumpTabIntent(1),
          SingleActivator(LogicalKeyboardKey.digit2, meta: isApple, control: !isApple): const _JumpTabIntent(2),
          SingleActivator(LogicalKeyboardKey.digit3, meta: isApple, control: !isApple): const _JumpTabIntent(3),
          SingleActivator(LogicalKeyboardKey.digit4, meta: isApple, control: !isApple): const _JumpTabIntent(4),
          SingleActivator(LogicalKeyboardKey.digit5, meta: isApple, control: !isApple): const _JumpTabIntent(5),
          SingleActivator(LogicalKeyboardKey.digit6, meta: isApple, control: !isApple): const _JumpTabIntent(6),
          SingleActivator(LogicalKeyboardKey.digit7, meta: isApple, control: !isApple): const _JumpTabIntent(7),
          SingleActivator(LogicalKeyboardKey.digit8, meta: isApple, control: !isApple): const _JumpTabIntent(8),
          SingleActivator(LogicalKeyboardKey.digit9, meta: isApple, control: !isApple): const _JumpTabIntent(9),
          SingleActivator(LogicalKeyboardKey.keyF, meta: isApple, control: !isApple): const _FindIntent(),
          SingleActivator(LogicalKeyboardKey.keyI, meta: isApple, control: !isApple, shift: true): const _DevToolsIntent(),
          SingleActivator(LogicalKeyboardKey.backslash, meta: isApple, control: !isApple): const _ToggleSplitIntent(),
          SingleActivator(LogicalKeyboardKey.bracketLeft, meta: isApple, control: !isApple, shift: true): const _PrevTabIntent(),
          SingleActivator(LogicalKeyboardKey.bracketRight, meta: isApple, control: !isApple, shift: true): const _NextTabIntent(),
          SingleActivator(LogicalKeyboardKey.equal, meta: isApple, control: !isApple): const _ZoomInIntent(),
          SingleActivator(LogicalKeyboardKey.minus, meta: isApple, control: !isApple): const _ZoomOutIntent(),
          SingleActivator(LogicalKeyboardKey.digit0, meta: isApple, control: !isApple): const _ZoomResetIntent(),
        };

        final tabContent = IndexedStack(
          index: c.activeTabIndex,
          children: c.tabs.map((t) => _buildSingleTabSurface(t, c, isDesktop: isDesktop)).toList(growable: false),
        );

        final rawShell = isDesktop
            ? _buildDesktopLayout(context, p, c, tab, tabContent, width)
            : _buildMobileLayout(context, p, c, tab, tabContent);

        final nightTint = c.nightFilterPreset.tintColorValue;
        final shell = nightTint == 0
            ? rawShell
            : Stack(
                fit: StackFit.expand,
                children: [
                  rawShell,
                  IgnorePointer(
                    child: ColoredBox(color: Color(nightTint)),
                  ),
                ],
              );

        return Shortcuts(
          shortcuts: shortcuts,
          child: Actions(
            actions: <Type, Action<Intent>>{
              _NewTabIntent: CallbackAction<_NewTabIntent>(onInvoke: (_) => c.openNewTab()),
              _ReopenTabIntent: CallbackAction<_ReopenTabIntent>(onInvoke: (_) {
                final reopened = c.reopenLastClosedTab();
                if (reopened != null) _toast('Reopened: ${reopened.title}');
                return null;
              }),
              _NewPrivateTabIntent: CallbackAction<_NewPrivateTabIntent>(onInvoke: (_) => c.openNewTab(isPrivate: true)),
              _CloseTabIntent: CallbackAction<_CloseTabIntent>(onInvoke: (_) => c.closeTab(c.activeTabId)),
              _FocusOmnibarIntent: CallbackAction<_FocusOmnibarIntent>(
                onInvoke: (_) => isDesktop ? _focusDesktopOmnibar() : _openMobileOmnibar(),
              ),
              _ReloadIntent: CallbackAction<_ReloadIntent>(onInvoke: (_) => c.reloadOrStopActive()),
              _CommandPaletteIntent: CallbackAction<_CommandPaletteIntent>(onInvoke: (_) => _openCommandPalette()),
              _BookmarkIntent: CallbackAction<_BookmarkIntent>(onInvoke: (_) {
                c.toggleBookmarkForActive();
                _toast('Bookmark toggled ✓');
                return null;
              }),
              _PrintIntent: CallbackAction<_PrintIntent>(onInvoke: (_) => c.printActivePage()),
              _SaveReadingIntent: CallbackAction<_SaveReadingIntent>(onInvoke: (_) => _saveToReadingList()),
              _NotesIntent: CallbackAction<_NotesIntent>(onInvoke: (_) => showPageNotesSheet(context, c, onToast: _toast)),
              _QrIntent: CallbackAction<_QrIntent>(onInvoke: (_) => showQrHandoffSheet(context, c, onToast: _toast)),
              _GrabberIntent: CallbackAction<_GrabberIntent>(onInvoke: (_) => showPageGrabberSheet(context, c, onToast: _toast)),
              _SessionsIntent: CallbackAction<_SessionsIntent>(onInvoke: (_) => showSavedSessionsSheet(context, c, onToast: _toast)),
              _FeedsIntent: CallbackAction<_FeedsIntent>(onInvoke: (_) => showFeedsSheet(context, c, onToast: _toast)),
              _FocusIntent: CallbackAction<_FocusIntent>(onInvoke: (_) => showFocusTimerSheet(context, c, onToast: _toast)),
              _ShortcutsHelpIntent: CallbackAction<_ShortcutsHelpIntent>(onInvoke: (_) => showShortcutsSheet(context)),
              _PrivacyDashIntent: CallbackAction<_PrivacyDashIntent>(onInvoke: (_) => showPrivacyDashboardSheet(context, c, onToast: _toast)),
              _AiAssistantIntent: CallbackAction<_AiAssistantIntent>(onInvoke: (_) => showAiAssistantSheet(context, c, onToast: _toast)),
              _TableExportIntent: CallbackAction<_TableExportIntent>(onInvoke: (_) => showTableExporterSheet(context, c, onToast: _toast)),
              _OutlineSeoIntent: CallbackAction<_OutlineSeoIntent>(onInvoke: (_) => showPageOutlineSeoSheet(context, c, onToast: _toast)),
              _PageWatcherIntent: CallbackAction<_PageWatcherIntent>(onInvoke: (_) => showPageWatcherSheet(context, c, onToast: _toast)),
              _SnippetsIntent: CallbackAction<_SnippetsIntent>(onInvoke: (_) => showSnippetsSheet(context, c, onToast: _toast)),
              _JumpTabIntent: CallbackAction<_JumpTabIntent>(onInvoke: (intent) {
                c.selectTabByShortcutNumber(intent.index);
                return null;
              }),
              _FindIntent: CallbackAction<_FindIntent>(onInvoke: (_) => _openFindBar()),
              _DevToolsIntent: CallbackAction<_DevToolsIntent>(onInvoke: (_) => showDevToolsSheet(context, c)),
              _ToggleSplitIntent: CallbackAction<_ToggleSplitIntent>(onInvoke: (_) {
                if (c.splitTab != null) {
                  c.closeSplitTab();
                } else {
                  c.openSplitTab();
                }
                return null;
              }),
              _PrevTabIntent: CallbackAction<_PrevTabIntent>(onInvoke: (_) => c.switchAdjacentTab(-1)),
              _NextTabIntent: CallbackAction<_NextTabIntent>(onInvoke: (_) => c.switchAdjacentTab(1)),
              _ZoomInIntent: CallbackAction<_ZoomInIntent>(onInvoke: (_) => c.setZoomActive(c.activeTab.zoomPercent + 10)),
              _ZoomOutIntent: CallbackAction<_ZoomOutIntent>(onInvoke: (_) => c.setZoomActive(c.activeTab.zoomPercent - 10)),
              _ZoomResetIntent: CallbackAction<_ZoomResetIntent>(onInvoke: (_) => c.setZoomActive(100)),
            },
            child: Focus(autofocus: true, child: shell),
          ),
        );
      },
    );
  }

  // ── MOBILE LAYOUT (< 840dp) ────────────────────────────────────────────────
  Widget _buildMobileLayout(
    BuildContext context,
    AurexPalette p,
    BrowserController c,
    BrowserTab tab,
    Widget tabContent,
  ) {
    final kbInset = MediaQuery.viewInsetsOf(context).bottom;
    final bottomOffset = kbInset > 0
        ? kbInset + 10.0
        : (MediaQuery.paddingOf(context).bottom > 12 ? MediaQuery.paddingOf(context).bottom : 14.0) + 6.0;
    final pillH = c.compactNavPill ? 44.0 : 50.0;
    final btnSize = c.compactNavPill ? 42.0 : 48.0;
    final siteShieldOn = c.isAdBlockEnabledForHost(tab.host);

    return PopScope(
      canPop: !_mobileOmnibarOpen && !_findBarOpen && tab.isStartPage && !tab.webAppMode,
      onPopInvokedWithResult: (didPop, _) {
        if (didPop) return;
        if (_findBarOpen) {
          _closeFindBar();
          return;
        }
        if (_mobileOmnibarOpen) {
          _closeMobileOmnibar();
          return;
        }
        if (tab.webAppMode && !tab.canGoBack) {
          c.toggleWebAppModeActive();
          return;
        }
        c.goBackActive();
      },
      child: Scaffold(
        backgroundColor: Colors.transparent,
        resizeToAvoidBottomInset: false,
        body: DaybreakBackdrop(
          glowStrength: c.bgGlow,
          privateTint: tab.isPrivate,
          child: Stack(
            children: [
              SafeArea(
                bottom: false,
                child: Column(
                  children: [
                    if (tab.isLoading && !tab.isStartPage)
                      LinearProgressIndicator(
                        value: tab.progress > 0.05 ? tab.progress : null,
                        minHeight: 2.5,
                        backgroundColor: Colors.transparent,
                        valueColor: AlwaysStoppedAnimation(tab.isPrivate ? p.purple : p.accent),
                      ),
                    if (_findBarOpen && !tab.isStartPage)
                      Padding(
                        padding: const EdgeInsets.fromLTRB(12, 8, 12, 6),
                        child: _buildFindOverlayBar(p),
                      ),
                    if (tab.elementZapperActive)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
                        color: p.accent.withValues(alpha: 0.90),
                        child: Row(
                          children: [
                            const Icon(Icons.auto_fix_high_rounded, color: Colors.white, size: 16),
                            const SizedBox(width: 8),
                            const Expanded(
                              child: Text(
                                'Tap any annoying ad or banner to zap it',
                                style: TextStyle(color: Colors.white, fontSize: 12.5, fontWeight: FontWeight.w600),
                              ),
                            ),
                            GestureDetector(
                              onTap: () => c.toggleElementZapperActive(),
                              child: const Text('Done', style: TextStyle(color: Colors.white, fontWeight: FontWeight.w800)),
                            ),
                          ],
                        ),
                      ),
                    if (tab.boxInspectorActive && !tab.isStartPage)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
                        color: p.indigo.withValues(alpha: 0.92),
                        child: Row(
                          children: [
                            const Icon(Icons.ads_click_rounded, color: Colors.white, size: 16),
                            const SizedBox(width: 8),
                            const Expanded(
                              child: Text(
                                'Element Box Inspector active — tap any element',
                                style: TextStyle(color: Colors.white, fontSize: 12.5, fontWeight: FontWeight.w600),
                              ),
                            ),
                            GestureDetector(
                              onTap: () => c.toggleBoxInspectorActive(),
                              child: const Text('Done', style: TextStyle(color: Colors.white, fontWeight: FontWeight.w800)),
                            ),
                          ],
                        ),
                      ),
                    if (c.focusActive)
                      GestureDetector(
                        onTap: () => showFocusTimerSheet(context, c, onToast: _toast),
                        child: Container(
                          width: double.infinity,
                          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 5),
                          color: p.good.withValues(alpha: 0.88),
                          child: Row(
                            children: [
                              const Icon(Icons.self_improvement_rounded, color: Colors.white, size: 15),
                              const SizedBox(width: 7),
                              Expanded(
                                child: Text(
                                  '${c.focusLabel} · ${c.focusTimeFormatted} remaining',
                                  style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w700),
                                ),
                              ),
                              const Text('Manage', style: TextStyle(color: Colors.white, fontSize: 11.5, fontWeight: FontWeight.w800)),
                            ],
                          ),
                        ),
                      ),
                    if (tab.autoRefreshSec > 0 && !tab.isStartPage)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 5),
                        color: p.accent.withValues(alpha: 0.86),
                        child: Row(
                          children: [
                            const Icon(Icons.autorenew_rounded, color: Colors.white, size: 15),
                            const SizedBox(width: 7),
                            Expanded(
                              child: Text(
                                'Auto-Refresh in ${c.autoRefreshRemainingFor(tab.id)}s (every ${tab.autoRefreshSec}s)',
                                style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w700),
                              ),
                            ),
                            GestureDetector(
                              onTap: () => c.setAutoRefreshActive(0),
                              child: const Text('Stop', style: TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w800)),
                            ),
                          ],
                        ),
                      ),
                    if (tab.autoScrollSpeed > 0 && !tab.isStartPage)
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                        color: p.purple.withValues(alpha: 0.90),
                        child: Row(
                          children: [
                            const Icon(Icons.swap_vert_circle_rounded, color: Colors.white, size: 16),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                'Auto-Scroll ${tab.autoScrollSpeed}x active · Touch page to pause',
                                style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w600),
                              ),
                            ),
                            GestureDetector(
                              onTap: _cycleAutoScroll,
                              child: const Padding(
                                padding: EdgeInsets.symmetric(horizontal: 8),
                                child: Text('Speed', style: TextStyle(color: Colors.white, fontWeight: FontWeight.w800)),
                              ),
                            ),
                            GestureDetector(
                              onTap: () => c.setAutoScrollActive(0),
                              child: const Text('Stop', style: TextStyle(color: Colors.white, fontWeight: FontWeight.w800)),
                            ),
                          ],
                        ),
                      ),
                    Expanded(
                      child: Padding(
                        padding: EdgeInsets.only(
                          top: (c.topAddressBarMobile && !tab.webAppMode && !_findBarOpen) ? (pillH + 14) : 0,
                          bottom: (!c.topAddressBarMobile && !tab.isStartPage && !tab.webAppMode) ? (pillH + 24) : 0,
                        ),
                        child: tabContent,
                      ),
                    ),
                  ],
                ),
              ),

              if (tab.webAppMode && !tab.isStartPage)
                Positioned(
                  right: 12,
                  bottom: bottomOffset,
                  child: GlassIconButton(
                    icon: Icons.fullscreen_exit_rounded,
                    size: 42,
                    iconSize: 19,
                    tooltip: 'Exit Web App Mode',
                    onTap: () => c.toggleWebAppModeActive(),
                  ),
                ),

              // Floating Smart Omnibar Suggestions Panel (above bottom bar OR below top bar)
              if (_mobileOmnibarOpen && _suggestions.isNotEmpty)
                Positioned(
                  left: 14,
                  right: 14,
                  top: (c.topAddressBarMobile && kbInset == 0) ? (MediaQuery.paddingOf(context).top + pillH + 16) : null,
                  bottom: (c.topAddressBarMobile && kbInset == 0) ? null : (bottomOffset + 62),
                  child: _buildSuggestionsCard(p),
                ),

              if (!tab.webAppMode && !_findBarOpen)
                AnimatedPositioned(
                  duration: const Duration(milliseconds: 210),
                  curve: Curves.easeOutCubic,
                  left: 14,
                  right: 14,
                  top: (c.topAddressBarMobile && kbInset == 0) ? (MediaQuery.paddingOf(context).top + 8) : null,
                  bottom: (c.topAddressBarMobile && kbInset == 0) ? null : bottomOffset,
                  child: RepaintBoundary(
                    child: AnimatedSwitcher(
                      duration: const Duration(milliseconds: 220),
                      switchInCurve: Curves.easeOutCubic,
                      switchOutCurve: Curves.easeInCubic,
                      child: _mobileOmnibarOpen
                          ? Row(
                              key: const ValueKey('mobile_omnibar_open'),
                              children: [
                                Expanded(
                                  child: ClipRRect(
                                    borderRadius: BorderRadius.circular(AurexRadii.capsule),
                                    child: BackdropFilter(
                                      filter: ImageFilter.blur(sigmaX: 18, sigmaY: 18),
                                      child: Container(
                                        height: 54,
                                        padding: const EdgeInsets.symmetric(horizontal: 10),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(AurexRadii.capsule),
                                          color: p.glass.withValues(alpha: p.dark ? 0.86 : 0.94),
                                          border: Border.all(
                                            color: (tab.isPrivate ? p.purple : p.accent).withValues(alpha: 0.55),
                                            width: 1.15,
                                          ),
                                        ),
                                        child: Row(
                                          children: [
                                            Icon(Icons.search_rounded, color: tab.isPrivate ? p.purple : p.accent, size: 20),
                                            const SizedBox(width: 8),
                                            Expanded(
                                              child: TextField(
                                                controller: _omnibarCtrl,
                                                focusNode: _omnibarFocus,
                                                keyboardType: TextInputType.url,
                                                textInputAction: TextInputAction.go,
                                                onChanged: (v) => _onOmnibarChanged(v, isDesktop: false),
                                                onSubmitted: _submitOmnibar,
                                                style: TextStyle(color: p.textPrimary, fontSize: 15),
                                                decoration: InputDecoration(
                                                  hintText: 'Search, URL, or !yt !gh !lc…',
                                                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 14),
                                                  border: InputBorder.none,
                                                  isDense: true,
                                                ),
                                              ),
                                            ),
                                            IconButton(
                                              icon: Icon(Icons.arrow_forward_rounded, color: p.accent, size: 20),
                                              onPressed: () => _submitOmnibar(_omnibarCtrl.text),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 8),
                                GlassIconButton(
                                  icon: Icons.close_rounded,
                                  size: 54,
                                  iconSize: 22,
                                  onTap: _closeMobileOmnibar,
                                ),
                              ],
                            )
                          : Row(
                              key: const ValueKey('mobile_bottom_dock'),
                              children: [
                                GestureDetector(
                                  onLongPress: tab.isStartPage ? null : _showTabHistoryPicker,
                                  child: GlassIconButton(
                                    icon: Icons.chevron_left_rounded,
                                    size: btnSize,
                                    iconSize: 23,
                                    onTap: tab.isStartPage ? null : () => c.goBackActive(),
                                  ),
                                ),
                                if (c.showHomeButton) ...[
                                  const SizedBox(width: 6),
                                  GlassIconButton(
                                    icon: Icons.home_rounded,
                                    size: btnSize,
                                    iconSize: 20,
                                    onTap: () => c.goHomeActive(),
                                  ),
                                ],
                                const SizedBox(width: 8),
                                Expanded(
                                  child: GestureDetector(
                                    onTap: _openMobileOmnibar,
                                    onDoubleTap: tab.isStartPage
                                        ? null
                                        : () {
                                            HapticFeedback.lightImpact();
                                            c.scrollToTopActive();
                                          },
                                    onHorizontalDragUpdate: (d) {
                                      if (c.tabs.length < 2) return;
                                      setState(() {
                                        _pillSwipeDx = (_pillSwipeDx + d.delta.dx).clamp(-42.0, 42.0);
                                      });
                                    },
                                    onHorizontalDragEnd: (d) {
                                      final vx = d.primaryVelocity ?? 0;
                                      final dx = _pillSwipeDx;
                                      setState(() => _pillSwipeDx = 0);
                                      if (c.tabs.length < 2) return;
                                      if (dx < -22 || vx < -320) {
                                        HapticFeedback.lightImpact();
                                        c.switchAdjacentTab(1);
                                      } else if (dx > 22 || vx > 320) {
                                        HapticFeedback.lightImpact();
                                        c.switchAdjacentTab(-1);
                                      }
                                    },
                                    onHorizontalDragCancel: () => setState(() => _pillSwipeDx = 0),
                                    child: AnimatedContainer(
                                      duration: _pillSwipeDx == 0 ? const Duration(milliseconds: 180) : Duration.zero,
                                      curve: Curves.easeOutCubic,
                                      transform: Matrix4.translationValues(_pillSwipeDx * 0.45, 0, 0),
                                      child: ClipRRect(
                                        borderRadius: BorderRadius.circular(AurexRadii.capsule),
                                        child: BackdropFilter(
                                          filter: ImageFilter.blur(sigmaX: 16, sigmaY: 16),
                                          child: Container(
                                            height: pillH,
                                            padding: const EdgeInsets.symmetric(horizontal: 13),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(AurexRadii.capsule),
                                              color: p.glass.withValues(alpha: p.dark ? 0.78 : 0.88),
                                              border: Border.all(
                                                color: tab.isPrivate
                                                    ? p.purple.withValues(alpha: 0.45)
                                                    : (p.dark ? Colors.white.withValues(alpha: 0.18) : const Color(0xFF0F172A).withValues(alpha: 0.10)),
                                                width: 0.9,
                                              ),
                                            ),
                                            child: Row(
                                              children: [
                                                // Tap Shield icon to open Per-Site Shield Control Center!
                                                GestureDetector(
                                                  onTap: tab.isStartPage
                                                      ? null
                                                      : () => showSiteShieldSheet(context, c, onToast: _toast),
                                                  child: Padding(
                                                    padding: const EdgeInsets.only(right: 8),
                                                    child: Icon(
                                                      tab.isPrivate
                                                          ? Icons.visibility_off_rounded
                                                          : (tab.isStartPage
                                                              ? Icons.search_rounded
                                                              : (siteShieldOn ? Icons.shield_rounded : Icons.shield_outlined)),
                                                      size: 16.5,
                                                      color: tab.isPrivate
                                                          ? p.purple
                                                          : (tab.isStartPage
                                                              ? p.accent
                                                              : (siteShieldOn ? p.goodText : p.warnText)),
                                                    ),
                                                  ),
                                                ),
                                                Expanded(
                                                  child: Text(
                                                    tab.isStartPage
                                                        ? 'Search or enter URL'
                                                        : (tab.host.isNotEmpty ? tab.host : tab.url),
                                                    maxLines: 1,
                                                    overflow: TextOverflow.ellipsis,
                                                    style: TextStyle(
                                                      color: tab.isStartPage ? p.textTertiary : p.textPrimary,
                                                      fontSize: 13.8,
                                                      fontWeight: FontWeight.w600,
                                                    ),
                                                  ),
                                                ),
                                                if (tab.isMuted && !tab.isStartPage)
                                                  Padding(
                                                    padding: const EdgeInsets.only(right: 5),
                                                    child: Icon(Icons.volume_off_rounded, size: 16, color: p.badText),
                                                  ),
                                                if (tab.media.isNotEmpty && c.builtInPlayerEnabled)
                                                  GestureDetector(
                                                    onTap: () => showLibrarySheet(context, c, initialTab: 3),
                                                    child: Padding(
                                                      padding: const EdgeInsets.only(right: 6),
                                                      child: Icon(Icons.play_circle_fill_rounded, size: 19, color: p.purple),
                                                    ),
                                                  ),
                                                if (!tab.isStartPage)
                                                  GestureDetector(
                                                    onTap: () => c.reloadOrStopActive(),
                                                    child: Icon(
                                                      tab.isLoading ? Icons.close_rounded : Icons.refresh_rounded,
                                                      size: 18,
                                                      color: p.textSecondary,
                                                    ),
                                                  ),
                                              ],
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 8),
                                GlowPress(
                                  onTap: () => showTabSwitcherSheet(context, c),
                                  child: Container(
                                    width: btnSize,
                                    height: btnSize,
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      color: p.glass.withValues(alpha: p.dark ? 0.80 : 0.88),
                                      border: Border.all(color: p.separator, width: 0.9),
                                    ),
                                    alignment: Alignment.center,
                                    child: Container(
                                      width: 22,
                                      height: 22,
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(6),
                                        border: Border.all(
                                          color: tab.isPrivate ? p.purple : p.textPrimary,
                                          width: 1.7,
                                        ),
                                      ),
                                      alignment: Alignment.center,
                                      child: Text(
                                        '${tab.isPrivate ? c.privateTabs.length : c.workspaceNormalTabs.length}',
                                        style: TextStyle(
                                          color: tab.isPrivate ? p.purple : p.textPrimary,
                                          fontSize: 11,
                                          fontWeight: FontWeight.w800,
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 8),
                                GlassIconButton(
                                  icon: Icons.more_horiz_rounded,
                                  size: btnSize,
                                  iconSize: 22,
                                  onTap: () => _showBrowserMenuSheet(context),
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
    );
  }

  // ── DESKTOP LAYOUT (macOS / Windows / Linux >= 840dp) with Workspaces + Split-View ──
  Widget _buildDesktopLayout(
    BuildContext context,
    AurexPalette p,
    BrowserController c,
    BrowserTab tab,
    Widget tabContent,
    double totalWidth,
  ) {
    final bookmarked = !tab.isStartPage && c.isBookmarked(tab.url);
    final siteShieldOn = c.isAdBlockEnabledForHost(tab.host);
    final split = totalWidth >= 960 ? c.splitTab : null;
    final sidebarTabs = tab.isPrivate ? c.privateTabs : c.workspaceNormalTabs;

    Widget viewport;
    if (split != null) {
      viewport = LayoutBuilder(
        builder: (_, constraints) {
          final maxW = constraints.maxWidth;
          final leftW = (maxW * _splitRatio).clamp(280.0, maxW - 280.0);
          return Row(
            children: [
              SizedBox(
                width: leftW - 5,
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(AurexRadii.card),
                  child: tabContent,
                ),
              ),
              MouseRegion(
                cursor: SystemMouseCursors.resizeColumn,
                child: GestureDetector(
                  onHorizontalDragUpdate: (d) {
                    setState(() {
                      _splitRatio = (_splitRatio + d.delta.dx / maxW).clamp(0.28, 0.72);
                    });
                  },
                  child: Container(
                    width: 10,
                    color: Colors.transparent,
                    alignment: Alignment.center,
                    child: Container(
                      width: 3.5,
                      height: 54,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: p.accent.withValues(alpha: 0.55),
                      ),
                    ),
                  ),
                ),
              ),
              Expanded(
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(AurexRadii.card),
                  child: Column(
                    children: [
                      Container(
                        height: 34,
                        padding: const EdgeInsets.symmetric(horizontal: 10),
                        color: p.glass.withValues(alpha: p.dark ? 0.84 : 0.92),
                        child: Row(
                          children: [
                            SiteFaviconAvatar(host: split.host, title: split.title, size: 18, radius: 5),
                            const SizedBox(width: 7),
                            Expanded(
                              child: Text(
                                split.title,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600),
                              ),
                            ),
                            GestureDetector(
                              onTap: () {
                                final oldActive = c.activeTabId;
                                c.selectTab(split.id);
                                c.openSplitTab(oldActive);
                              },
                              child: Padding(
                                padding: const EdgeInsets.symmetric(horizontal: 6),
                                child: Icon(Icons.swap_horiz_rounded, size: 16, color: p.accent),
                              ),
                            ),
                            GestureDetector(
                              onTap: () => c.closeSplitTab(),
                              child: Icon(Icons.close_rounded, size: 16, color: p.textSecondary),
                            ),
                          ],
                        ),
                      ),
                      Expanded(
                        child: _buildSingleTabSurface(split, c, isDesktop: true),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          );
        },
      );
    } else {
      viewport = ClipRRect(
        borderRadius: BorderRadius.circular(AurexRadii.card),
        child: tabContent,
      );
    }

    return Scaffold(
      backgroundColor: Colors.transparent,
      body: DaybreakBackdrop(
        glowStrength: c.bgGlow,
        privateTint: tab.isPrivate,
        child: SafeArea(
          child: Row(
            children: [
              if (_sidebarOpen && !tab.webAppMode)
                Container(
                  width: 256,
                  margin: const EdgeInsets.fromLTRB(10, 10, 0, 10),
                  child: GlassCard(
                    radius: AurexRadii.card,
                    padding: const EdgeInsets.all(12),
                    child: Column(
                      children: [
                        Row(
                          children: [
                            ClipRRect(
                              borderRadius: BorderRadius.circular(8),
                              child: Image.asset('assets/logo.png', width: 26, height: 26),
                            ),
                            const SizedBox(width: 9),
                            Expanded(
                              child: Text(
                                'Aurex Browser',
                                style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w800),
                              ),
                            ),
                            GlassIconButton(
                              icon: Icons.visibility_off_rounded,
                              size: 30,
                              iconSize: 15,
                              tint: p.purple,
                              tooltip: 'New Private Tab',
                              onTap: () => c.openNewTab(isPrivate: true),
                            ),
                            const SizedBox(width: 5),
                            GlassIconButton(
                              icon: Icons.add_rounded,
                              size: 30,
                              iconSize: 17,
                              accent: true,
                              tooltip: 'New Tab',
                              onTap: () => c.openNewTab(),
                            ),
                          ],
                        ),

                        // Workspace Switcher Pills inside Desktop Sidebar
                        const SizedBox(height: 10),
                        SizedBox(
                          height: 28,
                          child: ListView(
                            scrollDirection: Axis.horizontal,
                            children: c.workspaces.map((ws) {
                              final sel = !tab.isPrivate && ws.id == c.activeWorkspaceId;
                              final col = Color(ws.colorValue);
                              return Padding(
                                padding: const EdgeInsets.only(right: 5),
                                child: GestureDetector(
                                  onTap: () => c.selectWorkspace(ws.id),
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 9),
                                    alignment: Alignment.center,
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(999),
                                      color: sel ? col : col.withValues(alpha: 0.14),
                                    ),
                                    child: Text(
                                      ws.name,
                                      style: TextStyle(
                                        color: sel ? Colors.white : p.textPrimary,
                                        fontSize: 11.2,
                                        fontWeight: sel ? FontWeight.w700 : FontWeight.w600,
                                      ),
                                    ),
                                  ),
                                ),
                              );
                            }).toList(),
                          ),
                        ),

                        const SizedBox(height: 10),
                        Expanded(
                          child: ListView.builder(
                            itemCount: sidebarTabs.length,
                            itemBuilder: (_, idx) {
                              final t = sidebarTabs[idx];
                              final active = t.id == c.activeTabId;
                              return Padding(
                                padding: const EdgeInsets.only(bottom: 5),
                                child: GlowPress(
                                  pressScale: 0.98,
                                  onTap: () => c.selectTab(t.id),
                                  onLongPress: !t.isPrivate ? () => c.togglePinTab(t.id) : null,
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 8),
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(13),
                                      color: active
                                          ? (t.isPrivate ? p.purple : p.accent).withValues(alpha: p.dark ? 0.24 : 0.14)
                                          : Colors.transparent,
                                      border: Border.all(
                                        color: active
                                            ? (t.isPrivate ? p.purple : p.accent).withValues(alpha: 0.50)
                                            : Colors.transparent,
                                      ),
                                    ),
                                    child: Row(
                                      children: [
                                        SiteFaviconAvatar(host: t.host, title: t.title, size: 22, radius: 6),
                                        const SizedBox(width: 8),
                                        Expanded(
                                          child: Text(
                                            t.title,
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(
                                              color: active ? p.textPrimary : p.textSecondary,
                                              fontSize: 12.8,
                                              fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                                            ),
                                          ),
                                        ),
                                        if (t.groupTag.isNotEmpty)
                                          Container(
                                            margin: const EdgeInsets.only(right: 4),
                                            width: 7,
                                            height: 7,
                                            decoration: BoxDecoration(
                                              shape: BoxShape.circle,
                                              color: Color(TabGroupTag.colorFor(t.groupTag)),
                                            ),
                                          ),
                                        if (t.isPinned)
                                          Padding(
                                            padding: const EdgeInsets.only(right: 4),
                                            child: Icon(Icons.push_pin_rounded, size: 13, color: p.warn),
                                          ),
                                        if (t.isMuted)
                                          Padding(
                                            padding: const EdgeInsets.only(right: 4),
                                            child: Icon(Icons.volume_off_rounded, size: 13, color: p.badText),
                                          ),
                                        GestureDetector(
                                          onTap: () => c.closeTab(t.id),
                                          child: Icon(Icons.close_rounded, size: 15, color: p.textTertiary),
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              );
                            },
                          ),
                        ),
                        if (c.recentlyClosedTabs.isNotEmpty) ...[
                          TextButton.icon(
                            icon: Icon(Icons.restore_rounded, size: 15, color: p.accent),
                            label: Text('Reopen Closed Tab', style: TextStyle(color: p.accent, fontSize: 12, fontWeight: FontWeight.w700)),
                            onPressed: () => c.reopenLastClosedTab(),
                          ),
                        ],
                        Divider(height: 1, color: p.separator),
                        const SizedBox(height: 8),
                        Row(
                          mainAxisAlignment: MainAxisAlignment.spaceAround,
                          children: [
                            GlassIconButton(
                              icon: Icons.bookmarks_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Bookmarks',
                              onTap: () => showLibrarySheet(context, c, initialTab: 0),
                            ),
                            GlassIconButton(
                              icon: Icons.history_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'History & Watch History',
                              onTap: () => showLibrarySheet(context, c, initialTab: 1),
                            ),
                            GlassIconButton(
                              icon: Icons.download_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Downloads',
                              onTap: () => showLibrarySheet(context, c, initialTab: 2),
                            ),
                            GlassIconButton(
                              icon: Icons.rss_feed_rounded,
                              size: 34,
                              iconSize: 16,
                              tint: tab.discoveredFeeds.isNotEmpty ? p.warn : p.textPrimary,
                              tooltip: 'RSS Feeds (Cmd/Ctrl+Shift+R)',
                              onTap: () => showFeedsSheet(context, c, onToast: _toast),
                            ),
                            GlassIconButton(
                              icon: Icons.layers_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Saved Sessions (Cmd/Ctrl+Shift+L)',
                              onTap: () => showSavedSessionsSheet(context, c, onToast: _toast),
                            ),
                            GlassIconButton(
                              icon: Icons.description_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Open Offline Doc',
                              onTap: _openOfflineDocument,
                            ),
                            GlassIconButton(
                              icon: Icons.settings_rounded,
                              size: 34,
                              iconSize: 16,
                              tooltip: 'Settings',
                              onTap: () => Navigator.push(
                                context,
                                MaterialPageRoute(builder: (_) => BrowserSettingsScreen(controller: c)),
                              ),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                ),

              Expanded(
                child: Stack(
                  children: [
                    Column(
                      children: [
                        if (!tab.webAppMode)
                          Padding(
                            padding: const EdgeInsets.fromLTRB(10, 10, 10, 8),
                            child: GlassCard(
                              radius: AurexRadii.capsule,
                              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                              child: Row(
                                children: [
                                  GlassIconButton(
                                    icon: Icons.view_sidebar_rounded,
                                    size: 34,
                                    iconSize: 17,
                                    tooltip: 'Toggle Sidebar',
                                    onTap: () => setState(() => _sidebarOpen = !_sidebarOpen),
                                  ),
                                  const SizedBox(width: 6),
                                  GlassIconButton(
                                    icon: Icons.chevron_left_rounded,
                                    size: 34,
                                    iconSize: 20,
                                    onTap: tab.isStartPage ? null : () => c.goBackActive(),
                                  ),
                                  const SizedBox(width: 4),
                                  GlassIconButton(
                                    icon: Icons.chevron_right_rounded,
                                    size: 34,
                                    iconSize: 20,
                                    onTap: tab.canGoForward ? () => c.goForwardActive() : null,
                                  ),
                                  const SizedBox(width: 4),
                                  GlassIconButton(
                                    icon: tab.isLoading ? Icons.close_rounded : Icons.refresh_rounded,
                                    size: 34,
                                    iconSize: 17,
                                    onTap: tab.isStartPage ? null : () => c.reloadOrStopActive(),
                                  ),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: Container(
                                      height: 36,
                                      padding: const EdgeInsets.symmetric(horizontal: 12),
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                        border: Border.all(color: p.separator),
                                      ),
                                      child: Row(
                                        children: [
                                          GestureDetector(
                                            onTap: tab.isStartPage
                                                ? null
                                                : () => showSiteShieldSheet(context, c, onToast: _toast),
                                            child: Icon(
                                              tab.isStartPage
                                                  ? Icons.search_rounded
                                                  : (siteShieldOn ? Icons.shield_rounded : Icons.shield_outlined),
                                              size: 16,
                                              color: tab.isStartPage
                                                  ? p.textTertiary
                                                  : (siteShieldOn ? p.goodText : p.warnText),
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          Expanded(
                                            child: TextField(
                                              controller: _omnibarCtrl,
                                              focusNode: _omnibarFocus,
                                              onChanged: (v) => _onOmnibarChanged(v, isDesktop: true),
                                              onSubmitted: _submitOmnibar,
                                              style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                                              decoration: InputDecoration(
                                                hintText: 'Search ${c.searchEngine.label}, URL, or !yt !gh !lc…',
                                                hintStyle: TextStyle(color: p.textTertiary, fontSize: 13.5),
                                                border: InputBorder.none,
                                                isDense: true,
                                              ),
                                            ),
                                          ),
                                          if (tab.zoomPercent != 100 && !tab.isStartPage)
                                            GestureDetector(
                                              onTap: () => c.setZoomActive(100),
                                              child: Padding(
                                                padding: const EdgeInsets.only(right: 6),
                                                child: Text(
                                                  '${tab.zoomPercent}%',
                                                  style: TextStyle(color: p.accent, fontSize: 11, fontWeight: FontWeight.w700),
                                                ),
                                              ),
                                            ),
                                          if (tab.blockedCount > 0)
                                            Padding(
                                              padding: const EdgeInsets.only(right: 6),
                                              child: Text(
                                                '${tab.blockedCount} blocked',
                                                style: TextStyle(color: p.goodText, fontSize: 11, fontWeight: FontWeight.w700),
                                              ),
                                            ),
                                        ],
                                      ),
                                    ),
                                  ),
                                  const SizedBox(width: 8),
                                  if (c.focusActive) ...[
                                    GlowPress(
                                      onTap: () => showFocusTimerSheet(context, c, onToast: _toast),
                                      child: Container(
                                        height: 34,
                                        padding: const EdgeInsets.symmetric(horizontal: 10),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.good.withValues(alpha: 0.20),
                                          border: Border.all(color: p.good.withValues(alpha: 0.45)),
                                        ),
                                        child: Row(
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            Icon(Icons.self_improvement_rounded, size: 15, color: p.goodText),
                                            const SizedBox(width: 5),
                                            Text(
                                              c.focusTimeFormatted,
                                              style: TextStyle(color: p.goodText, fontSize: 12, fontWeight: FontWeight.w800, fontFamily: 'monospace'),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 5),
                                  ] else ...[
                                    GlassIconButton(
                                      icon: Icons.self_improvement_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Focus Mode (Cmd/Ctrl+Shift+F)',
                                      onTap: () => showFocusTimerSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                  ],
                                  GlassIconButton(
                                    icon: Icons.bolt_rounded,
                                    size: 34,
                                    iconSize: 18,
                                    tint: p.warn,
                                    tooltip: 'Command Palette (Cmd/Ctrl+K)',
                                    onTap: _openCommandPalette,
                                  ),
                                  const SizedBox(width: 5),
                                  if (totalWidth >= 960) ...[
                                    GlassIconButton(
                                      icon: Icons.vertical_split_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: split != null ? p.accent : p.textPrimary,
                                      tooltip: split != null ? 'Close Split View' : 'Split View (Cmd/Ctrl+\\)',
                                      onTap: () => split != null ? c.closeSplitTab() : c.openSplitTab(),
                                    ),
                                    const SizedBox(width: 5),
                                  ],
                                  if (!tab.isStartPage) ...[
                                    GlassIconButton(
                                      icon: Icons.toc_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Outline & SEO (Cmd/Ctrl+Shift+O)',
                                      onTap: () => showPageOutlineSeoSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.auto_awesome_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: p.purple,
                                      tooltip: 'Aurex AI Assistant (Cmd/Ctrl+J)',
                                      onTap: () => showAiAssistantSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.radar_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Page Grabber (Cmd/Ctrl+Shift+G)',
                                      onTap: () => showPageGrabberSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.translate_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: tab.translatedLang.isNotEmpty ? p.accent : p.textPrimary,
                                      tooltip: 'Translate Webpage',
                                      onTap: () => showTranslateSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.sticky_note_2_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: c.notesForHost(tab.host).isNotEmpty ? p.warn : p.textPrimary,
                                      tooltip: 'Page Notes (Cmd/Ctrl+Shift+M)',
                                      onTap: () => showPageNotesSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.qr_code_2_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'QR Link Handoff (Cmd/Ctrl+Shift+Q)',
                                      onTap: () => showQrHandoffSheet(context, c, onToast: _toast),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.article_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Reader Mode',
                                      onTap: _openReaderMode,
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.find_in_page_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: _findBarOpen ? p.accent : p.textPrimary,
                                      tooltip: 'Find in Page (Cmd/Ctrl+F)',
                                      onTap: _findBarOpen ? _closeFindBar : _openFindBar,
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.terminal_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Aurex DevTools (Cmd/Ctrl+Shift+I)',
                                      onTap: () => showDevToolsSheet(context, c),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: bookmarked ? Icons.star_rounded : Icons.star_outline_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tint: bookmarked ? p.warn : p.textPrimary,
                                      tooltip: 'Bookmark Page',
                                      onTap: () => c.toggleBookmarkForActive(),
                                    ),
                                    const SizedBox(width: 5),
                                    GlassIconButton(
                                      icon: Icons.screenshot_rounded,
                                      size: 34,
                                      iconSize: 17,
                                      tooltip: 'Scrolling Screenshot',
                                      onTap: () => _takeScreenshot(fullPage: true),
                                    ),
                                    const SizedBox(width: 5),
                                  ],
                                  if (tab.media.isNotEmpty)
                                    GlassIconButton(
                                      icon: Icons.play_circle_fill_rounded,
                                      size: 34,
                                      iconSize: 18,
                                      tint: p.purple,
                                      tooltip: '${tab.media.length} media streams detected',
                                      onTap: () => showLibrarySheet(context, c, initialTab: 3),
                                    ),
                                ],
                              ),
                            ),
                          ),
                        if (_findBarOpen && !tab.isStartPage)
                          Align(
                            alignment: Alignment.centerRight,
                            child: Padding(
                              padding: const EdgeInsets.fromLTRB(10, 0, 14, 8),
                              child: ConstrainedBox(
                                constraints: const BoxConstraints(maxWidth: 380),
                                child: _buildFindOverlayBar(p),
                              ),
                            ),
                          ),
                        if (tab.isLoading && !tab.isStartPage)
                          Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 14),
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(999),
                              child: LinearProgressIndicator(
                                value: tab.progress > 0.05 ? tab.progress : null,
                                minHeight: 2.5,
                                backgroundColor: Colors.transparent,
                                valueColor: AlwaysStoppedAnimation(p.accent),
                              ),
                            ),
                          ),
                        Expanded(
                          child: Padding(
                            padding: const EdgeInsets.fromLTRB(10, 0, 10, 10),
                            child: viewport,
                          ),
                        ),
                      ],
                    ),

                    // Floating Desktop Smart Omnibar Suggestions Dropdown
                    if (_desktopSuggestionsOpen && _suggestions.isNotEmpty)
                      Positioned(
                        left: 140,
                        right: 140,
                        top: 64,
                        child: _buildSuggestionsCard(p),
                      ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ContextActionRow extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final VoidCallback onTap;

  const _ContextActionRow({
    required this.icon,
    required this.color,
    required this.label,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return InkWell(
      borderRadius: BorderRadius.circular(14),
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 9, horizontal: 4),
        child: Row(
          children: [
            SquircleIcon(icon: icon, color: color, size: 30),
            const SizedBox(width: 12),
            Expanded(
              child: Text(label, style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w600)),
            ),
            Icon(Icons.chevron_right_rounded, size: 18, color: p.textTertiary),
          ],
        ),
      ),
    );
  }
}

class _MenuTile extends StatelessWidget {
  final IconData icon;
  final Color color;
  final String label;
  final VoidCallback onTap;

  const _MenuTile({
    required this.icon,
    required this.color,
    required this.label,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GlowPress(
      onTap: onTap,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          SquircleIcon(icon: icon, color: color, size: 42),
          const SizedBox(height: 6),
          Text(
            label,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w600),
          ),
        ],
      ),
    );
  }
}

class _ToggleChip extends StatelessWidget {
  final IconData icon;
  final String label;
  final bool active;
  final VoidCallback onTap;

  const _ToggleChip({
    required this.icon,
    required this.label,
    required this.active,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GlowPress(
      onTap: onTap,
      child: Container(
        height: 42,
        padding: const EdgeInsets.symmetric(horizontal: 10),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(999),
          color: active ? p.accent : p.glass.withValues(alpha: p.dark ? 0.65 : 0.80),
          border: Border.all(color: active ? Colors.white.withValues(alpha: 0.35) : p.separator),
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon, size: 16, color: active ? Colors.white : p.textPrimary),
            const SizedBox(width: 6),
            Flexible(
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: active ? Colors.white : p.textPrimary,
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _NewTabIntent extends Intent {
  const _NewTabIntent();
}

class _ReopenTabIntent extends Intent {
  const _ReopenTabIntent();
}

class _NewPrivateTabIntent extends Intent {
  const _NewPrivateTabIntent();
}

class _CloseTabIntent extends Intent {
  const _CloseTabIntent();
}

class _FocusOmnibarIntent extends Intent {
  const _FocusOmnibarIntent();
}

class _ReloadIntent extends Intent {
  const _ReloadIntent();
}

class _CommandPaletteIntent extends Intent {
  const _CommandPaletteIntent();
}

class _BookmarkIntent extends Intent {
  const _BookmarkIntent();
}

class _PrintIntent extends Intent {
  const _PrintIntent();
}

class _SaveReadingIntent extends Intent {
  const _SaveReadingIntent();
}

class _NotesIntent extends Intent {
  const _NotesIntent();
}

class _QrIntent extends Intent {
  const _QrIntent();
}

class _GrabberIntent extends Intent {
  const _GrabberIntent();
}

class _SessionsIntent extends Intent {
  const _SessionsIntent();
}

class _FeedsIntent extends Intent {
  const _FeedsIntent();
}

class _FocusIntent extends Intent {
  const _FocusIntent();
}

class _ShortcutsHelpIntent extends Intent {
  const _ShortcutsHelpIntent();
}

class _PrivacyDashIntent extends Intent {
  const _PrivacyDashIntent();
}

class _AiAssistantIntent extends Intent {
  const _AiAssistantIntent();
}

class _TableExportIntent extends Intent {
  const _TableExportIntent();
}

class _OutlineSeoIntent extends Intent {
  const _OutlineSeoIntent();
}

class _PageWatcherIntent extends Intent {
  const _PageWatcherIntent();
}

class _SnippetsIntent extends Intent {
  const _SnippetsIntent();
}

class _JumpTabIntent extends Intent {
  final int index;
  const _JumpTabIntent(this.index);
}

class _FindIntent extends Intent {
  const _FindIntent();
}

class _DevToolsIntent extends Intent {
  const _DevToolsIntent();
}

class _ToggleSplitIntent extends Intent {
  const _ToggleSplitIntent();
}

class _PrevTabIntent extends Intent {
  const _PrevTabIntent();
}

class _NextTabIntent extends Intent {
  const _NextTabIntent();
}

class _ZoomInIntent extends Intent {
  const _ZoomInIntent();
}

class _ZoomOutIntent extends Intent {
  const _ZoomOutIntent();
}

class _ZoomResetIntent extends Intent {
  const _ZoomResetIntent();
}
