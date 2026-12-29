import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/download_tools_engine.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/video_page_engine.dart';
import '../core/native_bridge.dart';
import '../core/extractors/image_extractor.dart';
import '../core/social_extractor.dart';
import 'download_parts_view.dart';
import 'image_gallery_sheet.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import '../theme/drag_select.dart';
import '../theme/favicon_avatar.dart';
import '../theme/file_type_tile.dart';
import '../theme/download_thumb_tile.dart';
import '../theme/swipe_action_row.dart';
import 'audio_player_screen.dart';
import 'aurex_toolbar.dart';
import 'settings_screen.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
enum PanelKind { bookmarks, history, downloads }

class LibraryPanelSheet extends StatefulWidget {
  final BrowserController ctrl;
  final PanelKind initialKind;

  const LibraryPanelSheet({
    super.key,
    required this.ctrl,
    required this.initialKind,
  });

  @override
  State<LibraryPanelSheet> createState() => _LibraryPanelSheetState();
}

class _LibraryPanelSheetState extends State<LibraryPanelSheet> {
  late PanelKind _kind;
  String _query = '';
  String _selectedFolder = ''; // '' = All, '__private__' = Private Bookmarks
  bool _dlActiveOnly = false;
  DlCategory _dlCategory = DlCategory.all;
  String _clipDlUrl = '';
  String _dismissedClipUrl = '';
  bool _selecting = false;
  final Set<String> _selectedUrls = {};
  final Set<int> _expandedDlIds = {};
  final DragSelectController<String> _dragSelect = DragSelectController<String>();
  final ScrollController _bmScrollCtrl = ScrollController();
  final ScrollController _histScrollCtrl = ScrollController();
  final ScrollController _dlScrollCtrl = ScrollController();
  final TextEditingController _searchCtrl = TextEditingController();

  static const _folderColors = [
    Color(0xFFFF6A1A),
    Color(0xFF12A38F),
    Color(0xFF0A84FF),
    Color(0xFF7D5CFF),
    Color(0xFF30B050),
  ];

  @override
  void initState() {
    super.initState();
    _kind = widget.initialKind;
    if (_kind == PanelKind.downloads) {
      Future<void>.delayed(const Duration(milliseconds: 340), () {
        if (mounted && _kind == PanelKind.downloads) {
          _checkClipboardDownload();
        }
      });
    }
  }

  Future<void> _checkClipboardDownload() async {
    try {
      final clip = await Clipboard.getData('text/plain');
      final url = DownloadTools.extractDownloadableClipboardUrl(clip?.text);
      final clean = url ?? '';
      final alreadyTracked = clean.isNotEmpty &&
          (clean == _dismissedClipUrl ||
              widget.ctrl.downloads.items.any((d) => d.url == clean));
      final next = alreadyTracked ? '' : clean;
      if (mounted && next != _clipDlUrl) {
        setState(() => _clipDlUrl = next);
      }
    } catch (_) {}
  }

  @override
  void dispose() {
    _dragSelect.dispose();
    _bmScrollCtrl.dispose();
    _histScrollCtrl.dispose();
    _dlScrollCtrl.dispose();
    _searchCtrl.dispose();
    super.dispose();
  }

  void _switchKind(PanelKind next) {
    if (_kind == next) return;
    if (next == PanelKind.downloads) {
      _checkClipboardDownload();
    }
    setState(() {
      _kind = next;
      _selecting = false;
      _selectedUrls.clear();
      _query = '';
      _searchCtrl.clear();
    });
  }

  Future<void> _selectPrivateBookmarks() async {
    final ok = await widget.ctrl.requirePrivateUnlock(title: 'Unlock Private Bookmarks');
    if (!ok || !mounted) return;
    setState(() {
      _selectedFolder = '__private__';
      _selecting = false;
      _selectedUrls.clear();
    });
  }

  Future<void> _showCreateFolderDialog() async {
    final ctrl = widget.ctrl;
    final name = await showGlassInputDialog(
      context,
      title: 'New Bookmark Folder',
      hint: 'Folder name (e.g. Study, Coding)',
      confirmLabel: ctrl.t('Add'),
      cancelLabel: ctrl.t('Cancel'),
      accent: ctrl.accentColor,
    );
    if (name != null && name.isNotEmpty) {
      ctrl.addBookmarkFolder(name);
      if (mounted) setState(() => _selectedFolder = name);
    }
  }

  Future<void> _showAddDownloadUrlDialog() async {
    final ctrl = widget.ctrl;
    final raw = await showGlassInputDialog(
      context,
      title: 'New Download',
      hint: 'Paste 1 or more https:// links',
      confirmLabel: ctrl.t('Download'),
      cancelLabel: ctrl.t('Cancel'),
      accent: ctrl.accentColor,
    );
    if (raw == null || raw.trim().isEmpty) return;
    final lines = raw
        .split(RegExp(r'[\r\n]+'))
        .map((s) => s.trim())
        .where((s) => s.isNotEmpty)
        .toList();
    var httpCount = 0;
    for (final line in lines) {
      final clean = line.replaceAll(RegExp(r'\s+'), '');
      if (clean.startsWith('http://') || clean.startsWith('https://')) {
        httpCount++;
        unawaited(ctrl.downloads.startDownload(url: clean));
      }
    }
    if (httpCount == 0) {
      ctrl.notify('Enter a valid http/https link');
    } else if (httpCount > 1) {
      ctrl.notify('Queued $httpCount downloads');
    } else {
      ctrl.notify(ctrl.t('Download started'));
    }
  }

