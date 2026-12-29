import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import 'link_peek_sheet.dart';

/// Clean, unified Apple Liquid Glass long-press context menu for links & images.
/// Organized into just 2 cohesive surfaces:
///  1. Compact Preview Header (thumbnail/icon + sanitized title & clean URL)
///  2. Unified Action Card (4-tile quick dock + optional inline Link|Image pill + crisp grouped rows)
class LinkContextMenuSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final LinkContextData data;

  const LinkContextMenuSheet({
    super.key,
    required this.ctrl,
    required this.tab,
    required this.data,
  });

  @override
  State<LinkContextMenuSheet> createState() => _LinkContextMenuSheetState();
}

class _LinkContextMenuSheetState extends State<LinkContextMenuSheet> {
  static final _leadingDurationRe = RegExp(r'^\s*\d{1,2}:\d{2}(?::\d{2})?\s*');
  static final _durationOnlyRe = RegExp(r'^\d{1,2}:\d{2}(?::\d{2})?$');
  static final _multiSpaceRe = RegExp(r'[ \t]{2,}');
  static final _newlineRe = RegExp(r'[\r\n]+');

  List<Map<String, dynamic>> _extMenus = const [];
  int _segment = 0; // 0 = Link, 1 = Image (used only when both link & image exist)

  BrowserController get ctrl => widget.ctrl;
  BrowserTab get tab => widget.tab;
  LinkContextData get data => widget.data;

  @override
  void initState() {
    super.initState();
    _loadExtMenus();
  }

  Future<void> _loadExtMenus() async {
    final ctx = data.url.isNotEmpty ? 'link' : (data.imageUrl.isNotEmpty ? 'image' : 'page');
    final items = await NativeBridge.extListContextMenus(context: ctx);
    if (mounted && items.isNotEmpty) {
      setState(() => _extMenus = items);
    }
  }

  String _cleanTitle(String rawTitle, String host, bool isData) {
    var t = rawTitle.trim();
    if (t.isNotEmpty) {
      // Normalize multiline anchor text into clean separator, strip glued leading video duration (e.g. "14:43Listen...")
      t = t.replaceAll(_newlineRe, ' · ');
      t = t.replaceFirst(_leadingDurationRe, '').trim();
      t = t.replaceAll(_multiSpaceRe, ' ').trim();
      if (t.startsWith('·')) t = t.substring(1).trim();
    }
    if (t.isNotEmpty && !_durationOnlyRe.hasMatch(t)) return t;
    if (isData) return 'Embedded Image';
    if (host.isNotEmpty) return host;
    return 'Link';
  }

