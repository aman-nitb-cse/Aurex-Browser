import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/doc_parser.dart';
import '../core/native_bridge.dart';
import '../engine/aurex_web_engine.dart';
import 'doc_viewer_screen.dart';
import 'glass_theme.dart';
import 'library_sheets.dart';
import 'start_page.dart';

class BrowserShell extends StatefulWidget {
  final BrowserController controller;
  const BrowserShell({super.key, required this.controller});

  @override
  State<BrowserShell> createState() => _BrowserShellState();
}

class _BrowserShellState extends State<BrowserShell> {
  final TextEditingController _omnibarCtrl = TextEditingController();
  final FocusNode _omnibarFocus = FocusNode();
  final TextEditingController _findCtrl = TextEditingController();
  final FocusNode _findFocus = FocusNode();

  bool _mobileOmnibarOpen = false;
  bool _findBarOpen = false;
  bool _menuOpen = false;
  FindResult _findResult = const FindResult();

  // Safari-style macOS Auto-Hide Top Chrome (Toolbar + Horizontal Tabs)
  bool _desktopChromeVisible = true;
  bool _cursorInTopChrome = false;
  Timer? _chromeHideTimer;

  double _pillSwipeDx = 0;

  @override
  void initState() {
    super.initState();
    _omnibarFocus.addListener(_onOmnibarFocusChanged);
    widget.controller.addListener(_onControllerSync);
  }

  @override
  void dispose() {
    _chromeHideTimer?.cancel();
    widget.controller.removeListener(_onControllerSync);
    _omnibarFocus.removeListener(_onOmnibarFocusChanged);
    _omnibarCtrl.dispose();
    _omnibarFocus.dispose();
    _findCtrl.dispose();
    _findFocus.dispose();
    super.dispose();
  }

  void _onControllerSync() {
    final tab = widget.controller.activeTab;
    if (!_omnibarFocus.hasFocus && _omnibarCtrl.text != tab.url) {
      _omnibarCtrl.text = tab.url;
    }
    if ((tab.isStartPage || !widget.controller.autoHideDesktopToolbar) && !_desktopChromeVisible) {
      _chromeHideTimer?.cancel();
      if (mounted) setState(() => _desktopChromeVisible = true);
    }
  }

  void _onOmnibarFocusChanged() {
    if (_omnibarFocus.hasFocus) {
      _revealDesktopChrome();
    } else {
      if (_mobileOmnibarOpen && mounted) {
        setState(() => _mobileOmnibarOpen = false);
      }
      if (!_cursorInTopChrome) {
        _scheduleHideDesktopChrome();
      }
    }
  }

  void _revealDesktopChrome() {
    _chromeHideTimer?.cancel();
    if (!_desktopChromeVisible && mounted) {
      setState(() => _desktopChromeVisible = true);
    }
  }

  void _scheduleHideDesktopChrome() {
    _chromeHideTimer?.cancel();
    final c = widget.controller;
    final tab = c.activeTab;
    if (!c.autoHideDesktopToolbar ||
        tab.isStartPage ||
        _omnibarFocus.hasFocus ||
        _findBarOpen ||
        _menuOpen ||
        _cursorInTopChrome) {
      return;
    }
    _chromeHideTimer = Timer(const Duration(milliseconds: 240), () {
      if (!mounted) return;
      final cur = widget.controller.activeTab;
      if (widget.controller.autoHideDesktopToolbar &&
          !cur.isStartPage &&
          !_omnibarFocus.hasFocus &&
          !_findBarOpen &&
          !_menuOpen &&
          !_cursorInTopChrome) {
        setState(() => _desktopChromeVisible = false);
      }
    });
  }