  Future<void> _showBookmarkEditorDialog({Bookmark? existing, bool privateMode = false}) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = privateMode ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final titleCtrl = TextEditingController(text: existing?.title ?? '');
    final urlCtrl = TextEditingController(text: existing?.url ?? '');
    var folder = existing?.folder ?? (_selectedFolder == '__private__' ? '' : _selectedFolder);

    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => Center(
          child: Material(
            type: MaterialType.transparency,
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 344),
                child: GlassSurface(
                  radius: kHeroRadius,
                  variant: GlassVariant.liquid,
                  padding: const EdgeInsets.all(18),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        existing == null ? 'Add Bookmark' : 'Edit Bookmark',
                        style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 12),
                      GlassSurface(
                        radius: 14,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                        child: TextField(
                          controller: titleCtrl,
                          style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                          decoration: InputDecoration(
                            hintText: 'Title',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                        ),
                      ),
                      const SizedBox(height: 10),
                      GlassSurface(
                        radius: 14,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                        child: TextField(
                          controller: urlCtrl,
                          autofocus: existing == null,
                          style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                          decoration: InputDecoration(
                            hintText: 'https://…',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                        ),
                      ),
                      if (!privateMode && ctrl.bookmarkFolders.isNotEmpty) ...[
                        const SizedBox(height: 10),
                        SizedBox(
                          height: 34,
                          child: ListView(
                            cacheExtent: 640,
                            scrollDirection: Axis.horizontal,
                            children: [
                              _DlFilterChip(
                                label: 'Root',
                                selected: folder.isEmpty,
                                accent: accent,
                                onTap: () => setDlg(() => folder = ''),
                              ),
                              const SizedBox(width: 6),
                              for (final f in ctrl.bookmarkFolders) ...[
                                _DlFilterChip(
                                  label: f,
                                  selected: folder == f,
                                  accent: accent,
                                  onTap: () => setDlg(() => folder = f),
                                ),
                                const SizedBox(width: 6),
                              ],
                            ],
                          ),
                        ),
                      ],
                      const SizedBox(height: 16),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.end,
                        children: [
                          GlassPillButton(text: ctrl.t('Cancel'), onTap: () => Navigator.pop(ctx)),
                          const SizedBox(width: 8),
                          GlassPillButton(
                            text: ctrl.t('Save'),
                            accent: true,
                            accentColor: accent,
                            onTap: () {
                              final ok = existing == null
                                  ? ctrl.addCustomBookmark(urlCtrl.text, titleCtrl.text, privateMode: privateMode, folder: folder)
                                  : ctrl.updateBookmark(existing.url, rawTitle: titleCtrl.text, rawUrl: urlCtrl.text, privateMode: privateMode, folder: folder);
                              if (ok) Navigator.pop(ctx);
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
      ),
    );
    disposeAfterRouteExit([titleCtrl, urlCtrl]);
  }

  Future<void> _showClearHistoryRangeSheet() async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final c1h = ctrl.historyCountWithin(const Duration(hours: 1));
    final c24h = ctrl.historyCountWithin(const Duration(hours: 24));
    final c7d = ctrl.historyCountWithin(const Duration(days: 7));

    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const SheetHandle(),
                AurexSectionHeader(title: ctrl.t('Clear history'), compact: true, accent: p.badText),
                const SizedBox(height: 10),
                SettingsGroup(
                  nested: true,
                  children: [
                    SettingsRow(
                      icon: AppleIcons.history,
                      iconColor: const Color(0xFFFF9F0A),
                      title: 'Last hour',
                      value: '$c1h',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.clearHistoryWithin(const Duration(hours: 1), 'Last hour');
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.history,
                      iconColor: const Color(0xFFFF6A1A),
                      title: 'Last 24 hours',
                      value: '$c24h',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.clearHistoryWithin(const Duration(hours: 24), 'Last 24 hours');
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.history,
                      iconColor: const Color(0xFFBF5AF2),
                      title: 'Last 7 days',
                      value: '$c7d',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.clearHistoryWithin(const Duration(days: 7), 'Last 7 days');
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.delete,
                      iconColor: p.bad,
                      title: 'All history',
                      value: '${ctrl.history.length}',
                      destructive: true,
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.clearHistory();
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

  Future<void> _showBookmarksMenuSheet() async {
    final ctrl = widget.ctrl;
    final tab = ctrl.focusedTab;
    final accent = ctrl.accentColor;

    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(12, 10, 12, 12),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const SheetHandle(),
                SettingsGroup(
                  nested: true,
                  children: [
                    if (!tab.isHome)
                      SettingsRow(
                        icon: AppleIcons.star,
                        iconColor: const Color(0xFFFF9F0A),
                        title: ctrl.t('Add bookmark'),
                        value: hostOfUrl(tab.url).replaceFirst('www.', ''),
                        onTap: () {
                          Navigator.pop(ctx);
                          ctrl.toggleBookmark(tab, folder: _selectedFolder == '__private__' ? '' : _selectedFolder);
                        },
                      ),
                    SettingsRow(
                      icon: AppleIcons.add,
                      iconColor: accent,
                      title: 'Add custom bookmark',
                      onTap: () {
                        Navigator.pop(ctx);
                        _showBookmarkEditorDialog(privateMode: _selectedFolder == '__private__');
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.folderZip,
                      iconColor: const Color(0xFFFF6A1A),
                      title: 'New folder',
                      onTap: () {
                        Navigator.pop(ctx);
                        _showCreateFolderDialog();
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.download,
                      iconColor: accent,
                      title: ctrl.t('Import bookmarks (.html)'),
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.importBookmarksHtml();
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.share,
                      iconColor: const Color(0xFF12A38F),
                      title: ctrl.t('Export bookmarks (.html)'),
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.exportBookmarksHtml();
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.check,
                      iconColor: const Color(0xFF8E8E93),
                      title: 'Select bookmarks',
                      onTap: () {
                        Navigator.pop(ctx);
                        setState(() => _selecting = true);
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

  Future<void> _showMoveFolderSheet(Bookmark bm) async {
    final ctrl = widget.ctrl;
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const SheetHandle(),
                AurexSectionHeader(title: 'Move to folder', compact: true, accent: ctrl.accentColor),
                const SizedBox(height: 10),
                SettingsGroup(
                  nested: true,
                  children: [
                    SettingsRow(
                      icon: AppleIcons.bookmark,
                      iconColor: ctrl.accentColor,
                      title: 'Unfiled (Root)',
                      onTap: () {
                        ctrl.moveBookmarkToFolder(bm.url, '');
                        Navigator.pop(ctx);
                      },
                    ),
                    ...List.generate(ctrl.bookmarkFolders.length, (i) {
                      final f = ctrl.bookmarkFolders[i];
                      return SettingsRow(
                        icon: AppleIcons.folderZip,
                        iconColor: _folderColors[i % _folderColors.length],
                        title: f,
                        onTap: () {
                          ctrl.moveBookmarkToFolder(bm.url, f);
                          Navigator.pop(ctx);
                        },
                      );
                    }),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Future<void> _showSha256Dialog(DownloadItem d) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final expectedCtrl = TextEditingController(text: d.expectedSha256 ?? '');
    final actual = d.sha256 ?? await NativeBridge.computeSha256(d.filePath) ?? '';
    if (actual.isNotEmpty) d.sha256 = actual;
    String? matchStatus;
    if ((d.expectedSha256 ?? '').isNotEmpty && actual.isNotEmpty) {
      matchStatus = d.expectedSha256!.toLowerCase() == actual.toLowerCase()
          ? 'Verified · Exact Match (Auto)'
          : 'Mismatch · Checksum differs';
    }
    if (!mounted) return;

    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => Center(
          child: Material(
            type: MaterialType.transparency,
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 348),
                child: GlassSurface(
                  radius: kHeroRadius,
                  variant: GlassVariant.liquid,
                  padding: const EdgeInsets.all(18),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('SHA-256 Verification', style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700)),
                      const SizedBox(height: 6),
                      Text(d.fileName, style: TextStyle(color: p.textSecondary, fontSize: 12), maxLines: 1, overflow: TextOverflow.ellipsis),
                      const SizedBox(height: 10),
                      GlassSurface(
                        radius: 12,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.all(10),
                        child: SelectableText(
                          actual.isNotEmpty ? actual : 'Unavailable',
                          style: TextStyle(color: p.textPrimary, fontSize: 11, fontFamily: 'monospace'),
                        ),
                      ),
                      const SizedBox(height: 10),
                      GlassSurface(
                        radius: 12,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 2),
                        child: TextField(
                          controller: expectedCtrl,
                          style: TextStyle(color: p.textPrimary, fontSize: 12.5),
                          decoration: InputDecoration(
                            hintText: 'Paste expected SHA-256 to verify…',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                          onChanged: (v) {
                            final clean = v.trim().toLowerCase();
                            setDlg(() {
                              if (clean.isEmpty) {
                                matchStatus = null;
                              } else if (clean == actual.toLowerCase()) {
                                matchStatus = 'Verified · Exact Match';
                              } else {
                                matchStatus = 'Mismatch · Checksum differs';
                              }
                            });
                          },
                        ),
                      ),
                      if (matchStatus != null) ...[
                        const SizedBox(height: 8),
                        Text(
                          matchStatus!,
                          style: TextStyle(
                            color: matchStatus!.startsWith('Verified') ? p.goodText : p.badText,
                            fontSize: 12,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ],
                      const SizedBox(height: 16),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.end,
                        children: [
                          if (actual.isNotEmpty)
                            GlassPillButton(
                              text: ctrl.t('Copy'),
                              icon: AppleIcons.copy,
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                              onTap: () {
                                Clipboard.setData(ClipboardData(text: actual));
                                ctrl.notify('SHA-256 copied');
                              },
                            ),
                          const SizedBox(width: 8),
                          GlassPillButton(
                            text: ctrl.t('Close'),
                            accent: true,
                            accentColor: ctrl.accentColor,
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
                            onTap: () => Navigator.pop(ctx),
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
      ),
    );
    disposeAfterRouteExit([expectedCtrl]);
  }

  static String _timeAgo(int ms) {
    if (ms <= 0) return '';
    final diff = DateTime.now().millisecondsSinceEpoch - ms;
    if (diff < 60000) return 'now';
    final m = diff ~/ 60000;
    if (m < 60) return '${m}m';
    final h = m ~/ 60;
    if (h < 24) return '${h}h';
    return '${h ~/ 24}d';
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final isPrivBm = _kind == PanelKind.bookmarks && _selectedFolder == '__private__';
    final accent = isPrivBm ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final outerTheme = Theme.of(context);
    final needDarkWrap = isPrivBm && outerTheme.brightness != Brightness.dark;

    Widget buildSheet(BuildContext context) {
      final p = AurexPalette.of(context);
      return AnimatedBuilder(
        animation: ctrl,
        builder: (context, _) {
        final visibleBmUrls = _kind == PanelKind.bookmarks
            ? (isPrivBm ? ctrl.privateBookmarks : ctrl.bookmarks)
                .where((b) => (isPrivBm || _selectedFolder.isEmpty || b.folder == _selectedFolder))
                .where((b) => _query.isEmpty || b.title.toLowerCase().contains(_query) || b.url.toLowerCase().contains(_query))
                .map((b) => b.url)
                .toSet()
            : const <String>{};
        final visibleHistUrls = _kind == PanelKind.history
            ? ctrl.history
                .where((h) => _query.isEmpty || h.title.toLowerCase().contains(_query) || h.url.toLowerCase().contains(_query))
                .map((h) => h.url)
                .toSet()
            : const <String>{};
        final visibleDlIds = _kind == PanelKind.downloads
            ? ctrl.downloads.items
                .where((d) {
                  final activeCount = ctrl.downloads.items.where((x) => x.status != DlStatus.done).length;
                  final effActive = _dlActiveOnly && activeCount > 0;
                  if (effActive && d.status == DlStatus.done) return false;
                  if (!effActive && _dlCategory != DlCategory.all && DlCategoryClassifier.of(d) != _dlCategory) return false;
                  if (_query.isNotEmpty && !d.fileName.toLowerCase().contains(_query)) return false;
                  return true;
                })
                .map((d) => '${d.id}')
                .toSet()
            : const <String>{};
        final allVisibleUrls = _kind == PanelKind.bookmarks
            ? visibleBmUrls
            : (_kind == PanelKind.history ? visibleHistUrls : visibleDlIds);
        final allSelected = allVisibleUrls.isNotEmpty && _selectedUrls.length >= allVisibleUrls.length;

        final headerTitle = _kind == PanelKind.downloads ? ctrl.t('Downloads') : 'Library';

        return PopScope(
          canPop: !_selecting && _query.isEmpty && _selectedFolder.isEmpty,
          onPopInvokedWithResult: (didPop, _) {
            if (didPop) return;
            if (_selecting) {
              AurexHaptics.tick();
              setState(() {
                _selecting = false;
                _selectedUrls.clear();
              });
              return;
            }
            if (_query.isNotEmpty) {
              AurexHaptics.tick();
              _searchCtrl.clear();
              setState(() => _query = '');
              return;
            }
            if (_selectedFolder.isNotEmpty) {
              AurexHaptics.tick();
              setState(() => _selectedFolder = '');
            }
          },
          child: DaybreakBackdrop(
            dark: p.dark,
            pureOled: ctrl.pureOled,
            privateMode: isPrivBm,
            wallpaperId: ctrl.wallpaperId,
            child: Scaffold(
            backgroundColor: Colors.transparent,
            resizeToAvoidBottomInset: false,
            body: NotificationListener<ScrollNotification>(
              onNotification: (n) {
                if (n is ScrollStartNotification) { DaybreakBackdrop.setScrolling(true); }
                else if (n is ScrollEndNotification) { DaybreakBackdrop.setScrolling(false); }
                return false;
              },
              child: lgw.GlassBackdropGroup(
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    Positioned.fill(
                      child: RepaintBoundary(
                        child: AurexAnimatedSwitch(
                          child: KeyedSubtree(
                            key: ValueKey('panel_${_kind.name}'),
                            child: switch (_kind) {
                              PanelKind.bookmarks => _buildBookmarks(ctrl, p, accent),
                              PanelKind.history => _buildHistory(ctrl, p, accent),
                              PanelKind.downloads => AnimatedBuilder(
                                animation: ctrl.downloads,
                                builder: (_, __) => _buildDownloads(ctrl, p, accent),
                              ),
                            },
                          ),
                        ),
                      ),
                    ),
                    Positioned(
                      top: 0,
                      left: 0,
                      right: 0,
                      child: RepaintBoundary(
                        child: AurexGlassHeaderBar(
                        padding: EdgeInsets.zero,
                        child: _selecting ? UnifiedSelectionHeader(
                          count: _selectedUrls.length,
                          total: allVisibleUrls.length,
                          allSelected: allSelected,
                          accent: accent,
                          t: ctrl.t,
                          onCancel: () => setState(() {
                            _selecting = false;
                            _selectedUrls.clear();
                          }),
                          onToggleSelectAll: () {
                            AurexHaptics.tick();
                            setState(() {
                              if (allSelected) {
                                _selectedUrls.clear();
                                _selecting = false;
                              } else {
                                _selectedUrls
                                  ..clear()
                                  ..addAll(allVisibleUrls);
                              }
                            });
                          },
                        ) : AnimatedBuilder(
                          animation: ctrl.downloads,
                          builder: (_, __) {
                          final dlItems = _kind == PanelKind.downloads ? ctrl.downloads.items : const <DownloadItem>[];
                          final dlRunningCount = dlItems.where((d) => d.status == DlStatus.running || d.status == DlStatus.merging).length;
                          final dlPausedCount = dlItems.where((d) => d.status == DlStatus.paused || d.status == DlStatus.queuedWifi || d.status == DlStatus.failed).length;
                          final dlFailedCount = dlItems.where((d) => d.status == DlStatus.failed).length;
                          final dlTotalSpd = dlItems.where((d) => d.status == DlStatus.running).fold<int>(0, (s, d) => s + d.speedBytesPerSec);
                          return Padding(
                            padding: kAurexHeaderRowPadding,
                            child: SizedBox(
                              height: kAurexHeaderRowHeight,
                              child: Row(
                                children: [
                                  GlassCircleButton(
                                    icon: AppleIcons.arrowBack,
                                    semanticLabel: 'Back',
                                    onTap: () => Navigator.pop(context),
                                    size: 40,
                                    iconSize: 19,
                                    useBlur: false,
                                  ),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: _kind == PanelKind.downloads
                                        ? Column(
                                            crossAxisAlignment: CrossAxisAlignment.start,
                                            mainAxisAlignment: MainAxisAlignment.center,
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              Text(
                                                headerTitle,
                                                style: TextStyle(
                                                  color: p.textPrimary,
                                                  fontSize: 22,
                                                  fontWeight: FontWeight.w700,
                                                  letterSpacing: -0.55,
                                                  height: 1.06,
                                                ),
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                              ),
                                              const SizedBox(height: 2),
                                              SizedBox(
                                                height: 18,
                                                child: Row(
                                                  children: [
                                                    if (dlRunningCount > 0) ...[
                                                      Container(
                                                        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 1),
                                                        decoration: BoxDecoration(
                                                          color: accent.withAlpha(p.dark ? 44 : 28),
                                                          borderRadius: BorderRadius.circular(999),
                                                        ),
                                                        child: Row(
                                                          mainAxisSize: MainAxisSize.min,
                                                          children: [
                                                            _PulsingStatusDot(color: accent, pulsing: true),
                                                            const SizedBox(width: 5),
                                                            Text(
                                                              '$dlRunningCount active',
                                                              style: TextStyle(
                                                                color: accent,
                                                                fontSize: 11.5,
                                                                fontWeight: FontWeight.w600,
                                                                height: 1.1,
                                                                fontFeatures: const [FontFeature.tabularFigures()],
                                                              ),
                                                            ),
                                                          ],
                                                        ),
                                                      ),
                                                      if (dlTotalSpd > 0) ...[
                                                        const SizedBox(width: 6),
                                                        _buildSpeedText(
                                                          dlTotalSpd,
                                                          p.dark,
                                                          fontSize: 12,
                                                          reduced: MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion,
                                                        ),
                                                      ],
                                                      Flexible(
                                                        child: Text(
                                                          ' · ${dlItems.length} total',
                                                          maxLines: 1,
                                                          overflow: TextOverflow.ellipsis,
                                                          style: TextStyle(
                                                            color: p.textSecondary,
                                                            fontSize: 12,
                                                            fontWeight: FontWeight.w500,
                                                            height: 1.1,
                                                            fontFeatures: const [FontFeature.tabularFigures()],
                                                          ),
                                                        ),
                                                      ),
                                                    ] else if (dlFailedCount > 0) ...[
                                                      Text(
                                                        '$dlFailedCount failed',
                                                        style: TextStyle(
                                                          color: p.badText,
                                                          fontSize: 12,
                                                          fontWeight: FontWeight.w600,
                                                          height: 1.1,
                                                          fontFeatures: const [FontFeature.tabularFigures()],
                                                        ),
                                                      ),
                                                      Flexible(
                                                        child: Text(
                                                          ' · ${dlItems.length} total',
                                                          maxLines: 1,
                                                          overflow: TextOverflow.ellipsis,
                                                          style: TextStyle(
                                                            color: p.textSecondary,
                                                            fontSize: 12,
                                                            fontWeight: FontWeight.w500,
                                                            height: 1.1,
                                                            fontFeatures: const [FontFeature.tabularFigures()],
                                                          ),
                                                        ),
                                                      ),
                                                    ] else
                                                      Text(
                                                        '${dlItems.length} total',
                                                        style: TextStyle(
                                                          color: p.textSecondary,
                                                          fontSize: 12,
                                                          fontWeight: FontWeight.w500,
                                                          height: 1.1,
                                                          fontFeatures: const [FontFeature.tabularFigures()],
                                                        ),
                                                      ),
                                                  ],
                                                ),
                                              ),
                                            ],
                                          )
                                        : Text(
                                            headerTitle,
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: 26,
                                              fontWeight: FontWeight.w700,
                                              letterSpacing: -0.65,
                                              height: 1.05,
                                            ),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                          ),
                                  ),
                                  if (_kind == PanelKind.bookmarks)
                                    GlassCircleButton(
                                      icon: AppleIcons.add,
                                      semanticLabel: 'Add bookmark or folder',
                                      size: 36,
                                      iconSize: 17,
                                      useBlur: false,
                                      onTap: _showBookmarksMenuSheet,
                                    )
                                  else if (_kind == PanelKind.history && ctrl.history.isNotEmpty)
                                    GlassCircleButton(
                                      icon: AppleIcons.delete,
                                      semanticLabel: ctrl.t('Clear history'),
                                      size: 36,
                                      iconSize: 16,
                                      useBlur: false,
                                      tint: p.badText,
                                      onTap: _showClearHistoryRangeSheet,
                                    )
                                  else if (_kind == PanelKind.downloads)
                                    GlassSurface(
                                      radius: 999,
                                      variant: GlassVariant.bar,
                                      useBlur: false,
                                      padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 3),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          if (dlRunningCount > 0)
                                            Semantics(
                                              button: true,
                                              label: ctrl.t('Pause all'),
                                              child: GlowPress(
                                                onTap: () {
                                                  AurexHaptics.tick();
                                                  ctrl.downloads.pauseAll();
                                                },
                                                radius: 17,
                                                child: SizedBox(
                                                  width: 34,
                                                  height: 34,
                                                  child: Center(child: AppleIcon(AppleIcons.pause, size: 16, color: accent)),
                                                ),
                                              ),
                                            )
                                          else if (dlPausedCount > 0)
                                            Semantics(
                                              button: true,
                                              label: ctrl.t('Resume all'),
                                              child: GlowPress(
                                                onTap: () {
                                                  AurexHaptics.tick();
                                                  ctrl.downloads.resumeAll();
                                                },
                                                radius: 17,
                                                child: SizedBox(
                                                  width: 34,
                                                  height: 34,
                                                  child: Center(child: AppleIcon(AppleIcons.playArrow, size: 16, color: accent)),
                                                ),
                                              ),
                                            ),
                                          Semantics(
                                            button: true,
                                            label: 'New download URL',
                                            child: GlowPress(
                                              onTap: () {
                                                AurexHaptics.tick();
                                                _showAddDownloadUrlDialog();
                                              },
                                              radius: 17,
                                              child: SizedBox(
                                                width: 34,
                                                height: 34,
                                                child: Center(child: AppleIcon(AppleIcons.add, size: 17, color: p.textPrimary)),
                                              ),
                                            ),
                                          ),
                                          Semantics(
                                            button: true,
                                            label: 'Download settings',
                                            child: GlowPress(
                                              onTap: () {
                                                AurexHaptics.tick();
                                                Navigator.of(context).push(
                                                  AurexPageRoute.push(DownloadSettingsScreen(ctrl: ctrl)),
                                                );
                                              },
                                              radius: 17,
                                              child: SizedBox(
                                                width: 34,
                                                height: 34,
                                                child: Center(child: AppleIcon(AppleIcons.settings, size: 17, color: p.textPrimary)),
                                              ),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                ],
                              ),
                            ),
                          );
                        },),
                      ),
                      ),
                    ),

                  if (!_selecting)
                    Positioned(
                      left: AurexToolbarSpec.horizontalMarginFor(context),
                      right: AurexToolbarSpec.horizontalMarginFor(context),
                      bottom: AurexToolbarSpec.bottomMarginFor(context),
                      child: AurexLiquidDockBar(
                        activeIndex: _kind.index,
                        itemCount: 3,
                        accent: accent,
                        captureSignature: '${_kind.index}_${ctrl.downloads.items.where((d) => d.status == DlStatus.running).length}',
                        onSelect: (idx) => _switchKind(PanelKind.values[idx]),
                        children: [
                          for (final item in [
                            (idx: 0, icon: AppleIcons.bookmark, label: ctrl.t('Bookmarks')),
                            (idx: 1, icon: AppleIcons.history, label: ctrl.t('History')),
                            (idx: 2, icon: AppleIcons.download, label: ctrl.t('Downloads')),
                          ])
                            Column(
                              mainAxisAlignment: MainAxisAlignment.center,
                              children: [
                                AppleIcon(item.icon, size: 19, color: _kind.index == item.idx ? accent : p.textSecondary),
                                const SizedBox(height: 2),
                                Text(item.label, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: _kind.index == item.idx ? accent : p.textSecondary, fontSize: 10.5, fontWeight: _kind.index == item.idx ? FontWeight.w700 : FontWeight.w500, letterSpacing: -0.1)),
                              ],
                            ),
                        ],
                      ),
                    ),

                  // 4. Multi-Select Action Dock
                  if (_selecting && _selectedUrls.isNotEmpty)
                    Positioned(
                      left: AurexToolbarSpec.horizontalMarginFor(context),
                      right: AurexToolbarSpec.horizontalMarginFor(context),
                      bottom: AurexToolbarSpec.bottomMarginFor(context),
                      child: Center(
                        child: UnifiedSelectionActionBar(
                          children: [
                            if (_kind == PanelKind.history)
                              UnifiedSelectionAction(
                                icon: AppleIcons.bookmark,
                                label: ctrl.t('Bookmark'),
                                tint: accent,
                                onTap: () {
                                  ctrl.bookmarkHistoryUrls(_selectedUrls);
                                  setState(() {
                                    _selecting = false;
                                    _selectedUrls.clear();
                                  });
                                },
                              ),
                            UnifiedSelectionAction(
                              icon: AppleIcons.share,
                              label: ctrl.t('Share'),
                              tint: p.textPrimary,
                              onTap: () async {
                                if (_kind == PanelKind.downloads) {
                                  final selItems = ctrl.downloads.items
                                      .where((d) => _selectedUrls.contains('${d.id}'))
                                      .toList();
                                  if (selItems.length == 1 && selItems.first.status == DlStatus.done) {
                                    final d = selItems.first;
                                    final hasLocal = d.filePath.isNotEmpty && await File(d.filePath).exists();
                                    final target = hasLocal
                                        ? d.filePath
                                        : (d.publicUri.isNotEmpty ? d.publicUri : d.filePath);
                                    NativeBridge.shareFile(target, mime: d.mime);
                                  } else {
                                    final lines = selItems.map((d) => d.url.isNotEmpty ? d.url : d.fileName).join('\n');
                                    if (lines.isNotEmpty) NativeBridge.shareText(lines);
                                  }
                                } else {
                                  NativeBridge.shareText(_selectedUrls.join('\n'));
                                }
                                if (!mounted) return;
                                setState(() {
                                  _selecting = false;
                                  _selectedUrls.clear();
                                });
                              },
                            ),
                            UnifiedSelectionAction(
                              icon: AppleIcons.delete,
                              label: '${ctrl.t('Delete')} (${_selectedUrls.length})',
                              tint: p.badText,
                              onTap: () {
                                AurexHaptics.destructive();
                                if (_kind == PanelKind.bookmarks) {
                                  ctrl.removeBookmarksBulk(_selectedUrls, privateOnly: isPrivBm);
                                } else if (_kind == PanelKind.history) {
                                  ctrl.removeHistoryBulk(_selectedUrls);
                                } else if (_kind == PanelKind.downloads) {
                                  final toDel = ctrl.downloads.items
                                      .where((d) => _selectedUrls.contains('${d.id}'))
                                      .toList();
                                  for (final item in toDel) {
                                    ctrl.downloads.deleteItem(item);
                                  }
                                }
                                setState(() {
                                  _selecting = false;
                                  _selectedUrls.clear();
                                });
                              },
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
        ),
        );
      },
    );
    }

    if (needDarkWrap) {
      return Theme(
        data: outerTheme.copyWith(brightness: Brightness.dark),
        child: Builder(builder: buildSheet),
      );
    }
    return buildSheet(context);
  }

  /// Exact iOS 27 `.g.sf` inline 36dp search field.
  Widget _buildGlassSearchField(String placeholder, AurexPalette p) {
    return GlassSurface(
      radius: 18,
      variant: GlassVariant.bar,
      useBlur: false,
      padding: const EdgeInsets.symmetric(horizontal: 13),
      child: SizedBox(
        height: 42,
        child: Row(
          children: [
            AppleIcon(AppleIcons.search, size: 14, color: p.textTertiary),
            const SizedBox(width: 8),
            Expanded(
              child: TextField(
                controller: _searchCtrl,
                style: TextStyle(color: p.textPrimary, fontSize: 15),
                decoration: InputDecoration(
                  hintText: placeholder,
                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 15),
                  border: InputBorder.none,
                  isDense: true,
                ),
                onChanged: (v) => setState(() => _query = v.trim().toLowerCase()),
              ),
            ),
            if (_query.isNotEmpty)
              GestureDetector(
                onTap: () {
                  _searchCtrl.clear();
                  setState(() => _query = '');
                },
                child: AppleIcon(AppleIcons.close, size: 14, color: p.textTertiary),
              ),
          ],
        ),
      ),
    );
  }

  Widget _buildBookmarks(BrowserController ctrl, AurexPalette p, Color accent) {
    final isPriv = _selectedFolder == '__private__';
    final inSubFolder = !isPriv && _selectedFolder.isNotEmpty;
    final source = isPriv ? ctrl.privateBookmarks : ctrl.bookmarks;
    final folderSet = ctrl.bookmarkFolders.toSet();
    final list = source.where((b) {
      if (inSubFolder && b.folder != _selectedFolder) return false;
      if (!inSubFolder && !isPriv && _query.isEmpty && b.folder.isNotEmpty && folderSet.contains(b.folder)) return false;
      if (_query.isNotEmpty) {
        return b.title.toLowerCase().contains(_query) || b.url.toLowerCase().contains(_query);
      }
      return true;
    }).toList();

    final showFolders = !isPriv && !inSubFolder && _query.isEmpty && !_selecting;
    final folders = ctrl.bookmarkFolders;

    _dragSelect.pruneMissing(list.map((e) => e.url));

    Future<void> renameFolder(String f) async {
      final next = await showGlassInputDialog(
        context,
        title: 'Rename Folder',
        initialValue: f,
        confirmLabel: ctrl.t('Save'),
        cancelLabel: ctrl.t('Cancel'),
        accent: accent,
      );
      if (next != null && next.trim().isNotEmpty) {
        ctrl.renameBookmarkFolder(f, next);
      }
    }

    Future<void> confirmDeleteFolder(String f) async {
      AurexHaptics.hold();
      await showAurexModalSheet<void>(
        context: context,
        builder: (ctx) => SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(12, 10, 12, 12),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SheetHandle(),
                  SettingsGroup(
                    nested: true,
                    children: [
                      SettingsRow(
                        icon: AppleIcons.delete,
                        iconColor: p.bad,
                        title: 'Delete "$f" (keep bookmarks)',
                        destructive: true,
                        onTap: () {
                          Navigator.pop(ctx);
                          ctrl.deleteBookmarkFolder(f, deleteBookmarks: false);
                        },
                      ),
                      SettingsRow(
                        icon: AppleIcons.deleteSweep,
                        iconColor: p.bad,
                        title: 'Delete "$f" & bookmarks',
                        destructive: true,
                        onTap: () {
                          Navigator.pop(ctx);
                          ctrl.deleteBookmarkFolder(f, deleteBookmarks: true);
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

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _bmScrollCtrl,
      orderedIds: list.map((e) => e.url).toList(growable: false),
      onStrokeEnd: () => setState(() {}),
      onApply: (url, select) {
        setState(() {
          _selecting = true;
          if (select) _selectedUrls.add(url); else _selectedUrls.remove(url);
        });
      },
      child: CustomScrollView(
        cacheExtent: 480,
        controller: _bmScrollCtrl,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        slivers: [
          SliverPadding(
            padding: EdgeInsets.fromLTRB(16, MediaQuery.paddingOf(context).top + 80, 16, 0),
            sliver: SliverToBoxAdapter(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
          _buildGlassSearchField(ctrl.t('Search Bookmarks'), p),
          const SizedBox(height: 10),

          // Old Aurex Normal | Private segmented switch at top (when not inside a subfolder)
          if (!inSubFolder) ...[
            GlassSegmented(
              options: [
                '${ctrl.t('Normal')}  ${ctrl.bookmarks.length}',
                '${ctrl.t('Private')}  ${ctrl.privateBookmarks.length}',
              ],
              selected: isPriv ? 1 : 0,
              accent: accent,
              onSelect: (sel) {
                if (sel == 1 && !isPriv) {
                  _selectPrivateBookmarks();
                } else if (sel == 0 && isPriv) {
                  setState(() {
                    _selectedFolder = '';
                    _selecting = false;
                    _selectedUrls.clear();
                  });
                }
              },
            ),
            const SizedBox(height: 10),
          ] else ...[
            Row(
              children: [
                _DlFilterChip(
                  label: '← ${ctrl.t('All')}',
                  selected: false,
                  accent: ctrl.accentColor,
                  onTap: () => setState(() => _selectedFolder = ''),
                ),
                const SizedBox(width: 8),
                _DlFilterChip(
                  label: _selectedFolder,
                  selected: true,
                  accent: accent,
                  onTap: () {},
                ),
              ],
            ),
            const SizedBox(height: 10),
          ],

          // Old Aurex Folders Section (top comfortable cards with 38dp tinted icon + count)
          if (showFolders) ...[
            Padding(
              padding: const EdgeInsets.fromLTRB(2, 2, 2, 8),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      folders.isEmpty ? 'Organize with folders' : ctrl.t('Folders'),
                      style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w600),
                    ),
                  ),
                  GlowPress(
                    onTap: _showCreateFolderDialog,
                    radius: 99,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                      decoration: BoxDecoration(
                        color: accent.withAlpha(p.dark ? 42 : 28),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          AppleIcon(AppleIcons.add, size: 14, color: accent),
                          const SizedBox(width: 4),
                          Text('New folder', style: TextStyle(color: accent, fontSize: 12, fontWeight: FontWeight.w600)),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
            for (var i = 0; i < folders.length; i++) ...[
              Builder(builder: (_) {
                final f = folders[i];
                final fCnt = ctrl.bookmarks.where((b) => b.folder == f).length;
                final fColor = _folderColors[i % _folderColors.length];
                return Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: GlassSurface(
                    radius: kCardRadius,
                    variant: GlassVariant.grouped,
                    useBlur: false,
                    onTap: () => setState(() => _selectedFolder = f),
                    padding: const EdgeInsets.fromLTRB(12, 10, 8, 10),
                    child: Row(
                      children: [
                        Container(
                          width: 38,
                          height: 38,
                          decoration: BoxDecoration(
                            color: fColor.withAlpha(p.dark ? 52 : 34),
                            borderRadius: BorderRadius.circular(11),
                          ),
                          alignment: Alignment.center,
                          child: AppleIcon(AppleIcons.folderZip, size: 20, color: fColor),
                        ),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                f,
                                style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w600, letterSpacing: -0.2),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                              const SizedBox(height: 1),
                              Text(
                                fCnt == 0 ? 'Empty folder' : '$fCnt ${fCnt == 1 ? 'bookmark' : 'bookmarks'}',
                                style: TextStyle(color: p.textSecondary, fontSize: 12),
                                maxLines: 1,
                              ),
                            ],
                          ),
                        ),
                        GlowPress(
                          onTap: () => renameFolder(f),
                          radius: 16,
                          child: SizedBox(
                            width: 32,
                            height: 32,
                            child: Center(child: AppleIcon(AppleIcons.edit, size: 15, color: p.textSecondary)),
                          ),
                        ),
                        GlowPress(
                          onTap: () => confirmDeleteFolder(f),
                          radius: 16,
                          child: SizedBox(
                            width: 32,
                            height: 32,
                            child: Center(child: AppleIcon(AppleIcons.delete, size: 15, color: p.textSecondary)),
                          ),
                        ),
                        const SizedBox(width: 2),
                        AppleIcon(AppleIcons.chevronRight, size: 17, color: p.textTertiary),
                      ],
                    ),
                  ),
                );
              }),
            ],
            if (folders.isNotEmpty && list.isNotEmpty)
              Padding(
                padding: const EdgeInsets.fromLTRB(2, 2, 2, 8),
                child: Text(
                  ctrl.t('Bookmarks'),
                  style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w600),
                ),
              ),
          ],

          // Old Aurex Comfortable Individual 2-Line Bookmark Cards (10dp gap, 36dp SiteBadge)
          if (list.isEmpty && (!showFolders || folders.isEmpty || _query.isNotEmpty))
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 32),
              child: AurexEmptyState(
                icon: inSubFolder ? AppleIcons.folderZip : (isPriv ? AppleIcons.incognito : AppleIcons.bookmark),
                title: _query.isNotEmpty
                    ? 'No matches'
                    : (inSubFolder ? 'Folder is empty' : (isPriv ? 'No private bookmarks' : 'No bookmarks yet')),
                subtitle: _query.isNotEmpty
                    ? 'Try a different search.'
                    : 'Tap + above or Bookmark in the menu to save sites.',
              ),
            ),
                ],
              ),
            ),
          ),
          if (list.isNotEmpty)
            SliverPadding(
              padding: EdgeInsets.fromLTRB(16, 0, 16, AurexToolbarSpec.bottomMarginFor(context) + (_selecting ? 96 : 80)),
              sliver: SliverList.builder(
                itemCount: list.length,
                itemBuilder: (context, idx) {
                  final b = list[idx];
                  final isSel = _selectedUrls.contains(b.url);
                  final host = hostOfUrl(b.url).replaceFirst('www.', '');
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                child: SwipeActionRow(
                  itemKey: ValueKey('bm_${b.url}_$idx'),
                  enabled: !_selecting && !_dragSelect.isDragging,
                  cornerRadius: kCardRadius,
                  shareColor: accent,
                  canShare: b.url.startsWith('http'),
                  onShare: () => NativeBridge.shareText(b.url),
                  onDelete: () {
                    if (isPriv) {
                      ctrl.removeBookmarksBulk({b.url}, privateOnly: true);
                    } else {
                      ctrl.removeBookmark(b.url);
                    }
                  },
                  child: KeyedSubtree(
                    key: _dragSelect.keyFor(b.url),
                    child: AnimatedScale(
                      scale: isSel ? 0.985 : 1.0,
                      duration: AurexMotion.fast,
                      curve: AurexMotion.easeSpring,
                      child: GlassSurface(
                        radius: kCardRadius,
                        variant: GlassVariant.grouped,
                        useBlur: false,
                        tint: isSel ? accent.withAlpha(p.dark ? 62 : 34) : null,
                        onTap: () {
                          AurexHaptics.tick();
                          if (_selecting) {
                            setState(() {
                              if (isSel) {
                                _selectedUrls.remove(b.url);
                                if (_selectedUrls.isEmpty) _selecting = false;
                              } else {
                                _selectedUrls.add(b.url);
                              }
                            });
                            return;
                          }
                          ctrl.loadInTab(ctrl.focusedTab, b.url);
                          Navigator.pop(context);
                        },
                        onLongPress: () {
                          final pre = Set<String>.from(_selectedUrls);
                          final adding = !isSel;
                          setState(() {
                            _selecting = true;
                            if (adding) _selectedUrls.add(b.url); else _selectedUrls.remove(b.url);
                          });
                          _dragSelect.startStroke(b.url, adding: adding, preStrokeSelected: pre);
                        },
                        padding: const EdgeInsets.fromLTRB(14, 11, 10, 11),
                        child: Row(
                          children: [
                            if (_selecting) ...[
                              SelectDot(selected: isSel, accent: accent, size: 20),
                              const SizedBox(width: 12),
                            ],
                            SiteBadge(host: host.isEmpty ? 'aurex' : host, size: 36, letter: b.title),
                            const SizedBox(width: 12),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    b.title.isNotEmpty ? b.title : host,
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 16,
                                      fontWeight: FontWeight.w500,
                                      letterSpacing: -0.3,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  const SizedBox(height: 2),
                                  Row(
                                    children: [
                                      if (_query.isNotEmpty && b.folder.isNotEmpty) ...[
                                        Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 1),
                                          decoration: BoxDecoration(
                                            color: accent.withAlpha(36),
                                            borderRadius: BorderRadius.circular(99),
                                          ),
                                          child: Text(
                                            b.folder,
                                            style: TextStyle(color: accent, fontSize: 10.5, fontWeight: FontWeight.w600),
                                            maxLines: 1,
                                          ),
                                        ),
                                        const SizedBox(width: 6),
                                      ],
                                      Expanded(
                                        child: Text(
                                          host.isNotEmpty ? host : b.url,
                                          style: TextStyle(color: p.textSecondary, fontSize: 12),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                      ),
                                    ],
                                  ),
                                ],
                              ),
                            ),
                            if (!_selecting) ...[
                              const SizedBox(width: 4),
                              if (!isPriv && folders.isNotEmpty)
                                GlowPress(
                                  onTap: () => _showMoveFolderSheet(b),
                                  radius: 16,
                                  child: SizedBox(
                                    width: 32,
                                    height: 32,
                                    child: Center(child: AppleIcon(AppleIcons.folderZip, size: 15, color: p.textSecondary)),
                                  ),
                                ),
                              GlowPress(
                                onTap: () => _showBookmarkEditorDialog(existing: b, privateMode: isPriv),
                                radius: 16,
                                child: SizedBox(
                                  width: 32,
                                  height: 32,
                                  child: Center(child: AppleIcon(AppleIcons.edit, size: 15, color: p.textSecondary)),
                                ),
                              ),
                              GlowPress(
                                onTap: () {
                                  if (isPriv) {
                                    ctrl.removeBookmarksBulk({b.url}, privateOnly: true);
                                  } else {
                                    ctrl.removeBookmark(b.url);
                                  }
                                },
                                radius: 16,
                                child: SizedBox(
                                  width: 32,
                                  height: 32,
                                  child: Center(child: AppleIcon(AppleIcons.delete, size: 15, color: p.textSecondary)),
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
                },
              ),
            )
          else
            SliverToBoxAdapter(child: SizedBox(height: _selecting ? 92 : 28)),
        ],
      ),
    );
  }
  Widget _buildHistory(BrowserController ctrl, AurexPalette p, Color accent) {
    final list = ctrl.history.where((h) {
      if (_query.isEmpty) return true;
      return h.title.toLowerCase().contains(_query) || h.url.toLowerCase().contains(_query);
    }).toList();

    _dragSelect.pruneMissing(list.map((e) => e.url));

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _histScrollCtrl,
      orderedIds: list.map((e) => e.url).toList(growable: false),
      onStrokeEnd: () => setState(() {}),
      onApply: (url, select) {
        setState(() {
          _selecting = true;
          if (select) _selectedUrls.add(url); else _selectedUrls.remove(url);
        });
      },
      child: CustomScrollView(
        cacheExtent: 480,
        controller: _histScrollCtrl,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        slivers: [
          SliverPadding(
            padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 80, 14, 0),
            sliver: SliverToBoxAdapter(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
          _buildGlassSearchField(ctrl.t('Search History'), p),
          if (ctrl.history.isNotEmpty) ...[
            const SizedBox(height: 8),
            AurexHorizontalFade(
              child: SizedBox(height: 32, child: ListView(
                scrollDirection: Axis.horizontal,
                physics: const AurexBouncingScrollPhysics(),
                children: [
                _DlFilterChip(
                  label: 'Clear last hour',
                  selected: false,
                  accent: accent,
                  onTap: () {
                    AurexHaptics.tick();
                    ctrl.clearHistoryWithin(const Duration(hours: 1), 'Last hour');
                  },
                ),
                const SizedBox(width: 6),
                _DlFilterChip(
                  label: 'Clear today',
                  selected: false,
                  accent: accent,
                  onTap: () {
                    AurexHaptics.tick();
                    ctrl.clearHistoryWithin(const Duration(hours: 24), 'Today');
                  },
                ),
                const SizedBox(width: 6),
                _DlFilterChip(
                  label: 'Last 7 days',
                  selected: false,
                  accent: accent,
                  onTap: () {
                    AurexHaptics.tick();
                    ctrl.clearHistoryWithin(const Duration(days: 7), 'Last 7 days');
                  },
                ),
                const SizedBox(width: 6),
                _DlFilterChip(
                  label: 'Clear all',
                  selected: false,
                  accent: p.bad,
                  onTap: () async {
                    final ok = await showGlassConfirmDialog(
                      context,
                      title: 'Clear all history?',
                      message: 'All browsing history entries will be removed.',
                      confirmLabel: ctrl.t('Clear'),
                      cancelLabel: ctrl.t('Cancel'),
                      destructive: true,
                    );
                    if (ok) ctrl.clearHistory();
                  },
                ),
              ],
            )),
            ),
          ],
          const SizedBox(height: 10),
          if (list.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 34),
              child: AurexEmptyState(
                icon: AppleIcons.history,
                title: _query.isNotEmpty ? 'No matching history' : 'History is empty',
                subtitle: 'Websites you visit appear here.',
              ),
            ),
                ],
              ),
            ),
          ),
          if (list.isNotEmpty)
            SliverPadding(
              padding: EdgeInsets.fromLTRB(14, 0, 14, AurexToolbarSpec.bottomMarginFor(context) + (_selecting ? 96 : 80)),
              sliver: SliverList.builder(
                itemCount: list.length,
                itemBuilder: (context, idx) {
                  final h = list[idx];
                  final isSel = _selectedUrls.contains(h.url);
                  final host = hostOfUrl(h.url).replaceFirst('www.', '');
                  final title = h.title.isNotEmpty ? h.title : host;
                  final ago = _timeAgo(h.timeMs);
                  final isFirst = idx == 0;
                  final isLast = idx == list.length - 1;
                  final scope = AurexGlassScope.of(context);
                  final rowRadius = BorderRadius.vertical(
                    top: isFirst ? const Radius.circular(kCardRadius) : Radius.zero,
                    bottom: isLast ? const Radius.circular(kCardRadius) : Radius.zero,
                  );
                  return ClipRRect(
                    borderRadius: rowRadius,
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        color: p.groupedFill(scope.glassStrength),
                        borderRadius: rowRadius,
                      ),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                      SwipeActionRow(
                        itemKey: ValueKey('hist_${h.url}_$idx'),
                        enabled: !_selecting && !_dragSelect.isDragging,
                        cornerRadius: 14,
                        shareColor: accent,
                        canShare: h.url.startsWith('http'),
                        onShare: () => NativeBridge.shareText(h.url),
                        onDelete: () => ctrl.removeHistoryBulk({h.url}),
                        child: KeyedSubtree(
                          key: _dragSelect.keyFor(h.url),
                          child: GlowPress(
                            radius: 14,
                            haptic: false,
                            onTap: () {
                              AurexHaptics.tick();
                              if (_selecting) {
                                setState(() {
                                  if (isSel) {
                                    _selectedUrls.remove(h.url);
                                    if (_selectedUrls.isEmpty) _selecting = false;
                                  } else {
                                    _selectedUrls.add(h.url);
                                  }
                                });
                                return;
                              }
                              ctrl.loadInTab(ctrl.focusedTab, h.url);
                              Navigator.pop(context);
                            },
                            onLongPress: () {
                              final pre = Set<String>.from(_selectedUrls);
                              final adding = !isSel;
                              setState(() {
                                _selecting = true;
                                if (adding) _selectedUrls.add(h.url); else _selectedUrls.remove(h.url);
                              });
                              _dragSelect.startStroke(h.url, adding: adding, preStrokeSelected: pre);
                            },
                            child: AnimatedScale(
                              scale: isSel ? 0.98 : 1.0,
                              duration: AurexMotion.fast,
                              curve: AurexMotion.easeSpring,
                              child: Container(
                                color: isSel ? accent.withAlpha(36) : Colors.transparent,
                                constraints: BoxConstraints(minHeight: AurexGlassScope.of(context).rowHeight),
                                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                                child: Row(
                                  children: [
                                    if (_selecting) ...[
                                      SelectDot(selected: isSel, accent: accent, size: 20),
                                      const SizedBox(width: 10),
                                    ] else ...[
                                      SiteBadge(host: host.isEmpty ? 'aurex' : host, size: 32, letter: title),
                                      const SizedBox(width: 10),
                                    ],
                                    Expanded(
                                      child: Text(
                                        title,
                                        style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w500),
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    ConstrainedBox(
                                      constraints: const BoxConstraints(maxWidth: 135),
                                      child: Text(
                                        ago.isNotEmpty ? '$host · $ago' : host,
                                        style: TextStyle(color: p.textTertiary, fontSize: 13),
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    ),
                                    const SizedBox(width: 4),
                                    AppleIcon(AppleIcons.chevronRight, size: 13, color: p.textTertiary),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                      if (!isLast) const GlassDivider(indent: 48),
                        ],
                      ),
                    ),
                  );
                },
              ),
            )
          else
            SliverToBoxAdapter(child: SizedBox(height: _selecting ? 92 : 24)),
        ],
      ),
    );
  }

  Widget _buildDownloads(BrowserController ctrl, AurexPalette p, Color accent) {
    final all = ctrl.downloads.items;
    final activeCount = all.where((d) => d.status != DlStatus.done).length;
    final catCounts = <DlCategory, int>{};
    for (final d in all) {
      final c = DlCategoryClassifier.of(d);
      catCounts[c] = (catCounts[c] ?? 0) + 1;
    }
    final effectiveActiveOnly = _dlActiveOnly && activeCount > 0;
    final effectiveCategory = (!effectiveActiveOnly && _dlCategory != DlCategory.all && (catCounts[_dlCategory] ?? 0) > 0)
        ? _dlCategory
        : DlCategory.all;

    final filtered = all.where((d) {
      if (effectiveActiveOnly && d.status == DlStatus.done) return false;
      if (effectiveCategory != DlCategory.all && DlCategoryClassifier.of(d) != effectiveCategory) return false;
      if (_query.isNotEmpty && !d.fileName.toLowerCase().contains(_query)) return false;
      return true;
    }).toList();

    final showClipBanner = _clipDlUrl.isNotEmpty &&
        _clipDlUrl != _dismissedClipUrl &&
        !all.any((d) => d.url == _clipDlUrl);
    final showCatStrip = all.isNotEmpty && (activeCount > 0 || catCounts.length > 1);

    final orderedIds = filtered.map((d) => '${d.id}').toList(growable: false);
    _dragSelect.pruneMissing(orderedIds);

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _dlScrollCtrl,
      orderedIds: orderedIds,
      onStrokeEnd: () => setState(() {}),
      onApply: (id, select) {
        setState(() {
          _selecting = true;
          if (select) _selectedUrls.add(id); else _selectedUrls.remove(id);
        });
      },
      child: AurexScrollEdgeWrapper(child: CustomScrollView(
      controller: _dlScrollCtrl,
      cacheExtent: 640,
      physics: _dragSelect.isDragging
          ? const NeverScrollableScrollPhysics()
          : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
      slivers: [
        SliverPadding(
          padding: EdgeInsets.fromLTRB(16, MediaQuery.paddingOf(context).top + 84, 16, 0),
          sliver: SliverToBoxAdapter(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (all.length > 5) ...[
                  _buildGlassSearchField(ctrl.t('Search Downloads'), p),
                  const SizedBox(height: 10),
                ],
                if (showCatStrip) ...[
                  AurexHorizontalFade(
                    child: SizedBox(
                      height: 34,
                      child: ListView(
                        cacheExtent: 640,
                        scrollDirection: Axis.horizontal,
                        physics: const AurexBouncingScrollPhysics(),
                      children: [
                        Padding(
                          padding: const EdgeInsets.only(right: 7),
                          child: _DlCategoryChip(
                            icon: AppleIcons.download,
                            label: ctrl.t('All'),
                            count: all.length,
                            color: accent,
                            selected: !effectiveActiveOnly && effectiveCategory == DlCategory.all,
                            onTap: () {
                              AurexHaptics.tick();
                              setState(() {
                                _dlActiveOnly = false;
                                _dlCategory = DlCategory.all;
                              });
                            },
                          ),
                        ),
                        if (activeCount > 0)
                          Padding(
                            padding: const EdgeInsets.only(right: 7),
                            child: _DlCategoryChip(
                              icon: AppleIcons.bolt,
                              label: ctrl.t('Active'),
                              count: activeCount,
                              color: accent,
                              selected: effectiveActiveOnly,
                              onTap: () {
                                AurexHaptics.tick();
                                setState(() {
                                  _dlActiveOnly = true;
                                  _dlCategory = DlCategory.all;
                                });
                              },
                            ),
                          ),
                        for (final c in DlCategory.values)
                          if (c != DlCategory.all && (catCounts[c] ?? 0) > 0)
                            Padding(
                              padding: const EdgeInsets.only(right: 7),
                              child: Builder(builder: (_) {
                                final vis = _dlCategoryVisual(c, accent);
                                return _DlCategoryChip(
                                  icon: vis.icon,
                                  label: c.label,
                                  count: catCounts[c]!,
                                  color: vis.color,
                                  selected: !effectiveActiveOnly && effectiveCategory == c,
                                  onTap: () {
                                    AurexHaptics.tick();
                                    setState(() {
                                      _dlActiveOnly = false;
                                      _dlCategory = c;
                                    });
                                  },
                                );
                              }),
                            ),
                      ],
                    ),
                  ),
                  ),
                  const SizedBox(height: 10),
                ],
                if (showClipBanner) ...[
                  GlassSurface(
                    radius: 18,
                    variant: GlassVariant.grouped,
                    useBlur: false,
                    padding: const EdgeInsets.fromLTRB(12, 10, 8, 10),
                    child: Row(
                      children: [
                        Container(
                          width: 34,
                          height: 34,
                          decoration: BoxDecoration(
                            color: accent.withAlpha(p.dark ? 44 : 26),
                            borderRadius: BorderRadius.circular(11),
                          ),
                          alignment: Alignment.center,
                          child: AppleIcon(AppleIcons.download, size: 17, color: accent),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(
                                'Link in clipboard',
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                  letterSpacing: -0.15,
                                ),
                              ),
                              const SizedBox(height: 1),
                              Text(
                                _clipDlUrl,
                                style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ],
                          ),
                        ),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: ctrl.t('Download'),
                          accent: true,
                          accentColor: accent,
                          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                          onTap: () async {
                            final u = _clipDlUrl;
                            setState(() {
                              _dismissedClipUrl = u;
                              _clipDlUrl = '';
                            });
                            await ctrl.downloads.startDownload(url: u);
                            ctrl.notify(ctrl.t('Download started'));
                          },
                        ),
                        const SizedBox(width: 2),
                        GlowPress(
                          onTap: () => setState(() {
                            _dismissedClipUrl = _clipDlUrl;
                            _clipDlUrl = '';
                          }),
                          radius: 15,
                          child: SizedBox(
                            width: 30,
                            height: 30,
                            child: Center(child: AppleIcon(AppleIcons.close, size: 14, color: p.textTertiary)),
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 10),
                ],
              ],
            ),
          ),
        ),
        if (filtered.isEmpty)
          SliverPadding(
            padding: const EdgeInsets.fromLTRB(16, 28, 16, 28),
            sliver: SliverToBoxAdapter(
              child: AurexEmptyState(
                icon: AppleIcons.download,
                title: all.isEmpty ? 'No downloads yet' : 'No matching downloads',
                subtitle: 'Tap + to add a URL.',
              ),
            ),
          )
        else
          SliverPadding(
            padding: EdgeInsets.fromLTRB(16, 0, 16, AurexToolbarSpec.bottomMarginFor(context) + 80),
            sliver: SliverList.builder(
              itemCount: filtered.length,
              itemBuilder: (_, i) => Padding(
                key: ValueKey('dl_row_${filtered[i].id}'),
                padding: EdgeInsets.only(top: i == 0 ? 0 : 10),
                child: RepaintBoundary(
                  child: _buildDownloadCard(ctrl, filtered[i], p, accent),
                ),
              ),
            ),
          ),
      ],
    )));
  }

  /// 5-tier high-contrast internet speed color coding:
  /// < 500 KB/s: Coral Red · 500 KB/s–2 MB/s: Warm Amber-Gold · 2–10 MB/s: Emerald Green
  /// 10–25 MB/s: Chess Brilliant Teal · >= 25 MB/s: Electric Sky-Cyan
  Color _downloadSpeedColor(int bytesPerSec, bool dark) {
    const int oneKb = 1024;
    const int oneMb = 1024 * 1024;
    if (bytesPerSec < 500 * oneKb) {
      return dark ? const Color(0xFFFF453A) : const Color(0xFFD70015);
    }
    if (bytesPerSec < 2 * oneMb) {
      return dark ? const Color(0xFFFFBE0B) : const Color(0xFFB45309);
    }
    if (bytesPerSec < 10 * oneMb) {
      return dark ? const Color(0xFF32D74B) : const Color(0xFF1B8A3A);
    }
    if (bytesPerSec < 25 * oneMb) {
      return dark ? const Color(0xFF29E0C8) : const Color(0xFF0E9F96);
    }
    return dark ? const Color(0xFF5CE1FF) : const Color(0xFF0284C7);
  }

  Widget _buildSpeedText(
    int bytesPerSec,
    bool dark, {
    required double fontSize,
    required bool reduced,
  }) {
    const int tenMb = 10 * 1024 * 1024;
    final col = _downloadSpeedColor(bytesPerSec, dark);
    final isBrilliantOrHigher = bytesPerSec >= tenMb;
    return AnimatedDefaultTextStyle(
      duration: reduced ? Duration.zero : const Duration(milliseconds: 300),
      curve: Curves.easeOut,
      maxLines: 1,
      softWrap: false,
      overflow: TextOverflow.ellipsis,
      style: TextStyle(
        color: col,
        fontSize: fontSize,
        fontWeight: FontWeight.w700,
        fontFeatures: const [FontFeature.tabularFigures()],
        shadows: (dark && isBrilliantOrHigher)
            ? [
                Shadow(
                  color: col.withAlpha(115),
                  blurRadius: 8,
                ),
              ]
            : const <Shadow>[],
      ),
      child: Text('${formatBytes(bytesPerSec)}/s'),
    );
  }

  /// Ported 1:1 from old Aurex Browser `DownloadCard` design (`Panels.kt`).
  Widget _buildDownloadCard(BrowserController ctrl, DownloadItem d, AurexPalette p, Color accent) {
    final running = d.status == DlStatus.running;
    final merging = d.status == DlStatus.merging;
    final isDownloading = running;
    final done = d.status == DlStatus.done;
    final failed = d.status == DlStatus.failed;
    final scheduled = d.status == DlStatus.scheduled;
    final expanded = _expandedDlIds.contains(d.id);
    final hasChunks = DownloadPartsView.canShowParts(d);
    final reduced = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    final isAudio = d.isAudioOnly || d.mime.startsWith('audio/');
    final mainColor = isAudio ? kMusicRed : accent;
    final activeTint = isAudio
        ? (p.dark ? const Color(0xFFFF5C8A) : kMusicRed)
        : (p.dark ? const Color(0xFF5AC8FA) : accent);
    final doneGreen = p.dark ? const Color(0xFF30D158) : const Color(0xFF248A3D);
    final pausedAmber = p.dark ? const Color(0xFFFFB340) : const Color(0xFFD97706);
    final mergingViolet = p.dark ? const Color(0xFFBF5AF2) : const Color(0xFF9333EA);
    final failedRed = p.dark ? const Color(0xFFFF453A) : p.bad;

    final statusColor = switch (d.status) {
      DlStatus.done => doneGreen,
      DlStatus.running => activeTint,
      DlStatus.merging => mergingViolet,
      DlStatus.paused => pausedAmber,
      DlStatus.failed => failedRed,
      DlStatus.queued || DlStatus.queuedWifi || DlStatus.scheduled => p.textSecondary,
    };

    final rawNote = d.statusNote?.trim() ?? '';
    final note = (running || d.status == DlStatus.queued) && rawNote.isNotEmpty ? rawNote : null;
    final rawProgress = done ? 1.0 : d.progress.clamp(0.0, 1.0);
    final pctInt = (rawProgress * 100).toInt();
    final showPctInline = (running && note == null && rawProgress > 0.005) ||
        (d.status == DlStatus.paused && rawProgress > 0.005);

    final statusLabel = switch (d.status) {
      DlStatus.running => note ?? (showPctInline ? 'Downloading' : 'Downloading…'),
      DlStatus.merging => (d.audioUrl.isNotEmpty && !d.isAudioOnly) ? 'Merging audio & video…' : 'Saving file…',
      DlStatus.done => 'Completed',
      DlStatus.paused => 'Paused',
      DlStatus.failed => 'Failed',
      DlStatus.queued => 'Queued',
      DlStatus.queuedWifi => 'Waiting for Wi-Fi',
      DlStatus.scheduled => formatScheduleLabel(d.scheduledAtMs),
    };

    final etaStr = (isDownloading && d.etaSeconds >= 1 && d.etaSeconds <= 86400)
        ? (d.etaSeconds < 60
            ? '${d.etaSeconds}s left'
            : (d.etaSeconds < 3600
                ? '${(d.etaSeconds + 30) ~/ 60}m left'
                : '${d.etaSeconds ~/ 3600}h ${(d.etaSeconds % 3600) ~/ 60}m left'))
        : '';

    final showSpeedRow = isDownloading && d.speedBytesPerSec > 0;
    final qualityTag = d.qualityLabel.isNotEmpty ? MediaToolsEngine.playerText(d.qualityLabel) : '';

    String resolveOpenTarget() {
      if (done) {
        if (d.filePath.isNotEmpty && File(d.filePath).existsSync()) return d.filePath;
        if (d.publicUri.isNotEmpty) return d.publicUri;
        return d.filePath;
      }
      if (d.filePath.isNotEmpty && File(d.filePath).existsSync()) return d.filePath;
      final axdl = d.filePath.isNotEmpty ? '${d.filePath}.axdl' : '';
      if (axdl.isNotEmpty && File(axdl).existsSync()) return axdl;
      return d.publicUri.isNotEmpty ? d.publicUri : d.filePath;
    }

    bool isVideoFileName(String name) {
      final low = name.toLowerCase();
      return low.endsWith('.mp4') ||
          low.endsWith('.mkv') ||
          low.endsWith('.webm') ||
          low.endsWith('.mov') ||
          low.endsWith('.m4v') ||
          low.endsWith('.3gp') ||
          low.endsWith('.ts') ||
          low.endsWith('.avi') ||
          low.endsWith('.flv');
    }

    bool isAudioFileName(String name) {
      final low = name.toLowerCase();
      return low.endsWith('.mp3') ||
          low.endsWith('.m4a') ||
          low.endsWith('.aac') ||
          low.endsWith('.opus') ||
          low.endsWith('.ogg') ||
          low.endsWith('.flac') ||
          low.endsWith('.wav');
    }

    bool isApkFile() => d.fileName.toLowerCase().endsWith('.apk');

    void openItem() {
      final target = resolveOpenTarget();
      if (d.mime.startsWith('audio/') || isAudioFileName(d.fileName)) {
        ctrl.playAudioQueue([AudioTrackItem(uri: target, title: d.fileName, artist: 'Aurex Downloads')]);
        Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
      } else if (d.mime.startsWith('video/') || isVideoFileName(d.fileName)) {
        ctrl.openLocalFileInMedia3(d);
      } else {
        NativeBridge.openFile(target, mime: d.mime);
      }
    }

    void onThumbTap() {
      AurexHaptics.tick();
      if (done) {
        openItem();
      } else {
        ctrl.notify('Wait for download to finish');
      }
    }

    final showExpired = d.urlExpired && !running && !merging && !done;
    final actionColor = failed || showExpired
        ? failedRed
        : (d.status == DlStatus.paused ? pausedAmber : activeTint);
    final barColor = failed || showExpired
        ? failedRed
        : (d.status == DlStatus.paused
            ? pausedAmber
            : (merging ? mergingViolet : mainColor));
    final barTipColor = failed || showExpired
        ? failedRed
        : (d.status == DlStatus.paused
            ? const Color(0xFFFFD60A)
            : (merging ? const Color(0xFFDA8FFF) : activeTint));
    final barFraction = (running || d.status == DlStatus.paused) && (d.totalBytes > 0 || d.hlsTotalSegments > 0)
        ? rawProgress.clamp(0.01, 1.0)
        : (merging ? null : rawProgress.clamp(0.0, 1.0));
    final isHighResTag = qualityTag.contains('4K') || qualityTag.contains('2K') || qualityTag.contains('2160') || qualityTag.contains('1440');

    String compactSizeRatio() {
      if (done) {
        return formatBytes(d.totalBytes > d.downloadedBytes ? d.totalBytes : d.downloadedBytes);
      }
      if (d.totalBytes > 0) {
        final a = formatBytesOrZero(d.downloadedBytes);
        final b = formatBytes(d.totalBytes);
        final aParts = a.split(' ');
        final bParts = b.split(' ');
        if (aParts.length == 2 && bParts.length == 2 && aParts[1] == bParts[1]) {
          return '${aParts[0]} / $b';
        }
        return '$a / $b';
      }
      return d.downloadedBytes > 0 ? formatBytes(d.downloadedBytes) : '';
    }

    final sizeOnlyLabel = compactSizeRatio();
    final selKey = '${d.id}';
    final isSel = _selectedUrls.contains(selKey);

    return KeyedSubtree(
      key: _dragSelect.keyFor(selKey),
      child: SwipeActionRow(
      key: ValueKey('dl_swipe_${d.id}'),
      itemKey: ValueKey('dl_${d.id}'),
      enabled: !_selecting && !_dragSelect.isDragging,
      cornerRadius: kCardRadius,
      shareColor: accent,
      canShare: done,
      onShare: () => NativeBridge.shareFile(resolveOpenTarget(), mime: d.mime),
      onShareBlocked: () => ctrl.notify('Finish download to share'),
      onDelete: () => ctrl.downloads.deleteItem(d),
      child: AnimatedScale(
        scale: isSel ? 0.975 : 1.0,
        duration: AurexMotion.fast,
        curve: AurexMotion.easeSpring,
        child: GlassSurface(
        radius: kCardRadius,
        variant: GlassVariant.grouped,
        useBlur: false,
        borderAccent: isSel ? accent : null,
        padding: EdgeInsets.fromLTRB(0, 14, 0, expanded ? 0 : 14),
        onTap: () {
          if (_selecting) {
            AurexHaptics.tick();
            setState(() {
              if (isSel) {
                _selectedUrls.remove(selKey);
                if (_selectedUrls.isEmpty) _selecting = false;
              } else {
                _selectedUrls.add(selKey);
              }
            });
            return;
          }
          if (done) {
            openItem();
          } else {
            setState(() => expanded ? _expandedDlIds.remove(d.id) : _expandedDlIds.add(d.id));
          }
        },
        onLongPress: () {
          final pre = Set<String>.from(_selectedUrls);
          final adding = !isSel;
          setState(() {
            _selecting = true;
            if (adding) {
              _selectedUrls.add(selKey);
            } else {
              _selectedUrls.remove(selKey);
            }
          });
          _dragSelect.startStroke(selKey, adding: adding, preStrokeSelected: pre);
        },
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            // Row matching Aurex-browser-old sizing: 56px Thumbnail + Info + 42px Action + Expand
            Padding(
              padding: const EdgeInsets.fromLTRB(14, 0, 8, 0),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.center,
                children: [
                  if (_selecting) ...[
                    Padding(
                      padding: const EdgeInsets.only(right: 10),
                      child: SelectDot(selected: isSel, accent: accent, size: 20),
                    ),
                  ],
                  GlowPress(
                    radius: 14,
                    haptic: false,
                    onTap: done ? onThumbTap : null,
                    child: DownloadThumbTile(
                      item: d,
                      width: 56,
                      height: 56,
                      radius: 14,
                      showQualityBadge: false,
                      showProgressBar: false,
                      showPlayOverlay: done,
                      accentColor: mainColor,
                    ),
                  ),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        // Line 1: Strictly single-line Title + Quality / Verified pill
                        Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            Flexible(
                              child: Text(
                                d.fileName,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  color: p.textPrimary,
                                  fontSize: 15.5,
                                  fontWeight: FontWeight.w600,
                                  letterSpacing: -0.25,
                                  height: 1.2,
                                ),
                              ),
                            ),
                            if (qualityTag.isNotEmpty) ...[
                              const SizedBox(width: 6),
                              Container(
                                padding: const EdgeInsets.symmetric(horizontal: 6.5, vertical: 2),
                                decoration: BoxDecoration(
                                  color: isHighResTag
                                      ? (p.dark ? const Color(0xFFFFD60A) : const Color(0xFFB45309)).withAlpha(p.dark ? 32 : 22)
                                      : p.textPrimary.withAlpha(p.dark ? 22 : 14),
                                  border: Border.all(
                                    color: isHighResTag
                                        ? (p.dark ? const Color(0xFFFFD60A) : const Color(0xFFB45309)).withAlpha(p.dark ? 70 : 45)
                                        : p.textPrimary.withAlpha(p.dark ? 34 : 24),
                                    width: 0.6,
                                  ),
                                  borderRadius: BorderRadius.circular(999),
                                ),
                                child: Text(
                                  qualityTag,
                                  maxLines: 1,
                                  softWrap: false,
                                  style: TextStyle(
                                    color: isHighResTag
                                        ? (p.dark ? const Color(0xFFFFD60A) : const Color(0xFFA16207))
                                        : p.textPrimary.withAlpha(p.dark ? 224 : 196),
                                    fontSize: 10.0,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: 0.2,
                                    height: 1.1,
                                  ),
                                ),
                              ),
                            ],
                            if (done && d.sha256Verified != null) ...[
                              const SizedBox(width: 6),
                              Container(
                                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 1.5),
                                decoration: BoxDecoration(
                                  color: (d.sha256Verified! ? const Color(0xFF34C759) : p.bad).withAlpha(34),
                                  borderRadius: BorderRadius.circular(999),
                                ),
                                child: Text(
                                  d.sha256Verified! ? 'Verified ✓' : 'Mismatch ✗',
                                  maxLines: 1,
                                  softWrap: false,
                                  style: TextStyle(
                                    color: d.sha256Verified! ? p.goodText : p.badText,
                                    fontSize: 9.5,
                                    fontWeight: FontWeight.w700,
                                    height: 1.1,
                                  ),
                                ),
                              ),
                            ],
                          ],
                        ),
                        const SizedBox(height: 3.5),

                        // Line 2: Status dot + Status & % (plus size/error inline when completed or failed)
                        Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            Container(
                              width: 6.5,
                              height: 6.5,
                              decoration: BoxDecoration(
                                color: statusColor,
                                shape: BoxShape.circle,
                                boxShadow: running
                                    ? [
                                        BoxShadow(
                                          color: statusColor.withAlpha(110),
                                          blurRadius: 5,
                                          spreadRadius: 0.5,
                                        ),
                                      ]
                                    : null,
                              ),
                            ),
                            const SizedBox(width: 6),
                            Expanded(
                              child: Text.rich(
                                TextSpan(
                                  children: [
                                    TextSpan(
                                      text: statusLabel,
                                      style: TextStyle(
                                        color: statusColor,
                                        fontSize: 12.2,
                                        fontWeight: FontWeight.w600,
                                        fontFeatures: const [FontFeature.tabularFigures()],
                                      ),
                                    ),
                                    if (showPctInline) ...[
                                      TextSpan(
                                        text: ' · ',
                                        style: TextStyle(color: p.textTertiary, fontSize: 12.0),
                                      ),
                                      TextSpan(
                                        text: '$pctInt%',
                                        style: TextStyle(
                                          color: p.textPrimary,
                                          fontSize: 12.2,
                                          fontWeight: FontWeight.w700,
                                          fontFeatures: const [FontFeature.tabularFigures()],
                                        ),
                                      ),
                                    ],
                                    if (done && sizeOnlyLabel.isNotEmpty) ...[
                                      TextSpan(
                                        text: ' · ',
                                        style: TextStyle(color: p.textTertiary, fontSize: 12.0),
                                      ),
                                      TextSpan(
                                        text: sizeOnlyLabel,
                                        style: TextStyle(
                                          color: p.textSecondary,
                                          fontSize: 12.0,
                                          fontWeight: FontWeight.w500,
                                          fontFeatures: const [FontFeature.tabularFigures()],
                                        ),
                                      ),
                                    ] else if (failed && (d.error ?? '').isNotEmpty) ...[
                                      TextSpan(
                                        text: ' · ',
                                        style: TextStyle(color: p.textTertiary, fontSize: 12.0),
                                      ),
                                      TextSpan(
                                        text: d.error!,
                                        style: TextStyle(
                                          color: p.textSecondary,
                                          fontSize: 11.8,
                                          fontWeight: FontWeight.w500,
                                        ),
                                      ),
                                    ],
                                  ],
                                ),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                softWrap: false,
                              ),
                            ),
                          ],
                        ),

                        // Line 3: Live speed with 5-tier smooth color coding + Brilliant glow
                        if (!done && !failed && showSpeedRow) ...[
                          const SizedBox(height: 3.0),
                          _buildSpeedText(
                            d.speedBytesPerSec,
                            p.dark,
                            fontSize: 13.0,
                            reduced: reduced,
                          ),
                        ],
                      ],
                    ),
                  ),
                  const SizedBox(width: 10),
                  SizedBox(
                    width: 42,
                    height: 42,
                    child: AnimatedSwitcher(
                      duration: reduced ? Duration.zero : const Duration(milliseconds: 180),
                      switchInCurve: AurexMotion.easeSpring,
                      switchOutCurve: AurexMotion.easeExit,
                      child: done
                          ? Container(
                              key: const ValueKey('dl_done'),
                              width: 42,
                              height: 42,
                              decoration: BoxDecoration(
                                color: doneGreen.withAlpha(p.dark ? 36 : 24),
                                border: Border.all(color: doneGreen.withAlpha(p.dark ? 62 : 36), width: 0.6),
                                shape: BoxShape.circle,
                              ),
                              alignment: Alignment.center,
                              child: AppleIcon(AppleIcons.check, size: 19, color: doneGreen),
                            )
                          : merging
                              ? Container(
                                  key: const ValueKey('dl_merging'),
                                  width: 42,
                                  height: 42,
                                  decoration: BoxDecoration(
                                    color: mergingViolet.withAlpha(p.dark ? 36 : 22),
                                    border: Border.all(color: mergingViolet.withAlpha(p.dark ? 62 : 34), width: 0.6),
                                    shape: BoxShape.circle,
                                  ),
                                  alignment: Alignment.center,
                                  child: SizedBox(
                                    width: 17,
                                    height: 17,
                                    child: CircularProgressIndicator(
                                      strokeWidth: 2.2,
                                      color: mergingViolet,
                                    ),
                                  ),
                                )
                              : GlowPress(
                                  key: ValueKey('dl_act_${d.status.name}'),
                                  onTap: () {
                                    AurexHaptics.tick();
                                    if (running) {
                                      ctrl.downloads.pause(d);
                                    } else {
                                      ctrl.downloads.resume(d);
                                    }
                                  },
                                  radius: 21,
                                  child: Container(
                                    width: 42,
                                    height: 42,
                                    decoration: BoxDecoration(
                                      color: actionColor.withAlpha(p.dark ? 38 : 22),
                                      border: Border.all(color: actionColor.withAlpha(p.dark ? 64 : 36), width: 0.6),
                                      shape: BoxShape.circle,
                                    ),
                                    alignment: Alignment.center,
                                    child: AppleIcon(
                                      running
                                          ? AppleIcons.pause
                                          : (failed ? AppleIcons.refresh : (scheduled ? AppleIcons.bolt : AppleIcons.playArrow)),
                                      size: 18,
                                      color: actionColor,
                                    ),
                                  ),
                                ),
                    ),
                  ),
                  GlowPress(
                    onTap: () {
                      AurexHaptics.tick();
                      setState(() => expanded ? _expandedDlIds.remove(d.id) : _expandedDlIds.add(d.id));
                    },
                    radius: 16,
                    child: SizedBox(
                      width: 28,
                      height: 42,
                      child: Center(
                        child: AnimatedRotation(
                          turns: expanded ? 0.5 : 0.0,
                          duration: reduced ? Duration.zero : const Duration(milliseconds: 180),
                          curve: AurexMotion.easeApple,
                          child: AppleIcon(AppleIcons.chevronDown, size: 19, color: p.textTertiary),
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),

            // Full-width 5px progress bar + bottom Size & Time Left row (matching Aurex-browser-old)
            if (!done) ...[
              const SizedBox(height: 12),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 14),
                child: RepaintBoundary(
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(999),
                    child: SizedBox(
                      height: 5.0,
                      width: double.infinity,
                      child: barFraction == null
                          ? LinearProgressIndicator(
                              minHeight: 5.0,
                              color: barColor,
                              backgroundColor: p.textPrimary.withAlpha(24),
                            )
                          : Stack(
                              fit: StackFit.expand,
                              children: [
                                ColoredBox(color: p.textPrimary.withAlpha(p.dark ? 28 : 20)),
                                Align(
                                  alignment: Alignment.centerLeft,
                                  child: reduced
                                      ? FractionallySizedBox(
                                          widthFactor: barFraction.clamp(0.01, 1.0),
                                          heightFactor: 1.0,
                                          child: DecoratedBox(
                                            decoration: BoxDecoration(
                                              gradient: LinearGradient(colors: [barColor, barTipColor]),
                                              borderRadius: BorderRadius.circular(999),
                                            ),
                                          ),
                                        )
                                      : AnimatedFractionallySizedBox(
                                          duration: const Duration(milliseconds: 140),
                                          curve: Curves.easeOut,
                                          widthFactor: barFraction.clamp(0.01, 1.0),
                                          heightFactor: 1.0,
                                          child: DecoratedBox(
                                            decoration: BoxDecoration(
                                              gradient: LinearGradient(colors: [barColor, barTipColor]),
                                              borderRadius: BorderRadius.circular(999),
                                            ),
                                          ),
                                        ),
                                ),
                              ],
                            ),
                    ),
                  ),
                ),
              ),
              if (!failed && (sizeOnlyLabel.isNotEmpty || etaStr.isNotEmpty)) ...[
                const SizedBox(height: 7),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 14),
                  child: Row(
                    children: [
                      if (sizeOnlyLabel.isNotEmpty)
                        Expanded(
                          child: Text(
                            sizeOnlyLabel,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            softWrap: false,
                            style: TextStyle(
                              color: p.textSecondary,
                              fontSize: 12.2,
                              fontWeight: FontWeight.w500,
                              fontFeatures: const [FontFeature.tabularFigures()],
                            ),
                          ),
                        )
                      else
                        const Spacer(),
                      if (etaStr.isNotEmpty)
                        Text(
                          etaStr,
                          maxLines: 1,
                          softWrap: false,
                          style: TextStyle(
                            color: p.textPrimary.withAlpha(p.dark ? 215 : 190),
                            fontSize: 12.2,
                            fontWeight: FontWeight.w600,
                            fontFeatures: const [FontFeature.tabularFigures()],
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ],

            RepaintBoundary(
              child: ClipRect(
                child: AnimatedSize(
                  duration: reduced ? Duration.zero : const Duration(milliseconds: 200),
                  curve: AurexMotion.easeApple,
                  alignment: Alignment.topCenter,
                  child: expanded
                      ? Padding(
                          padding: const EdgeInsets.only(top: 10),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Padding(
                                padding: const EdgeInsets.symmetric(horizontal: 14),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                              if (failed && (d.error ?? '').isNotEmpty) ...[
                                Text(
                                  d.error!,
                                  maxLines: 3,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(color: p.badText, fontSize: 12.5),
                                ),
                                const SizedBox(height: 10),
                              ],
                              if (!done && !merging && hasChunks) ...[
                                DownloadPartsView(
                                  item: d,
                                  accent: mainColor,
                                  expanded: true,
                                ),
                                const SizedBox(height: 10),
                              ],
                              if (done && (d.sha256 ?? '').isNotEmpty && d.sha256Verified != null) ...[
                                Container(
                                  margin: const EdgeInsets.only(bottom: 10),
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                                  decoration: BoxDecoration(
                                    color: p.textPrimary.withAlpha(15),
                                    borderRadius: BorderRadius.circular(12),
                                  ),
                                  child: Row(
                                    children: [
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Row(
                                              children: [
                                                Text(
                                                  'SHA-256',
                                                  style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w600),
                                                ),
                                                const SizedBox(width: 6),
                                                Text(
                                                  d.sha256Verified! ? 'Match ✓' : 'Mismatch ✗',
                                                  style: TextStyle(
                                                    color: d.sha256Verified! ? const Color(0xFF34C759) : p.badText,
                                                    fontSize: 11,
                                                    fontWeight: FontWeight.w700,
                                                  ),
                                                ),
                                              ],
                                            ),
                                            const SizedBox(height: 2),
                                            Text(
                                              d.sha256!,
                                              maxLines: 2,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(color: p.textPrimary, fontSize: 11, fontFamily: 'monospace'),
                                            ),
                                          ],
                                        ),
                                      ),
                                      const SizedBox(width: 8),
                                      _DlChip(AppleIcons.copy, 'Copy', p.textPrimary, () {
                                        Clipboard.setData(ClipboardData(text: d.sha256!));
                                        ctrl.notify('SHA-256 copied');
                                      }),
                                    ],
                                  ),
                                ),
                              ],
                              if (showExpired) ...[
                                Container(
                                  margin: const EdgeInsets.only(bottom: 10),
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                  decoration: BoxDecoration(
                                    color: p.warn.withAlpha(p.dark ? 38 : 22),
                                    borderRadius: BorderRadius.circular(12),
                                    border: Border.all(color: p.warn.withAlpha(p.dark ? 115 : 90), width: 0.75),
                                  ),
                                  child: Row(
                                    children: [
                                      AppleIcon(AppleIcons.link, size: 14, color: p.warnText),
                                      const SizedBox(width: 7),
                                      Expanded(
                                        child: Text(
                                          'Link expired · downloaded bytes kept',
                                          style: TextStyle(color: p.warnText, fontSize: 11.5, fontWeight: FontWeight.w600),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                      ),
                                      const SizedBox(width: 8),
                                      GlowPress(
                                        onTap: () => _showRefreshLinkDialog(d, accent),
                                        radius: 99,
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                          decoration: BoxDecoration(
                                            color: accent,
                                            borderRadius: BorderRadius.circular(99),
                                          ),
                                          child: const Text(
                                            'Refresh',
                                            style: TextStyle(color: Colors.white, fontSize: 11, fontWeight: FontWeight.w700),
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
                              AurexHorizontalFade(
                                child: SingleChildScrollView(
                                  scrollDirection: Axis.horizontal,
                                  physics: const AurexBouncingScrollPhysics(),
                                  padding: const EdgeInsets.fromLTRB(14, 2, 14, 12),
                                  child: Row(
                                  children: [
                                    if (d.url.startsWith('http')) ...[
                                      _DlChip(AppleIcons.copy, 'Copy link', p.textPrimary, () {
                                        Clipboard.setData(ClipboardData(text: d.url));
                                        ctrl.notify('Link copied');
                                      }),
                                      const SizedBox(width: 8),
                                    ],
                                    if (done) ...[
                                      _DlChip(
                                        isApkFile() ? AppleIcons.installer : AppleIcons.openInBrowser,
                                        isApkFile() ? 'Install' : 'Open with',
                                        isApkFile() ? accent : p.textPrimary,
                                        openItem,
                                      ),
                                      const SizedBox(width: 8),
                                      if (DlCategoryClassifier.of(d) == DlCategory.video) ...[
                                        _DlChip(AppleIcons.musicNote, 'Extract Audio', kMusicRed, () async {
                                          ctrl.notify('Extracting audio…');
                                          final out = await ctrl.downloads.extractAudioFromDownload(d);
                                          ctrl.notify(out != null ? 'Saved ${out.fileName}' : 'Could not extract audio');
                                        }),
                                        const SizedBox(width: 8),
                                      ],
                                      _DlChip(AppleIcons.share, ctrl.t('Share'), p.textPrimary, () => NativeBridge.shareFile(resolveOpenTarget(), mime: d.mime)),
                                      const SizedBox(width: 8),
                                      _DlChip(
                                        d.sha256Verified == true ? AppleIcons.check : AppleIcons.security,
                                        d.sha256Verified == true ? 'SHA-256 ✓' : 'SHA-256',
                                        d.sha256Verified == true ? p.goodText : p.textPrimary,
                                        () => _showSha256Dialog(d),
                                      ),
                                      const SizedBox(width: 8),
                                      _DlChip(AppleIcons.folderZip, 'Folder', p.textPrimary, () async {
                                        final ok = await NativeBridge.openDownloadsFolder();
                                        if (!ok) ctrl.notify('Downloads saved in Download/Aurex');
                                      }),
                                      const SizedBox(width: 8),
                                    ],

                                    if ((failed || showExpired) && d.sourcePageUrl.startsWith('http')) ...[
                                      _DlChip(AppleIcons.refresh, 'Auto-refresh', accent, () {
                                        Navigator.pop(context);
                                        ctrl.armInteractiveLinkRefresh(d);
                                      }),
                                      const SizedBox(width: 8),
                                    ],
                                    if (failed && !showExpired) ...[
                                      _DlChip(AppleIcons.link, 'Refresh link', accent, () => _showRefreshLinkDialog(d, accent)),
                                      const SizedBox(width: 8),
                                    ],
                                    _DlChip(
                                      AppleIcons.delete,
                                      ctrl.downloads.deleteLocalFiles ? ctrl.t('Delete') : 'Remove',
                                      p.bad,
                                      () => ctrl.downloads.deleteItem(d),
                                    ),
                                  ],
                                ),
                              ),
                              ),
                            ],
                          ),
                        )
                      : const SizedBox.shrink(),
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

  Future<void> _showRefreshLinkDialog(DownloadItem d, Color accent) async {
    final fresh = await showGlassInputDialog(
      context,
      title: 'Refresh Download Link',
      hint: 'https://…',
      initialValue: d.url,
      confirmLabel: 'Resume',
      cancelLabel: widget.ctrl.t('Cancel'),
      accent: accent,
    );
    if (fresh != null && fresh.trim().startsWith('http')) {
      widget.ctrl.downloads.updateDownloadUrl(d, fresh.trim(), autoResume: true);
      widget.ctrl.notify('Link refreshed · resuming download');
    }
  }

}


({AppleIconData icon, Color color}) _dlCategoryVisual(DlCategory c, Color accent) => switch (c) {
      DlCategory.all => (icon: AppleIcons.download, color: accent),
      DlCategory.video => (icon: AppleIcons.movie, color: const Color(0xFFBF5AF2)),
      DlCategory.audio => (icon: AppleIcons.musicNote, color: kMusicRed),
      DlCategory.doc => (icon: AppleIcons.article, color: const Color(0xFFFF9F0A)),
      DlCategory.image => (icon: AppleIcons.image, color: const Color(0xFF30D158)),
      DlCategory.archive => (icon: AppleIcons.archive, color: const Color(0xFF40C8E0)),
      DlCategory.apk => (icon: AppleIcons.android, color: const Color(0xFF34C759)),
      DlCategory.other => (icon: AppleIcons.doc, color: const Color(0xFF8E8E93)),
    };

/// Unified Liquid Glass capsule chip matching old `Panels.kt` category strip (`icon + label + count`).
class _DlCategoryChip extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final int count;
  final Color color;
  final bool selected;
  final VoidCallback onTap;

  const _DlCategoryChip({
    required this.icon,
    required this.label,
    required this.count,
    required this.color,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final fg = selected ? Colors.white : p.textPrimary;
    final iconTint = selected ? Colors.white : color;
    final countBg = selected
        ? Colors.white.withAlpha(56)
        : p.textPrimary.withAlpha(p.dark ? 22 : 14);
    final countFg = selected ? Colors.white : p.textSecondary;
    return GlowPress(
      onTap: onTap,
      radius: 999,
      swell: selected,
      child: GlassSurface(
        radius: 999,
        variant: selected ? GlassVariant.tinted : GlassVariant.tile,
        tint: selected ? color : null,
        useBlur: false,
        padding: const EdgeInsets.fromLTRB(10, 0, 8, 0),
        child: SizedBox(
          height: 34,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              AppleIcon(icon, size: 14, color: iconTint),
              const SizedBox(width: 5),
              Text(
                label,
                style: TextStyle(
                  color: fg,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                  letterSpacing: -0.15,
                ),
              ),
              const SizedBox(width: 5),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 5.5, vertical: 1),
                decoration: BoxDecoration(
                  color: countBg,
                  borderRadius: BorderRadius.circular(999),
                ),
                child: Text(
                  '$count',
                  style: TextStyle(
                    color: countFg,
                    fontSize: 10.5,
                    fontWeight: FontWeight.w700,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Exact iOS 27 `32dp` `16dp`-radius glass filter chip (`.g.ch` / `.g.ch.on`).
class _DlFilterChip extends StatelessWidget {
  final String label;
  final bool selected;
  final Color accent;
  final VoidCallback onTap;

  const _DlFilterChip({
    required this.label,
    required this.selected,
    required this.accent,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GlowPress(
      onTap: onTap,
      radius: 16,
      swell: selected,
      child: GlassSurface(
        radius: 16,
        variant: selected ? GlassVariant.tinted : GlassVariant.tile,
        tint: selected ? accent : null,
        useBlur: false,
        padding: const EdgeInsets.symmetric(horizontal: 13),
        child: SizedBox(
          height: 36,
          child: Center(
            child: Text(
              label,
              style: TextStyle(
                color: selected ? Colors.white : p.textPrimary,
                fontSize: 13.5,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Smooth 800ms breathing status dot matching old `Panels.kt` `StatusDot`.
class _PulsingStatusDot extends StatefulWidget {
  final Color color;
  final bool pulsing;
  const _PulsingStatusDot({required this.color, required this.pulsing});

  @override
  State<_PulsingStatusDot> createState() => _PulsingStatusDotState();
}

class _PulsingStatusDotState extends State<_PulsingStatusDot>
    with SingleTickerProviderStateMixin {
  AnimationController? _ctrl;

  @override
  void initState() {
    super.initState();
    if (widget.pulsing) _start();
  }

  @override
  void didUpdateWidget(covariant _PulsingStatusDot oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.pulsing && !oldWidget.pulsing) {
      _start();
    } else if (!widget.pulsing && oldWidget.pulsing) {
      _ctrl?.stop();
      _ctrl?.value = 1.0;
    }
  }

  void _start() {
    if (AurexPerfTier.instance.reducedMotion) return;
    final existing = _ctrl;
    if (existing != null) {
      if (!existing.isAnimating) existing.repeat(reverse: true);
      return;
    }
    _ctrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 800),
      lowerBound: 0.35,
      upperBound: 1.0,
    )..repeat(reverse: true);
  }

  @override
  void dispose() {
    _ctrl?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final dot = Container(
      width: 6,
      height: 6,
      decoration: BoxDecoration(color: widget.color, shape: BoxShape.circle),
    );
    final ctrl = _ctrl;
    if (!widget.pulsing || ctrl == null) return dot;
    return FadeTransition(opacity: ctrl, child: dot);
  }
}

class _DlChip extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final Color tint;
  final VoidCallback onTap;
  const _DlChip(this.icon, this.label, this.tint, this.onTap);

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GlowPress(
      onTap: onTap,
      radius: 99,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
        decoration: BoxDecoration(
          color: p.textPrimary.withAlpha(18),
          borderRadius: BorderRadius.circular(999),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            AppleIcon(icon, size: 16, color: tint),
            const SizedBox(width: 6),
            Text(label, style: TextStyle(color: tint, fontSize: 13, fontWeight: FontWeight.w500)),
          ],
        ),
      ),
    );
  }
}

// ==============================================================================
// iOS 27 LIQUID GLASS `MediaQualitySheet` (Compact Right-Anchored Floating Popover)
// ==============================================================================

class MediaQualitySheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final bool asPopover;
  final VoidCallback? onDismiss;

  const MediaQualitySheet({
    super.key,
    required this.ctrl,
    required this.tab,
    this.asPopover = false,
    this.onDismiss,
  });

  @override
  State<MediaQualitySheet> createState() => _MediaQualitySheetState();
}

class _MediaQualitySheetState extends State<MediaQualitySheet> {
  bool _loading = true;
  int _tabMode = 0; // 0 = Video, 1 = Audio, 2 = Images, 3 = Files
  String? _resolveError;
  List<PageImageItem> _pageImages = const [];
  List<({String url, String name, String ext})> _pageFiles = const [];
  final Set<String> _selectedFileUrls = <String>{};
  String _resolvedTitle = '';
  String _resolvedPageUrl = '';
  String _resolvedThumbUrl = '';
  final List<MediaQualityChoice> _choices = [];
  String? _selectedAudioUrl;
  MediaTrackOption? _selectedSubtitle;
  Timer? _liveRefreshTimer;
  int _lastSeenStreamCount = 0;
  bool _resolving = false;

  void _closeSheet() {
    if (widget.onDismiss != null) {
      widget.onDismiss!();
    } else if (mounted) {
      Navigator.pop(context);
    }
  }

  void _onMediaRevisionChanged() {
    if (!mounted) return;
    final curCount = widget.tab.detectedStreams.length + widget.tab.ytCapturedStreams.length;
    if (curCount <= _lastSeenStreamCount) return;
    _lastSeenStreamCount = curCount;
    _liveRefreshTimer?.cancel();
    _liveRefreshTimer = Timer(const Duration(milliseconds: 450), () {
      if (mounted && !_resolving) _resolve();
    });
  }

  @override
  void initState() {
    super.initState();
    _resolvedPageUrl = widget.tab.url;
    _resolvedTitle = widget.tab.displayTitle;
    _lastSeenStreamCount = widget.tab.detectedStreams.length + widget.tab.ytCapturedStreams.length;
    widget.ctrl.mediaRevision.addListener(_onMediaRevisionChanged);
    final cached = SocialMediaExtractor.peekCached(widget.tab.url);
    if (cached != null && cached.choices.isNotEmpty) {
      if (cached.title.isNotEmpty) _resolvedTitle = cached.title;
      if (cached.thumbnailUrl.isNotEmpty) _resolvedThumbUrl = cached.thumbnailUrl;
      _choices.addAll(cached.choices);
      _choices.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        final hc = b.height.compareTo(a.height);
        if (hc != 0) return hc;
        return b.estBytes.compareTo(a.estBytes);
      });
      _loading = false;
    }
    if (_resolvedThumbUrl.isEmpty) {
      final ytId = MediaToolsEngine.ytThumbIdOf(widget.tab.url);
      if (ytId != null && ytId.isNotEmpty) {
        _resolvedThumbUrl = MediaToolsEngine.ytThumbCandidates(ytId).last;
      }
    }
    _resolve();
  }

  @override
  void dispose() {
    _liveRefreshTimer?.cancel();
    widget.ctrl.mediaRevision.removeListener(_onMediaRevisionChanged);
    super.dispose();
  }

  Future<void> _probeMissingSizes() async {
    final targets = <int>[];
    for (var i = 0; i < _choices.length && targets.length < 8; i++) {
      final c = _choices[i];
      if (c.estBytes <= 0 && !c.isHls && !c.isDash && c.url.startsWith('http')) {
        targets.add(i);
      }
    }
    if (targets.isEmpty) return;
    final results = await Future.wait<int>(
      targets.map((idx) => widget.ctrl.downloads.probeChoiceSize(_choices[idx]).catchError((_) => -1)),
    );
    if (!mounted) return;
    var changed = false;
    for (var k = 0; k < targets.length; k++) {
      final idx = targets[k];
      final sz = results[k];
      if (sz > 0 && idx < _choices.length && _choices[idx].estBytes <= 0) {
        final old = _choices[idx];
        final szStr = formatBytes(sz);
        final nextDetail = old.detail.isEmpty
            ? szStr
            : (old.detail.contains(szStr) ? old.detail : '${old.detail} · $szStr');
        _choices[idx] = MediaQualityChoice(
          label: old.label,
          detail: nextDetail,
          url: old.url,
          audioUrl: old.audioUrl,
          height: old.height,
          estBytes: sz,
          isAudioOnly: old.isAudioOnly,
          isHls: old.isHls,
          isDash: old.isDash,
          dashVideoRepId: old.dashVideoRepId,
          dashAudioRepId: old.dashAudioRepId,
          referer: old.referer,
          origin: old.origin,
          ua: old.ua,
          cookie: old.cookie,
          inlinePlaylist: old.inlinePlaylist,
          audioTracks: old.audioTracks,
          subtitleTracks: old.subtitleTracks,
        );
        changed = true;
      }
    }
    if (changed && mounted) setState(() {});
  }

  Future<void> _resolve({bool forceRefresh = false}) async {
    if (!widget.ctrl.videoDownload) {
      if (mounted) {
        _closeSheet();
        widget.ctrl.notify(VideoPageEngine.videoDlOffHint);
      }
      return;
    }
    _resolving = true;
    if (forceRefresh && mounted) {
      setState(() {
        _loading = true;
        _resolveError = null;
        _choices.clear();
        _pageImages = const [];
      });
    }
    try {
      await SiteQualityPrefs.load();
      final live = await VideoPageEngine.resolveLive(
        fallbackUrl: widget.tab.url,
        fallbackTitle: widget.tab.displayTitle,
        webController: widget.ctrl.webControllers[widget.tab.id],
      );
      _resolvedPageUrl = live.url;
      if (_resolvedTitle.isEmpty || forceRefresh) _resolvedTitle = live.title;
      final streams = widget.tab.detectedStreams.take(8).toList();
      final wv = widget.ctrl.webControllers[widget.tab.id];
      var extracted = await SocialMediaExtractor.extractRichForPage(
        _resolvedPageUrl,
        webController: wv,
        sniffedStreams: widget.tab.ytCapturedStreams,
        forceRefresh: forceRefresh,
      );
      final isDegradedYt = extracted.isYouTube &&
          !extracted.isLive &&
          !(extracted.choices.any((c) => !c.isAudioOnly && c.height >= 480) || extracted.choices.length > 1);
      if (isDegradedYt && !forceRefresh) {
        final upgraded = await SocialMediaExtractor.extractRichForPage(
          _resolvedPageUrl,
          webController: wv,
          sniffedStreams: widget.tab.ytCapturedStreams,
          forceRefresh: true,
        );
        if (upgraded.choices.length > extracted.choices.length ||
            upgraded.choices.any((c) => !c.isAudioOnly && c.height >= 480)) {
          extracted = upgraded;
        }
      }
      if (extracted.title.isNotEmpty) _resolvedTitle = extracted.title;
      if (extracted.thumbnailUrl.isNotEmpty) {
        _resolvedThumbUrl = extracted.thumbnailUrl;
      } else if (_resolvedThumbUrl.isEmpty) {
        final ytId = MediaToolsEngine.ytThumbIdOf(_resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url);
        if (ytId != null && ytId.isNotEmpty) {
          _resolvedThumbUrl = MediaToolsEngine.ytThumbCandidates(ytId).last;
        }
      }

      final nextChoices = <MediaQualityChoice>[];
      final seenUrls = <String>{};
      final seenKeys = <String, int>{};
      void addDeduped(MediaQualityChoice item) {
        final fmt = item.isHls ? 'HLS' : (item.isDash ? 'DASH' : (item.audioUrl.isNotEmpty ? 'MUX' : 'MP4'));
        final resKey = item.height > 0 ? '${item.height}p' : MediaToolsEngine.playerText(item.label).toUpperCase();
        final semKey = '${item.isAudioOnly ? 'A' : 'V'}|$resKey|$fmt';
        final existingIdx = seenKeys[semKey];
        if (existingIdx == null) {
          if (seenUrls.add('${item.url}|${item.label}|${item.isAudioOnly}')) {
            seenKeys[semKey] = nextChoices.length;
            nextChoices.add(item);
          }
        } else if (item.estBytes > nextChoices[existingIdx].estBytes) {
          nextChoices[existingIdx] = item;
        }
      }

      for (final item in extracted.choices) {
        addDeduped(item);
      }

      final hasRichYt = extracted.choices.any((c) => !c.isAudioOnly && c.height >= 480) || extracted.choices.length > 1;
      final skipSniffedYt = extracted.isYouTube && hasRichYt;
      if (!skipSniffedYt && streams.isNotEmpty) {
        final durSec = extracted.durationSec > 0
            ? extracted.durationSec.toDouble()
            : widget.tab.mediaState.durationSec;
        final batches = await Future.wait<List<MediaQualityChoice>>(
          streams.map((s) => widget.ctrl.downloads.inspectStreamQualities(s, durationSec: durSec).catchError((_) => const <MediaQualityChoice>[])),
        );
        for (final list in batches) {
          for (final item in list) {
            addDeduped(item);
          }
        }
      }
      final hasResolvedHls = nextChoices.any((c) => c.isHls && c.height >= 144);
      if (hasResolvedHls) {
        nextChoices.removeWhere((c) => c.isHls && c.height < 144);
      }
      nextChoices.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        final hc = b.height.compareTo(a.height);
        if (hc != 0) return hc;
        return b.estBytes.compareTo(a.estBytes);
      });
      if (mounted) {
        setState(() {
          if (nextChoices.isNotEmpty || forceRefresh) {
            _choices
              ..clear()
              ..addAll(nextChoices);
          }
          _loading = false;
          _resolveError = null;
        });
        unawaited(_probeMissingSizes());
      }
      final playableVids = _choices.where((c) => !c.isAudioOnly && c.url.startsWith('http')).toList();
      if (playableVids.isNotEmpty) {
        final top = playableVids.first;
        unawaited(NativeBridge.prewarmPlayer(
          url: top.url,
          audioUrl: top.audioUrl,
          ua: top.ua,
          referer: top.referer.isNotEmpty ? top.referer : widget.tab.url,
          origin: top.origin,
          cookie: top.cookie,
          isHls: top.isHls,
          isDash: top.isDash,
          startPosMs: (widget.tab.mediaState.currentTimeSec * 1000).round(),
        ));
      }
      unawaited(widget.ctrl.harvestPageImages(widget.tab, extraUrls: extracted.imageUrls).then((imgs) {
        if (!mounted) return;
        setState(() => _pageImages = imgs);
      }).catchError((_) {}));
      if (wv != null) {
        unawaited(wv.evaluateJs(r'''(function(){try{var re=/\.(pdf|zip|rar|7z|tar|gz|apk|xapk|mp3|m4a|flac|wav|mp4|mkv|webm|mov|iso|docx|xlsx|pptx|epub|csv|torrent)(\?|#|$)/i;var out=[],seen={};var as=document.querySelectorAll('a[href]');for(var i=0;i<as.length&&out.length<80;i++){var h=as[i].href||'';if(!h||h.indexOf('http')!==0||seen[h])continue;var m=h.match(re);if(!m)continue;seen[h]=1;var seg=h.split('?')[0].split('#')[0].split('/').pop()||'';var txt=(as[i].download||as[i].innerText||seg).trim().slice(0,80);out.push({u:h,n:txt||seg,e:m[1].toUpperCase()});}return JSON.stringify(out);}catch(e){return '[]';}})()''').then((raw) {
          if (!mounted || raw.length < 3) return;
          try {
            var decoded = jsonDecode(raw);
            if (decoded is String) decoded = jsonDecode(decoded);
            if (decoded is List && decoded.isNotEmpty) {
              final parsed = <({String url, String name, String ext})>[];
              for (final e in decoded) {
                if (e is Map) {
                  final u = (e['u'] ?? '').toString();
                  final n = (e['n'] ?? '').toString();
                  final ext = (e['e'] ?? '').toString();
                  if (u.startsWith('http')) parsed.add((url: u, name: n.isNotEmpty ? n : u.split('/').last, ext: ext));
                }
              }
              if (parsed.isNotEmpty && mounted) {
                setState(() {
                  _pageFiles = parsed;
                  if (_selectedFileUrls.isEmpty) {
                    _selectedFileUrls.addAll(parsed.map((f) => f.url));
                  }
                });
              }
            }
          } catch (_) {}
        }).catchError((_) {}));
      }
      if (mounted && !forceRefresh) {
        final prefH = SiteQualityPrefs.effectiveHeight(widget.tab.url);
        if ((widget.ctrl.alwaysBestQuality || prefH > 0) && _choices.isNotEmpty) {
          final vids = _choices.where((c) => !c.isAudioOnly).toList();
          if (prefH > 0 && vids.isNotEmpty) {
            final exact = vids.where((c) => c.height == prefH).toList();
            if (exact.isNotEmpty) {
              _startChoice(exact.first);
              return;
            }
          }
          if (widget.ctrl.alwaysBestQuality) {
            final best = vids.isNotEmpty ? vids.first : _choices.first;
            _startChoice(best);
          }
        }
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _loading = false;
          _resolveError = 'Could not inspect media streams on this page.';
        });
      }
    } finally {
      _resolving = false;
    }
  }

  void _startChoice(MediaQualityChoice c) {
    AurexHaptics.tap();
    _closeSheet();
    final baseTitle = _resolvedTitle.isNotEmpty ? _resolvedTitle : VideoPageEngine.cleanTitle(widget.tab.displayTitle);
    final effAudioUrl = (!c.isAudioOnly && _selectedAudioUrl != null && c.audioTracks.any((t) => t.url == _selectedAudioUrl))
        ? _selectedAudioUrl!
        : c.audioUrl;
    widget.ctrl.downloads.startDownload(
      url: c.url,
      title: baseTitle,
      qualityLabel: c.label,
      userAgent: c.ua,
      referer: c.referer.isNotEmpty ? c.referer : widget.tab.url,
      origin: c.origin,
      sourcePageUrl: _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url,
      cookie: c.cookie,
      isHls: c.isHls,
      isDash: c.isDash,
      isAudioOnly: c.isAudioOnly,
      dashVideoRepId: c.dashVideoRepId,
      dashAudioRepId: c.dashAudioRepId,
      inlinePlaylist: c.inlinePlaylist,
      audioUrl: effAudioUrl,
      estBytes: c.estBytes,
      thumbnailUrl: _resolvedThumbUrl,
    );
    final sub = _selectedSubtitle;
    if (!c.isAudioOnly && sub != null && sub.url.startsWith('http')) {
      final subLower = sub.url.toLowerCase();
      widget.ctrl.downloads.startDownload(
        url: sub.url,
        title: '$baseTitle (${sub.label})',
        qualityLabel: 'SUB',
        userAgent: c.ua,
        referer: c.referer.isNotEmpty ? c.referer : widget.tab.url,
        origin: c.origin,
        sourcePageUrl: _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url,
        cookie: c.cookie,
        isHls: subLower.contains('.m3u8'),
      );
    }
    widget.ctrl.notify('${widget.ctrl.t('Download started')} · ${c.label}');
  }

  Future<void> _playAndRescan() async {
    if (_loading) return;
    AurexHaptics.tick();
    final wv = widget.ctrl.webControllers[widget.tab.id];
    setState(() {
      _loading = true;
      _resolveError = null;
    });
    if (wv != null) {
      unawaited(wv.mediaControl('play'));
      await Future<void>.delayed(const Duration(milliseconds: 1400));
    }
    if (!mounted) return;
    await _resolve(forceRefresh: true);
  }

  Widget _buildCompactHeader(BrowserController ctrl, AurexPalette p, Color accent, AppleIconData modeIcon) {
    final title = _resolvedTitle.isNotEmpty ? _resolvedTitle : widget.tab.displayTitle;
    final badge = Container(
      width: 28,
      height: 28,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: accent.withAlpha(p.dark ? 42 : 24),
        border: Border.all(color: accent.withAlpha(p.dark ? 85 : 58), width: 0.55),
      ),
      alignment: Alignment.center,
      child: AppleIcon(
        modeIcon,
        size: 13.5,
        color: p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent,
      ),
    );

    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        _resolvedThumbUrl.isNotEmpty
            ? Container(
                width: 44,
                height: 28,
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(8),
                  border: Border.all(
                    color: p.dark ? Colors.white.withAlpha(24) : Colors.black.withAlpha(14),
                    width: 0.5,
                  ),
                ),
                clipBehavior: Clip.antiAlias,
                child: Image.network(
                  _resolvedThumbUrl,
                  fit: BoxFit.cover,
                  cacheWidth: 144,
                  errorBuilder: (_, __, ___) => badge,
                ),
              )
            : badge,
        const SizedBox(width: 9),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                ctrl.t('Download'),
                style: TextStyle(
                  color: p.textPrimary,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.2,
                  height: 1.15,
                ),
                maxLines: 1,
              ),
              if (title.isNotEmpty) ...[
                const SizedBox(height: 1),
                Text(
                  title,
                  style: TextStyle(color: p.textSecondary, fontSize: 10.5, height: 1.2),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ],
          ),
        ),
        const SizedBox(width: 6),
        GlowPress(
          onTap: () {
            AurexHaptics.tick();
            _closeSheet();
          },
          radius: 99,
          child: Container(
            width: 24,
            height: 24,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10),
            ),
            alignment: Alignment.center,
            child: AppleIcon(AppleIcons.close, size: 11.5, color: p.textSecondary),
          ),
        ),
      ],
    );
  }

  Widget _buildPillTabs(List<({int id, String label, int count})> tabs, int selectedIdx, AurexPalette p) {
    return Container(
      height: 30,
      padding: const EdgeInsets.all(2.5),
      decoration: BoxDecoration(
        color: p.dark ? Colors.white.withAlpha(12) : Colors.black.withAlpha(8),
        borderRadius: BorderRadius.circular(999),
      ),
      child: Row(
        children: [
          for (var i = 0; i < tabs.length; i++)
            Expanded(
              child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: () {
                  if (_tabMode == tabs[i].id) return;
                  AurexHaptics.tick();
                  setState(() => _tabMode = tabs[i].id);
                },
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 170),
                  curve: AurexMotion.easeApple,
                  alignment: Alignment.center,
                  padding: const EdgeInsets.symmetric(horizontal: 4),
                  decoration: BoxDecoration(
                    color: i == selectedIdx
                        ? (p.dark ? Colors.white.withAlpha(28) : Colors.white)
                        : Colors.transparent,
                    borderRadius: BorderRadius.circular(999),
                    boxShadow: i == selectedIdx && !p.dark
                        ? [
                            BoxShadow(
                              color: Colors.black.withAlpha(18),
                              blurRadius: 4,
                              offset: const Offset(0, 1),
                            ),
                          ]
                        : null,
                  ),
                  child: Text.rich(
                    TextSpan(
                      children: [
                        TextSpan(
                          text: tabs[i].label,
                          style: TextStyle(
                            color: i == selectedIdx ? p.textPrimary : p.textSecondary,
                            fontSize: 11,
                            fontWeight: i == selectedIdx ? FontWeight.w600 : FontWeight.w500,
                            letterSpacing: -0.1,
                          ),
                        ),
                        if (tabs[i].count > 0)
                          TextSpan(
                            text: ' ${tabs[i].count}',
                            style: TextStyle(
                              color: i == selectedIdx ? p.textSecondary : p.textTertiary,
                              fontSize: 10,
                              fontWeight: FontWeight.w500,
                              fontFeatures: const [FontFeature.tabularFigures()],
                            ),
                          ),
                      ],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = ctrl.accentColor;
    final reduced = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    final videos = _choices.where((c) => !c.isAudioOnly).toList();
    final audios = _choices.where((c) => c.isAudioOnly).toList();
    final images = _pageImages;
    final effUrl = _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url;
    final isVideoPage = SocialMediaExtractor.isSupportedVideoPage(effUrl) ||
        widget.tab.detectedStreams.isNotEmpty ||
        widget.tab.ytCapturedStreams.isNotEmpty ||
        widget.tab.mediaState.hasActiveMedia;
    final tabs = <({int id, String label, int count})>[
      if (videos.isNotEmpty || isVideoPage) (id: 0, label: ctrl.t('Video'), count: videos.length),
      if (audios.isNotEmpty) (id: 1, label: ctrl.t('Audio'), count: audios.length),
      if (images.isNotEmpty) (id: 2, label: 'Images', count: images.length),
      if (_pageFiles.isNotEmpty) (id: 3, label: 'Files', count: _pageFiles.length),
    ];
    final activeTabPos = tabs.indexWhere((t) => t.id == _tabMode);
    final effectiveMode = tabs.isEmpty ? 0 : (activeTabPos >= 0 ? _tabMode : tabs.first.id);
    final selectedTabIdx = activeTabPos >= 0 ? activeTabPos : 0;

    final modeIcon = effectiveMode == 1
        ? AppleIcons.musicNote
        : (effectiveMode == 2
            ? AppleIcons.image
            : (effectiveMode == 3 ? AppleIcons.folderZip : AppleIcons.download));

    final tileFill = p.dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7);
    final tileBorder = p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10);
    final dividerColor = p.dark ? Colors.white.withAlpha(20) : Colors.black.withAlpha(14);

    Widget buildTabBody() {
      if (effectiveMode == 0) {
        if (videos.isEmpty) {
          return Padding(
            key: const ValueKey('mq_vid_empty'),
            padding: const EdgeInsets.symmetric(vertical: 10),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  _resolveError ?? 'Play the video briefly to detect streams.',
                  style: TextStyle(color: p.textSecondary, fontSize: 11.5, height: 1.35),
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: GlassPrimaryButton(
                        text: 'Play & Detect',
                        icon: AppleIcons.playArrow,
                        accentColor: accent,
                        onTap: _playAndRescan,
                      ),
                    ),
                  ],
                ),
              ],
            ),
          );
        }
        final rest = videos.skip(1).toList();
        final audioTracks = videos.firstWhere((v) => v.audioTracks.length > 1, orElse: () => videos.first).audioTracks;
        final subtitleTracks = videos.firstWhere((v) => v.subtitleTracks.isNotEmpty, orElse: () => videos.first).subtitleTracks;
        final activeAudioUrl = _selectedAudioUrl ??
            (audioTracks.isNotEmpty
                ? audioTracks.firstWhere((t) => t.isDefault, orElse: () => audioTracks.first).url
                : null);
        return ConstrainedBox(
          key: ValueKey('mq_vid_${videos.length}'),
          constraints: BoxConstraints(maxHeight: (audioTracks.length > 1 || subtitleTracks.isNotEmpty) ? 268 : 226),
          child: SingleChildScrollView(
            physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (audioTracks.length > 1) ...[
                  SizedBox(
                    height: 26,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: audioTracks.length,
                      separatorBuilder: (_, __) => const SizedBox(width: 5),
                      itemBuilder: (_, idx) {
                        final t = audioTracks[idx];
                        final sel = t.url == activeAudioUrl;
                        return GlowPress(
                          onTap: () {
                            AurexHaptics.tick();
                            setState(() => _selectedAudioUrl = t.url);
                          },
                          radius: 99,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 10),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              color: sel ? accent.withAlpha(p.dark ? 44 : 24) : tileFill,
                              borderRadius: BorderRadius.circular(99),
                              border: Border.all(
                                color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                                width: 0.6,
                              ),
                            ),
                            child: Text(
                              t.label,
                              style: TextStyle(
                                color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textSecondary,
                                fontSize: 10.5,
                                fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                  const SizedBox(height: 6),
                ],
                if (subtitleTracks.isNotEmpty) ...[
                  SizedBox(
                    height: 26,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: subtitleTracks.length + 1,
                      separatorBuilder: (_, __) => const SizedBox(width: 5),
                      itemBuilder: (_, idx) {
                        final isOff = idx == 0;
                        final t = isOff ? null : subtitleTracks[idx - 1];
                        final sel = isOff ? _selectedSubtitle == null : _selectedSubtitle?.url == t?.url;
                        return GlowPress(
                          onTap: () {
                            AurexHaptics.tick();
                            setState(() => _selectedSubtitle = t);
                          },
                          radius: 99,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 9),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              color: sel ? accent.withAlpha(p.dark ? 44 : 24) : tileFill,
                              borderRadius: BorderRadius.circular(99),
                              border: Border.all(
                                color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                                width: 0.6,
                              ),
                            ),
                            child: Text(
                              isOff ? 'CC: Off' : 'CC: ${t!.label}',
                              style: TextStyle(
                                color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textSecondary,
                                fontSize: 10.5,
                                fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                  const SizedBox(height: 6),
                ],
                _StaggerIn(
                  index: 0,
                  child: _HeroQualityCard(
                    o: videos.first,
                    accent: accent,
                    onPick: () => _startChoice(videos.first),
                  ),
                ),
                if (rest.isNotEmpty) ...[
                  const SizedBox(height: 6),
                  for (var row = 0; row < rest.length; row += 2) ...[
                    if (row > 0) const SizedBox(height: 6),
                    _StaggerIn(
                      index: 1 + (row ~/ 2),
                      child: Row(
                        children: [
                          Expanded(
                            child: _QualityGridChip(
                              o: rest[row],
                              accent: accent,
                              onPick: () => _startChoice(rest[row]),
                            ),
                          ),
                          const SizedBox(width: 6),
                          if (row + 1 < rest.length)
                            Expanded(
                              child: _QualityGridChip(
                                o: rest[row + 1],
                                accent: accent,
                                onPick: () => _startChoice(rest[row + 1]),
                              ),
                            )
                          else
                            const Expanded(child: SizedBox.shrink()),
                        ],
                      ),
                    ),
                  ],
                ],
              ],
            ),
          ),
        );
      }
      if (effectiveMode == 1) {
        return ConstrainedBox(
          key: ValueKey('mq_aud_${audios.length}'),
          constraints: const BoxConstraints(maxHeight: 226),
          child: ListView.separated(
            shrinkWrap: true,
            physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
            itemCount: audios.length,
            separatorBuilder: (_, __) => const SizedBox(height: 6),
            itemBuilder: (_, idx) => _StaggerIn(
              index: idx,
              child: _AudioQualityCard(
                o: audios[idx],
                accent: accent,
                isBest: idx == 0 && audios.length > 1,
                onPick: () => _startChoice(audios[idx]),
              ),
            ),
          ),
        );
      }
      if (effectiveMode == 3) {
        final selCount = _pageFiles.where((f) => _selectedFileUrls.contains(f.url)).length;
        final allSel = selCount == _pageFiles.length && _pageFiles.isNotEmpty;
        return ConstrainedBox(
          key: ValueKey('mq_files_${_pageFiles.length}'),
          constraints: const BoxConstraints(maxHeight: 226),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Row(
                children: [
                  GlowPress(
                    onTap: () {
                      AurexHaptics.tick();
                      setState(() {
                        if (allSel) {
                          _selectedFileUrls.clear();
                        } else {
                          _selectedFileUrls.addAll(_pageFiles.map((f) => f.url));
                        }
                      });
                    },
                    radius: 8,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                      child: Text(
                        allSel ? 'Clear all' : 'Select all',
                        style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w600),
                      ),
                    ),
                  ),
                  const Spacer(),
                  GlowPress(
                    onTap: selCount == 0
                        ? null
                        : () {
                            AurexHaptics.tap();
                            final picked = _pageFiles.where((f) => _selectedFileUrls.contains(f.url)).toList();
                            _closeSheet();
                            for (final f in picked) {
                              unawaited(ctrl.downloads.startDownload(
                                url: f.url,
                                title: f.name,
                                referer: widget.tab.url,
                                sourcePageUrl: widget.tab.url,
                              ));
                            }
                            ctrl.notify('Queued ${picked.length} file${picked.length == 1 ? '' : 's'}');
                          },
                    radius: 99,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                      decoration: BoxDecoration(
                        color: selCount > 0 ? accent : tileFill,
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        'Download ($selCount)',
                        style: TextStyle(
                          color: selCount > 0 ? Colors.white : p.textTertiary,
                          fontSize: 11,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              Flexible(
                child: ListView.separated(
                  shrinkWrap: true,
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  itemCount: _pageFiles.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 5),
                  itemBuilder: (_, idx) {
                    final f = _pageFiles[idx];
                    final sel = _selectedFileUrls.contains(f.url);
                    return GlowPress(
                      onTap: () {
                        AurexHaptics.tick();
                        setState(() {
                          if (sel) {
                            _selectedFileUrls.remove(f.url);
                          } else {
                            _selectedFileUrls.add(f.url);
                          }
                        });
                      },
                      radius: 12,
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                        decoration: BoxDecoration(
                          color: sel ? accent.withAlpha(p.dark ? 40 : 22) : tileFill,
                          borderRadius: BorderRadius.circular(12),
                          border: Border.all(
                            color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                            width: 0.6,
                          ),
                        ),
                        child: Row(
                          children: [
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                              decoration: BoxDecoration(
                                color: accent.withAlpha(p.dark ? 38 : 22),
                                borderRadius: BorderRadius.circular(6),
                              ),
                              child: Text(
                                f.ext,
                                style: TextStyle(
                                  color: p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent,
                                  fontSize: 9.5,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                f.name,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w500),
                              ),
                            ),
                            const SizedBox(width: 6),
                            AppleIcon(
                              sel ? AppleIcons.check : AppleIcons.download,
                              size: 14,
                              color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textTertiary,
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
        );
      }
      return ConstrainedBox(
        key: ValueKey('mq_img_${images.length}'),
        constraints: const BoxConstraints(maxHeight: 226),
        child: SingleChildScrollView(
          physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  for (int r = 0; r < (images.length > 6 ? 6 : images.length); r += 3) ...[
                    if (r > 0) const SizedBox(height: 6),
                    Row(
                      children: [
                        for (int c = 0; c < 3; c++) ...[
                          if (c > 0) const SizedBox(width: 6),
                          Expanded(
                            child: r + c >= (images.length > 6 ? 6 : images.length)
                                ? const SizedBox.shrink()
                                : AspectRatio(
                                    aspectRatio: 1.0,
                                    child: GlowPress(
                                      onTap: () async {
                                        final im = images[r + c];
                                        _closeSheet();
                                        await ImageExtractor.batchDownloadImages(
                                          ctrl.downloads,
                                          [im],
                                          pageTitle: _resolvedTitle.isNotEmpty ? _resolvedTitle : widget.tab.displayTitle,
                                        );
                                        ctrl.notify('Downloading image…');
                                      },
                                      radius: 10,
                                      child: Container(
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(10),
                                          border: Border.all(color: tileBorder, width: 0.5),
                                        ),
                                        clipBehavior: Clip.antiAlias,
                                        child: CachedPageImageView(item: images[r + c], fit: BoxFit.cover),
                                      ),
                                    ),
                                  ),
                          ),
                        ],
                      ],
                    ),
                  ],
                ],
              ),
              const SizedBox(height: 8),
              GlowPress(
                onTap: () {
                  AurexHaptics.tick();
                  _closeSheet();
                  Navigator.push(
                    context,
                    AurexPageRoute.push(PageImageGallerySheet(ctrl: ctrl, tab: widget.tab, initialImages: images)),
                  );
                },
                radius: 12,
                child: Container(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(vertical: 8),
                  decoration: BoxDecoration(
                    color: tileFill,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: tileBorder, width: 0.55),
                  ),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      AppleIcon(AppleIcons.image, size: 13.5, color: p.textSecondary),
                      const SizedBox(width: 6),
                      Text(
                        'Open Gallery (${images.length})',
                        style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
      );
    }

    final Widget stateBody = _loading
        ? Padding(
            key: const ValueKey('mq_loading'),
            padding: const EdgeInsets.symmetric(vertical: 20),
            child: Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(color: accent, strokeWidth: 2.2),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    ctrl.t('Finding best qualities…'),
                    style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w500),
                  ),
                ],
              ),
            ),
          )
        : (_choices.isEmpty && images.isEmpty)
            ? Padding(
                key: const ValueKey('mq_empty'),
                padding: const EdgeInsets.symmetric(vertical: 12),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      _resolveError ?? 'Play the video first to detect its stream.',
                      style: TextStyle(color: p.textSecondary, fontSize: 11.5, height: 1.35),
                      textAlign: TextAlign.center,
                    ),
                    const SizedBox(height: 10),
                    GlassPillButton(
                      text: 'Retry',
                      icon: AppleIcons.refresh,
                      accent: true,
                      accentColor: accent,
                      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
                      onTap: () => _resolve(forceRefresh: true),
                    ),
                  ],
                ),
              )
            : Column(
                key: const ValueKey('mq_ready'),
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (tabs.length >= 2) ...[
                    _buildPillTabs(tabs, selectedTabIdx, p),
                    const SizedBox(height: 8),
                  ],
                  AnimatedSwitcher(
                    duration: reduced ? Duration.zero : const Duration(milliseconds: 160),
                    reverseDuration: reduced ? Duration.zero : const Duration(milliseconds: 100),
                    switchInCurve: AurexMotion.easeApple,
                    switchOutCurve: AurexMotion.easeExit,
                    transitionBuilder: (child, anim) => FadeTransition(
                      opacity: anim,
                      child: ScaleTransition(
                        scale: Tween<double>(begin: 0.97, end: 1.0).animate(anim),
                        child: child,
                      ),
                    ),
                    child: buildTabBody(),
                  ),
                  if (effectiveMode != 2 && _choices.isNotEmpty) ...[
                    const SizedBox(height: 8),
                    Container(height: 0.5, color: dividerColor),
                    const SizedBox(height: 6),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            'Always best',
                            style: TextStyle(
                              color: ctrl.alwaysBestQuality ? p.textPrimary : p.textSecondary,
                              fontSize: 12,
                              fontWeight: FontWeight.w500,
                            ),
                            maxLines: 1,
                          ),
                        ),
                        Transform.scale(
                          scale: 0.78,
                          alignment: Alignment.centerRight,
                          child: GlassToggle(
                            value: ctrl.alwaysBestQuality,
                            onChanged: (next) {
                              ctrl.alwaysBestQuality = next;
                              ctrl.saveSettings();
                              setState(() {});
                            },
                          ),
                        ),
                      ],
                    ),
                  ],
                ],
              );

    final content = Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _buildCompactHeader(ctrl, p, accent, modeIcon),
        const SizedBox(height: 8),
        AnimatedSize(
          duration: reduced ? Duration.zero : const Duration(milliseconds: 180),
          curve: AurexMotion.easeApple,
          alignment: Alignment.topCenter,
          child: AnimatedSwitcher(
            duration: reduced ? Duration.zero : const Duration(milliseconds: 170),
            switchInCurve: AurexMotion.easeApple,
            switchOutCurve: AurexMotion.easeExit,
            child: stateBody,
          ),
        ),
      ],
    );

    if (widget.asPopover) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: content,
      );
    }

    return SafeArea(
      child: Align(
        alignment: Alignment.bottomRight,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 272),
            child: GlassSurface(
              radius: kHeroRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(12, 10, 12, 10),
              child: content,
            ),
          ),
        ),
      ),
    );
  }
}

class _StaggerIn extends StatelessWidget {
  final int index;
  final Widget child;
  const _StaggerIn({required this.index, required this.child});

  @override
  Widget build(BuildContext context) => child;
}

class _QualityMicroPill extends StatelessWidget {
  final String label;
  final Color tint;
  final bool filled;

  const _QualityMicroPill({required this.label, required this.tint, this.filled = false});

  @override
  Widget build(BuildContext context) {
    final dark = AurexPalette.of(context).dark;
    final bg = filled ? tint : tint.withAlpha(dark ? 38 : 22);
    final fg = filled ? Colors.white : (dark ? Color.lerp(tint, Colors.white, 0.30)! : tint);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 5.5, vertical: 1.5),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(99),
      ),
      child: Text(
        label,
        style: TextStyle(
          color: fg,
          fontSize: 8.5,
          fontWeight: FontWeight.w800,
          letterSpacing: 0.25,
          fontFeatures: const [FontFeature.tabularFigures()],
        ),
        maxLines: 1,
      ),
    );
  }
}

({
  String container,
  String sizeText,
}) _parseChoiceBadges(MediaQualityChoice o) {
  final det = o.detail;
  final detUp = det.toUpperCase();
  final container = o.isHls
      ? 'HLS'
      : (o.isDash ? 'DASH' : (detUp.contains('WEBM') ? 'WebM' : (detUp.contains('MP4') || !o.isAudioOnly ? 'MP4' : 'M4A')));
  final isApprox = det.contains('~') || o.isHls || o.isDash;
  final sizeText = o.estBytes > 0 ? '${isApprox ? '~' : ''}${formatBytes(o.estBytes)}' : '';
  return (container: container, sizeText: sizeText);
}

class _HeroQualityCard extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final VoidCallback onPick;
  const _HeroQualityCard({required this.o, required this.accent, required this.onPick});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final dark = p.dark;
    final info = _parseChoiceBadges(o);
    final tier = qualityTierTagFor(o.label);
    final subLine = [
      if (tier.isNotEmpty) tier,
      if (info.sizeText.isNotEmpty) info.sizeText else info.container,
    ].join(' · ');

    return GlowPress(
      onTap: onPick,
      radius: 14,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          color: accent.withAlpha(dark ? 42 : 22),
          border: Border.all(color: accent.withAlpha(dark ? 105 : 75), width: 0.65),
        ),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(
                    children: [
                      Flexible(
                        child: Text(
                          MediaToolsEngine.playerText(o.label),
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 15,
                            fontWeight: FontWeight.w700,
                            letterSpacing: -0.25,
                            height: 1.15,
                          ),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      const SizedBox(width: 6),
                      _QualityMicroPill(label: 'BEST', tint: accent, filled: true),
                    ],
                  ),
                  const SizedBox(height: 2.5),
                  Text(
                    subLine,
                    style: TextStyle(
                      color: p.textSecondary,
                      fontSize: 11,
                      fontWeight: FontWeight.w500,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
            const SizedBox(width: 8),
            Container(
              width: 28,
              height: 28,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: accent,
              ),
              alignment: Alignment.center,
              child: const AppleIcon(AppleIcons.download, size: 14, color: Colors.white),
            ),
          ],
        ),
      ),
    );
  }
}

class _QualityGridChip extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final VoidCallback onPick;
  const _QualityGridChip({required this.o, required this.accent, required this.onPick});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final info = _parseChoiceBadges(o);
    final tier = qualityTierTagFor(o.label);
    final tierShort = tier.isNotEmpty ? tier.split(' ').first : '';
    final isHiRes = tierShort == 'HD' || tierShort == '4K' || tierShort == '2K' || tierShort == '8K';
    final bottomText = info.sizeText.isNotEmpty ? info.sizeText : info.container;

    return GlowPress(
      onTap: onPick,
      radius: 12,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7.5),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          color: p.dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7),
          border: Border.all(
            color: p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10),
            width: 0.55,
          ),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    MediaToolsEngine.playerText(o.label),
                    style: TextStyle(
                      color: p.textPrimary,
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                if (tierShort.isNotEmpty) ...[
                  const SizedBox(width: 4),
                  Text(
                    tierShort,
                    style: TextStyle(
                      color: isHiRes
                          ? (p.dark ? Color.lerp(accent, Colors.white, 0.28)! : accent)
                          : p.textTertiary,
                      fontSize: 9.5,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ],
              ],
            ),
            const SizedBox(height: 2),
            Text(
              bottomText,
              style: TextStyle(
                color: p.textSecondary,
                fontSize: 10.5,
                fontWeight: FontWeight.w500,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ),
      ),
    );
  }
}