  String _cleanSubtitle(String url, bool isData) {
    if (isData) return 'Embedded image data';
    return url.replaceFirst(RegExp(r'^https?://(www\.)?'), '');
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final hasLink = data.url.isNotEmpty;
    final isWebLink = data.url.startsWith('http://') || data.url.startsWith('https://');
    final hasImage = data.imageUrl.isNotEmpty;
    final isWebImage = data.imageUrl.startsWith('http://') || data.imageUrl.startsWith('https://');
    final hasBoth = hasLink && hasImage;
    final showImageSection = hasImage && (!hasLink || _segment == 1);

    final previewUrl = showImageSection ? data.imageUrl : (hasLink ? data.url : data.imageUrl);
    final isDataPreview = previewUrl.startsWith('data:');
    final host = hostOfUrl(previewUrl).replaceFirst('www.', '');
    final headerTitle = _cleanTitle(data.title, host, isDataPreview);
    final headerSub = _cleanSubtitle(previewUrl, isDataPreview);

    void dismiss() => Navigator.pop(context);

    final quickActions = <_QuickAction>[
      if (hasLink) ...[
        if (isWebLink)
          _QuickAction(
            icon: AppleIcons.add,
            label: 'New Tab',
            tint: accent,
            onTap: () {
              dismiss();
              ctrl.openNewTab(url: data.url, incognito: tab.incognito, select: true, openerId: tab.id, openerHost: hostOfUrl(tab.url));
            },
          ),
        if (isWebLink)
          _QuickAction(
            icon: AppleIcons.visibility,
            label: 'Peek',
            tint: p.textPrimary,
            onTap: () {
              dismiss();
              showLinkPeekSheet(
                context: context,
                ctrl: ctrl,
                tab: tab,
                url: data.url,
                title: headerTitle,
              );
            },
          ),
        _QuickAction(
          icon: AppleIcons.copy,
          label: 'Copy',
          tint: p.textPrimary,
          onTap: () {
            dismiss();
            Clipboard.setData(ClipboardData(text: data.url));
            ctrl.notify(ctrl.t('Link copied'));
          },
        ),
        _QuickAction(
          icon: AppleIcons.share,
          label: 'Share',
          tint: p.textPrimary,
          onTap: () {
            dismiss();
            NativeBridge.shareText(data.url);
          },
        ),
      ] else if (hasImage) ...[
        _QuickAction(
          icon: AppleIcons.copy,
          label: 'Copy',
          tint: accent,
          onTap: () async {
            dismiss();
            ctrl.notify('Copying image…');
            final ok = await NativeBridge.copyImageToClipboard(
              url: data.imageUrl,
              referer: tab.url,
              incognito: tab.incognito,
            );
            ctrl.notify(ok ? 'Image copied to clipboard' : 'Could not copy image');
          },
        ),
        if (isWebImage) ...[
          _QuickAction(
            icon: AppleIcons.download,
            label: 'Save',
            tint: p.textPrimary,
            onTap: () {
              dismiss();
              ctrl.downloads.startDownload(url: data.imageUrl, mime: 'image/jpeg', referer: tab.url);
              ctrl.notify('Downloading image…');
            },
          ),
          _QuickAction(
            icon: AppleIcons.openInBrowser,
            label: 'Open',
            tint: p.textPrimary,
            onTap: () {
              dismiss();
              ctrl.openNewTab(url: data.imageUrl, incognito: tab.incognito, select: true, openerId: tab.id, openerHost: hostOfUrl(tab.url));
            },
          ),
          _QuickAction(
            icon: AppleIcons.palette,
            label: 'Wallpaper',
            tint: p.textPrimary,
            onTap: () {
              dismiss();
              ctrl.applyWallpaperFromUrl(data.imageUrl);
            },
          ),
        ],
      ],
    ];

    final linkRows = <_MenuAction>[
      if (hasLink && isWebLink) ...[
        _MenuAction(
          icon: AppleIcons.tabs,
          label: 'Open in background',
          onTap: () {
            dismiss();
            ctrl.openBackgroundTab(data.url, incognito: tab.incognito, openerId: tab.id, openerHost: hostOfUrl(tab.url));
          },
        ),
        _MenuAction(
          icon: AppleIcons.incognito,
          label: 'Open in private tab',
          onTap: () {
            dismiss();
            ctrl.openPrivateTabGuarded(url: data.url);
          },
        ),
        _MenuAction(
          icon: AppleIcons.splitScreen,
          label: 'Open in split screen',
          onTap: () {
            dismiss();
            final sec = ctrl.openNewTab(url: data.url, incognito: tab.incognito, select: false);
            if (ctrl.splitActive) ctrl.closeSplitScreen();
            ctrl.openSplitScreen(secondary: sec);
          },
        ),
        _MenuAction(
          icon: AppleIcons.download,
          label: 'Download link',
          onTap: () {
            dismiss();
            ctrl.downloads.startDownload(url: data.url, title: headerTitle, referer: tab.url);
            ctrl.notify(ctrl.t('Download started'));
          },
        ),
      ],
    ];

    final imageRows = <_MenuAction>[
      if (hasImage) ...[
        if (hasBoth)
          _MenuAction(
            icon: AppleIcons.copy,
            label: 'Copy image',
            onTap: () async {
              dismiss();
              ctrl.notify('Copying image…');
              final ok = await NativeBridge.copyImageToClipboard(
                url: data.imageUrl,
                referer: tab.url,
                incognito: tab.incognito,
              );
              ctrl.notify(ok ? 'Image copied to clipboard' : 'Could not copy image');
            },
          ),
        if (isWebImage) ...[
          if (hasBoth)
            _MenuAction(
              icon: AppleIcons.openInBrowser,
              label: 'Open image in new tab',
              onTap: () {
                dismiss();
                ctrl.openNewTab(url: data.imageUrl, incognito: tab.incognito, select: true, openerId: tab.id, openerHost: hostOfUrl(tab.url));
              },
            ),
          _MenuAction(
            icon: AppleIcons.link,
            label: 'Copy image link',
            onTap: () {
              dismiss();
              Clipboard.setData(ClipboardData(text: data.imageUrl));
              ctrl.notify('Image link copied');
            },
          ),
          if (hasBoth)
            _MenuAction(
              icon: AppleIcons.download,
              label: 'Download image',
              onTap: () {
                dismiss();
                ctrl.downloads.startDownload(url: data.imageUrl, mime: 'image/jpeg', referer: tab.url);
                ctrl.notify('Downloading image…');
              },
            ),
          if (hasBoth)
            _MenuAction(
              icon: AppleIcons.palette,
              label: 'Set as Start Page wallpaper',
              onTap: () {
                dismiss();
                ctrl.applyWallpaperFromUrl(data.imageUrl);
              },
            ),
        ],
      ],
    ];

    final extRows = <_MenuAction>[
      for (final m in _extMenus)
        _MenuAction(
          icon: AppleIcons.extension,
          label: (m['title'] ?? 'Extension Action').toString(),
          tint: accent,
          onTap: () {
            dismiss();
            final extId = (m['extId'] ?? '').toString();
            final menuId = (m['id'] ?? '').toString();
            if (extId.isNotEmpty && menuId.isNotEmpty) {
              NativeBridge.extTriggerContextMenu(
                extId: extId,
                menuId: menuId,
                linkUrl: data.url,
                srcUrl: data.imageUrl,
                pageUrl: tab.url,
              );
            }
          },
        ),
    ];

    final activeRows = showImageSection ? imageRows : linkRows;
    final hasCardBody = quickActions.isNotEmpty || hasBoth || activeRows.isNotEmpty || extRows.isNotEmpty;

    return Center(
      child: Material(
        type: MaterialType.transparency,
        child: SafeArea(
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 344),
              child: LiquidWindowDrag(
                dismissDir: LiquidDismissDir.down,
                dismissThresholdDp: 68,
                verticalScrollChild: true,
                onDismiss: dismiss,
                child: RepaintBoundary(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        // 1. Compact Preview Header Card
                        GlassSurface(
                          radius: 22,
                          variant: GlassVariant.liquid,
                          child: Padding(
                            padding: const EdgeInsets.fromLTRB(12, 12, 14, 12),
                            child: Row(
                              children: [
                                _PreviewThumb(
                                  imageUrl: isWebImage ? data.imageUrl : '',
                                  isHttps: previewUrl.startsWith('https://'),
                                  isImageOnly: hasImage && !hasLink,
                                  accent: accent,
                                  p: p,
                                ),
                                const SizedBox(width: 12),
                                Expanded(
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      Text(
                                        headerTitle,
                                        style: TextStyle(
                                          color: p.textPrimary,
                                          fontSize: 15,
                                          fontWeight: FontWeight.w600,
                                          letterSpacing: -0.2,
                                          height: 1.2,
                                        ),
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                      const SizedBox(height: 3),
                                      Text(
                                        headerSub,
                                        style: TextStyle(
                                          color: p.textSecondary,
                                          fontSize: 12,
                                          fontWeight: FontWeight.w400,
                                        ),
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                      ),
                                    ],
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),

                        // 2. Single Unified Action Card (Quick Dock + Inline Link|Image Switcher + Action Rows)
                        if (hasCardBody) ...[
                          const SizedBox(height: 10),
                          Flexible(
                            child: GlassSurface(
                              radius: 22,
                              variant: GlassVariant.liquid,
                              child: SingleChildScrollView(
                                physics: const AurexBouncingScrollPhysics(),
                                child: Column(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    if (quickActions.isNotEmpty) ...[
                                      Padding(
                                        padding: const EdgeInsets.fromLTRB(8, 10, 8, 9),
                                        child: Row(
                                          children: [
                                            for (final act in quickActions)
                                              Expanded(child: _QuickActionTile(action: act, p: p)),
                                          ],
                                        ),
                                      ),
                                      if (hasBoth || activeRows.isNotEmpty || extRows.isNotEmpty)
                                        const GlassDivider(indent: 14),
                                    ],
                                    if (hasBoth) ...[
                                      Padding(
                                        padding: const EdgeInsets.fromLTRB(12, 10, 12, 6),
                                        child: Container(
                                          padding: const EdgeInsets.all(3),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(13),
                                            color: p.dark
                                                ? Colors.white.withAlpha(14)
                                                : Colors.black.withAlpha(10),
                                          ),
                                          child: Row(
                                            children: [
                                              Expanded(
                                                child: _SegmentPill(
                                                  icon: AppleIcons.link,
                                                  label: 'Link',
                                                  selected: _segment == 0,
                                                  accent: accent,
                                                  p: p,
                                                  onTap: () {
                                                    if (_segment == 0) return;
                                                    AurexHaptics.tick();
                                                    setState(() => _segment = 0);
                                                  },
                                                ),
                                              ),
                                              const SizedBox(width: 3),
                                              Expanded(
                                                child: _SegmentPill(
                                                  icon: AppleIcons.image,
                                                  label: 'Image',
                                                  selected: _segment == 1,
                                                  accent: accent,
                                                  p: p,
                                                  onTap: () {
                                                    if (_segment == 1) return;
                                                    AurexHaptics.tick();
                                                    setState(() => _segment = 1);
                                                  },
                                                ),
                                              ),
                                            ],
                                          ),
                                        ),
                                      ),
                                    ],
                                    // Lock row section height when both Link & Image tabs exist so
                                    // switching tabs never shifts the centered dialog or pill vertically.
                                    ConstrainedBox(
                                      constraints: BoxConstraints(
                                        minHeight: hasBoth
                                            ? ((linkRows.length > imageRows.length
                                                    ? linkRows.length
                                                    : imageRows.length) *
                                                46.5)
                                            : 0.0,
                                      ),
                                      child: AnimatedSwitcher(
                                        duration: const Duration(milliseconds: 130),
                                        switchInCurve: Curves.easeOutCubic,
                                        switchOutCurve: Curves.easeInCubic,
                                        layoutBuilder: (currentChild, previousChildren) => Stack(
                                          alignment: Alignment.topCenter,
                                          children: [
                                            ...previousChildren,
                                            if (currentChild != null) currentChild,
                                          ],
                                        ),
                                        child: Column(
                                          key: ValueKey<int>(_segment),
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            for (var i = 0; i < activeRows.length; i++) ...[
                                              _ContextMenuRow(action: activeRows[i], p: p),
                                              if (i < activeRows.length - 1 || extRows.isNotEmpty)
                                                const GlassDivider(indent: 46),
                                            ],
                                            for (var i = 0; i < extRows.length; i++) ...[
                                              _ContextMenuRow(action: extRows[i], p: p),
                                              if (i < extRows.length - 1) const GlassDivider(indent: 46),
                                            ],
                                          ],
                                        ),
                                      ),
                                    ),
                                    const SizedBox(height: 4),
                                  ],
                                ),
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
        ),
      ),
    );
  }
}

class _PreviewThumb extends StatelessWidget {
  final String imageUrl;
  final bool isHttps;
  final bool isImageOnly;
  final Color accent;
  final AurexPalette p;

  const _PreviewThumb({
    required this.imageUrl,
    required this.isHttps,
    required this.isImageOnly,
    required this.accent,
    required this.p,
  });

  Widget _fallback() => Container(
        width: 44,
        height: 44,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(13),
          color: accent.withAlpha(p.dark ? 42 : 28),
        ),
        alignment: Alignment.center,
        child: AppleIcon(
          isImageOnly ? AppleIcons.image : (isHttps ? AppleIcons.lock : AppleIcons.link),
          size: 19,
          color: accent,
        ),
      );

  @override
  Widget build(BuildContext context) {
    if (imageUrl.isEmpty) return _fallback();
    return ClipRRect(
      borderRadius: BorderRadius.circular(13),
      child: Image.network(
        imageUrl,
        width: 44,
        height: 44,
        fit: BoxFit.cover,
        cacheWidth: 144,
        errorBuilder: (_, __, ___) => _fallback(),
      ),
    );
  }
}

class _QuickAction {
  final AppleIconData icon;
  final String label;
  final Color tint;
  final VoidCallback onTap;

  const _QuickAction({
    required this.icon,
    required this.label,
    required this.tint,
    required this.onTap,
  });
}

class _QuickActionTile extends StatelessWidget {
  final _QuickAction action;
  final AurexPalette p;

  const _QuickActionTile({required this.action, required this.p});

  @override
  Widget build(BuildContext context) {
    return GlowPress(
      onTap: action.onTap,
      radius: 14,
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 5, horizontal: 4),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Container(
              width: 38,
              height: 38,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: p.dark ? Colors.white.withAlpha(20) : Colors.black.withAlpha(12),
              ),
              alignment: Alignment.center,
              child: AppleIcon(action.icon, size: 17.5, color: action.tint),
            ),
            const SizedBox(height: 5),
            Text(
              action.label,
              style: TextStyle(
                color: p.textPrimary,
                fontSize: 11.5,
                fontWeight: FontWeight.w500,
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

class _SegmentPill extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final bool selected;
  final Color accent;
  final AurexPalette p;
  final VoidCallback onTap;

  const _SegmentPill({
    required this.icon,
    required this.label,
    required this.selected,
    required this.accent,
    required this.p,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return GlowPress(
      onTap: onTap,
      radius: 10,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 160),
        curve: AurexMotion.easeSpring,
        height: 32,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(10),
          color: selected
              ? (p.dark ? Colors.white.withAlpha(28) : Colors.white.withAlpha(215))
              : Colors.transparent,
        ),
        alignment: Alignment.center,
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            AppleIcon(
              icon,
              size: 13.5,
              color: selected ? accent : p.textSecondary,
            ),
            const SizedBox(width: 6),
            Text(
              label,
              style: TextStyle(
                color: selected ? p.textPrimary : p.textSecondary,
                fontSize: 13,
                fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _MenuAction {
  final AppleIconData icon;
  final String label;
  final Color? tint;
  final VoidCallback onTap;

  const _MenuAction({
    required this.icon,
    required this.label,
    this.tint,
    required this.onTap,
  });
}

class _ContextMenuRow extends StatelessWidget {
  final _MenuAction action;
  final AurexPalette p;

  const _ContextMenuRow({required this.action, required this.p});

  @override
  Widget build(BuildContext context) {
    final fg = action.tint ?? p.textPrimary;
    return GlowPress(
      onTap: action.onTap,
      radius: 0,
      child: SizedBox(
        height: 46,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 15),
          child: Row(
            children: [
              AppleIcon(action.icon, size: 17.5, color: action.tint ?? p.textSecondary),
              const SizedBox(width: 13),
              Expanded(
                child: Text(
                  action.label,
                  style: TextStyle(
                    color: fg,
                    fontSize: 14.5,
                    fontWeight: FontWeight.w500,
                    letterSpacing: -0.1,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