  void _toast(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          content: Text(msg),
          behavior: SnackBarBehavior.floating,
          duration: const Duration(seconds: 2),
        ),
      );
  }

  void _openMobileOmnibar() {
    final tab = widget.controller.activeTab;
    _omnibarCtrl.text = tab.url;
    _omnibarCtrl.selection = TextSelection(baseOffset: 0, extentOffset: _omnibarCtrl.text.length);
    setState(() => _mobileOmnibarOpen = true);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && _mobileOmnibarOpen) _omnibarFocus.requestFocus();
    });
  }

  void _focusDesktopOmnibar() {
    _revealDesktopChrome();
    final tab = widget.controller.activeTab;
    _omnibarCtrl.text = tab.url;
    _omnibarCtrl.selection = TextSelection(baseOffset: 0, extentOffset: _omnibarCtrl.text.length);
    _omnibarFocus.requestFocus();
  }

  void _submitOmnibar(String raw) {
    final trimmed = raw.trim();
    _omnibarFocus.unfocus();
    setState(() => _mobileOmnibarOpen = false);
    if (trimmed.isEmpty) return;
    widget.controller.navigateActive(trimmed);
  }

  void _openFindBar() {
    if (widget.controller.activeTab.isStartPage) {
      _toast('Open a webpage first to search inside it');
      return;
    }
    _revealDesktopChrome();
    setState(() {
      _findBarOpen = true;
      _findResult = const FindResult();
    });
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _findFocus.requestFocus();
    });
  }

  Future<void> _closeFindBar() async {
    _findFocus.unfocus();
    _findCtrl.clear();
    await widget.controller.clearFindActive();
    if (mounted) {
      setState(() {
        _findBarOpen = false;
        _findResult = const FindResult();
      });
    }
    _scheduleHideDesktopChrome();
  }

  Future<void> _runFindQuery(String q) async {
    final res = await widget.controller.findInPageActive(q);
    if (mounted) setState(() => _findResult = res);
  }

  Future<void> _stepFind(int delta) async {
    final res = await widget.controller.stepFindActive(delta);
    if (mounted) setState(() => _findResult = res);
  }

  Future<void> _openOfflineDocument() async {
    final picked = await NativeBridge.pickFile();
    if (picked == null || picked.bytes.isEmpty || !mounted) return;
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
    _toast(fullPage ? 'Capturing scrolling screenshot…' : 'Capturing screenshot…');
    final saved = await widget.controller.captureActiveScreenshot(fullPage: fullPage);
    _toast(saved != null ? 'Saved: $saved' : 'Could not capture screenshot');
  }

  Future<void> _pinCurrentSiteShortcut() async {
    final tab = widget.controller.activeTab;
    if (tab.isStartPage) {
      _toast('Open a website first to pin as a Web-App shortcut');
      return;
    }
    final ok = await NativeBridge.pinWebAppShortcut(
      title: tab.title.isNotEmpty ? tab.title : tab.host,
      url: tab.url,
    );
    _toast(ok ? 'Shortcut prompt sent to Home Screen' : 'Pin shortcuts are supported on Android');
  }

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
                url,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(color: p.textSecondary, fontSize: 12.2, fontWeight: FontWeight.w500),
              ),
              const SizedBox(height: 12),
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
                icon: Icons.tab_rounded,
                color: p.teal,
                label: 'Open in Background Tab',
                onTap: () {
                  Navigator.pop(ctx);
                  c.openNewTab(url: url, isPrivate: c.activeTab.isPrivate, switchTo: false);
                  _toast('Opened in background tab');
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
                label: isImage ? 'Download Image' : 'Download Link',
                onTap: () {
                  Navigator.pop(ctx);
                  c.startDownload(url);
                  _toast('Download started');
                },
              ),
              _ContextActionRow(
                icon: Icons.copy_rounded,
                color: p.indigo,
                label: 'Copy Link Address',
                onTap: () {
                  Navigator.pop(ctx);
                  Clipboard.setData(ClipboardData(text: url));
                  _toast('Link copied');
                },
              ),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _showBrowserMenuSheet(BuildContext context) async {
    final c = widget.controller;
    final p = AurexPalette.of(context);
    setState(() => _menuOpen = true);

    try {
      await showModalBottomSheet<void>(
        context: context,
        isScrollControlled: true,
        useSafeArea: true,
        backgroundColor: Colors.transparent,
        builder: (ctx) {
          final tab = c.activeTab;
          final bookmarked = !tab.isStartPage && c.isBookmarked(tab.url);
          final mq = MediaQuery.of(ctx);

          return Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: mq.size.height * 0.80, maxWidth: 480),
              child: GlassCard(
                radius: AurexRadii.window,
                optical: true,
                opacityOverride: p.dark ? 0.92 : 0.96,
                padding: const EdgeInsets.fromLTRB(14, 10, 14, 16),
                child: SingleChildScrollView(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Container(
                        width: 38,
                        height: 4.5,
                        margin: const EdgeInsets.only(bottom: 14),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.textTertiary.withValues(alpha: 0.4),
                        ),
                      ),
                      GridView.count(
                        shrinkWrap: true,
                        physics: const NeverScrollableScrollPhysics(),
                        crossAxisCount: 4,
                        crossAxisSpacing: 8,
                        mainAxisSpacing: 12,
                        childAspectRatio: 0.92,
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
                              _toast(bookmarked ? 'Removed bookmark' : 'Bookmarked');
                            },
                          ),
                          _MenuTile(
                            icon: Icons.bookmarks_rounded,
                            color: p.indigo,
                            label: 'Library',
                            onTap: () {
                              Navigator.pop(ctx);
                              showLibrarySheet(context, c, initialTab: 0);
                            },
                          ),
                          _MenuTile(
                            icon: Icons.history_rounded,
                            color: p.teal,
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
                            icon: Icons.find_in_page_rounded,
                            color: p.accent,
                            label: 'Find',
                            onTap: () {
                              Navigator.pop(ctx);
                              _openFindBar();
                            },
                          ),
                          _MenuTile(
                            icon: Icons.desktop_mac_rounded,
                            color: tab.desktopMode ? p.accent : p.textTertiary,
                            label: 'Desktop',
                            onTap: () {
                              Navigator.pop(ctx);
                              c.toggleDesktopModeActive();
                            },
                          ),
                          _MenuTile(
                            icon: Icons.auto_fix_high_rounded,
                            color: tab.elementZapperActive ? p.accent : p.warn,
                            label: 'Hide Items',
                            onTap: () {
                              Navigator.pop(ctx);
                              c.toggleElementZapperActive();
                              _toast(c.activeTab.elementZapperActive
                                  ? 'Tap any ad/banner to hide it'
                                  : 'Hide Items turned off');
                            },
                          ),
                          _MenuTile(
                            icon: Icons.dark_mode_rounded,
                            color: c.forceDarkWeb ? p.indigo : p.textTertiary,
                            label: 'Dark Web',
                            onTap: () {
                              Navigator.pop(ctx);
                              c.setForceDarkWeb(!c.forceDarkWeb);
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
                            color: p.indigo,
                            label: 'Open Doc',
                            onTap: () {
                              Navigator.pop(ctx);
                              _openOfflineDocument();
                            },
                          ),
                          _MenuTile(
                            icon: Icons.tune_rounded,
                            color: p.accent,
                            label: 'Toolbar',
                            onTap: () {
                              Navigator.pop(ctx);
                              Navigator.push(
                                context,
                                MaterialPageRoute(builder: (_) => CustomizeToolbarScreen(controller: c)),
                              );
                            },
                          ),
                          _MenuTile(
                            icon: Icons.apps_rounded,
                            color: tab.webAppMode ? p.good : p.textTertiary,
                            label: 'Web-App',
                            onTap: () {
                              Navigator.pop(ctx);
                              c.toggleWebAppModeActive();
                            },
                          ),
                          _MenuTile(
                            icon: Icons.ios_share_rounded,
                            color: p.accent,
                            label: 'Share',
                            onTap: () async {
                              Navigator.pop(ctx);
                              if (tab.isStartPage) return;
                              final ok = await NativeBridge.shareText(tab.url, subject: tab.title);
                              if (!ok) _toast('URL copied');
                            },
                          ),
                          _MenuTile(
                            icon: Icons.settings_rounded,
                            color: p.textSecondary,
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
                    ],
                  ),
                ),
              ),
            ),
          );
        },
      );
    } finally {
      if (mounted) {
        setState(() => _menuOpen = false);
        _scheduleHideDesktopChrome();
      }
    }
  }

  /// Unified Toolbar Button Builder — renders the exact same customizable actions across Android & macOS.
  Widget _buildToolbarActionWidget(
    BuildContext context,
    AurexPalette p,
    BrowserController c,
    BrowserTab tab,
    ToolbarAction action, {
    required double btnSize,
    required bool isDesktop,
  }) {
    final visibleTabsCount = tab.isPrivate ? c.privateTabs.length : c.normalTabs.length;
    final iconSz = isDesktop ? 17.5 : (btnSize <= 36 ? 19.0 : 20.5);

    switch (action) {
      case ToolbarAction.back:
        return GlassIconButton(
          icon: Icons.chevron_left_rounded,
          size: btnSize,
          iconSize: iconSz + 2,
          tooltip: 'Back',
          onTap: tab.isStartPage ? null : () => c.goBackActive(),
        );
      case ToolbarAction.forward:
        return GlassIconButton(
          icon: Icons.chevron_right_rounded,
          size: btnSize,
          iconSize: iconSz + 2,
          tooltip: 'Forward',
          onTap: tab.canGoForward ? () => c.goForwardActive() : null,
        );
      case ToolbarAction.home:
        return GlassIconButton(
          icon: Icons.home_rounded,
          size: btnSize,
          iconSize: iconSz,
          tooltip: 'Start Page',
          onTap: () => c.goHomeActive(),
        );
      case ToolbarAction.reload:
        return GlassIconButton(
          icon: tab.isLoading ? Icons.close_rounded : Icons.refresh_rounded,
          size: btnSize,
          iconSize: iconSz,
          tooltip: tab.isLoading ? 'Stop' : 'Reload',
          onTap: tab.isStartPage ? null : () => c.reloadOrStopActive(),
        );
      case ToolbarAction.bookmarks:
        return GlassIconButton(
          icon: Icons.bookmarks_rounded,
          size: btnSize,
          iconSize: iconSz - 1,
          tooltip: 'Bookmarks',
          onTap: () => showLibrarySheet(context, c, initialTab: 0),
        );
      case ToolbarAction.history:
        return GlassIconButton(
          icon: Icons.history_rounded,
          size: btnSize,
          iconSize: iconSz,
          tooltip: 'History',
          onTap: () => showLibrarySheet(context, c, initialTab: 1),
        );
      case ToolbarAction.downloads:
        return GlassIconButton(
          icon: Icons.download_rounded,
          size: btnSize,
          iconSize: iconSz,
          tooltip: 'Downloads',
          onTap: () => showLibrarySheet(context, c, initialTab: 2),
        );
      case ToolbarAction.newTab:
        return GlassIconButton(
          icon: Icons.add_rounded,
          size: btnSize,
          iconSize: iconSz + 1,
          tooltip: 'New Tab',
          onTap: () => c.openNewTab(isPrivate: tab.isPrivate),
        );
      case ToolbarAction.privateMode:
        return GlassIconButton(
          icon: Icons.visibility_off_rounded,
          size: btnSize,
          iconSize: iconSz - 1,
          tint: tab.isPrivate ? p.purple : p.textPrimary,
          tooltip: tab.isPrivate ? 'Switch to Normal Tabs' : 'Switch to Private Tabs',
          onTap: () => c.togglePrivateModeView(),
        );
      case ToolbarAction.darkWeb:
        return GlassIconButton(
          icon: Icons.dark_mode_rounded,
          size: btnSize,
          iconSize: iconSz - 1,
          tint: c.forceDarkWeb ? p.accent : p.textPrimary,
          tooltip: 'Web Dark Mode',
          onTap: () => c.setForceDarkWeb(!c.forceDarkWeb),
        );
      case ToolbarAction.hideItems:
        return GlassIconButton(
          icon: Icons.auto_fix_high_rounded,
          size: btnSize,
          iconSize: iconSz - 1,
          tint: tab.elementZapperActive ? p.accent : p.textPrimary,
          tooltip: 'Hide Distracting Items',
          onTap: tab.isStartPage ? null : () => c.toggleElementZapperActive(),
        );
      case ToolbarAction.settings:
        return GlassIconButton(
          icon: Icons.settings_rounded,
          size: btnSize,
          iconSize: iconSz - 1,
          tooltip: 'Settings',
          onTap: () => Navigator.push(
            context,
            MaterialPageRoute(builder: (_) => BrowserSettingsScreen(controller: c)),
          ),
        );
      case ToolbarAction.tabs:
        return GlowPress(
          onTap: () => showTabSwitcherSheet(context, c),
          child: Container(
            width: btnSize,
            height: btnSize,
            alignment: Alignment.center,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: p.dark ? Colors.white.withValues(alpha: 0.08) : const Color(0xFF0F172A).withValues(alpha: 0.06),
            ),
            child: Container(
              width: isDesktop ? 19 : 21,
              height: isDesktop ? 19 : 21,
              alignment: Alignment.center,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(5.5),
                border: Border.all(
                  color: tab.isPrivate ? p.purple : p.textPrimary,
                  width: 1.55,
                ),
              ),
              child: Text(
                '$visibleTabsCount',
                style: TextStyle(
                  color: tab.isPrivate ? p.purple : p.textPrimary,
                  fontSize: isDesktop ? 10 : 11,
                  fontWeight: FontWeight.w800,
                ),
              ),
            ),
          ),
        );
      case ToolbarAction.menu:
        return GlassIconButton(
          icon: Icons.more_horiz_rounded,
          size: btnSize,
          iconSize: iconSz + 1,
          tooltip: 'Menu',
          onTap: () => _showBrowserMenuSheet(context),
        );
      case ToolbarAction.addressBar:
        return const SizedBox.shrink();
    }
  }

  Widget _buildFindBar(AurexPalette p) {
    final countLabel = _findCtrl.text.isEmpty
        ? ''
        : (_findResult.total > 0 ? '${_findResult.current}/${_findResult.total}' : '0/0');

    return GlassCard(
      radius: AurexRadii.capsule,
      optical: true,
      opacityOverride: p.dark ? 0.90 : 0.95,
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
      child: Row(
        children: [
          Icon(Icons.find_in_page_rounded, color: p.accent, size: 18),
          const SizedBox(width: 8),
          Expanded(
            child: TextField(
              controller: _findCtrl,
              focusNode: _findFocus,
              style: TextStyle(color: p.textPrimary, fontSize: 14),
              textInputAction: TextInputAction.search,
              onChanged: _runFindQuery,
              onSubmitted: (_) => _stepFind(1),
              decoration: InputDecoration(
                hintText: 'Find in page…',
                hintStyle: TextStyle(color: p.textTertiary, fontSize: 13.5),
                border: InputBorder.none,
                isDense: true,
                contentPadding: EdgeInsets.zero,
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
          GlassIconButton(icon: Icons.keyboard_arrow_up_rounded, size: 32, iconSize: 18, onTap: () => _stepFind(-1)),
          const SizedBox(width: 3),
          GlassIconButton(icon: Icons.keyboard_arrow_down_rounded, size: 32, iconSize: 18, onTap: () => _stepFind(1)),
          const SizedBox(width: 3),
          GlassIconButton(icon: Icons.close_rounded, size: 32, iconSize: 17, onTap: _closeFindBar),
        ],
      ),
    );
  }

  Widget _buildSingleTabSurface(BrowserTab t, BrowserController c, {required bool isDesktop}) {
    if (t.isStartPage) {
      return AurexStartPage(
        key: ValueKey('start_${t.id}'),
        controller: c,
        isPrivate: t.isPrivate,
        onFocusSearch: isDesktop ? _focusDesktopOmnibar : _openMobileOmnibar,
        onOpenUrl: (u) => c.navigateActive(u),
      );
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
    final isApple = !kIsWeb && (Platform.isMacOS || Platform.isIOS);

    return AnimatedBuilder(
      animation: widget.controller,
      builder: (context, _) {
        final c = widget.controller;
        final p = AurexPalette.of(context);
        final tab = c.activeTab;
        final width = MediaQuery.sizeOf(context).width;
        final isDesktop = width >= 820;

        final activeIdx = c.tabs.indexWhere((t) => t.id == c.activeTabId).clamp(0, c.tabs.length - 1);
        final tabContent = IndexedStack(
          index: activeIdx,
          children: c.tabs.map((t) => _buildSingleTabSurface(t, c, isDesktop: isDesktop)).toList(growable: false),
        );

        final shell = isDesktop
            ? _buildSafariDesktopLayout(context, p, c, tab, tabContent)
            : _buildMobileLayout(context, p, c, tab, tabContent);

        return Shortcuts(
          shortcuts: {
            SingleActivator(LogicalKeyboardKey.keyT, meta: isApple, control: !isApple): const _NewTabIntent(),
            SingleActivator(LogicalKeyboardKey.keyN, meta: isApple, control: !isApple, shift: true): const _NewPrivateTabIntent(),
            SingleActivator(LogicalKeyboardKey.keyW, meta: isApple, control: !isApple): const _CloseTabIntent(),
            SingleActivator(LogicalKeyboardKey.keyL, meta: isApple, control: !isApple): const _FocusUrlIntent(),
            SingleActivator(LogicalKeyboardKey.keyR, meta: isApple, control: !isApple): const _ReloadIntent(),
            SingleActivator(LogicalKeyboardKey.keyF, meta: isApple, control: !isApple): const _FindIntent(),
            SingleActivator(LogicalKeyboardKey.keyD, meta: isApple, control: !isApple): const _BookmarkIntent(),
            SingleActivator(LogicalKeyboardKey.bracketLeft, meta: isApple, control: !isApple, shift: true): const _PrevTabIntent(),
            SingleActivator(LogicalKeyboardKey.bracketRight, meta: isApple, control: !isApple, shift: true): const _NextTabIntent(),
            SingleActivator(LogicalKeyboardKey.digit1, meta: isApple, control: !isApple): const _JumpTabIntent(1),
            SingleActivator(LogicalKeyboardKey.digit2, meta: isApple, control: !isApple): const _JumpTabIntent(2),
            SingleActivator(LogicalKeyboardKey.digit3, meta: isApple, control: !isApple): const _JumpTabIntent(3),
            SingleActivator(LogicalKeyboardKey.digit4, meta: isApple, control: !isApple): const _JumpTabIntent(4),
            SingleActivator(LogicalKeyboardKey.digit5, meta: isApple, control: !isApple): const _JumpTabIntent(5),
            SingleActivator(LogicalKeyboardKey.digit6, meta: isApple, control: !isApple): const _JumpTabIntent(6),
            SingleActivator(LogicalKeyboardKey.digit7, meta: isApple, control: !isApple): const _JumpTabIntent(7),
            SingleActivator(LogicalKeyboardKey.digit8, meta: isApple, control: !isApple): const _JumpTabIntent(8),
            SingleActivator(LogicalKeyboardKey.digit9, meta: isApple, control: !isApple): const _JumpTabIntent(9),
          },
          child: Actions(
            actions: {
              _NewTabIntent: CallbackAction<_NewTabIntent>(onInvoke: (_) {
                _revealDesktopChrome();
                c.openNewTab(isPrivate: c.activeTab.isPrivate);
                return null;
              }),
              _NewPrivateTabIntent: CallbackAction<_NewPrivateTabIntent>(onInvoke: (_) {
                _revealDesktopChrome();
                c.openNewTab(isPrivate: true);
                return null;
              }),
              _CloseTabIntent: CallbackAction<_CloseTabIntent>(onInvoke: (_) => c.closeTab(c.activeTabId)),
              _FocusUrlIntent: CallbackAction<_FocusUrlIntent>(onInvoke: (_) {
                if (isDesktop) {
                  _focusDesktopOmnibar();
                } else {
                  _openMobileOmnibar();
                }
                return null;
              }),
              _ReloadIntent: CallbackAction<_ReloadIntent>(onInvoke: (_) => c.reloadOrStopActive()),
              _FindIntent: CallbackAction<_FindIntent>(onInvoke: (_) => _openFindBar()),
              _BookmarkIntent: CallbackAction<_BookmarkIntent>(onInvoke: (_) {
                c.toggleBookmarkForActive();
                _toast(c.isBookmarked(c.activeTab.url) ? 'Bookmarked' : 'Removed bookmark');
                return null;
              }),
              _PrevTabIntent: CallbackAction<_PrevTabIntent>(onInvoke: (_) => c.switchAdjacentTab(-1)),
              _NextTabIntent: CallbackAction<_NextTabIntent>(onInvoke: (_) => c.switchAdjacentTab(1)),
              _JumpTabIntent: CallbackAction<_JumpTabIntent>(onInvoke: (intent) {
                c.selectTabByNumber(intent.index);
                return null;
              }),
            },
            child: PopScope(
              canPop: false,
              onPopInvokedWithResult: (didPop, _) async {
                if (didPop) return;
                if (_findBarOpen) {
                  await _closeFindBar();
                  return;
                }
                if (_mobileOmnibarOpen) {
                  _omnibarFocus.unfocus();
                  setState(() => _mobileOmnibarOpen = false);
                  return;
                }
                if (tab.webAppMode) {
                  c.toggleWebAppModeActive();
                  return;
                }
                if (!tab.isStartPage) {
                  await c.goBackActive();
                } else {
                  await SystemNavigator.pop();
                }
              },
              child: shell,
            ),
          ),
        );
      },
    );
  }

  // ── UNIFIED ANDROID / MOBILE LAYOUT (Customizable Liquid Glass Bottom Pill) ──
  Widget _buildMobileLayout(
    BuildContext context,
    AurexPalette p,
    BrowserController c,
    BrowserTab tab,
    Widget tabContent,
  ) {
    final kbInset = MediaQuery.viewInsetsOf(context).bottom;
    final bottomSafe = MediaQuery.paddingOf(context).bottom;
    final bottomOffset = kbInset > 0 ? kbInset + 10 : bottomSafe + 12;
    final pillH = c.compactNavPill ? 48.0 : 56.0;
    final activeItems = c.toolbarItems.where((e) => e.visible).toList(growable: false);
    final extraBtnCount = activeItems.length - 1;
    final btnSize = extraBtnCount >= 5 ? 32.0 : (c.compactNavPill ? 35.0 : 38.0);

    final pillChildren = <Widget>[];
    for (var i = 0; i < activeItems.length; i++) {
      final act = activeItems[i].action;
      if (i > 0) pillChildren.add(const SizedBox(width: 4));
      if (act == ToolbarAction.addressBar) {
        pillChildren.add(
          Expanded(
            child: GestureDetector(
              onTap: _openMobileOmnibar,
              child: Container(
                height: btnSize,
                padding: const EdgeInsets.symmetric(horizontal: 10),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(999),
                  color: p.dark
                      ? Colors.white.withValues(alpha: 0.08)
                      : const Color(0xFF0F172A).withValues(alpha: 0.06),
                ),
                child: Row(
                  children: [
                    Icon(
                      tab.isPrivate
                          ? Icons.visibility_off_rounded
                          : (tab.isStartPage
                              ? Icons.search_rounded
                              : (c.adBlockEnabled ? Icons.shield_rounded : Icons.public_rounded)),
                      size: 15.5,
                      color: tab.isPrivate
                          ? p.purple
                          : (tab.isStartPage
                              ? p.textTertiary
                              : (c.adBlockEnabled ? p.goodText : p.textSecondary)),
                    ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: Text(
                        tab.isStartPage
                            ? 'Search or enter URL'
                            : (tab.host.isNotEmpty ? tab.host : tab.title),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: tab.isStartPage ? p.textTertiary : p.textPrimary,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ),
                    if (!tab.isStartPage)
                      GestureDetector(
                        onTap: () => c.reloadOrStopActive(),
                        child: Icon(
                          tab.isLoading ? Icons.close_rounded : Icons.refresh_rounded,
                          size: 16.5,
                          color: p.textSecondary,
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
        );
        if (tab.media.isNotEmpty) {
          pillChildren.add(const SizedBox(width: 4));
          pillChildren.add(
            GlowPress(
              onTap: () => showLibrarySheet(context, c, initialTab: 3),
              child: Container(
                height: btnSize,
                padding: const EdgeInsets.symmetric(horizontal: 8),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(999),
                  color: p.purple.withValues(alpha: 0.25),
                  border: Border.all(color: p.purple.withValues(alpha: 0.55)),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.play_arrow_rounded, size: 16, color: p.purple),
                    Text(
                      '${tab.media.length}',
                      style: TextStyle(color: p.textPrimary, fontSize: 11, fontWeight: FontWeight.w800),
                    ),
                  ],
                ),
              ),
            ),
          );
        }
      } else {
        pillChildren.add(
          _buildToolbarActionWidget(context, p, c, tab, act, btnSize: btnSize, isDesktop: false),
        );
      }
    }

    return Scaffold(
      backgroundColor: Colors.transparent,
      resizeToAvoidBottomInset: false,
      body: DaybreakBackdrop(
        glowStrength: c.bgGlow,
        privateTint: tab.isPrivate,
        child: Stack(
          fit: StackFit.expand,
          children: [
            SafeArea(
              bottom: false,
              child: Column(
                children: [
                  if (!tab.isStartPage && tab.isLoading)
                    LinearProgressIndicator(
                      value: tab.progress > 0.05 ? tab.progress : null,
                      minHeight: 2.4,
                      backgroundColor: Colors.transparent,
                      valueColor: AlwaysStoppedAnimation(tab.isPrivate ? p.purple : p.accent),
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
                              'Tap any ad or banner to hide it',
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
                  Expanded(
                    child: Padding(
                      padding: EdgeInsets.only(bottom: (tab.isStartPage || tab.webAppMode) ? 0 : (pillH + 24)),
                      child: tabContent,
                    ),
                  ),
                ],
              ),
            ),

            if (tab.webAppMode)
              Positioned(
                top: MediaQuery.paddingOf(context).top + 8,
                right: 12,
                child: GlassIconButton(
                  icon: Icons.fullscreen_exit_rounded,
                  size: 36,
                  iconSize: 18,
                  tooltip: 'Exit Web-App Mode',
                  onTap: () => c.toggleWebAppModeActive(),
                ),
              ),

            if (_findBarOpen)
              Positioned(
                left: 14,
                right: 14,
                bottom: bottomOffset,
                child: _buildFindBar(p),
              ),

            if (!tab.webAppMode && !_findBarOpen)
              AnimatedPositioned(
                duration: const Duration(milliseconds: 210),
                curve: Curves.easeOutCubic,
                left: 14,
                right: 14,
                bottom: bottomOffset,
                child: _mobileOmnibarOpen
                    ? GlassCard(
                        radius: AurexRadii.capsule,
                        optical: true,
                        opacityOverride: p.dark ? 0.90 : 0.95,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                        child: Row(
                          children: [
                            Icon(Icons.search_rounded, color: p.accent, size: 20),
                            const SizedBox(width: 8),
                            Expanded(
                              child: TextField(
                                controller: _omnibarCtrl,
                                focusNode: _omnibarFocus,
                                style: TextStyle(color: p.textPrimary, fontSize: 15),
                                keyboardType: TextInputType.url,
                                textInputAction: TextInputAction.go,
                                onSubmitted: _submitOmnibar,
                                decoration: InputDecoration(
                                  hintText: 'Search or enter URL',
                                  hintStyle: TextStyle(color: p.textTertiary),
                                  border: InputBorder.none,
                                  isDense: true,
                                  contentPadding: const EdgeInsets.symmetric(vertical: 8),
                                ),
                              ),
                            ),
                            GlassIconButton(
                              icon: Icons.close_rounded,
                              size: 34,
                              iconSize: 18,
                              onTap: () {
                                _omnibarFocus.unfocus();
                                setState(() => _mobileOmnibarOpen = false);
                              },
                            ),
                          ],
                        ),
                      )
                    : GestureDetector(
                        onHorizontalDragStart: (_) => _pillSwipeDx = 0,
                        onHorizontalDragUpdate: (d) => _pillSwipeDx += d.delta.dx,
                        onHorizontalDragEnd: (_) {
                          if (_pillSwipeDx.abs() > 42) {
                            final switched = c.switchAdjacentTab(_pillSwipeDx < 0 ? 1 : -1);
                            if (switched) HapticFeedback.lightImpact();
                          }
                          _pillSwipeDx = 0;
                        },
                        child: GlassCard(
                          radius: AurexRadii.capsule,
                          optical: true,
                          opacityOverride: p.dark ? 0.84 : 0.90,
                          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 5),
                          child: SizedBox(
                            height: pillH - 10,
                            child: Row(children: pillChildren),
                          ),
                        ),
                      ),
              ),
          ],
        ),
      ),
    );
  }

  // ── MINIMAL SAFARI-STYLE macOS DESKTOP LAYOUT (Horizontal Tabs + Auto-Hide Top Bar) ──
  Widget _buildSafariDesktopLayout(
    BuildContext context,
    AurexPalette p,
    BrowserController c,
    BrowserTab tab,
    Widget tabContent,
  ) {
    final bookmarked = !tab.isStartPage && c.isBookmarked(tab.url);
    final activeTabs = tab.isPrivate ? c.privateTabs : c.normalTabs;
    final chromeShown = !tab.webAppMode &&
        (!c.autoHideDesktopToolbar ||
            tab.isStartPage ||
            _desktopChromeVisible ||
            _omnibarFocus.hasFocus ||
            _findBarOpen);
    final reserveTopSpace = !tab.webAppMode && (!c.autoHideDesktopToolbar || tab.isStartPage);

    final activeItems = c.toolbarItems.where((e) => e.visible).toList(growable: false);
    final toolbarChildren = <Widget>[];
    for (var i = 0; i < activeItems.length; i++) {
      final act = activeItems[i].action;
      if (i > 0) toolbarChildren.add(const SizedBox(width: 5));
      if (act == ToolbarAction.addressBar) {
        toolbarChildren.add(
          Expanded(
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 540),
                child: Container(
                  height: 34,
                  padding: const EdgeInsets.symmetric(horizontal: 11),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: p.dark
                        ? Colors.white.withValues(alpha: 0.08)
                        : const Color(0xFF0F172A).withValues(alpha: 0.05),
                    border: Border.all(color: p.separator),
                  ),
                  child: Row(
                    children: [
                      Icon(
                        tab.isPrivate
                            ? Icons.visibility_off_rounded
                            : (c.adBlockEnabled ? Icons.shield_rounded : Icons.search_rounded),
                        size: 14.5,
                        color: tab.isPrivate
                            ? p.purple
                            : (c.adBlockEnabled ? p.goodText : p.textTertiary),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: TextField(
                          controller: _omnibarCtrl,
                          focusNode: _omnibarFocus,
                          style: TextStyle(color: p.textPrimary, fontSize: 13.2),
                          onSubmitted: _submitOmnibar,
                          decoration: InputDecoration(
                            hintText: 'Search ${c.searchEngine.label} or enter website name',
                            hintStyle: TextStyle(color: p.textTertiary, fontSize: 13),
                            border: InputBorder.none,
                            isDense: true,
                            contentPadding: EdgeInsets.zero,
                          ),
                        ),
                      ),
                      if (!tab.isStartPage) ...[
                        GestureDetector(
                          onTap: () {
                            c.toggleBookmarkForActive();
                            _toast(bookmarked ? 'Removed bookmark' : 'Bookmarked');
                          },
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 4),
                            child: Icon(
                              bookmarked ? Icons.star_rounded : Icons.star_outline_rounded,
                              size: 16,
                              color: bookmarked ? p.warn : p.textTertiary,
                            ),
                          ),
                        ),
                        GestureDetector(
                          onTap: () => c.reloadOrStopActive(),
                          child: Padding(
                            padding: const EdgeInsets.only(left: 2),
                            child: Icon(
                              tab.isLoading ? Icons.close_rounded : Icons.refresh_rounded,
                              size: 16,
                              color: p.textSecondary,
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
            ),
          ),
        );
        if (tab.media.isNotEmpty) {
          toolbarChildren.add(const SizedBox(width: 6));
          toolbarChildren.add(
            GlowPress(
              onTap: () => showLibrarySheet(context, c, initialTab: 3),
              child: Container(
                height: 32,
                padding: const EdgeInsets.symmetric(horizontal: 9),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(999),
                  color: p.purple.withValues(alpha: 0.22),
                  border: Border.all(color: p.purple.withValues(alpha: 0.45)),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.play_arrow_rounded, size: 16, color: p.purple),
                    Text(
                      '${tab.media.length}',
                      style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w800),
                    ),
                  ],
                ),
              ),
            ),
          );
        }
      } else {
        toolbarChildren.add(
          _buildToolbarActionWidget(context, p, c, tab, act, btnSize: 32, isDesktop: true),
        );
      }
    }

    return Scaffold(
      backgroundColor: Colors.transparent,
      body: DaybreakBackdrop(
        glowStrength: c.bgGlow,
        privateTint: tab.isPrivate,
        child: SafeArea(
          child: Stack(
            fit: StackFit.expand,
            children: [
              // Clean Full-Width Webpage Viewport (expands edge-to-edge when Safari chrome hides!)
              AnimatedPadding(
                duration: const Duration(milliseconds: 220),
                curve: Curves.easeOutCubic,
                padding: EdgeInsets.only(top: reserveTopSpace ? 96 : 0),
                child: Column(
                  children: [
                    if (!tab.isStartPage && tab.isLoading)
                      LinearProgressIndicator(
                        value: tab.progress > 0.05 ? tab.progress : null,
                        minHeight: 2.0,
                        backgroundColor: Colors.transparent,
                        valueColor: AlwaysStoppedAnimation(tab.isPrivate ? p.purple : p.accent),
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
                                'Click any annoying ad or banner to hide it',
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
                    Expanded(child: tabContent),
                  ],
                ),
              ),

              // Subtle Top-Edge Hover Sensor: moving cursor up reveals Safari Toolbar + Horizontal Tabs
              if (!tab.webAppMode && !chromeShown)
                Positioned(
                  top: 0,
                  left: 0,
                  right: 0,
                  height: 16,
                  child: MouseRegion(
                    opaque: false,
                    onEnter: (_) {
                      _cursorInTopChrome = true;
                      _revealDesktopChrome();
                    },
                    child: Container(
                      alignment: Alignment.topCenter,
                      padding: const EdgeInsets.only(top: 3),
                      child: Container(
                        width: 48,
                        height: 3.5,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.textTertiary.withValues(alpha: 0.35),
                        ),
                      ),
                    ),
                  ),
                ),

              // Minimal Safari-Style Top Chrome (Row 1: Unified Toolbar + Row 2: Horizontal Tabs)
              if (!tab.webAppMode)
                AnimatedPositioned(
                  duration: const Duration(milliseconds: 220),
                  curve: Curves.easeOutCubic,
                  top: chromeShown ? 8 : -110,
                  left: 10,
                  right: 10,
                  child: AnimatedOpacity(
                    duration: const Duration(milliseconds: 180),
                    opacity: chromeShown ? 1.0 : 0.0,
                    child: MouseRegion(
                      onEnter: (_) {
                        _cursorInTopChrome = true;
                        _revealDesktopChrome();
                      },
                      onExit: (_) {
                        _cursorInTopChrome = false;
                        _scheduleHideDesktopChrome();
                      },
                      child: GlassCard(
                        radius: 20,
                        optical: true,
                        opacityOverride: p.dark ? 0.88 : 0.94,
                        padding: const EdgeInsets.fromLTRB(10, 7, 10, 7),
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            // Row 1: Unified Customizable Toolbar
                            Row(children: toolbarChildren),
                            const SizedBox(height: 6),
                            // Row 2: Safari-Style Horizontal Tab Bar
                            SizedBox(
                              height: 30,
                              child: Row(
                                children: [
                                  // Subtle Private / Normal Switch Pill
                                  GestureDetector(
                                    onTap: () => c.togglePrivateModeView(),
                                    child: Container(
                                      height: 28,
                                      padding: const EdgeInsets.symmetric(horizontal: 9),
                                      alignment: Alignment.center,
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: tab.isPrivate
                                            ? p.purple.withValues(alpha: 0.28)
                                            : (p.dark
                                                ? Colors.white.withValues(alpha: 0.06)
                                                : const Color(0xFF0F172A).withValues(alpha: 0.05)),
                                        border: Border.all(
                                          color: tab.isPrivate ? p.purple.withValues(alpha: 0.55) : p.separator,
                                        ),
                                      ),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Icon(
                                            tab.isPrivate ? Icons.visibility_off_rounded : Icons.public_rounded,
                                            size: 13.5,
                                            color: tab.isPrivate ? p.purple : p.textSecondary,
                                          ),
                                          if (tab.isPrivate) ...[
                                            const SizedBox(width: 4),
                                            Text(
                                              'Private',
                                              style: TextStyle(color: p.purple, fontSize: 11, fontWeight: FontWeight.w700),
                                            ),
                                          ],
                                        ],
                                      ),
                                    ),
                                  ),
                                  const SizedBox(width: 6),
                                  // Horizontal Adaptive Safari Tab Strip
                                  Expanded(
                                    child: ListView.separated(
                                      scrollDirection: Axis.horizontal,
                                      itemCount: activeTabs.length,
                                      separatorBuilder: (_, __) => const SizedBox(width: 5),
                                      itemBuilder: (_, idx) {
                                        final t = activeTabs[idx];
                                        final active = t.id == c.activeTabId;
                                        return GestureDetector(
                                          onTap: () => c.selectTab(t.id),
                                          child: AnimatedContainer(
                                            duration: const Duration(milliseconds: 160),
                                            width: activeTabs.length <= 5 ? 190 : 156,
                                            padding: const EdgeInsets.symmetric(horizontal: 9),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(10),
                                              color: active
                                                  ? (t.isPrivate ? p.purple : p.accent)
                                                      .withValues(alpha: p.dark ? 0.24 : 0.14)
                                                  : (p.dark
                                                      ? Colors.white.withValues(alpha: 0.04)
                                                      : const Color(0xFF0F172A).withValues(alpha: 0.04)),
                                              border: Border.all(
                                                color: active
                                                    ? (t.isPrivate ? p.purple : p.accent).withValues(alpha: 0.45)
                                                    : Colors.transparent,
                                                width: 0.9,
                                              ),
                                            ),
                                            child: Row(
                                              children: [
                                                SiteFaviconAvatar(host: t.host, title: t.title, size: 16, radius: 4),
                                                const SizedBox(width: 7),
                                                Expanded(
                                                  child: Text(
                                                    t.title,
                                                    maxLines: 1,
                                                    overflow: TextOverflow.ellipsis,
                                                    style: TextStyle(
                                                      color: active ? p.textPrimary : p.textSecondary,
                                                      fontSize: 12,
                                                      fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                                                    ),
                                                  ),
                                                ),
                                                const SizedBox(width: 4),
                                                GestureDetector(
                                                  onTap: () => c.closeTab(t.id),
                                                  child: Icon(Icons.close_rounded, size: 13.5, color: p.textTertiary),
                                                ),
                                              ],
                                            ),
                                          ),
                                        );
                                      },
                                    ),
                                  ),
                                  const SizedBox(width: 6),
                                  GlassIconButton(
                                    icon: Icons.add_rounded,
                                    size: 28,
                                    iconSize: 16,
                                    tooltip: 'New Tab (Cmd+T)',
                                    onTap: () => c.openNewTab(isPrivate: tab.isPrivate),
                                  ),
                                ],
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),

              if (tab.webAppMode)
                Positioned(
                  top: 10,
                  right: 12,
                  child: GlassIconButton(
                    icon: Icons.fullscreen_exit_rounded,
                    size: 34,
                    iconSize: 17,
                    tooltip: 'Exit Web-App Mode',
                    onTap: () => c.toggleWebAppModeActive(),
                  ),
                ),

              if (_findBarOpen)
                Positioned(
                  top: chromeShown ? 104 : 14,
                  right: 14,
                  width: 340,
                  child: _buildFindBar(p),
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
        padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 9),
        child: Row(
          children: [
            SquircleIcon(icon: icon, color: color, size: 32),
            const SizedBox(width: 12),
            Text(label, style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w600)),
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
      pressScale: 0.92,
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

class _NewTabIntent extends Intent {
  const _NewTabIntent();
}

class _NewPrivateTabIntent extends Intent {
  const _NewPrivateTabIntent();
}

class _CloseTabIntent extends Intent {
  const _CloseTabIntent();
}

class _FocusUrlIntent extends Intent {
  const _FocusUrlIntent();
}

class _ReloadIntent extends Intent {
  const _ReloadIntent();
}

class _FindIntent extends Intent {
  const _FindIntent();
}

class _BookmarkIntent extends Intent {
  const _BookmarkIntent();
}

class _PrevTabIntent extends Intent {
  const _PrevTabIntent();
}

class _NextTabIntent extends Intent {
  const _NextTabIntent();
}

class _JumpTabIntent extends Intent {
  final int index;
  const _JumpTabIntent(this.index);
}
