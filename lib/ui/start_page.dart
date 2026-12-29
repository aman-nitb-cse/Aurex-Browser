import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/start_wallpaper_engine.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/glass_fx.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';
import '../theme/swipe_action_row.dart';
import 'aurex_toolbar.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
class StartPage extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final VoidCallback onFocusAddress;
  final VoidCallback onOpenBookmarks;

  const StartPage({
    super.key,
    required this.ctrl,
    required this.tab,
    required this.onFocusAddress,
    required this.onOpenBookmarks,
  });

  @override
  State<StartPage> createState() => _StartPageState();
}

class _StartPageState extends State<StartPage> with TickerProviderStateMixin {
  final PageController _favPageCtrl = PageController();
  final LiquidWindowDragController _bmDragCtrl = LiquidWindowDragController();
  late final AnimationController _enterCtrl;
  late final AnimationController _jiggleCtrl;
  bool _didStartEnter = false;
  bool _editMode = false;
  bool _bmShowAll = false;
  bool _actionsSheetOpen = false;
  int _favPageIdx = 0;
  bool _rcShowAll = false;
  String? _copiedKey;
  Timer? _copiedTimer;
  Timer? _clockTimer;
  final ValueNotifier<DateTime> _nowNotifier = ValueNotifier<DateTime>(DateTime.now());