class _AudioQualityCard extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final bool isBest;
  final VoidCallback onPick;
  const _AudioQualityCard({
    required this.o,
    required this.accent,
    this.isBest = false,
    required this.onPick,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final dark = p.dark;
    final accentFg = dark ? Color.lerp(accent, Colors.white, 0.30)! : accent;
    final info = _parseChoiceBadges(o);
    final sizeLabel = info.sizeText.isNotEmpty ? info.sizeText : info.container;

    return GlowPress(
      onTap: onPick,
      radius: 12,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8.5),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          color: isBest
              ? accent.withAlpha(dark ? 42 : 22)
              : (dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7)),
          border: Border.all(
            color: isBest
                ? accent.withAlpha(dark ? 105 : 75)
                : (dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10)),
            width: isBest ? 0.65 : 0.55,
          ),
        ),
        child: Row(
          children: [
            Container(
              width: 28,
              height: 28,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: isBest
                    ? accent
                    : (dark ? Colors.white.withAlpha(16) : Colors.black.withAlpha(9)),
              ),
              alignment: Alignment.center,
              child: AppleIcon(
                AppleIcons.musicNote,
                size: 13.5,
                color: isBest ? Colors.white : p.textSecondary,
              ),
            ),
            const SizedBox(width: 9),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(
                    children: [
                      Flexible(
                        child: Text(
                          MediaToolsEngine.playerText(o.label),
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.15,
                          ),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      if (isBest) ...[
                        const SizedBox(width: 5),
                        _QualityMicroPill(label: 'BEST', tint: accent, filled: true),
                      ],
                    ],
                  ),
                  const SizedBox(height: 1.5),
                  Text(
                    o.detail.isNotEmpty ? o.detail : 'M4A audio',
                    style: TextStyle(
                      color: p.textSecondary,
                      fontSize: 10.5,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
            const SizedBox(width: 6),
            Text(
              sizeLabel,
              style: TextStyle(
                color: isBest ? accentFg : p.textSecondary,
                fontSize: 10.5,
                fontWeight: FontWeight.w600,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