  @override
  void initState() {
    super.initState();
    _enterCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 165),
    );
    _jiggleCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 260),
    );
    _scheduleClockTick();
  }

  static bool _hasAnimatedOnce = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!_didStartEnter) {
      _didStartEnter = true;
      final reduced = MediaQuery.disableAnimationsOf(context) ||
          widget.ctrl.reducedMotion ||
          AurexPerfTier.instance.lightGpu;
      if (reduced || _hasAnimatedOnce) {
        _enterCtrl.value = 1.0;
      } else {
        _hasAnimatedOnce = true;
        _enterCtrl.forward();
      }
    }
  }

  void _scheduleClockTick() {
    _clockTimer?.cancel();
    final now = DateTime.now();
    final waitMs = (60000 - (now.second * 1000 + now.millisecond) + 80).clamp(250, 60100);
    _clockTimer = Timer(Duration(milliseconds: waitMs), () {
      if (!mounted) return;
      _nowNotifier.value = DateTime.now();
      _scheduleClockTick();
    });
  }

  void _setEditMode(bool enabled) {
    if (_editMode == enabled) return;
    setState(() {
      _editMode = enabled;
      if (enabled) _bmShowAll = false;
    });
    if (enabled) {
      AurexHaptics.hold();
      if (!(MediaQuery.disableAnimationsOf(context) || widget.ctrl.reducedMotion)) {
        _jiggleCtrl.repeat(reverse: true);
      }
    } else {
      AurexHaptics.tick();
      _jiggleCtrl.stop();
      _jiggleCtrl.value = 0.5;
    }
  }

  @override
  void dispose() {
    _enterCtrl.dispose();
    _jiggleCtrl.dispose();
    _clockTimer?.cancel();
    _copiedTimer?.cancel();
    _nowNotifier.dispose();
    _favPageCtrl.dispose();
    super.dispose();
  }

  Widget _choreograph({
    required double start,
    required double end,
    required double dy,
    required bool reducedMotion,
    required Widget child,
  }) {
    if (_enterCtrl.isCompleted || reducedMotion || AurexPerfTier.instance.lightGpu) {
      return child;
    }
    final interval = Interval(start, end, curve: AurexMotion.easeOutStrong);
    return AnimatedBuilder(
      animation: _enterCtrl,
      child: child,
      builder: (_, c) {
        final v = interval.transform(_enterCtrl.value).clamp(0.0, 1.0);
        final offsetY = dy * (1.0 - v);
        final Widget positioned = offsetY.abs() < 0.05
            ? c!
            : Transform.translate(offset: Offset(0, offsetY), child: c);
        return FadeTransition(
          opacity: AlwaysStoppedAnimation<double>(v),
          child: positioned,
        );
      },
    );
  }

  Future<void> _openWallpaperEditor() async {
    final ctrl = widget.ctrl;
    await showStartWallpaperEditorModal(
      context,
      currentPresetId: ctrl.wallpaperId,
      customImagePath: ctrl.customWallpaperPath,
      dim: ctrl.wallpaperDim,
      blur: ctrl.wallpaperBlur,
      accent: ctrl.accentColor,
      onSelectPreset: ctrl.setWallpaperPreset,
      onPickGallery: ctrl.pickCustomWallpaper,
      onApplyImageUrl: ctrl.applyWallpaperFromUrl,
      onClearCustom: ctrl.clearCustomWallpaper,
      onAdjustDimBlur: ctrl.setWallpaperDimBlur,
    );
  }

  void _copyWithFlash(String key, String url) {
    AurexHaptics.success();
    Clipboard.setData(ClipboardData(text: url));
    widget.ctrl.notify(widget.ctrl.t('Link copied'));
    setState(() => _copiedKey = key);
    _copiedTimer?.cancel();
    _copiedTimer = Timer(const Duration(milliseconds: 1100), () {
      if (mounted) setState(() => _copiedKey = null);
    });
  }

  Future<void> _showBookmarkEditDialog({Bookmark? existing}) async {
    if (!mounted) return;
    final ctrl = widget.ctrl;
    final isPriv = widget.tab.incognito;
    final p = AurexPalette.of(context);
    final accent = isPriv ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final titleCtrl = TextEditingController(text: existing?.title ?? '');
    final urlCtrl = TextEditingController(text: existing?.url ?? '');
    var folder = existing?.folder ?? '';

    void submitSave(BuildContext ctx) {
      final ok = existing == null
          ? ctrl.addCustomBookmark(
              urlCtrl.text,
              titleCtrl.text,
              privateMode: isPriv,
              folder: folder,
            )
          : ctrl.updateBookmark(
              existing.url,
              rawTitle: titleCtrl.text,
              rawUrl: urlCtrl.text,
              privateMode: isPriv,
              folder: folder,
            );
      if (ok) Navigator.pop(ctx);
    }

    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => Center(
          child: Material(
            type: MaterialType.transparency,
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 352),
                child: GlassSurface(
                  radius: kHeroRadius,
                  variant: GlassVariant.liquid,
                  padding: const EdgeInsets.all(18),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        existing != null
                            ? 'Edit bookmark'
                            : (isPriv ? 'Add private bookmark' : 'Add bookmark'),
                        style: TextStyle(
                          color: p.textPrimary,
                          fontSize: 17,
                          fontWeight: FontWeight.w700,
                          letterSpacing: -0.25,
                        ),
                      ),
                      const SizedBox(height: 12),
                      Text('Name', style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600)),
                      const SizedBox(height: 5),
                      GlassSurface(
                        radius: 12,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                        child: TextField(
                          controller: titleCtrl,
                          textInputAction: TextInputAction.next,
                          style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                          decoration: InputDecoration(
                            hintText: 'Site name (optional)',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                        ),
                      ),
                      const SizedBox(height: 10),
                      Text('Website link', style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600)),
                      const SizedBox(height: 5),
                      GlassSurface(
                        radius: 12,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                        child: TextField(
                          controller: urlCtrl,
                          autofocus: existing == null,
                          keyboardType: TextInputType.url,
                          textInputAction: TextInputAction.done,
                          onSubmitted: (_) => submitSave(ctx),
                          style: TextStyle(color: p.textPrimary, fontSize: 14),
                          decoration: InputDecoration(
                            hintText: 'https://example.com',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                        ),
                      ),
                      if (!isPriv && ctrl.bookmarkFolders.isNotEmpty) ...[
                        const SizedBox(height: 10),
                        SizedBox(
                          height: 32,
                          child: ListView(
                            scrollDirection: Axis.horizontal,
                            children: [
                              _FolderMiniChip(
                                label: 'Root',
                                selected: folder.isEmpty,
                                accent: accent,
                                onTap: () => setDlg(() => folder = ''),
                              ),
                              const SizedBox(width: 6),
                              for (final f in ctrl.bookmarkFolders) ...[
                                _FolderMiniChip(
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
                        children: [
                          if (existing != null)
                            GlassPillButton(
                              text: ctrl.t('Delete'),
                              icon: AppleIcons.delete,
                              accentColor: p.bad,
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                              onTap: () {
                                Navigator.pop(ctx);
                                if (isPriv) {
                                  ctrl.removeBookmarksBulk({existing.url}, privateOnly: true);
                                } else {
                                  ctrl.removeBookmark(existing.url);
                                  ctrl.notify('Bookmark removed');
                                }
                              },
                            ),
                          const Spacer(),
                          GlassPillButton(
                            text: ctrl.t('Cancel'),
                            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                            onTap: () => Navigator.pop(ctx),
                          ),
                          const SizedBox(width: 8),
                          GlassPillButton(
                            text: ctrl.t('Save'),
                            accent: true,
                            accentColor: accent,
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
                            onTap: () => submitSave(ctx),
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

  Future<void> _showBookmarkActions(Bookmark bm, int index, String copyKey) async {
    if (_actionsSheetOpen || !mounted) return;
    _actionsSheetOpen = true;
    final ctrl = widget.ctrl;
    final isPriv = widget.tab.incognito;
    final p = AurexPalette.of(context);
    final accent = isPriv ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final host = hostOfUrl(bm.url).replaceFirst('www.', '');
    final title = bm.title.isNotEmpty ? bm.title : host;
    final tileColor = _tileColorForHost(host, index);

    String? action;
    try {
      action = await showAurexModalSheet<String>(
        context: context,
        builder: (ctx) => SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SheetHandle(),
                  Row(
                    children: [
                      FaviconAvatar(
                        url: bm.url,
                        fallbackLetter: _firstGlyph(title, host),
                        fallbackColor: tileColor,
                        size: 36,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              title,
                              style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700, letterSpacing: -0.2),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                            Text(
                              host,
                              style: TextStyle(color: p.textSecondary, fontSize: 12),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: AppleIcons.close,
                        semanticLabel: ctrl.t('Close'),
                        size: 30,
                        iconSize: 14,
                        filled: false,
                        onTap: () => Navigator.pop(ctx),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  SettingsGroup(
                    nested: true,
                    children: [
                      SettingsRow(
                        icon: AppleIcons.add,
                        iconColor: accent,
                        title: 'Open in new tab',
                        onTap: () => Navigator.pop(ctx, 'new_tab'),
                      ),
                      if (!isPriv)
                        SettingsRow(
                          icon: AppleIcons.incognito,
                          iconColor: const Color(0xFFBF5AF2),
                          title: 'Open in private tab',
                          onTap: () => Navigator.pop(ctx, 'private_tab'),
                        ),
                      SettingsRow(
                        icon: AppleIcons.edit,
                        iconColor: const Color(0xFF0A84FF),
                        title: 'Edit bookmark',
                        onTap: () => Navigator.pop(ctx, 'edit'),
                      ),
                      SettingsRow(
                        icon: AppleIcons.copy,
                        iconColor: const Color(0xFF12A38F),
                        title: 'Copy link',
                        onTap: () => Navigator.pop(ctx, 'copy'),
                      ),
                      SettingsRow(
                        icon: AppleIcons.share,
                        iconColor: const Color(0xFFFF6A1A),
                        title: ctrl.t('Share'),
                        onTap: () => Navigator.pop(ctx, 'share'),
                      ),
                      if (index > 0)
                        SettingsRow(
                          icon: AppleIcons.arrowUpLeft,
                          iconColor: const Color(0xFF5E5CE6),
                          title: 'Move to front',
                          onTap: () => Navigator.pop(ctx, 'front'),
                        ),
                      if (!isPriv)
                        SettingsRow(
                          icon: AppleIcons.palette,
                          iconColor: const Color(0xFF8E8E93),
                          title: 'Edit start page',
                          onTap: () => Navigator.pop(ctx, 'edit_page'),
                        ),
                      SettingsRow(
                        icon: AppleIcons.delete,
                        iconColor: p.bad,
                        title: 'Remove bookmark',
                        destructive: true,
                        onTap: () => Navigator.pop(ctx, 'remove'),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    } finally {
      _actionsSheetOpen = false;
    }
    if (!mounted || action == null) return;
    switch (action) {
      case 'new_tab':
        if (_bmShowAll) setState(() => _bmShowAll = false);
        ctrl.openNewTab(url: bm.url, incognito: isPriv);
      case 'private_tab':
        if (_bmShowAll) setState(() => _bmShowAll = false);
        unawaited(ctrl.openPrivateTabGuarded(url: bm.url));
      case 'edit':
        await _showBookmarkEditDialog(existing: bm);
      case 'copy':
        _copyWithFlash(copyKey, bm.url);
      case 'share':
        unawaited(NativeBridge.shareText(bm.url));
      case 'front':
        ctrl.reorderBookmark(index, 0, privateMode: isPriv);
        ctrl.notify('Moved to front');
      case 'edit_page':
        _setEditMode(true);
      case 'remove':
        if (isPriv) {
          ctrl.removeBookmarksBulk({bm.url}, privateOnly: true);
        } else {
          ctrl.removeBookmark(bm.url);
          ctrl.notify('Bookmark removed');
        }
    }
  }

  Future<void> _showSiteActions({
    required String url,
    required String title,
    required String copyKey,
    required bool canRemoveHistory,
  }) async {
    if (_actionsSheetOpen || !mounted) return;
    _actionsSheetOpen = true;
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = ctrl.accentColor;
    final host = hostOfUrl(url).replaceFirst('www.', '');
    final displayTitle = title.isNotEmpty ? title : host;
    final bookmarked = ctrl.isBookmarked(url, incognito: false);

    try {
      await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const SheetHandle(),
                Row(
                  children: [
                    FaviconAvatar(
                      url: url,
                      fallbackLetter: _firstGlyph(displayTitle, host),
                      size: 36,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            displayTitle,
                            style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700, letterSpacing: -0.2),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                          Text(
                            host,
                            style: TextStyle(color: p.textSecondary, fontSize: 12),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                        ],
                      ),
                    ),
                    GlassIconButton(
                      icon: AppleIcons.close,
                      semanticLabel: ctrl.t('Close'),
                      size: 30,
                      iconSize: 14,
                      filled: false,
                      onTap: () => Navigator.pop(ctx),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                SettingsGroup(
                  nested: true,
                  children: [
                    SettingsRow(
                      icon: AppleIcons.add,
                      iconColor: accent,
                      title: 'Open in new tab',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.openNewTab(url: url);
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.incognito,
                      iconColor: const Color(0xFFBF5AF2),
                      title: 'Open in private tab',
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(ctrl.openPrivateTabGuarded(url: url));
                      },
                    ),
                    SettingsRow(
                      icon: bookmarked ? AppleIcons.bookmarkFilled : AppleIcons.bookmark,
                      iconColor: const Color(0xFFFF9F0A),
                      title: bookmarked ? 'Remove bookmark' : 'Add to bookmarks',
                      onTap: () {
                        Navigator.pop(ctx);
                        if (bookmarked) {
                          ctrl.removeBookmark(url);
                          ctrl.notify('Bookmark removed');
                        } else {
                          ctrl.addCustomBookmark(url, displayTitle);
                        }
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.copy,
                      iconColor: const Color(0xFF12A38F),
                      title: 'Copy link',
                      onTap: () {
                        Navigator.pop(ctx);
                        _copyWithFlash(copyKey, url);
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.share,
                      iconColor: const Color(0xFFFF6A1A),
                      title: ctrl.t('Share'),
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(NativeBridge.shareText(url));
                      },
                    ),
                    if (canRemoveHistory)
                      SettingsRow(
                        icon: AppleIcons.delete,
                        iconColor: p.bad,
                        title: 'Remove from history',
                        destructive: true,
                        onTap: () {
                          Navigator.pop(ctx);
                          ctrl.removeHistoryBulk({url});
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
    } finally {
      _actionsSheetOpen = false;
    }
  }

  static String _formatDate(DateTime dt) {
    const weekdays = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
    const months = [
      'January', 'February', 'March', 'April', 'May', 'June',
      'July', 'August', 'September', 'October', 'November', 'December',
    ];
    return '${weekdays[(dt.weekday - 1).clamp(0, 6)]} ${dt.day} ${months[(dt.month - 1).clamp(0, 11)]}';
  }

  static String _formatClock(DateTime dt, bool use24h) {
    final mm = dt.minute.toString().padLeft(2, '0');
    if (use24h) return '${dt.hour.toString().padLeft(2, '0')}:$mm';
    final h12 = dt.hour % 12 == 0 ? 12 : dt.hour % 12;
    return '${h12.toString().padLeft(2, '0')}:$mm';
  }

  static Color _tileColorForHost(String host, int fallbackIdx) {
    final h = host.toLowerCase();
    if (h.contains('youtube')) return const Color(0xFFFF3B30);
    if (h.contains('wikipedia')) return const Color(0xFF636366);
    if (h.contains('github')) return const Color(0xFF2C2C2E);
    if (h.contains('reddit')) return const Color(0xFFFF6A1A);
    if (h.contains('google')) return const Color(0xFF0A84FF);
    if (h.contains('instagram')) return const Color(0xFFFF375F);
    const palette = [
      Color(0xFFFF3B30),
      Color(0xFF636366),
      Color(0xFF2C2C2E),
      Color(0xFFFF6A1A),
      Color(0xFF0A84FF),
      Color(0xFF7D5CFF),
      Color(0xFF12A38F),
      Color(0xFF30B050),
    ];
    return palette[fallbackIdx % palette.length];
  }

  static final RegExp _kFavAlnumRe = RegExp(r'[A-Za-z0-9]');

  static String _firstGlyph(String title, String host) {
    for (final s in [title.trim(), host.trim()]) {
      for (var i = 0; i < s.length; i++) {
        final ch = s[i];
        if (_kFavAlnumRe.hasMatch(ch)) return ch.toUpperCase();
      }
    }
    return 'A';
  }

  Widget _buildBookmarkTile({
    required Bookmark? bm,
    required int flatIdx,
    required bool inSheet,
    required bool darkSurface,
    required AurexPalette p,
    required Color accent,
  }) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final isPriv = tab.incognito;
    final iconSz = ctrl.compactUi ? 52.0 : 56.0;

    if (bm == null) {
      return GlowPress(
        onTap: () {
          if (inSheet) setState(() => _bmShowAll = false);
          _showBookmarkEditDialog();
        },
        radius: kFavRadius,
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            GlassSurface(
              radius: 17.0,
              variant: GlassVariant.nested,
              useBlur: false,
              child: SizedBox(
                width: iconSz,
                height: iconSz,
                child: Center(
                  child: AppleIcon(AppleIcons.add, size: 23, color: accent),
                ),
              ),
            ),
            const SizedBox(height: 7),
            Text(
              ctrl.t('Add'),
              style: TextStyle(
                color: darkSurface ? const Color(0xCCE6E9F8) : p.textSecondary,
                fontSize: 11.5,
                fontWeight: FontWeight.w500,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              textAlign: TextAlign.center,
            ),
          ],
        ),
      );
    }

    final host = hostOfUrl(bm.url).replaceFirst('www.', '');
    final label = bm.title.isNotEmpty ? bm.title : host;
    final copyKey = 'fav_${bm.url}';
    final isCopied = _copiedKey == copyKey;
    final tileColor = _tileColorForHost(host, flatIdx);

    if (_editMode && !inSheet) {
      return AnimatedBuilder(
        animation: _jiggleCtrl,
        builder: (_, child) {
          final sign = flatIdx.isEven ? 1.0 : -1.0;
          final angle = sign * (_jiggleCtrl.value - 0.5) * 0.055;
          return Transform.rotate(angle: angle, child: child);
        },
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () => _showBookmarkEditDialog(existing: bm),
          child: Column(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              SizedBox(
                width: iconSz + 10,
                height: iconSz + 6,
                child: Stack(
                  clipBehavior: Clip.none,
                  alignment: Alignment.center,
                  children: [
                    Container(
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(iconSz * 0.28),
                        border: Border.all(color: accent.withAlpha(128), width: 1.0),
                      ),
                      child: FaviconAvatar(
                        url: bm.url,
                        fallbackLetter: _firstGlyph(label, host),
                        fallbackColor: tileColor,
                        size: iconSz,
                      ),
                    ),
                    Positioned(
                      right: 0,
                      top: -2,
                      child: _JiggleMinusBadge(
                        onTap: () {
                          AurexHaptics.tick();
                          if (isPriv) {
                            ctrl.removeBookmarksBulk({bm.url}, privateOnly: true);
                          } else {
                            ctrl.removeBookmark(bm.url);
                            ctrl.notify('Bookmark removed');
                          }
                        },
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 5),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 3),
                child: Text(
                  label,
                  style: TextStyle(
                    color: darkSurface ? const Color(0xECE6E9F8) : p.textPrimary,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w500,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  textAlign: TextAlign.center,
                ),
              ),
            ],
          ),
        ),
      );
    }

    return GlowPress(
      onTap: () {
        if (inSheet) setState(() => _bmShowAll = false);
        ctrl.loadInTab(tab, bm.url);
      },
      onLongPress: () => _showBookmarkActions(bm, flatIdx, copyKey),
      radius: kFavRadius,
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          isCopied
              ? _CopiedFavBadge(color: tileColor, size: iconSz)
              : FaviconAvatar(
                  url: bm.url,
                  fallbackLetter: _firstGlyph(label, host),
                  fallbackColor: tileColor,
                  size: iconSz,
                ),
          const SizedBox(height: 6),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 3),
            child: Text(
              isCopied ? 'Copied' : label,
              style: TextStyle(
                color: isCopied
                    ? accent
                    : (darkSurface ? const Color(0xE6E6E9F8) : p.textPrimary),
                fontSize: 11.5,
                fontWeight: isCopied ? FontWeight.w600 : FontWeight.w500,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              textAlign: TextAlign.center,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildOneHandBookmarksCard({
    required List<List<Bookmark?>> favPages,
    required bool floating,
    required bool darkSurface,
    required AurexPalette p,
    required Color accent,
  }) {
    final ctrl = widget.ctrl;
    final isPriv = widget.tab.incognito;

    return GestureDetector(
      onVerticalDragEnd: (d) {
        if ((d.primaryVelocity ?? 0) < -240) {
          AurexHaptics.windowOpen();
          setState(() => _bmShowAll = true);
        }
      },
      child: RepaintBoundary(
        child: GlassSurface(
          radius: kHeroRadius,
          variant: GlassVariant.liquid,
          tint: isPriv ? const Color(0xFF1A1429).withAlpha(182) : null,
          useBlur: true,
          padding: EdgeInsets.fromLTRB(14, 13, 14, favPages.length > 1 ? 12 : 14),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(4, 0, 2, 10),
                child: Row(
                  children: [
                    Text(
                      isPriv ? ctrl.t('Private bookmarks') : ctrl.t('Bookmarks'),
                      style: TextStyle(
                        color: darkSurface ? const Color(0xF2F6F7FC) : p.textPrimary,
                        fontSize: 15,
                        fontWeight: FontWeight.w700,
                        letterSpacing: -0.25,
                      ),
                    ),
                    const Spacer(),
                    AurexSectionActionPill(
                      label: ctrl.t('Show all'),
                      showChevron: true,
                      accent: accent,
                      onTap: () {
                        AurexHaptics.windowOpen();
                        setState(() => _bmShowAll = true);
                      },
                    ),
                  ],
                ),
              ),
              SizedBox(
                height: 92,
                child: PageView.builder(
                  controller: _favPageCtrl,
                  itemCount: favPages.length,
                  onPageChanged: (idx) {
                    AurexHaptics.pageSnap();
                    setState(() => _favPageIdx = idx);
                  },
                  itemBuilder: (_, pageIdx) {
                    final row = favPages[pageIdx];
                    return Row(
                      children: List.generate(4, (col) {
                        if (col >= row.length) return const Expanded(child: SizedBox.shrink());
                        final bm = row[col];
                        return Expanded(
                          child: _buildBookmarkTile(
                            bm: bm,
                            flatIdx: pageIdx * 4 + col,
                            inSheet: false,
                            darkSurface: darkSurface,
                            p: p,
                            accent: accent,
                          ),
                        );
                      }),
                    );
                  },
                ),
              ),
              if (favPages.length > 1) ...[
                const SizedBox(height: 6),
                Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: List.generate(favPages.length, (i) {
                    final active = i == _favPageIdx;
                    return GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        if (i == _favPageIdx) return;
                        AurexHaptics.tick();
                        _favPageCtrl.animateToPage(
                          i,
                          duration: AurexMotion.fluid,
                          curve: AurexMotion.easeApple,
                        );
                      },
                      child: Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 2.5, vertical: 3),
                        child: AnimatedContainer(
                          duration: const Duration(milliseconds: 220),
                          curve: AurexMotion.easeApple,
                          width: active ? 16 : 5.5,
                          height: 5.5,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(99),
                            color: active
                                ? accent
                                : (darkSurface ? Colors.white.withAlpha(88) : p.textTertiary.withAlpha(90)),
                          ),
                        ),
                      ),
                    );
                  }),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final isPriv = tab.incognito;
    final outerTheme = Theme.of(context);
    final needDarkWrap = isPriv && outerTheme.brightness != Brightness.dark;
    final reducedMotion = MediaQuery.disableAnimationsOf(context) || ctrl.reducedMotion;

    Widget buildBody(BuildContext context) {
      final p = AurexPalette.of(context);
      final accent = isPriv ? const Color(0xFFBF5AF2) : ctrl.accentColor;
      final hasWallpaper = !isPriv && !ctrl.pureOled && ctrl.customWallpaperPath.isNotEmpty;
      final darkSurface = p.dark || isPriv || hasWallpaper;
      final use24h = MediaQuery.alwaysUse24HourFormatOf(context);

      final favSource = isPriv ? ctrl.privateBookmarks : ctrl.bookmarks;
      final pagedEntries = <Bookmark?>[...favSource, null];
      final favPages = <List<Bookmark?>>[];
      for (var i = 0; i < pagedEntries.length; i += 4) {
        favPages.add(pagedEntries.sublist(i, (i + 4).clamp(0, pagedEntries.length)));
      }
      if (_favPageIdx >= favPages.length && favPages.isNotEmpty) {
        _favPageIdx = favPages.length - 1;
      }

      final freqSites = isPriv ? const <FrequentSite>[] : ctrl.frequentlyVisited(limit: 8);
      final recentAll = isPriv ? const <HistoryEntry>[] : ctrl.history.take(12).toList();
      final defaultRcLimit = (!ctrl.barTop && freqSites.isNotEmpty) ? 2 : 4;
      final recentShown = _rcShowAll ? recentAll : recentAll.take(defaultRcLimit).toList();

      // Pin Bookmarks right above the bottom toolbar for effortless one-handed thumb reach,
      // with exact bottom scroll clearance so Frequently Visited and History never overlap it.
      final navBottom = MediaQuery.viewPaddingOf(context).bottom;
      final topPad = ctrl.barTop ? (ctrl.toolbarRows == 2 ? 114.0 : 66.0) : 14.0;
      final floatingAudioPillVisible = !ctrl.hideFloatingMediaOverlay &&
          !ctrl.inInlineWebPlayer &&
          !ctrl.ttsState.active &&
          ((ctrl.inlinePip == null && ctrl.webAudioPillTab != null) ||
              ctrl.audioState.active);
      final audioPillClearance = floatingAudioPillVisible ? 76.0 : 0.0;
      final bottomBarClearance = (ctrl.barTop
          ? (18.0 + navBottom)
          : (AurexToolbarSpec.bottomMarginFor(context) +
              AurexToolbarSpec.capsuleHeight(
                ctrl.toolbarRows,
                screenWidth: MediaQuery.sizeOf(context).width,
              ) +
              10.0)) + audioPillClearance;
      final pinBookmarksBottom = !ctrl.barTop &&
          !_editMode &&
          ctrl.showHomeSites &&
          (!isPriv || favSource.isNotEmpty);
      final scrollBottomPad = pinBookmarksBottom ? 12.0 : (bottomBarClearance + 24.0);

      return Stack(
        fit: StackFit.expand,
        children: [
          Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Expanded(
                child: ClipRect(
                  child: NotificationListener<ScrollNotification>(
                    onNotification: (n) {
                      if (n is ScrollStartNotification) {
                        DaybreakBackdrop.setScrolling(true);
                      } else if (n is ScrollEndNotification) {
                        DaybreakBackdrop.setScrolling(false);
                      }
                      return false;
                    },
                    child: GestureDetector(
                      behavior: HitTestBehavior.translucent,
                      onTap: _editMode ? () => _setEditMode(false) : null,
                      onLongPress: isPriv
                          ? null
                          : () {
                              if (_actionsSheetOpen) return;
                              _setEditMode(!_editMode);
                            },
                      child: SingleChildScrollView(
                        physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                        padding: EdgeInsets.fromLTRB(16, topPad, 16, scrollBottomPad),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    // ── Top Edit-Mode Bar (`Wallpaper` + `Done`) or Private Badge ──
                    if (!isPriv)
                      AurexPopOverlay(
                        visible: _editMode,
                        slideBegin: const Offset(0, -0.15),
                        scaleBegin: 0.94,
                        scaleAlignment: Alignment.topCenter,
                        child: Padding(
                          padding: const EdgeInsets.only(bottom: 8),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Row(
                                children: [
                                  GlassPillButton(
                                    text: ctrl.t('Wallpaper'),
                                    icon: AppleIcons.palette,
                                    padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                                    onTap: () {
                                      _setEditMode(false);
                                      _openWallpaperEditor();
                                    },
                                  ),
                                  const Spacer(),
                                  GlassPillButton(
                                    text: ctrl.t('Done'),
                                    accent: true,
                                    accentColor: accent,
                                    padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 8),
                                    onTap: () => _setEditMode(false),
                                  ),
                                ],
                              ),
                              const SizedBox(height: 5),
                              Padding(
                                padding: const EdgeInsets.only(left: 2),
                                child: Text(
                                  'Tap − to remove · tap a bookmark to edit',
                                  style: TextStyle(
                                    color: darkSurface ? const Color(0xB8E2E6F8) : p.textSecondary,
                                    fontSize: 11.5,
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                      )
                    else
                      _choreograph(
                        start: 0.0,
                        end: 0.64,
                        dy: 0.0,
                        reducedMotion: reducedMotion,
                        child: Padding(
                          padding: const EdgeInsets.only(top: 6, bottom: 4),
                          child: Center(
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 5),
                              decoration: BoxDecoration(
                                color: const Color(0xFFBF5AF2).withAlpha(48),
                                borderRadius: BorderRadius.circular(99),
                                border: Border.all(
                                  color: const Color(0xFFE0AFFF).withAlpha(95),
                                  width: 0.6,
                                ),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  AppleIcon(AppleIcons.incognito, size: 13, color: const Color(0xFFE0B8FF)),
                                  const SizedBox(width: 6),
                                  Text(
                                    ctrl.t('Private Browsing'),
                                    style: const TextStyle(color: Color(0xFFECD6FF), fontSize: 12, fontWeight: FontWeight.w600),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ),

                    SizedBox(height: _editMode ? 4 : 16),

                    // ── Daybreak Date & 4-Layer Liquid Glass Clock ──
                    if (ctrl.showHomeDate || ctrl.showHomeClock)
                      _choreograph(
                        start: 0.0,
                        end: 0.78,
                        dy: 10.0,
                        reducedMotion: reducedMotion,
                        child: GestureDetector(
                          onLongPress: isPriv ? null : () => _setEditMode(true),
                          child: RepaintBoundary(
                            child: ValueListenableBuilder<DateTime>(
                              valueListenable: _nowNotifier,
                              builder: (_, now, __) {
                                final clock = _DaybreakClockHeader(
                                  dateText: _formatDate(now),
                                  timeText: _formatClock(now, use24h),
                                  showDate: ctrl.showHomeDate,
                                  showClock: ctrl.showHomeClock,
                                  compact: ctrl.compactUi,
                                  darkSurface: darkSurface,
                                  palette: p,
                                );
                                if (!_editMode) return clock;
                                return AnimatedBuilder(
                                  animation: _jiggleCtrl,
                                  builder: (_, child) => Transform.rotate(
                                    angle: (_jiggleCtrl.value - 0.5) * 0.022,
                                    child: child,
                                  ),
                                  child: clock,
                                );
                              },
                            ),
                          ),
                        ),
                      ),

                    // ── Inline Bookmarks Grid (only when barTop or edit mode; otherwise pinned above bottom toolbar) ──
                    if (!pinBookmarksBottom && ctrl.showHomeSites && (_editMode || (!isPriv || favSource.isNotEmpty))) ...[
                      const SizedBox(height: 18),
                      if (_editMode)
                        Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            AurexSectionHeader(
                              title: isPriv ? ctrl.t('Private bookmarks') : ctrl.t('Bookmarks'),
                              compact: true,
                              accent: accent,
                            ),
                            const SizedBox(height: 10),
                            GlassSurface(
                              radius: kCardRadius,
                              variant: GlassVariant.grouped,
                              useBlur: false,
                              padding: const EdgeInsets.fromLTRB(10, 12, 10, 10),
                              child: Column(
                                children: [
                                  for (var rowIdx = 0; rowIdx < favPages.length; rowIdx++) ...[
                                    if (rowIdx > 0) const SizedBox(height: 10),
                                    Row(
                                      children: List.generate(4, (col) {
                                        final row = favPages[rowIdx];
                                        if (col >= row.length) return const Expanded(child: SizedBox.shrink());
                                        return Expanded(
                                          child: _buildBookmarkTile(
                                            bm: row[col],
                                            flatIdx: rowIdx * 4 + col,
                                            inSheet: false,
                                            darkSurface: darkSurface,
                                            p: p,
                                            accent: accent,
                                          ),
                                        );
                                      }),
                                    ),
                                  ],
                                ],
                              ),
                            ),
                          ],
                        )
                      else
                        _choreograph(
                          start: 0.14,
                          end: 0.89,
                          dy: 8.0,
                          reducedMotion: reducedMotion,
                          child: _buildOneHandBookmarksCard(
                            favPages: favPages,
                            floating: false,
                            darkSurface: darkSurface,
                            p: p,
                            accent: accent,
                          ),
                        ),
                    ],

                    // ── Private Empty Notice ──
                    if (isPriv && favSource.isEmpty) ...[
                      const SizedBox(height: 24),
                      GlassSurface(
                        radius: kHeroRadius,
                        variant: GlassVariant.liquid,
                        tint: const Color(0xFF1A1429).withAlpha(178),
                        useBlur: true,
                        padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 16),
                        child: const Text(
                          'Private tabs do not save browsing history, cookies, or site data.',
                          style: TextStyle(color: Color(0xDCE6E9F8), fontSize: 13.5, height: 1.45, fontWeight: FontWeight.w500),
                          textAlign: TextAlign.center,
                        ),
                      ),
                    ],

                    // ── Frequently Visited (Unified 4×2 Frosted Glass Card · Max 8 Sites · Long-Press Action Menu) ──
                    if (!isPriv && ctrl.showHomeFrequent && freqSites.isNotEmpty)
                      _choreograph(
                        start: 0.16,
                        end: 0.90,
                        dy: 6.0,
                        reducedMotion: reducedMotion,
                        child: Padding(
                          padding: const EdgeInsets.only(top: 18),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              AurexSectionHeader(
                                title: ctrl.t('Frequently visited'),
                                compact: true,
                                accent: accent,
                              ),
                              const SizedBox(height: 8),
                              GlassSurface(
                                radius: kHeroRadius,
                                variant: GlassVariant.liquid,
                                useBlur: true,
                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 12),
                                child: Column(
                                  children: [
                                    for (var r = 0; r < freqSites.length; r += 4) ...[
                                      if (r > 0) const SizedBox(height: 10),
                                      Row(
                                        children: List.generate(4, (c) {
                                          final idx = r + c;
                                          if (idx >= freqSites.length) return const Expanded(child: SizedBox.shrink());
                                          final f = freqSites[idx];
                                          final key = 'freq_${f.url}';
                                          final copied = _copiedKey == key;
                                          final label = f.title.isNotEmpty ? f.title : f.host;
                                          final tileColor = _tileColorForHost(f.host, idx);
                                          return Expanded(
                                            child: GlowPress(
                                              onTap: () {
                                                if (_editMode) {
                                                  _setEditMode(false);
                                                } else {
                                                  ctrl.loadInTab(tab, f.url);
                                                }
                                              },
                                              onLongPress: () => _showSiteActions(
                                                url: f.url,
                                                title: label,
                                                copyKey: key,
                                                canRemoveHistory: true,
                                              ),
                                              radius: 14,
                                              child: Column(
                                                mainAxisAlignment: MainAxisAlignment.center,
                                                children: [
                                                  copied
                                                      ? _CopiedFavBadge(color: tileColor, size: 46)
                                                      : FaviconAvatar(
                                                          url: f.url,
                                                          fallbackLetter: _firstGlyph(label, f.host),
                                                          fallbackColor: tileColor,
                                                          size: 46,
                                                        ),
                                                  const SizedBox(height: 5),
                                                  Padding(
                                                    padding: const EdgeInsets.symmetric(horizontal: 3),
                                                    child: Text(
                                                      copied ? 'Copied' : label,
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                      textAlign: TextAlign.center,
                                                      style: TextStyle(
                                                        color: copied ? accent : p.textSecondary,
                                                        fontSize: 11.5,
                                                        fontWeight: copied ? FontWeight.w600 : FontWeight.w500,
                                                      ),
                                                    ),
                                                  ),
                                                ],
                                              ),
                                            ),
                                          );
                                        }),
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),

                    // ── Recently Visited (Daybreak Grouped Cards · Swipe to Delete/Share · Long-Press Action Menu) ──
                    if (!isPriv && ctrl.showRecent && recentShown.isNotEmpty)
                      _choreograph(
                        start: 0.24,
                        end: 1.0,
                        dy: 4.0,
                        reducedMotion: reducedMotion,
                        child: Padding(
                          padding: const EdgeInsets.only(top: 18),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.stretch,
                            children: [
                              Padding(
                                padding: const EdgeInsets.only(left: 4, right: 2, bottom: 8),
                                child: Row(
                                  children: [
                                    Text(
                                      ctrl.t('History'),
                                      style: TextStyle(
                                        color: darkSurface ? const Color(0xF0F6F7FC) : p.textPrimary,
                                        fontSize: 15,
                                        fontWeight: FontWeight.w700,
                                        letterSpacing: -0.25,
                                      ),
                                    ),
                                    const Spacer(),
                                    if (!_editMode && recentAll.length > defaultRcLimit)
                                      AurexSectionActionPill(
                                        label: _rcShowAll ? 'Show less' : 'Show all',
                                        showChevron: !_rcShowAll,
                                        accent: accent,
                                        onTap: () => setState(() => _rcShowAll = !_rcShowAll),
                                      ),
                                  ],
                                ),
                              ),
                              for (var i = 0; i < recentShown.length; i++) ...[
                                if (i > 0) const SizedBox(height: 8),
                                Builder(
                                  builder: (_) {
                                    final h = recentShown[i];
                                    final host = hostOfUrl(h.url).replaceFirst('www.', '');
                                    final title = h.title.isNotEmpty ? h.title : host;
                                    final copyKey = 'rec_${h.url}';
                                    final isCopied = _copiedKey == copyKey;
                                    return SwipeActionRow(
                                      itemKey: ValueKey('sp_rec_${h.url}_$i'),
                                      enabled: !_editMode,
                                      cornerRadius: kCardRadius,
                                      shareColor: accent,
                                      canShare: h.url.startsWith('http'),
                                      onShare: () => NativeBridge.shareText(h.url),
                                      onDelete: () => ctrl.removeHistoryBulk({h.url}),
                                      child: GlowPress(
                                        radius: kCardRadius,
                                        onTap: () {
                                          if (_editMode) {
                                            _setEditMode(false);
                                          } else {
                                            ctrl.loadInTab(tab, h.url);
                                          }
                                        },
                                        onLongPress: _editMode
                                            ? null
                                            : () => _showSiteActions(
                                                  url: h.url,
                                                  title: title,
                                                  copyKey: copyKey,
                                                  canRemoveHistory: true,
                                                ),
                                        child: GlassSurface(
                                          radius: kCardRadius,
                                          variant: GlassVariant.grouped,
                                          useBlur: false,
                                          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 10),
                                          child: Row(
                                            children: [
                                              SiteBadge(host: host.isEmpty ? 'aurex' : host, size: 36, letter: title),
                                              const SizedBox(width: 11),
                                              Expanded(
                                                child: Column(
                                                  crossAxisAlignment: CrossAxisAlignment.start,
                                                  children: [
                                                    Text(
                                                      title,
                                                      style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w500),
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                    ),
                                                    const SizedBox(height: 1),
                                                    Text(
                                                      host,
                                                      style: TextStyle(color: p.textSecondary, fontSize: 12),
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                    ),
                                                  ],
                                                ),
                                              ),
                                              const SizedBox(width: 8),
                                              if (_editMode)
                                                _JiggleMinusBadge(
                                                  onTap: () {
                                                    AurexHaptics.tick();
                                                    ctrl.removeHistoryBulk({h.url});
                                                  },
                                                )
                                              else if (isCopied)
                                                Container(
                                                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                                                  decoration: BoxDecoration(
                                                    color: accent.withAlpha(p.dark ? 48 : 30),
                                                    borderRadius: BorderRadius.circular(99),
                                                  ),
                                                  child: Text(
                                                    'Copied',
                                                    style: TextStyle(color: accent, fontSize: 11, fontWeight: FontWeight.w700),
                                                  ),
                                                )
                                              else
                                                AppleIcon(AppleIcons.chevronRight, size: 13, color: p.textTertiary),
                                            ],
                                          ),
                                        ),
                                      ),
                                    );
                                  },
                                ),
                              ],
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
              ),
              // ── Pinned One-Handed Bookmarks Dock (real Column slot: History/Freq can NEVER overlap behind it) ──
              if (pinBookmarksBottom)
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
                  child: _choreograph(
                    start: 0.10,
                    end: 0.85,
                    dy: 12.0,
                    reducedMotion: reducedMotion,
                    child: _buildOneHandBookmarksCard(
                      favPages: favPages,
                      floating: true,
                      darkSurface: darkSurface,
                      p: p,
                      accent: accent,
                    ),
                  ),
                ),
              if (pinBookmarksBottom)
                AnimatedContainer(
                  duration: AurexMotion.fast,
                  curve: Curves.easeOutCubic,
                  height: bottomBarClearance,
                ),
            ],
          ),

          // ── Expanded One-Handed Bookmarks Glass Sheet (`Show all` -> Full 4-col Grid) ──
          Positioned.fill(
            child: AnimatedSwitcher(
              duration: reducedMotion ? Duration.zero : AurexMotion.sheet,
              reverseDuration: reducedMotion ? Duration.zero : AurexMotion.routeOut,
              switchInCurve: AurexMotion.easeSpring,
              switchOutCurve: AurexMotion.easeExit,
              transitionBuilder: (child, anim) => FadeTransition(
                opacity: anim,
                child: SlideTransition(
                  position: Tween<Offset>(begin: const Offset(0, 0.08), end: Offset.zero).animate(anim),
                  child: child,
                ),
              ),
              child: (_bmShowAll && !_editMode)
                  ? GestureDetector(
                      key: const ValueKey('bm_show_all_open'),
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        AurexHaptics.windowClose();
                        setState(() => _bmShowAll = false);
                      },
                      child: ColoredBox(
                        color: p.scrim(0.46),
                  child: Align(
                    alignment: Alignment.bottomCenter,
                    child: GestureDetector(
                      onTap: () {},
                      child: Padding(
                        padding: EdgeInsets.fromLTRB(14, 0, 14, bottomBarClearance),
                        child: LiquidWindowDrag(
                          dismissDir: LiquidDismissDir.down,
                          dismissThresholdDp: 48.0,
                          verticalScrollChild: favPages.length > 3,
                          controller: _bmDragCtrl,
                          onDismiss: () {
                            AurexHaptics.windowClose();
                            setState(() => _bmShowAll = false);
                          },
                          child: GlassSurface(
                            radius: kHeroRadius,
                            variant: GlassVariant.liquid,
                            useBlur: true,
                            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                GestureDetector(
                                  behavior: HitTestBehavior.opaque,
                                  onVerticalDragStart: (_) => _bmDragCtrl.start(),
                                  onVerticalDragUpdate: (d) => _bmDragCtrl.update(d.delta),
                                  onVerticalDragEnd: (d) {
                                    if ((d.primaryVelocity ?? 0) > 220) {
                                      _bmDragCtrl.cancel();
                                      AurexHaptics.windowClose();
                                      setState(() => _bmShowAll = false);
                                    } else {
                                      _bmDragCtrl.end();
                                    }
                                  },
                                  onVerticalDragCancel: () => _bmDragCtrl.cancel(),
                                  child: Column(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      const SheetHandle(),
                                      Row(
                                        children: [
                                          Text(
                                            isPriv ? ctrl.t('Private bookmarks') : ctrl.t('Bookmarks'),
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: 16,
                                              fontWeight: FontWeight.w700,
                                              letterSpacing: -0.25,
                                            ),
                                          ),
                                          const Spacer(),
                                          AurexSectionActionPill(
                                            label: 'Manage',
                                            showChevron: false,
                                            accent: p.textSecondary,
                                            onTap: () {
                                              setState(() => _bmShowAll = false);
                                              widget.onOpenBookmarks();
                                            },
                                          ),
                                          const SizedBox(width: 6),
                                          AurexSectionActionPill(
                                            label: ctrl.t('Done'),
                                            showChevron: false,
                                            accent: accent,
                                            onTap: () {
                                              AurexHaptics.windowClose();
                                              setState(() => _bmShowAll = false);
                                            },
                                          ),
                                        ],
                                      ),
                                    ],
                                  ),
                                ),
                                const SizedBox(height: 12),
                                ConstrainedBox(
                                  constraints: BoxConstraints(
                                    maxHeight: math.min(360.0, MediaQuery.sizeOf(context).height * 0.45),
                                  ),
                                  child: SingleChildScrollView(
                                    physics: favPages.length > 3
                                        ? const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics())
                                        : const NeverScrollableScrollPhysics(),
                                    child: Column(
                                      mainAxisSize: MainAxisSize.min,
                                      children: [
                                        for (var r = 0; r < favPages.length; r++) ...[
                                          if (r > 0) const SizedBox(height: 10),
                                          Row(
                                            children: List.generate(4, (col) {
                                              final row = favPages[r];
                                              if (col >= row.length) return const Expanded(child: SizedBox.shrink());
                                              return Expanded(
                                                child: _buildBookmarkTile(
                                                  bm: row[col],
                                                  flatIdx: r * 4 + col,
                                                  inSheet: true,
                                                  darkSurface: darkSurface,
                                                  p: p,
                                                  accent: accent,
                                                ),
                                              );
                                            }),
                                          ),
                                        ],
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
                  ),
                ),
              )
                  : const SizedBox.shrink(key: ValueKey('bm_show_all_closed')),
            ),
          ),
        ],
      );
    }

    if (needDarkWrap) {
      return lgw.GlassBackdropGroup(
        child: Theme(
          data: outerTheme.copyWith(brightness: Brightness.dark),
          child: Builder(builder: buildBody),
        ),
      );
    }
    return lgw.GlassBackdropGroup(child: buildBody(context));
  }
}

class _JiggleMinusBadge extends StatelessWidget {
  final VoidCallback onTap;
  const _JiggleMinusBadge({required this.onTap});

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap,
      child: Container(
        width: 21,
        height: 21,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          color: const Color(0xFFFF3B30),
          border: Border.all(color: Colors.white.withAlpha(200), width: 1.2),
          boxShadow: [
            BoxShadow(color: Colors.black.withAlpha(80), blurRadius: 6, offset: const Offset(0, 2)),
          ],
        ),
        alignment: Alignment.center,
        child: Container(
          width: 9,
          height: 2,
          decoration: BoxDecoration(
            color: Colors.white,
            borderRadius: BorderRadius.circular(2),
          ),
        ),
      ),
    );
  }
}

class _FolderMiniChip extends StatelessWidget {
  final String label;
  final bool selected;
  final Color accent;
  final VoidCallback onTap;
  const _FolderMiniChip({
    required this.label,
    required this.selected,
    required this.accent,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          color: selected ? accent : (p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10)),
          borderRadius: BorderRadius.circular(99),
        ),
        child: Text(
          label,
          style: TextStyle(
            color: selected ? Colors.white : p.textPrimary,
            fontSize: 12,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

/// Exact aurex old DaybreakClockHeader:
/// Date (`17.5sp` SemiBold) ABOVE 4-layer Liquid Glass ExtraBold clock (`90sp` / `76sp` compact).
class _DaybreakClockHeader extends StatelessWidget {
  final String dateText;
  final String timeText;
  final bool showDate;
  final bool showClock;
  final bool compact;
  final bool darkSurface;
  final AurexPalette palette;

  const _DaybreakClockHeader({
    required this.dateText,
    required this.timeText,
    this.showDate = true,
    this.showClock = true,
    required this.compact,
    required this.darkSurface,
    required this.palette,
  });

  @override
  Widget build(BuildContext context) {
    final fontSize = compact ? 76.0 : 90.0;
    final baseStyle = TextStyle(
      fontSize: fontSize,
      fontWeight: FontWeight.w800,
      letterSpacing: -2.2,
      height: 0.96,
      fontFeatures: const [FontFeature.tabularFigures()],
    );

    final fillGradient = darkSurface
        ? const LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            stops: [0.0, 0.56, 1.0],
            colors: [
              Color(0xF0FFFFFF),
              Color(0x99CEDBFF),
              Color(0x618CA0FF),
            ],
          )
        : const LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            stops: [0.0, 0.58, 1.0],
            colors: [
              Color(0xE8182240),
              Color(0xB82C3E7A),
              Color(0x884A63B8),
            ],
          );

    return Padding(
      padding: const EdgeInsets.only(top: 10, bottom: 6),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (showDate)
            Text(
              dateText,
              style: TextStyle(
                color: darkSurface ? const Color(0xE6EDF0FF) : palette.textSecondary,
                fontSize: 17.5,
                fontWeight: FontWeight.w600,
                letterSpacing: -0.25,
                shadows: darkSurface
                    ? const [Shadow(color: Color(0x400A1026), blurRadius: 10, offset: Offset(0, 2))]
                    : null,
              ),
              maxLines: 1,
            ),
          if (showClock)
            Transform.translate(
              offset: Offset(0, showDate ? -6 : 0),
              child: Stack(
              alignment: Alignment.center,
              children: [
                Text(
                  timeText,
                  style: baseStyle.copyWith(
                    color: Colors.transparent,
                    shadows: [
                      Shadow(
                        color: darkSurface ? const Color(0x5A08102C) : const Color(0x281B2C66),
                        blurRadius: 24,
                        offset: const Offset(0, 8),
                      ),
                    ],
                  ),
                ),
                Transform.translate(
                  offset: const Offset(1.2, 1.6),
                  child: Text(
                    timeText,
                    style: baseStyle.copyWith(
                      color: darkSurface ? const Color(0x8A1C2A6E) : const Color(0x3D5E72B8),
                    ),
                  ),
                ),
                RepaintBoundary(
                  child: ShaderMask(
                    blendMode: BlendMode.srcIn,
                    shaderCallback: (bounds) => fillGradient.createShader(bounds),
                    child: Text(
                      timeText,
                      style: baseStyle.copyWith(color: Colors.white),
                    ),
                  ),
                ),
                Text(
                  timeText,
                  style: baseStyle.copyWith(
                    foreground: Paint()
                      ..style = PaintingStyle.stroke
                      ..strokeWidth = 1.4
                      ..color = Colors.white.withValues(alpha: darkSurface ? 0.36 : 0.62),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _CopiedFavBadge extends StatelessWidget {
  final Color color;
  final double size;
  const _CopiedFavBadge({required this.color, this.size = 50});

  @override
  Widget build(BuildContext context) {
    final lit = Color.lerp(color, Colors.white, 0.25)!;
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(size * 0.28),
        gradient: LinearGradient(
          begin: const Alignment(-0.35, -1.0),
          end: const Alignment(0.35, 1.0),
          colors: [lit, color],
        ),
        border: Border.all(color: Colors.white.withAlpha(130), width: 0.6),
        boxShadow: [
          BoxShadow(
            color: color.withAlpha(105),
            blurRadius: 12,
            spreadRadius: -4,
            offset: const Offset(0, 6),
          ),
        ],
      ),
      alignment: Alignment.center,
      child: AppleIcon(AppleIcons.check, size: 20, color: Colors.white),
    );
  }
}
