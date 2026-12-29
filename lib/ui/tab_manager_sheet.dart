import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollDirection;
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import '../theme/drag_select.dart';
import '../theme/favicon_avatar.dart';
import '../theme/swipe_action_row.dart';
import 'aurex_toolbar.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
const Color _kCurrentTabColor = Color(0xFFFF9F0A);
const Color _kSplitTabColor = Color(0xFF30D158);
const Color _kPrivatePurple = Color(0xFFBF5AF2);

Color _siteBrandColor(String host, Color fallback) {
  final h = host.toLowerCase();
  if (h.contains('youtube')) return const Color(0xFFFF3B30);
  if (h.contains('wikipedia')) return const Color(0xFF636366);
  if (h.contains('github')) return const Color(0xFF2C2C2E);
  if (h.contains('reddit')) return const Color(0xFFFF6A1A);
  if (h.contains('google')) return const Color(0xFF0A84FF);
  if (h.contains('instagram')) return const Color(0xFFFF375F);
  if (h.contains('x.com') || h.contains('twitter')) return const Color(0xFF1C1C1E);
  if (h.isEmpty) return fallback;
  const palette = [
    Color(0xFF0A84FF),
    Color(0xFF7D5CFF),
    Color(0xFF12A38F),
    Color(0xFFFF6A1A),
    Color(0xFFFF375F),
    Color(0xFF30B050),
  ];
  var sum = 0;
  for (var i = 0; i < h.length; i++) {
    sum += h.codeUnitAt(i);
  }
  return palette[sum.abs() % palette.length];
}

final RegExp _kTmAlnumRe = RegExp(r'[A-Za-z0-9]');

String _firstMonogram(String title, String host) {
  for (final s in [title.trim(), host.trim()]) {
    for (var i = 0; i < s.length; i++) {
      final ch = s[i];
      if (_kTmAlnumRe.hasMatch(ch)) return ch.toUpperCase();
    }
  }
  return 'A';
}


AppleIconData tabGroupIcon(String key) {
  switch (key) {
    case 'work':
      return AppleIcons.tabs;
    case 'star':
      return AppleIcons.star;
    case 'video':
      return AppleIcons.movie;
    case 'code':
      return AppleIcons.code;
    case 'book':
      return AppleIcons.book;
    case 'news':
      return AppleIcons.article;
    case 'search':
      return AppleIcons.search;
    default:
      return AppleIcons.folderZip;
  }
}


/// Shared Tab Rename dialog (1:1 parity with Aurex-browser-old TabRenameDialog).
Future<void> showTabRenameDialog(
  BuildContext context,
  BrowserController ctrl,
  BrowserTab tab, {
  VoidCallback? onSaved,
}) async {
  final p = AurexPalette.of(context);
  final accent = tab.incognito ? _kPrivatePurple : ctrl.accentColor;
  final nameCtrl = TextEditingController(
    text: tab.customTitle.trim().isNotEmpty
        ? tab.customTitle
        : (tab.isHome ? '' : tab.title),
  );
  AurexHaptics.windowOpen();
  await showAurexDialog<void>(
    context: context,
    builder: (ctx) => Center(
      child: Material(
        type: MaterialType.transparency,
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 350),
            child: GlassSurface(
              radius: kCardRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.all(16),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      SiteBadge(
                        host: tab.isHome ? 'Aurex' : hostOfUrl(tab.url),
                        size: 28,
                        letter: tab.displayTitle,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          'Rename tab',
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 17,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  Container(
                    decoration: BoxDecoration(
                      color: p.textPrimary.withValues(alpha: 0.07),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                    child: TextField(
                      controller: nameCtrl,
                      autofocus: true,
                      maxLength: 80,
                      style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                      cursorColor: accent,
                      decoration: InputDecoration(
                        hintText: 'Custom tab name',
                        hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                        border: InputBorder.none,
                        counterText: '',
                      ),
                      onSubmitted: (v) {
                        ctrl.renameTab(tab, v.trim());
                        Navigator.pop(ctx);
                        onSaved?.call();
                      },
                    ),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      if (tab.customTitle.trim().isNotEmpty)
                        GlassPillButton(
                          text: 'Reset',
                          onTap: () {
                            ctrl.renameTab(tab, '');
                            Navigator.pop(ctx);
                            onSaved?.call();
                          },
                        ),
                      const Spacer(),
                      GlassPillButton(
                        text: ctrl.t('Cancel'),
                        onTap: () => Navigator.pop(ctx),
                      ),
                      const SizedBox(width: 8),
                      GlassPillButton(
                        text: ctrl.t('Save'),
                        accent: true,
                        accentColor: accent,
                        onTap: () {
                          ctrl.renameTab(tab, nameCtrl.text.trim());
                          Navigator.pop(ctx);
                          onSaved?.call();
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
  nameCtrl.dispose();
}

/// Shared Create / Edit Tab Group dialog (1:1 parity with TabGroupEditorDialog).
Future<TabGroup?> showTabGroupEditorDialog(
  BuildContext context,
  BrowserController ctrl, {
  TabGroup? existing,
  Set<int>? assignTabIds,
  VoidCallback? onChanged,
}) async {
  final p = AurexPalette.of(context);
  final nameCtrl = TextEditingController(text: existing?.name ?? '');
  var pickedColor = existing?.colorValue ?? kTabGroupColors[ctrl.tabGroups.length % kTabGroupColors.length];
  var pickedIcon = existing?.icon ?? 'folder';
  TabGroup? resultGroup;

  AurexHaptics.windowOpen();
  await showAurexDialog<void>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setDlg) => Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 350),
              child: GlassSurface(
                radius: kCardRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(16),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      existing == null ? 'New tab group' : 'Edit group',
                      style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w600),
                    ),
                    const SizedBox(height: 12),
                    Container(
                      decoration: BoxDecoration(
                        color: p.textPrimary.withValues(alpha: 0.07),
                        borderRadius: BorderRadius.circular(14),
                      ),
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: nameCtrl,
                        autofocus: true,
                        maxLength: 24,
                        style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500),
                        cursorColor: Color(pickedColor),
                        decoration: InputDecoration(
                          hintText: 'Group name',
                          hintStyle: TextStyle(color: p.textTertiary, fontSize: 15),
                          border: InputBorder.none,
                          counterText: '',
                        ),
                      ),
                    ),
                    const SizedBox(height: 12),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        for (final c in kTabGroupColors)
                          GestureDetector(
                            onTap: () {
                              AurexHaptics.tick();
                              setDlg(() => pickedColor = c);
                            },
                            child: Container(
                              width: 30,
                              height: 30,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: Color(c),
                                border: pickedColor == c ? Border.all(color: Colors.white, width: 2.5) : null,
                              ),
                              alignment: Alignment.center,
                              child: pickedColor == c
                                  ? const AppleIcon(AppleIcons.check, size: 14, color: Colors.white)
                                  : null,
                            ),
                          ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        for (final ic in kTabGroupIcons)
                          GestureDetector(
                            onTap: () {
                              AurexHaptics.tick();
                              setDlg(() => pickedIcon = ic);
                            },
                            child: Container(
                              width: 34,
                              height: 34,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(10),
                                color: pickedIcon == ic
                                    ? Color(pickedColor).withValues(alpha: 0.24)
                                    : p.textPrimary.withValues(alpha: 0.06),
                                border: pickedIcon == ic
                                    ? Border.all(color: Color(pickedColor), width: 1.5)
                                    : null,
                              ),
                              alignment: Alignment.center,
                              child: AppleIcon(
                                tabGroupIcon(ic),
                                size: 16,
                                color: pickedIcon == ic ? Color(pickedColor) : p.textSecondary,
                              ),
                            ),
                          ),
                      ],
                    ),
                    const SizedBox(height: 14),
                    Row(
                      children: [
                        if (existing != null)
                          GlassPillButton(
                            text: ctrl.t('Delete'),
                            accent: true,
                            accentColor: p.bad,
                            onTap: () {
                              ctrl.deleteTabGroup(existing.id);
                              Navigator.pop(ctx);
                              onChanged?.call();
                            },
                          ),
                        const Spacer(),
                        GlassPillButton(
                          text: ctrl.t('Cancel'),
                          onTap: () => Navigator.pop(ctx),
                        ),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: ctrl.t('Save'),
                          accent: true,
                          accentColor: Color(pickedColor),
                          onTap: () {
                            final nm = nameCtrl.text.trim();
                            final finalName = nm.isEmpty ? 'Group' : nm;
                            if (existing != null) {
                              existing.name = finalName;
                              existing.colorValue = pickedColor;
                              existing.icon = pickedIcon;
                              ctrl.tabsRevision.value++;
                              unawaited(ctrl.saveTabs());
                              resultGroup = existing;
                            } else {
                              final created = ctrl.createTabGroup(finalName, pickedColor, icon: pickedIcon);
                              if (assignTabIds != null && assignTabIds.isNotEmpty) {
                                ctrl.bulkAssignGroup(assignTabIds, created.id);
                              }
                              resultGroup = created;
                            }
                            Navigator.pop(ctx);
                            onChanged?.call();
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
  nameCtrl.dispose();
  return resultGroup;
}

/// Shared Bulk Group picker (1:1 parity with BulkGroupDialog).
Future<void> showTabBulkGroupSheet(
  BuildContext context,
  BrowserController ctrl,
  Set<int> tabIds, {
  VoidCallback? onDone,
}) async {
  final p = AurexPalette.of(context);
  final anyGrouped = ctrl.tabs.any((t) => tabIds.contains(t.id) && t.groupId != null);
  AurexHaptics.windowOpen();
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
              AurexSectionHeader(
                title: 'Move ${tabIds.length} tab${tabIds.length == 1 ? "" : "s"} to group',
                compact: true,
                accent: ctrl.accentColor,
                actionLabel: '+ New',
                actionChevron: false,
                onAction: () async {
                  Navigator.pop(ctx);
                  final created = await showTabGroupEditorDialog(
                    context,
                    ctrl,
                    assignTabIds: tabIds,
                  );
                  if (created != null) onDone?.call();
                },
              ),
              const SizedBox(height: 10),
              SettingsGroup(
                nested: true,
                children: [
                  if (anyGrouped)
                    SettingsRow(
                      icon: AppleIcons.close,
                      iconColor: p.textSecondary,
                      title: 'Remove from group',
                      onTap: () {
                        ctrl.bulkAssignGroup(tabIds, null);
                        Navigator.pop(ctx);
                        onDone?.call();
                      },
                    ),
                  ...ctrl.tabGroups.map((g) => SettingsRow(
                        icon: tabGroupIcon(g.icon),
                        iconColor: Color(g.colorValue),
                        title: g.name,
                        onTap: () {
                          ctrl.bulkAssignGroup(tabIds, g.id);
                          Navigator.pop(ctx);
                          onDone?.call();
                        },
                      )),
                  if (ctrl.tabGroups.isEmpty)
                    SettingsRow(
                      icon: AppleIcons.add,
                      iconColor: ctrl.accentColor,
                      title: 'New tab group',
                      onTap: () async {
                        Navigator.pop(ctx);
                        final created = await showTabGroupEditorDialog(
                          context,
                          ctrl,
                          assignTabIds: tabIds,
                        );
                        if (created != null) onDone?.call();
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

/// Shared Recently Closed tabs sheet (1:1 parity with RecentlyClosedDialog).
Future<void> showTabRecentlyClosedSheet(
  BuildContext context,
  BrowserController ctrl, {
  VoidCallback? onRestored,
}) async {
  final p = AurexPalette.of(context);
  AurexHaptics.windowOpen();
  await showAurexModalSheet<void>(
    context: context,
    builder: (ctx) => SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
        child: GlassSurface(
          radius: kSheetRadius,
          variant: GlassVariant.liquid,
          padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxHeight: 380),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const SheetHandle(),
                AurexSectionHeader(
                  title: ctrl.t('Recently closed'),
                  compact: true,
                  accent: p.badText,
                  actionLabel: ctrl.recentlyClosed.isNotEmpty ? ctrl.t('Clear') : null,
                  actionChevron: false,
                  onAction: ctrl.recentlyClosed.isEmpty
                      ? null
                      : () {
                          ctrl.clearRecentlyClosed();
                          Navigator.pop(ctx);
                        },
                ),
                const SizedBox(height: 8),
                if (ctrl.recentlyClosed.isEmpty)
                  Padding(
                    padding: const EdgeInsets.symmetric(vertical: 20),
                    child: Text(
                      'No recently closed tabs',
                      style: TextStyle(color: p.textSecondary, fontSize: 13.5),
                    ),
                  )
                else
                  Flexible(
                    child: GlassSurface(
                      radius: kNestedRadius,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      child: ListView.separated(
                        shrinkWrap: true,
                        physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                        itemCount: ctrl.recentlyClosed.length,
                        separatorBuilder: (_, __) => const GlassDivider(indent: 52),
                        itemBuilder: (_, idx) {
                          final item = ctrl.recentlyClosed[idx];
                          final host = hostOfUrl(item.url);
                          return GlowPress(
                            radius: 0,
                            onTap: () {
                              ctrl.restoreClosedTab(item);
                              Navigator.pop(ctx);
                              onRestored?.call();
                            },
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                              child: Row(
                                children: [
                                  SiteBadge(host: host, size: 30, letter: item.title),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(
                                          item.title.isEmpty ? host : item.title,
                                          style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600),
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
                                  AppleIcon(AppleIcons.history, size: 15, color: ctrl.accentColor),
                                ],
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
    ),
  );
}

/// Shared Tab 3-Dot Quick Action dialog (exact 1:1 parity with Aurex-browser-old TabQuickActionDialog).
Future<void> showTabQuickActionDialog(
  BuildContext context,
  BrowserController ctrl,
  int tabIdx,
  BrowserTab tab, {
  VoidCallback? onOpenSplitDone,
  VoidCallback? onChanged,
}) async {
  final p = AurexPalette.of(context);
  final accent = tab.incognito ? _kPrivatePurple : ctrl.accentColor;

  AurexHaptics.windowOpen();
  await showAurexDialog<void>(
    context: context,
    builder: (ctx) => Center(
      child: Material(
        type: MaterialType.transparency,
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 350),
            child: GlassSurface(
              radius: kCardRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.all(14),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        SiteBadge(
                          host: tab.isHome ? 'Aurex' : hostOfUrl(tab.url),
                          size: 30,
                          letter: tab.displayTitle,
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                tab.displayTitle,
                                style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600),
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                              ),
                              if (!tab.isHome)
                                Text(
                                  hostOfUrl(tab.url),
                                  style: TextStyle(color: p.textTertiary, fontSize: 11.5),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                            ],
                          ),
                        ),
                        GlassIconButton(
                          icon: AppleIcons.close,
                          semanticLabel: 'Close',
                          size: 30,
                          iconSize: 14,
                          filled: false,
                          onTap: () => Navigator.pop(ctx),
                        ),
                      ],
                    ),
                    const SizedBox(height: 6),
                    const GlassDivider(),
                    const SizedBox(height: 3),
                    TabToolActionRow(
                      icon: AppleIcons.edit,
                      label: 'Rename tab',
                      accent: accent,
                      onTap: () {
                        Navigator.pop(ctx);
                        showTabRenameDialog(context, ctrl, tab, onSaved: onChanged);
                      },
                    ),
                    TabToolActionRow(
                      icon: AppleIcons.star,
                      label: tab.pinned ? 'Unpin tab' : 'Pin tab',
                      accent: accent,
                      onTap: () {
                        ctrl.bulkTogglePin({tab.id});
                        Navigator.pop(ctx);
                        onChanged?.call();
                      },
                    ),
                    TabToolActionRow(
                      icon: AppleIcons.fitScreen,
                      label: 'Open in split screen',
                      accent: accent,
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.openSplitScreen(secondary: tab);
                        onOpenSplitDone?.call();
                      },
                    ),
                    if (!tab.isHome && tab.url.trim().isNotEmpty) ...[
                      TabToolActionRow(
                        icon: AppleIcons.add,
                        label: 'Duplicate tab',
                        accent: accent,
                        onTap: () {
                          ctrl.duplicateTab(tab);
                          Navigator.pop(ctx);
                          onChanged?.call();
                        },
                      ),
                      TabToolActionRow(
                        icon: AppleIcons.share,
                        label: 'Share link',
                        accent: accent,
                        onTap: () {
                          NativeBridge.shareText(tab.url);
                          Navigator.pop(ctx);
                        },
                      ),
                      TabToolActionRow(
                        icon: AppleIcons.copy,
                        label: 'Copy link',
                        accent: accent,
                        onTap: () {
                          Clipboard.setData(ClipboardData(text: tab.url));
                          ctrl.notify('Link copied');
                          Navigator.pop(ctx);
                        },
                      ),
                    ],
                    if (!tab.incognito) ...[
                      Padding(
                        padding: const EdgeInsets.fromLTRB(8, 6, 8, 4),
                        child: Text(
                          'GROUP',
                          style: TextStyle(
                            color: p.textTertiary,
                            fontSize: 10.5,
                            fontWeight: FontWeight.w600,
                            letterSpacing: 0.5,
                          ),
                        ),
                      ),
                      SizedBox(
                        height: 34,
                        child: ListView(
                          scrollDirection: Axis.horizontal,
                          padding: const EdgeInsets.symmetric(horizontal: 4),
                          children: [
                            _TabFilterPill(
                              label: 'None',
                              selected: tab.groupId == null,
                              color: p.textSecondary,
                              onTap: () {
                                ctrl.bulkAssignGroup({tab.id}, null);
                                Navigator.pop(ctx);
                                onChanged?.call();
                              },
                            ),
                            for (final g in ctrl.tabGroups) ...[
                              const SizedBox(width: 6),
                              _TabFilterPill(
                                label: g.name,
                                selected: tab.groupId == g.id,
                                color: Color(g.colorValue),
                                icon: tabGroupIcon(g.icon),
                                onTap: () {
                                  ctrl.bulkAssignGroup({tab.id}, g.id);
                                  Navigator.pop(ctx);
                                  onChanged?.call();
                                },
                              ),
                            ],
                            const SizedBox(width: 6),
                            _TabFilterPill(
                              label: '+ New',
                              selected: false,
                              color: accent,
                              onTap: () {
                                Navigator.pop(ctx);
                                showTabGroupEditorDialog(
                                  context,
                                  ctrl,
                                  assignTabIds: {tab.id},
                                  onChanged: onChanged,
                                );
                              },
                            ),
                          ],
                        ),
                      ),
                    ],
                    const SizedBox(height: 6),
                    const GlassDivider(),
                    const SizedBox(height: 3),
                    TabToolActionRow(
                      icon: AppleIcons.delete,
                      label: 'Close tab',
                      accent: accent,
                      destructive: true,
                      onTap: () {
                        final idx = ctrl.tabs.indexWhere((t) => t.id == tab.id);
                        if (idx >= 0) ctrl.closeTab(idx);
                        Navigator.pop(ctx);
                        onChanged?.call();
                      },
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
}

class TabToolActionRow extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final String? badge;
  final Color accent;
  final bool destructive;
  final VoidCallback onTap;

  const TabToolActionRow({
    super.key,
    required this.icon,
    required this.label,
    required this.accent,
    required this.onTap,
    this.badge,
    this.destructive = false,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final tint = destructive ? p.badText : accent;
    return GlowPress(
      radius: 13,
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 8),
        child: Row(
          children: [
            AppleIcon(icon, size: 18, color: tint),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                label,
                style: TextStyle(
                  color: destructive ? p.badText : p.textPrimary,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w500,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            if (badge != null)
              Text(
                badge!,
                style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600),
              ),
          ],
        ),
      ),
    );
  }
}

/// Smooth horizontal marquee for overflowing tab titles (1:1 parity with Aurex-browser-old tabTitleMarquee).
/// Zero controllers, zero timers, and zero animation overhead when text fits or reduced motion is enabled.
class TabTitleMarquee extends StatelessWidget {
  final String text;
  final TextStyle style;
  final Duration initialDelay;
  final Duration repeatDelay;
  final double velocity;

  const TabTitleMarquee({
    super.key,
    required this.text,
    required this.style,
    this.initialDelay = const Duration(milliseconds: 1100),
    this.repeatDelay = const Duration(milliseconds: 2200),
    this.velocity = 24.0,
  });

  @override
  Widget build(BuildContext context) {
    if (MediaQuery.disableAnimationsOf(context)) {
      return Text(
        text,
        style: style,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      );
    }
    return LayoutBuilder(
      builder: (context, constraints) {
        final maxW = constraints.maxWidth;
        if (!maxW.isFinite || maxW <= 0) {
          return Text(
            text,
            style: style,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          );
        }
        final tp = TextPainter(
          text: TextSpan(text: text, style: style),
          maxLines: 1,
          textDirection: Directionality.of(context),
          textScaler: MediaQuery.textScalerOf(context),
        )..layout();
        if (tp.width <= maxW + 0.5) {
          return Text(
            text,
            style: style,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          );
        }
        return _OverflowMarqueeText(
          text: text,
          style: style,
          textWidth: tp.width,
          textHeight: tp.height,
          viewportWidth: maxW,
          initialDelay: initialDelay,
          repeatDelay: repeatDelay,
          velocity: velocity,
        );
      },
    );
  }
}

class _OverflowMarqueeText extends StatefulWidget {
  final String text;
  final TextStyle style;
  final double textWidth;
  final double textHeight;
  final double viewportWidth;
  final Duration initialDelay;
  final Duration repeatDelay;
  final double velocity;

  const _OverflowMarqueeText({
    required this.text,
    required this.style,
    required this.textWidth,
    required this.textHeight,
    required this.viewportWidth,
    required this.initialDelay,
    required this.repeatDelay,
    required this.velocity,
  });

  @override
  State<_OverflowMarqueeText> createState() => _OverflowMarqueeTextState();
}

class _OverflowMarqueeTextState extends State<_OverflowMarqueeText>
    with SingleTickerProviderStateMixin {
  static const double _gap = 34.0;
  late final AnimationController _anim;
  int _runToken = 0;

  double get _cycleDistance => widget.textWidth + _gap;

  @override
  void initState() {
    super.initState();
    _anim = AnimationController(vsync: this);
    WidgetsBinding.instance.addPostFrameCallback((_) => _startLoop());
  }

  @override
  void didUpdateWidget(covariant _OverflowMarqueeText oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.text != widget.text ||
        oldWidget.style != widget.style ||
        (oldWidget.textWidth - widget.textWidth).abs() > 1.0) {
      _runToken++;
      _anim.stop();
      _anim.value = 0.0;
      WidgetsBinding.instance.addPostFrameCallback((_) => _startLoop());
    }
  }

  @override
  void dispose() {
    _runToken++;
    _anim.dispose();
    super.dispose();
  }

  Future<void> _startLoop() async {
    final token = ++_runToken;
    var first = true;
    while (mounted && token == _runToken) {
      await Future<void>.delayed(first ? widget.initialDelay : widget.repeatDelay);
      first = false;
      if (!mounted || token != _runToken) return;
      final dist = _cycleDistance;
      if (dist <= 1.0) return;
      final speed = widget.velocity.clamp(14.0, 60.0);
      final ms = ((dist / speed) * 1000).round().clamp(1200, 36000);
      _anim.duration = Duration(milliseconds: ms);
      try {
        await _anim.forward(from: 0.0).orCancel;
      } on TickerCanceled {
        return;
      }
      if (!mounted || token != _runToken) return;
      _anim.value = 0.0;
    }
  }

  @override
  Widget build(BuildContext context) {
    final vpW = widget.viewportWidth.clamp(24.0, 1000.0);
    final rightFadeStop = (1.0 - (14.0 / vpW)).clamp(0.65, 0.94);
    final leftFadeStop = (12.0 / vpW).clamp(0.05, 0.25);
    final label = Text(
      widget.text,
      style: widget.style,
      maxLines: 1,
      softWrap: false,
    );
    final track = Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        label,
        const SizedBox(width: _gap),
        label,
      ],
    );
    return RepaintBoundary(
      child: AnimatedBuilder(
        animation: _anim,
        child: track,
        builder: (context, child) {
          final offset = _anim.value * _cycleDistance;
          final leftAlpha = (offset / 12.0).clamp(0.0, 1.0) *
              ((_cycleDistance - offset) / 12.0).clamp(0.0, 1.0);
          return ShaderMask(
            blendMode: BlendMode.dstIn,
            shaderCallback: (bounds) => LinearGradient(
              begin: Alignment.centerLeft,
              end: Alignment.centerRight,
              colors: [
                Color.fromRGBO(0, 0, 0, 1.0 - leftAlpha),
                Colors.black,
                Colors.black,
                Colors.transparent,
              ],
              stops: [0.0, leftFadeStop, rightFadeStop, 1.0],
            ).createShader(bounds),
            child: ClipRect(
              child: SizedBox(
                width: widget.viewportWidth,
                height: widget.textHeight,
                child: OverflowBox(
                  maxWidth: double.infinity,
                  maxHeight: widget.textHeight,
                  alignment: Alignment.centerLeft,
                  child: Transform.translate(
                    offset: Offset(-offset, 0.0),
                    child: child,
                  ),
                ),
              ),
            ),
          );
        },
      ),
    );
  }
}

class _TabFilterPill extends StatelessWidget {
  final String label;
  final bool selected;
  final Color color;
  final AppleIconData? icon;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;

  const _TabFilterPill({
    required this.label,
    required this.selected,
    required this.color,
    required this.onTap,
    this.icon,
    this.onLongPress,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final bg = selected
        ? color.withValues(alpha: p.dark ? 0.30 : 0.20)
        : (p.dark ? Colors.white.withValues(alpha: 0.08) : Colors.black.withValues(alpha: 0.06));
    final border = selected
        ? color.withValues(alpha: 0.78)
        : Colors.white.withValues(alpha: p.dark ? 0.14 : 0.35);

    return GestureDetector(
      onTap: () {
        AurexHaptics.tick();
        onTap();
      },
      onLongPress: onLongPress == null
          ? null
          : () {
              AurexHaptics.press();
              onLongPress!();
            },
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(999),
          border: Border.all(color: border, width: 0.8),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (icon != null)
              AppleIcon(icon!, size: 13, color: selected ? color : color.withValues(alpha: 0.9))
            else
              Container(
                width: 7,
                height: 7,
                decoration: BoxDecoration(shape: BoxShape.circle, color: color),
              ),
            const SizedBox(width: 5),
            Text(
              label,
              style: TextStyle(
                color: selected ? p.textPrimary : p.textSecondary,
                fontSize: 12,
                fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
              ),
              maxLines: 1,
            ),
          ],
        ),
      ),
    );
  }
}

class TabManagerSheet extends StatefulWidget {
  final BrowserController ctrl;
  const TabManagerSheet({super.key, required this.ctrl});

  @override
  State<TabManagerSheet> createState() => _TabManagerSheetState();
}

class _TabManagerSheetState extends State<TabManagerSheet> {
  late bool _showPrivate;
  late bool _gridView;
  bool _selecting = false;
  bool _toolsOpen = false;
  bool _searchOpen = false;
  bool _userDraggingScroll = false;
  bool _isFlinging = false;
  int _lastScrollEndMs = 0;

  bool get _scrollTapGuard =>
      _userDraggingScroll ||
      _isFlinging ||
      (DateTime.now().millisecondsSinceEpoch - _lastScrollEndMs) < 55;

  Rect? _previewRectForTab(int tabId) {
    final card = _dragSelect.rectFor(tabId);
    if (card == null) return null;
    if (!_gridView) return card;
    // Match exact preview thumbnail bounds inside the compact grid card.
    final preview = Rect.fromLTRB(
      card.left + 6,
      card.top + 31,
      card.right - 4,
      card.bottom - 5,
    );
    return (preview.width > 20 && preview.height > 20) ? preview : card;
  }

  Rect? _computedPreviewRectForTab(int tabId) {
    if (!mounted) return null;
    final ctrl = widget.ctrl;
    final regular = <int>[];
    for (var i = 0; i < ctrl.tabs.length; i++) {
      final t = ctrl.tabs[i];
      if (t.incognito != _showPrivate) continue;
      if (!_showPrivate && _selectedGroupId != null && t.groupId != _selectedGroupId) continue;
      if (!t.pinned) regular.add(i);
    }
    final pos = regular.indexWhere((i) => ctrl.tabs[i].id == tabId);
    if (pos < 0) return null;
    final size = MediaQuery.sizeOf(context);
    final dupCount = ctrl.duplicateTabCount(_showPrivate);
    final hasChips = (!_showPrivate && (ctrl.tabGroups.isNotEmpty || ctrl.recentlyClosed.isNotEmpty)) || dupCount > 0;
    final hasPinned = ctrl.tabs.any((t) => t.incognito == _showPrivate && t.pinned);
    final topPad = MediaQuery.paddingOf(context).top + 114.0 + (hasChips ? 46.0 : 0.0) + (hasPinned ? 46.0 : 0.0);
    final scrollOffset = _scrollCtrl.hasClients ? _scrollCtrl.offset : _initialScrollOffset;
    if (_gridView) {
      final cardW = (size.width - 28.0 - 12.0) * 0.5;
      final cardH = cardW / 0.74;
      final col = pos % 2;
      final row = pos ~/ 2;
      final left = 14.0 + col * (cardW + 12.0);
      final top = topPad + row * (cardH + 12.0) - scrollOffset;
      return Rect.fromLTRB(left + 6, top + 31, left + cardW - 4, top + cardH - 5);
    } else {
      final cardW = size.width - 28.0;
      const cardH = 64.0;
      final top = topPad + pos * (cardH + 8.0) - scrollOffset;
      return Rect.fromLTWH(14.0, top, cardW, cardH);
    }
  }

  Rect? _resolveActiveCardRect({bool exactOnly = false}) {
    if (!mounted) return null;
    final id = widget.ctrl.focusedTab.id;
    final exact = _previewRectForTab(id);
    if (exact != null || exactOnly) return exact;
    return _computedPreviewRectForTab(id);
  }

  TabsZoomCardPayload? _resolveFallbackExitCard() {
    if (!mounted) return null;
    final tab = widget.ctrl.focusedTab;
    final rect = _previewRectForTab(tab.id) ?? _computedPreviewRectForTab(tab.id);
    if (rect == null) return null;
    final isDark = Theme.of(context).brightness == Brightness.dark;
    return TabsZoomCardPayload(
      snapshot: tab.isHome ? null : widget.ctrl.tabSnapshotFor(tab.id),
      cardRect: rect,
      viewportRect: AurexTabsTransition.webViewportRectResolver?.call(),
      cardRadius: _gridView ? 13.0 : kCardRadius,
      fallbackBg: isDark ? const Color(0xFF0E121E) : const Color(0xFFF2F5FB),
    );
  }

  bool _poppingTab = false;

  Future<void> _selectTabWithZoom(int tabIdx, BrowserTab tab, AurexPalette p) async {
    if (_poppingTab) return;
    _poppingTab = true;
    final sw = Stopwatch()..start();
    final liveIdx = widget.ctrl.tabs.indexWhere((x) => x.id == tab.id);
    final targetIdx = liveIdx >= 0 ? liveIdx : tabIdx;
    final cardRect = _previewRectForTab(tab.id) ?? _computedPreviewRectForTab(tab.id);
    final snap = tab.isHome ? null : widget.ctrl.tabSnapshotFor(tab.id);
    final decoded = snap != null && snap.isNotEmpty
        ? await TabsZoomCardPayload.decodeSnapshot(snap, context)
        : null;
    debugPrint(
      '[AurexTiming][TabsToWeb] decode_done=${sw.elapsedMilliseconds}ms hasSnap=${snap != null && snap.isNotEmpty} decoded=${decoded != null}',
    );
    if (!mounted) {
      decoded?.dispose();
      _poppingTab = false;
      return;
    }
    AurexTabsTransition.exitCard = TabsZoomCardPayload(
      snapshot: snap,
      decodedImage: decoded,
      timingWatch: sw,
      cardRect: cardRect,
      viewportRect: AurexTabsTransition.webViewportRectResolver?.call(),
      cardRadius: _gridView ? 13.0 : kCardRadius,
      fallbackBg: p.dark ? const Color(0xFF0E121E) : const Color(0xFFF2F5FB),
    );
    // Pop immediately so frame 0 of the exit zoom starts on the very next frame.
    // Defer selectTab() to post-frame so BrowserScreen rebuild and native setActive()
    // never stall frame 0 of the zoom-out transition.
    Navigator.pop(context);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      widget.ctrl.selectTab(targetIdx);
    });
  }
  int? _selectedGroupId;
  String _query = '';
  TabMemStats? _memStats;
  final Set<int> _selectedIds = {};
  final DragSelectController<int> _dragSelect = DragSelectController<int>();
  double _initialScrollOffset = 0.0;
  late final ScrollController _scrollCtrl;
  final TextEditingController _searchCtrl = TextEditingController();
  final FocusNode _searchFocus = FocusNode();

  double _computeInitialScrollOffset() {
    final views = WidgetsBinding.instance.platformDispatcher.views;
    if (views.isEmpty) return 0.0;
    final view = views.first;
    final dpr = view.devicePixelRatio > 0 ? view.devicePixelRatio : 1.0;
    final viewW = view.physicalSize.width / dpr;
    final viewH = view.physicalSize.height / dpr;
    if (viewW <= 0 || viewH <= 0) return 0.0;
    final safeTop = view.padding.top / dpr;
    final safeBottom = view.padding.bottom / dpr;
    final ctrl = widget.ctrl;
    final activeId = ctrl.focusedTab.id;
    final regular = <int>[];
    for (var i = 0; i < ctrl.tabs.length; i++) {
      final t = ctrl.tabs[i];
      if (t.incognito != _showPrivate) continue;
      if (!_showPrivate && _selectedGroupId != null && t.groupId != _selectedGroupId) continue;
      if (!t.pinned) regular.add(i);
    }
    final pos = regular.indexWhere((i) => ctrl.tabs[i].id == activeId);
    if (pos < 0) return 0.0;
    final dupCount = ctrl.duplicateTabCount(_showPrivate);
    final hasChips = (!_showPrivate && (ctrl.tabGroups.isNotEmpty || ctrl.recentlyClosed.isNotEmpty)) || dupCount > 0;
    final hasPinned = ctrl.tabs.any((t) => t.incognito == _showPrivate && t.pinned);
    final topPad = safeTop + 114.0 + (hasChips ? 46.0 : 0.0) + (hasPinned ? 46.0 : 0.0);
    final double itemTop;
    final double itemH;
    final double contentH;
    if (_gridView) {
      final cardW = (viewW - 28.0 - 12.0) * 0.5;
      itemH = cardW / 0.74;
      final row = pos ~/ 2;
      final totalRows = (regular.length + 1) ~/ 2;
      itemTop = topPad + row * (itemH + 12.0);
      contentH = totalRows == 0 ? 0.0 : totalRows * itemH + (totalRows - 1) * 12.0;
    } else {
      itemH = 64.0;
      itemTop = topPad + pos * (itemH + 8.0);
      contentH = regular.isEmpty ? 0.0 : regular.length * itemH + (regular.length - 1) * 8.0;
    }
    final totalH = topPad + contentH + safeBottom + 92.0;
    final maxScroll = (totalH - viewH) > 0.0 ? (totalH - viewH) : 0.0;
    return (itemTop - (viewH - itemH) * 0.45).clamp(0.0, maxScroll);
  }

  void _scrollToActiveTab({bool animate = false}) {
    if (!mounted || !_scrollCtrl.hasClients) return;
    final ctrl = widget.ctrl;
    final activeId = ctrl.focusedTab.id;
    final regular = <int>[];
    for (var i = 0; i < ctrl.tabs.length; i++) {
      final t = ctrl.tabs[i];
      if (t.incognito != _showPrivate) continue;
      if (!_showPrivate && _selectedGroupId != null && t.groupId != _selectedGroupId) continue;
      if (!t.pinned) regular.add(i);
    }
    final pos = regular.indexWhere((i) => ctrl.tabs[i].id == activeId);
    if (pos < 0) return;
    final size = MediaQuery.sizeOf(context);
    final dupCount = ctrl.duplicateTabCount(_showPrivate);
    final hasChips = (!_showPrivate && (ctrl.tabGroups.isNotEmpty || ctrl.recentlyClosed.isNotEmpty)) || dupCount > 0;
    final hasPinned = ctrl.tabs.any((t) => t.incognito == _showPrivate && t.pinned);
    final topPad = MediaQuery.paddingOf(context).top + 114.0 + (hasChips ? 46.0 : 0.0) + (hasPinned ? 46.0 : 0.0);
    final double itemTop;
    final double itemH;
    if (_gridView) {
      final cardW = (size.width - 28.0 - 12.0) * 0.5;
      itemH = cardW / 0.74;
      final row = pos ~/ 2;
      itemTop = topPad + row * (itemH + 12.0);
    } else {
      itemH = 64.0;
      itemTop = topPad + pos * (itemH + 8.0);
    }
    final desired = (itemTop - (size.height - itemH) * 0.45)
        .clamp(0.0, _scrollCtrl.position.maxScrollExtent);
    if ((desired - _scrollCtrl.offset).abs() <= 1.0) return;
    if (animate) {
      unawaited(_scrollCtrl.animateTo(
        desired,
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOutCubic,
      ));
    } else {
      _scrollCtrl.jumpTo(desired);
    }
  }

  @override
  void initState() {
    super.initState();
    _showPrivate = widget.ctrl.activeTab.incognito &&
        (!widget.ctrl.lockPrivateTabs || widget.ctrl.privateUnlocked);
    _gridView = widget.ctrl.tabViewMode == 0;
    _initialScrollOffset = _computeInitialScrollOffset();
    _scrollCtrl = ScrollController(initialScrollOffset: _initialScrollOffset);
    AurexTabsTransition.activeCardRectResolver = () => _resolveActiveCardRect(exactOnly: false);
    AurexTabsTransition.exactActiveCardRectResolver = () => _resolveActiveCardRect(exactOnly: true);
    AurexTabsTransition.fallbackExitCardResolver = _resolveFallbackExitCard;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      _scrollToActiveTab(animate: false);
      // Defer RAM stats setState until after the 320ms enter zoom finishes so
      // the RepaintBoundary never re-rasterizes mid-animation.
      Future<void>.delayed(const Duration(milliseconds: 360), () {
        if (!mounted) return;
        unawaited(widget.ctrl.tabMemoryStats().then((st) {
          if (mounted) setState(() => _memStats = st);
        }));
      });
    });
  }

  @override
  void dispose() {
    AurexTabsTransition.activeCardRectResolver = null;
    AurexTabsTransition.exactActiveCardRectResolver = null;
    if (AurexTabsTransition.fallbackExitCardResolver == _resolveFallbackExitCard) {
      AurexTabsTransition.fallbackExitCardResolver = null;
    }
    _dragSelect.dispose();
    _scrollCtrl.dispose();
    _searchCtrl.dispose();
    _searchFocus.dispose();
    super.dispose();
  }

  Future<void> _setPrivateMode(bool priv) async {
    if (priv == _showPrivate && (!priv || _selectedGroupId == null)) return;
    if (priv) {
      final ok = await widget.ctrl.requirePrivateUnlock();
      if (!ok || !mounted) return;
    }
    setState(() {
      _showPrivate = priv;
      _selectedGroupId = null;
      _selecting = false;
      _selectedIds.clear();
      _toolsOpen = false;
    });
  }

  void _toggleSearch() {
    AurexHaptics.tick();
    setState(() {
      _searchOpen = !_searchOpen;
      if (!_searchOpen) {
        _query = '';
        _searchCtrl.clear();
        _searchFocus.unfocus();
      } else {
        Future<void>.delayed(const Duration(milliseconds: 50), () {
          if (mounted && _searchOpen) _searchFocus.requestFocus();
        });
      }
    });
  }

  void _toggleSel(int id) {
    AurexHaptics.tick();
    setState(() {
      if (_selectedIds.contains(id)) {
        _selectedIds.remove(id);
        if (_selectedIds.isEmpty) _selecting = false;
      } else {
        _selecting = true;
        _selectedIds.add(id);
      }
    });
  }

  Future<void> _confirmCloseAll() async {
    final ctrl = widget.ctrl;
    final hasPinned = ctrl.tabs.any((t) => t.pinned);
    final ok = await showGlassConfirmDialog(
      context,
      title: _showPrivate ? ctrl.t('Close all private tabs') : ctrl.t('Close all tabs?'),
      message: hasPinned
          ? 'Unpinned tabs will close (pinned tabs stay safe and closed tabs can be reopened).'
          : 'Every open tab will close and can be reopened from Recently closed.',
      confirmLabel: ctrl.t('Close all'),
      cancelLabel: ctrl.t('Cancel'),
      destructive: true,
    );
    if (ok) {
      ctrl.closeAllTabs(incognitoOnly: _showPrivate);
      if (mounted) Navigator.pop(context);
    }
  }

  Future<void> _showGroupEditor({TabGroup? existing}) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final nameCtrl = TextEditingController(text: existing?.name ?? '');
    var pickedColor = existing?.colorValue ?? kTabGroupColors[ctrl.tabGroups.length % kTabGroupColors.length];
    var pickedIcon = existing?.icon ?? 'folder';

    AurexHaptics.windowOpen();
    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => Center(
          child: Material(
            type: MaterialType.transparency,
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 336),
                child: GlassSurface(
                  radius: kHeroRadius,
                  variant: GlassVariant.liquid,
                  padding: const EdgeInsets.all(18),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        existing == null ? 'New Tab Group' : 'Edit Tab Group',
                        style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 12),
                      GlassSurface(
                        radius: 14,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                        child: TextField(
                          controller: nameCtrl,
                          autofocus: true,
                          style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                          decoration: InputDecoration(
                            hintText: 'Group name (e.g. Study, Work)',
                            hintStyle: TextStyle(color: p.textTertiary),
                            border: InputBorder.none,
                          ),
                        ),
                      ),
                      const SizedBox(height: 14),
                      Wrap(
                        spacing: 9,
                        runSpacing: 9,
                        children: kTabGroupColors.map((cVal) {
                          final sel = pickedColor == cVal;
                          return GestureDetector(
                            onTap: () {
                              AurexHaptics.tick();
                              setDlg(() => pickedColor = cVal);
                            },
                            child: Container(
                              width: 30,
                              height: 30,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: Color(cVal),
                                border: sel ? Border.all(color: Colors.white, width: 2.5) : null,
                              ),
                              alignment: Alignment.center,
                              child: sel ? AppleIcon(AppleIcons.check, size: 14, color: Colors.white) : null,
                            ),
                          );
                        }).toList(),
                      ),
                      const SizedBox(height: 12),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: kTabGroupIcons.map((ic) {
                          final sel = pickedIcon == ic;
                          final c = Color(pickedColor);
                          return GestureDetector(
                            onTap: () {
                              AurexHaptics.tick();
                              setDlg(() => pickedIcon = ic);
                            },
                            child: Container(
                              width: 34,
                              height: 34,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(10),
                                color: sel ? c.withValues(alpha: 0.24) : p.textPrimary.withValues(alpha: 0.06),
                                border: sel ? Border.all(color: c, width: 1.2) : null,
                              ),
                              alignment: Alignment.center,
                              child: AppleIcon(tabGroupIcon(ic), size: 17, color: sel ? c : p.textSecondary),
                            ),
                          );
                        }).toList(),
                      ),
                      const SizedBox(height: 18),
                      Row(
                        children: [
                          if (existing != null)
                            GlassPillButton(
                              text: ctrl.t('Delete'),
                              accentColor: p.bad,
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                              onTap: () {
                                ctrl.deleteTabGroup(existing.id);
                                if (_selectedGroupId == existing.id) _selectedGroupId = null;
                                Navigator.pop(ctx);
                                setState(() {});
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
                            accentColor: Color(pickedColor),
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
                            onTap: () {
                              final txt = nameCtrl.text.trim();
                              if (txt.isNotEmpty) {
                                if (existing == null) {
                                  ctrl.createTabGroup(txt, pickedColor, icon: pickedIcon);
                                } else {
                                  ctrl.renameTabGroup(existing.id, txt, pickedColor, icon: pickedIcon);
                                }
                              }
                              Navigator.pop(ctx);
                              setState(() {});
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
    disposeAfterRouteExit([nameCtrl]);
  }

  Future<void> _showAssignGroupSheet(Set<int> tabIds) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    AurexHaptics.windowOpen();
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
                AurexSectionHeader(
                  title: 'Move ${tabIds.length} tab${tabIds.length == 1 ? "" : "s"} to group',
                  compact: true,
                  accent: ctrl.accentColor,
                  actionLabel: '+ New',
                  actionChevron: false,
                  onAction: () async {
                    Navigator.pop(ctx);
                    await _showGroupEditor();
                  },
                ),
                const SizedBox(height: 10),
                SettingsGroup(
                  nested: true,
                  children: [
                    SettingsRow(
                      icon: AppleIcons.close,
                      iconColor: p.textSecondary,
                      title: 'Ungrouped',
                      onTap: () {
                        ctrl.bulkAssignGroup(tabIds, null);
                        Navigator.pop(ctx);
                        setState(() {
                          _selecting = false;
                          _selectedIds.clear();
                        });
                      },
                    ),
                    ...ctrl.tabGroups.map((g) => SettingsRow(
                          icon: tabGroupIcon(g.icon),
                          iconColor: Color(g.colorValue),
                          title: g.name,
                          onTap: () {
                            ctrl.bulkAssignGroup(tabIds, g.id);
                            Navigator.pop(ctx);
                            setState(() {
                              _selecting = false;
                              _selectedIds.clear();
                            });
                          },
                        )),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Future<void> _showRecentlyClosedSheet() async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxHeight: 380),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SheetHandle(),
                  AurexSectionHeader(
                    title: ctrl.t('Recently closed'),
                    compact: true,
                    accent: ctrl.accentColor,
                    actionLabel: ctrl.recentlyClosed.isNotEmpty ? ctrl.t('Clear') : null,
                    actionChevron: false,
                    onAction: () {
                      ctrl.clearRecentlyClosed();
                      Navigator.pop(ctx);
                      setState(() {});
                    },
                  ),
                  const SizedBox(height: 10),
                  if (ctrl.recentlyClosed.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 20),
                      child: Text(ctrl.t('No recently closed tabs.'), style: TextStyle(color: p.textSecondary)),
                    )
                  else
                    Flexible(
                      child: GlassSurface(
                        radius: kNestedRadius,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        child: ListView.separated(
                          shrinkWrap: ctrl.recentlyClosed.length <= 8,
                          itemCount: ctrl.recentlyClosed.length,
                          separatorBuilder: (_, __) => const GlassDivider(indent: 48),
                          itemBuilder: (_, i) {
                            final item = ctrl.recentlyClosed[i];
                            final host = hostOfUrl(item.url).replaceFirst('www.', '');
                            return SwipeActionRow(
                              itemKey: ValueKey('rc_${item.url}_${item.closedAtMs}'),
                              cornerRadius: 14,
                              shareColor: ctrl.accentColor,
                              canShare: item.url.startsWith('http'),
                              onShare: () => NativeBridge.shareText(item.url),
                              onDelete: () {
                                ctrl.removeClosedTab(item);
                                Navigator.pop(ctx);
                                setState(() {});
                              },
                              child: SettingsRow(
                                icon: AppleIcons.history,
                                iconColor: _siteBrandColor(host, ctrl.accentColor),
                                title: item.title,
                                value: host,
                                chevron: true,
                                onTap: () {
                                  ctrl.restoreClosedTab(item);
                                  Navigator.pop(ctx);
                                  Navigator.pop(context);
                                },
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
      ),
    );
  }

  Future<void> _showSavedSessionsSheet() async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setS) => SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 420),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const SheetHandle(),
                    AurexSectionHeader(
                      title: ctrl.t('Saved sessions'),
                      compact: true,
                      accent: ctrl.accentColor,
                      actionLabel: ctrl.t('Save'),
                      actionChevron: false,
                      onAction: () async {
                        final name = await showGlassInputDialog(
                          context,
                          title: 'Save current tabs',
                          hint: 'Session name (e.g. Research)',
                          confirmLabel: ctrl.t('Save'),
                          cancelLabel: ctrl.t('Cancel'),
                          accent: ctrl.accentColor,
                        );
                        if (name != null && name.isNotEmpty) {
                          ctrl.saveCurrentSession(name);
                          setS(() {});
                        }
                      },
                    ),
                    const SizedBox(height: 10),
                    if (ctrl.savedSessions.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 22),
                        child: Text(
                          'Save your current open tabs as a snapshot and reopen them anytime.',
                          style: TextStyle(color: p.textSecondary, fontSize: 13),
                          textAlign: TextAlign.center,
                        ),
                      )
                    else
                      Flexible(
                        child: GlassSurface(
                          radius: kNestedRadius,
                          variant: GlassVariant.nested,
                          useBlur: false,
                          child: ListView.separated(
                            shrinkWrap: ctrl.savedSessions.length <= 8,
                            itemCount: ctrl.savedSessions.length,
                            separatorBuilder: (_, __) => const GlassDivider(indent: 48),
                            itemBuilder: (_, idx) {
                              final s = ctrl.savedSessions[idx];
                              final shareUrls = s.tabs.map((t) => t.url).where((u) => u.startsWith('http')).join('\n');
                              return SwipeActionRow(
                                itemKey: ValueKey('sess_${s.id}'),
                                cornerRadius: 14,
                                shareColor: ctrl.accentColor,
                                canShare: shareUrls.isNotEmpty,
                                onShare: () => NativeBridge.shareText(shareUrls),
                                onShareBlocked: () => ctrl.notify('No web links in this session'),
                                onDelete: () {
                                  ctrl.deleteSavedSession(s.id);
                                  setS(() {});
                                },
                                child: SettingsRow(
                                  icon: AppleIcons.bookmark,
                                  iconColor: ctrl.accentColor,
                                  title: s.name,
                                  subtitle: '${s.tabs.length} tabs',
                                  trailing: Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      AurexSectionActionPill(
                                        label: ctrl.t('Open'),
                                        showChevron: false,
                                        accent: ctrl.accentColor,
                                        onTap: () {
                                          ctrl.restoreSavedSession(s);
                                          Navigator.pop(ctx);
                                          Navigator.pop(context);
                                        },
                                      ),
                                      const SizedBox(width: 4),
                                      GlassIconButton(
                                        icon: AppleIcons.delete,
                                        semanticLabel: 'Delete session',
                                        size: 30,
                                        iconSize: 15,
                                        filled: false,
                                        tint: p.badText,
                                        onTap: () {
                                          ctrl.deleteSavedSession(s.id);
                                          setS(() {});
                                        },
                                      ),
                                    ],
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
        ),
      ),
    );
  }

  Future<void> _showTabQuickActionSheet(int tabIdx, BrowserTab tab) async {
    await showTabQuickActionDialog(
      context,
      widget.ctrl,
      tabIdx,
      tab,
      onOpenSplitDone: () {
        if (mounted) Navigator.pop(context);
      },
      onChanged: () {
        if (mounted) setState(() {});
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final outerTheme = Theme.of(context);
    final effectiveTheme = _showPrivate && outerTheme.brightness != Brightness.dark
        ? outerTheme.copyWith(brightness: Brightness.dark)
        : outerTheme;
    final accent = _showPrivate ? _kPrivatePurple : ctrl.accentColor;

    return Theme(
      data: effectiveTheme,
      child: Builder(
        builder: (context) {
          final p = AurexPalette.of(context);
          return AnimatedBuilder(
            animation: Listenable.merge([ctrl.tabsRevision, ctrl.themeRevision]),
            builder: (context, _) {
        final normalCount = ctrl.tabs.where((t) => !t.incognito).length;
        final privateCount = ctrl.tabs.where((t) => t.incognito).length;
        final modeCount = _showPrivate ? privateCount : normalCount;
        final dupCount = ctrl.duplicateTabCount(_showPrivate);
        final groupMap = {for (final g in ctrl.tabGroups) g.id: g};

        final filteredIndices = <int>[];
        for (var i = 0; i < ctrl.tabs.length; i++) {
          final t = ctrl.tabs[i];
          if (t.incognito != _showPrivate) continue;
          if (!_showPrivate && _selectedGroupId != null && t.groupId != _selectedGroupId) continue;
          if (_query.isNotEmpty) {
            final ql = _query.toLowerCase();
            if (!t.displayTitle.toLowerCase().contains(ql) && !t.url.toLowerCase().contains(ql)) continue;
          }
          filteredIndices.add(i);
        }

        final pinnedIndices = filteredIndices.where((i) => ctrl.tabs[i].pinned).toList();
        final regularIndices = filteredIndices.where((i) => !ctrl.tabs[i].pinned).toList();
        final allVisibleIds = filteredIndices.map((i) => ctrl.tabs[i].id).toSet();
        final allSelected = allVisibleIds.isNotEmpty && _selectedIds.length >= allVisibleIds.length;
        final selectedTabs = ctrl.tabs.where((t) => _selectedIds.contains(t.id)).toList();

        _dragSelect.pruneMissing(allVisibleIds);

        return PopScope(
          canPop: !_toolsOpen && !_selecting && !_searchOpen && _query.isEmpty,
          onPopInvokedWithResult: (didPop, _) {
            if (didPop) return;
            if (_toolsOpen) {
              AurexHaptics.back();
              setState(() => _toolsOpen = false);
              return;
            }
            if (_selecting) {
              AurexHaptics.back();
              setState(() {
                _selecting = false;
                _selectedIds.clear();
              });
              return;
            }
            if (_searchOpen || _query.isNotEmpty) {
              AurexHaptics.back();
              _searchCtrl.clear();
              setState(() {
                _searchOpen = false;
                _query = '';
              });
            }
          },
          child: DaybreakBackdrop(
            dark: p.dark,
            pureOled: ctrl.pureOled,
            privateMode: _showPrivate,
            wallpaperId: ctrl.wallpaperId,
            child: Scaffold(
            backgroundColor: Colors.transparent,
            resizeToAvoidBottomInset: false,
            body: NotificationListener<ScrollNotification>(
              onNotification: (n) {
                // Only track the primary vertical tabs scroll view (ignore nested
                // horizontal chip strips or title marquees).
                if (n.depth != 0 || n.metrics.axis != Axis.vertical) return false;
                if (n is UserScrollNotification) {
                  final dragging = n.direction != ScrollDirection.idle;
                  _userDraggingScroll = dragging;
                  if (!dragging) {
                    _lastScrollEndMs = DateTime.now().millisecondsSinceEpoch;
                  }
                  DaybreakBackdrop.setScrolling(dragging);
                } else if (n is ScrollUpdateNotification) {
                  final delta = n.scrollDelta?.abs() ?? 0.0;
                  _isFlinging = delta > 6.0;
                } else if (n is ScrollEndNotification) {
                  _userDraggingScroll = false;
                  _isFlinging = false;
                  _lastScrollEndMs = DateTime.now().millisecondsSinceEpoch;
                  DaybreakBackdrop.setScrolling(false);
                }
                return false;
              },
              child: lgw.GlassBackdropGroup(
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    // 3. Main Scrolling Grid / List — scrolls under frosted header
                    Positioned.fill(
                      child: filteredIndices.isEmpty
                          ? Column(
                              children: [
                                SizedBox(height: MediaQuery.paddingOf(context).top + 114.0),
                                if ((!_showPrivate && (ctrl.tabGroups.isNotEmpty || ctrl.recentlyClosed.isNotEmpty)) || dupCount > 0)
                                  _buildSmartChipsStrip(p, dupCount),
                                Expanded(
                                  child: AurexEmptyState(
                                    icon: _query.isNotEmpty
                                        ? AppleIcons.search
                                        : (_showPrivate ? AppleIcons.incognito : AppleIcons.add),
                                    title: _query.isNotEmpty
                                        ? 'No matching tabs'
                                        : (_showPrivate ? ctrl.t('No private tabs open') : ctrl.t('No tabs open')),
                                    subtitle: _query.isNotEmpty
                                        ? 'Try a different keyword.'
                                        : (_showPrivate ? 'Tap Private tab to start browsing privately.' : 'Tap New tab to get started.'),
                                  ),
                                ),
                              ],
                            )
                          : DragSelectRegion<int>(
                              controller: _dragSelect,
                              scrollController: _scrollCtrl,
                              axis: _gridView ? DragSelectAxis.grid : DragSelectAxis.vertical,
                              orderedIds: [...pinnedIndices, ...regularIndices].map((i) => ctrl.tabs[i].id).toList(growable: false),
                              onStrokeEnd: () => setState(() {}),
                              onApply: (id, select) {
                                setState(() {
                                  _selecting = true;
                                  if (select) _selectedIds.add(id); else _selectedIds.remove(id);
                                });
                              },
                              child: AurexScrollEdgeWrapper(
                                child: CustomScrollView(
                                  cacheExtent: 640,
                                  controller: _scrollCtrl,
                                  physics: _dragSelect.isDragging
                                      ? const NeverScrollableScrollPhysics()
                                      : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                                  slivers: [
                                    SliverToBoxAdapter(
                                      child: SizedBox(height: MediaQuery.paddingOf(context).top + 114.0),
                                    ),
                                    if ((!_showPrivate && (ctrl.tabGroups.isNotEmpty || ctrl.recentlyClosed.isNotEmpty)) || dupCount > 0)
                                      SliverToBoxAdapter(
                                        child: Padding(
                                          padding: const EdgeInsets.only(bottom: 8),
                                          child: _buildSmartChipsStrip(p, dupCount),
                                        ),
                                      ),
                                    if (pinnedIndices.isNotEmpty)
                                      SliverToBoxAdapter(
                                        child: Padding(
                                          padding: const EdgeInsets.fromLTRB(14, 0, 14, 10),
                                          child: _buildPinnedStrip(pinnedIndices, p, accent),
                                        ),
                                      ),
                                    if (_gridView)
                                      SliverPadding(
                                        padding: EdgeInsets.fromLTRB(14, 0, 14, MediaQuery.paddingOf(context).bottom + 92),
                                        sliver: SliverGrid(
                                          gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                                            crossAxisCount: 2,
                                            mainAxisSpacing: 12,
                                            crossAxisSpacing: 12,
                                            childAspectRatio: 0.74,
                                          ),
                                          delegate: SliverChildBuilderDelegate(
                                            (_, idx) => _buildTabGridCard(regularIndices[idx], groupMap, p, accent),
                                            childCount: regularIndices.length,
                                          ),
                                        ),
                                      )
                                    else
                                      SliverPadding(
                                        padding: EdgeInsets.fromLTRB(14, 0, 14, MediaQuery.paddingOf(context).bottom + 92),
                                        sliver: SliverList.separated(
                                          itemCount: regularIndices.length,
                                          separatorBuilder: (_, __) => const SizedBox(height: 8),
                                          itemBuilder: (_, idx) => _buildTabListRow(regularIndices[idx], groupMap, p, accent),
                                        ),
                                      ),
                                  ],
                                ),
                              ),
                            ),
                    ),
                    // 1+2. Floating Frosted Header (Exact 1:1 parity with Aurex-browser-old TabsPanel)
                    Positioned(
                      top: 0,
                      left: 0,
                      right: 0,
                      child: AurexGlassHeaderBar(
                        padding: EdgeInsets.zero,
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            if (_selecting)
                              UnifiedSelectionHeader(
                                count: _selectedIds.length,
                                total: allVisibleIds.length,
                                allSelected: allSelected,
                                accent: accent,
                                t: ctrl.t,
                                onCancel: () => setState(() {
                                  _selecting = false;
                                  _selectedIds.clear();
                                }),
                                onToggleSelectAll: () {
                                  AurexHaptics.tick();
                                  setState(() {
                                    if (allSelected) {
                                      _selectedIds.clear();
                                      _selecting = false;
                                    } else {
                                      _selectedIds
                                        ..clear()
                                        ..addAll(allVisibleIds);
                                    }
                                  });
                                },
                              )
                            else
                              Padding(
                                padding: kAurexHeaderRowPadding,
                                child: SizedBox(
                                  height: kAurexHeaderRowHeight,
                                  child: Row(
                                    children: [
                                      GlassCircleButton(
                                        icon: AppleIcons.arrowBack,
                                        semanticLabel: 'Back',
                                        haptic: false,
                                        onTap: () {
                                          AurexHaptics.back();
                                          Navigator.pop(context);
                                        },
                                        size: 40,
                                        iconSize: 19,
                                        useBlur: false,
                                      ),
                                      const SizedBox(width: 10),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          mainAxisAlignment: MainAxisAlignment.center,
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            Text(
                                              ctrl.t('Tabs'),
                                              style: TextStyle(
                                                color: p.textPrimary,
                                                fontSize: 22,
                                                fontWeight: FontWeight.w700,
                                                letterSpacing: -0.5,
                                                height: 1.05,
                                              ),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                            const SizedBox(height: 1),
                                            Text(
                                              _memStats != null
                                                  ? '$modeCount ${modeCount == 1 ? "tab" : "tabs"} · ${_memStats!.appRamMb} MB'
                                                  : '$modeCount ${modeCount == 1 ? "tab" : "tabs"}',
                                              style: TextStyle(
                                                color: p.textSecondary,
                                                fontSize: 12,
                                                fontWeight: FontWeight.w500,
                                                height: 1.15,
                                              ),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                          ],
                                        ),
                                      ),
                                      GlassCircleButton(
                                        icon: _gridView ? AppleIcons.tabs : AppleIcons.article,
                                        semanticLabel: _gridView ? 'Switch to list view' : 'Switch to grid view',
                                        size: 42,
                                        iconSize: 18,
                                        useBlur: false,
                                        onTap: () {
                                          AurexHaptics.tick();
                                          setState(() => _gridView = !_gridView);
                                          ctrl.tabViewMode = _gridView ? 0 : 1;
                                          unawaited(ctrl.saveSettings());
                                          WidgetsBinding.instance.addPostFrameCallback((_) => _scrollToActiveTab(animate: false));
                                        },
                                      ),
                                      const SizedBox(width: 6),
                                      GlassCircleButton(
                                        icon: AppleIcons.moreVert,
                                        semanticLabel: ctrl.t('Tab tools'),
                                        size: 42,
                                        iconSize: 19,
                                        useBlur: false,
                                        accentFill: _toolsOpen ? accent : null,
                                        onTap: () {
                                          AurexHaptics.tick();
                                          setState(() => _toolsOpen = !_toolsOpen);
                                        },
                                      ),
                                    ],
                                  ),
                                ),
                              ),

                            // Normal / Private GlassSegmented (exact 1:1 with TabsPanel L508-516)
                            Padding(
                              padding: const EdgeInsets.fromLTRB(16, 3, 16, 4),
                              child: GlassSegmented(
                                options: [
                                  '${ctrl.t('Normal')}  $normalCount',
                                  '${ctrl.t('Private')}  $privateCount',
                                ],
                                selected: _showPrivate ? 1 : 0,
                                accent: accent,
                                onSelect: (idx) => _setPrivateMode(idx == 1),
                              ),
                            ),

                            const SizedBox(height: 4),
                          ],
                        ),
                      ),
                    ),

                  // 4. Bottom Bar: Multi-Select Action Dock OR "+ New tab" Pill + Expandable Search FAB (exact L575-636)
                  if (_selecting && _selectedIds.isNotEmpty)
                    Positioned(
                      left: AurexToolbarSpec.horizontalMarginFor(context),
                      right: AurexToolbarSpec.horizontalMarginFor(context),
                      bottom: AurexToolbarSpec.bottomMarginFor(context),
                      child: Center(
                        child: UnifiedSelectionActionBar(
                          children: [
                            if (!_showPrivate)
                              UnifiedSelectionAction(
                                icon: AppleIcons.folderZip,
                                label: ctrl.t('Group'),
                                tint: accent,
                                onTap: () => _showAssignGroupSheet(Set<int>.from(_selectedIds)),
                              ),
                            UnifiedSelectionAction(
                              icon: AppleIcons.star,
                              label: selectedTabs.every((t) => t.pinned) ? ctrl.t('Unpin') : ctrl.t('Pin'),
                              tint: p.textPrimary,
                              onTap: () {
                                ctrl.bulkTogglePin(_selectedIds);
                                setState(() {
                                  _selecting = false;
                                  _selectedIds.clear();
                                });
                              },
                            ),
                            UnifiedSelectionAction(
                              icon: AppleIcons.share,
                              label: ctrl.t('Share'),
                              tint: p.textPrimary,
                              enabled: selectedTabs.any((t) => t.url.startsWith('http')),
                              onTap: () {
                                final urls = selectedTabs.where((t) => t.url.startsWith('http')).map((t) => t.url).join('\n');
                                if (urls.isNotEmpty) NativeBridge.shareText(urls);
                                setState(() {
                                  _selecting = false;
                                  _selectedIds.clear();
                                });
                              },
                            ),
                            UnifiedSelectionAction(
                              icon: AppleIcons.delete,
                              label: ctrl.t('Delete'),
                              tint: p.badText,
                              onTap: () {
                                ctrl.bulkCloseTabs(_selectedIds);
                                setState(() {
                                  _selecting = false;
                                  _selectedIds.clear();
                                });
                              },
                            ),
                          ],
                        ),
                      ),
                    )
                  else
                    Positioned(
                      left: 16,
                      right: 16,
                      bottom: MediaQuery.paddingOf(context).bottom + 14 + MediaQuery.viewInsetsOf(context).bottom,
                      child: Row(
                        children: [
                          if (!_searchOpen) ...[
                            GlassSurface(
                              radius: 999,
                              variant: GlassVariant.liquid,
                              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
                              child: GlassPillButton(
                                text: ctrl.t('New tab'),
                                icon: AppleIcons.add,
                                accent: true,
                                accentColor: accent,
                                onTap: () {
                                  final nt = ctrl.openUserNewTab(incognito: _showPrivate);
                                  if (!_showPrivate && _selectedGroupId != null) {
                                    ctrl.bulkAssignGroup({nt.id}, _selectedGroupId);
                                  }
                                  Navigator.pop(context);
                                },
                              ),
                            ),
                            const Spacer(),
                          ],
                          if (_searchOpen)
                            Expanded(
                              child: GlassSurface(
                                radius: 999,
                                variant: GlassVariant.liquid,
                                padding: const EdgeInsets.symmetric(horizontal: 14),
                                child: SizedBox(
                                  height: 52,
                                  child: Row(
                                    children: [
                                      AppleIcon(AppleIcons.search, size: 17, color: p.textTertiary),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: TextField(
                                          controller: _searchCtrl,
                                          focusNode: _searchFocus,
                                          style: TextStyle(color: p.textPrimary, fontSize: 15),
                                          decoration: InputDecoration(
                                            hintText: ctrl.t('Search tabs'),
                                            hintStyle: TextStyle(color: p.textTertiary, fontSize: 15),
                                            border: InputBorder.none,
                                            isDense: true,
                                          ),
                                          onChanged: (v) => setState(() => _query = v.trim()),
                                        ),
                                      ),
                                      GestureDetector(
                                        onTap: _toggleSearch,
                                        child: Padding(
                                          padding: const EdgeInsets.all(6),
                                          child: AppleIcon(AppleIcons.close, size: 16, color: p.textSecondary),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            )
                          else
                            GlassCircleButton(
                              icon: AppleIcons.search,
                              semanticLabel: ctrl.t('Search tabs'),
                              size: 54,
                              iconSize: 21,
                              onTap: _toggleSearch,
                            ),
                        ],
                      ),
                    ),

                  // 5. Tools Floating Glass Menu (LiquidFloatingWindow parity with aurex old)
                  Positioned.fill(
                    child: IgnorePointer(
                      ignoring: !_toolsOpen,
                      child: AnimatedOpacity(
                        duration: MediaQuery.disableAnimationsOf(context) ? Duration.zero : AurexMotion.fast,
                        opacity: _toolsOpen ? 1.0 : 0.0,
                        child: GestureDetector(
                          onTap: () => setState(() => _toolsOpen = false),
                          child: Container(color: p.scrim(0.30)),
                        ),
                      ),
                    ),
                  ),
                  LiquidFloatingWindow(
                    visible: _toolsOpen,
                    fromTop: true,
                    anchorOffset: 64,
                    maxWidth: kPopoverWidth,
                    maxHeight: 340,
                    onDismiss: () => setState(() => _toolsOpen = false),
                    child: Padding(
                      padding: const EdgeInsets.all(6),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          TabToolActionRow(
                            icon: AppleIcons.tabs,
                            label: ctrl.t('Group by domain'),
                            accent: accent,
                            onTap: () {
                              setState(() => _toolsOpen = false);
                              ctrl.autoGroupByDomain(_showPrivate);
                            },
                          ),
                          TabToolActionRow(
                            icon: AppleIcons.bookmark,
                            label: ctrl.t('Saved sessions'),
                            badge: ctrl.savedSessions.isNotEmpty ? '${ctrl.savedSessions.length}' : null,
                            accent: accent,
                            onTap: () {
                              setState(() => _toolsOpen = false);
                              _showSavedSessionsSheet();
                            },
                          ),
                          TabToolActionRow(
                            icon: AppleIcons.fitScreen,
                            label: ctrl.splitActive ? 'Exit split screen' : ctrl.t('Split screen'),
                            accent: accent,
                            onTap: () {
                              setState(() => _toolsOpen = false);
                              if (ctrl.splitActive) {
                                ctrl.closeSplitScreen();
                              } else {
                                ctrl.openSplitScreen();
                              }
                              Navigator.pop(context);
                            },
                          ),
                          TabToolActionRow(
                            icon: AppleIcons.deleteSweep,
                            label: ctrl.t('Close all tabs'),
                            accent: accent,
                            destructive: true,
                            onTap: () {
                              setState(() => _toolsOpen = false);
                              _confirmCloseAll();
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
        },
      ),
    );
  }

  Widget _buildSmartChipsStrip(AurexPalette p, int dupCount) {
    final ctrl = widget.ctrl;
    final hasGroups = !_showPrivate && ctrl.tabGroups.isNotEmpty;
    final hasReopen = !_showPrivate && ctrl.recentlyClosed.isNotEmpty;
    return SizedBox(
      height: 38,
      child: ListView(
        cacheExtent: 640,
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 3),
        children: [
          if (hasGroups) ...[
            _TabFilterPill(
              label: ctrl.t('All'),
              selected: _selectedGroupId == null,
              color: ctrl.accentColor,
              onTap: () => setState(() => _selectedGroupId = null),
            ),
            for (final g in ctrl.tabGroups) ...[
              const SizedBox(width: 7),
              _TabFilterPill(
                label: '${g.name} ${ctrl.tabs.where((t) => !t.incognito && t.groupId == g.id).length}',
                selected: _selectedGroupId == g.id,
                color: Color(g.colorValue),
                icon: tabGroupIcon(g.icon),
                onTap: () => setState(() {
                  _selectedGroupId = _selectedGroupId == g.id ? null : g.id;
                }),
                onLongPress: () => _showGroupEditor(existing: g),
              ),
            ],
          ],
          if (hasReopen) ...[
            if (hasGroups) const SizedBox(width: 7),
            _TabFilterPill(
              label: '${ctrl.t('Reopen')} (${ctrl.recentlyClosed.length})',
              selected: false,
              color: p.goodText,
              icon: AppleIcons.history,
              onTap: _showRecentlyClosedSheet,
            ),
          ],
          if (dupCount > 0) ...[
            if (hasGroups || hasReopen) const SizedBox(width: 7),
            _TabFilterPill(
              label: 'Merge $dupCount dupes',
              selected: false,
              color: _kCurrentTabColor,
              onTap: () => ctrl.mergeDuplicateTabs(_showPrivate),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildPinnedStrip(List<int> pinnedIndices, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    return SizedBox(
      height: 36,
      child: ListView.separated(
        cacheExtent: 640,
        scrollDirection: Axis.horizontal,
        itemCount: pinnedIndices.length,
        separatorBuilder: (_, __) => const SizedBox(width: 7),
        itemBuilder: (_, idx) {
          final tabIdx = pinnedIndices[idx];
          final t = ctrl.tabs[tabIdx];
          final isCurrent = tabIdx == ctrl.currentIndex;
          final isSel = _selectedIds.contains(t.id);
          final host = hostOfUrl(t.url).replaceFirst('www.', '');
          final tileCol = _siteBrandColor(host, accent);
          return DragSelectTarget<int>(
            controller: _dragSelect,
            id: t.id,
            child: GestureDetector(
              key: ValueKey('tm_pin_${t.id}'),
              onTap: () {
              if (_selecting) {
                _toggleSel(t.id);
                return;
              }
              _selectTabWithZoom(tabIdx, t, p);
            },
            onLongPress: () {
              final pre = Set<int>.from(_selectedIds);
              final adding = !isSel;
              setState(() {
                _selecting = true;
                if (adding) _selectedIds.add(t.id); else _selectedIds.remove(t.id);
              });
              _dragSelect.startStroke(t.id, adding: adding, preStrokeSelected: pre);
            },
            child: Container(
              constraints: const BoxConstraints(minWidth: 96, maxWidth: 152),
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(18),
                border: Border.all(
                  color: isSel ? accent : (isCurrent ? _kCurrentTabColor : Colors.transparent),
                  width: (isSel || isCurrent) ? 1.8 : 0,
                ),
              ),
              child: GlassSurface(
                radius: 17,
                variant: GlassVariant.grouped,
                useBlur: false,
                padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (_selecting)
                      SelectDot(selected: isSel, accent: accent, size: 17)
                    else
                      _TabMiniBadge(color: tileCol, letter: _firstMonogram(t.displayTitle, host)),
                    const SizedBox(width: 6),
                    Flexible(
                      child: TabTitleMarquee(
                        text: t.displayTitle,
                        style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600),
                      ),
                    ),
                  ],
                ),
              ),
            ),
            ),
          );
        },
      ),
    );
  }

  /// Tab Grid Card matching aurex old 1:1 — Amber-Gold (#FF9F0A) active ring, blue multi-select pop, centered 44dp real SiteBadge favicon.
  Widget _buildTabGridCard(int tabIdx, Map<int, TabGroup> groupMap, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final t = ctrl.tabs[tabIdx];
    final isCurrent = tabIdx == ctrl.currentIndex;
    final isSplitSec = ctrl.splitTabId == t.id;
    final grp = t.groupId != null ? groupMap[t.groupId] : null;
    final isSel = _selectedIds.contains(t.id);
    final host = t.isHome ? '' : hostOfUrl(t.url).replaceFirst('www.', '');
    final ink = t.incognito
        ? _kPrivatePurple
        : (grp != null ? Color(grp.colorValue) : accent);

    final borderCol = isSel
        ? accent
        : (isCurrent && !_selecting
            ? _kCurrentTabColor
            : (isCurrent
                ? _kCurrentTabColor.withValues(alpha: 0.35)
                : (isSplitSec && !_selecting ? _kSplitTabColor : Colors.transparent)));
    final borderW = isSel ? 2.4 : (isCurrent && !_selecting ? 2.0 : (isCurrent ? 1.0 : (isSplitSec && !_selecting ? 1.5 : 0.0)));
    final dotColor = isSplitSec
        ? _kSplitTabColor
        : (isCurrent ? _kCurrentTabColor : (grp != null ? ink : null));

    const double gridCardRadius = 18.0;

    return DragSelectTarget<int>(
      controller: _dragSelect,
      id: t.id,
      child: SwipeTabCard(
        key: ValueKey('tm_grid_${t.id}'),
        enabled: !_selecting && !_dragSelect.isDragging,
        canShare: !t.isHome && t.url.startsWith('http'),
        cornerRadius: gridCardRadius,
        onClose: () {
          final idx = ctrl.tabs.indexWhere((x) => x.id == t.id);
          if (idx >= 0) ctrl.closeTab(idx);
        },
        onShare: () => NativeBridge.shareText(t.url),
        onShareBlocked: () => ctrl.notify('Start page cannot be shared'),
        child: AnimatedScale(
          scale: isSel ? 0.96 : 1.0,
          duration: AurexMotion.fast,
          curve: AurexMotion.easeSpring,
          child: Stack(
            fit: StackFit.expand,
            children: [
              GlowPress(
                radius: gridCardRadius,
                haptic: false,
                onTap: () {
                  if (_scrollTapGuard) return;
                  AurexHaptics.tick();
                  if (_selecting) {
                    _toggleSel(t.id);
                    return;
                  }
                  _selectTabWithZoom(tabIdx, t, p);
                },
                onLongPress: () {
                  if (_userDraggingScroll) return;
                  final pre = Set<int>.from(_selectedIds);
                  final adding = !isSel;
                  setState(() {
                    _selecting = true;
                    if (adding) _selectedIds.add(t.id); else _selectedIds.remove(t.id);
                  });
                  _dragSelect.startStroke(t.id, adding: adding, preStrokeSelected: pre);
                },
                child: Container(
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(gridCardRadius),
                    border: borderW > 0 ? Border.all(color: borderCol, width: borderW) : null,
                  ),
                  child: GlassSurface(
                    radius: gridCardRadius - (borderW > 0 ? 1.4 : 0),
                    variant: GlassVariant.grouped,
                    useBlur: false,
                    tint: isSel ? accent.withValues(alpha: 0.20) : null,
                    padding: const EdgeInsets.fromLTRB(6, 4, 4, 5),
                    child: Column(
                      children: [
                        SizedBox(
                          height: 24,
                          child: Row(
                            children: [
                              const SizedBox(width: 4),
                              if (!t.isHome) ...[
                                SiteBadge(
                                  host: host,
                                  size: 16,
                                  letter: t.displayTitle,
                                ),
                                const SizedBox(width: 6),
                              ] else if (!_selecting && dotColor != null) ...[
                                Container(
                                  width: 7,
                                  height: 7,
                                  decoration: BoxDecoration(shape: BoxShape.circle, color: dotColor),
                                ),
                                const SizedBox(width: 6),
                              ],
                              Expanded(
                                child: TabTitleMarquee(
                                  text: t.displayTitle,
                                  style: TextStyle(
                                    color: p.textPrimary,
                                    fontSize: 12.5,
                                    fontWeight: FontWeight.w600,
                                    height: 1.1,
                                  ),
                                ),
                              ),
                              if (_selecting)
                                Padding(
                                  padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 3),
                                  child: SelectDot(selected: isSel, accent: accent, size: 17),
                                )
                              else
                                const SizedBox(width: 30),
                            ],
                          ),
                        ),
                        const SizedBox(height: 3),
                        Expanded(
                          child: ClipRRect(
                            borderRadius: BorderRadius.circular(13),
                      child: ValueListenableBuilder<int>(
                        valueListenable: ctrl.tabPreviewRevision,
                        builder: (_, __, ___) {
                          final snap = t.isHome ? null : ctrl.tabSnapshotFor(t.id);
                          final Widget previewBody;
                          if (snap != null) {
                            previewBody = Image(
                              image: TabsZoomCardPayload.imageProviderFor(snap),
                              key: ValueKey('snap_${t.id}_${snap.length}'),
                              fit: BoxFit.cover,
                              alignment: Alignment.topCenter,
                              width: double.infinity,
                              height: double.infinity,
                              gaplessPlayback: true,
                              filterQuality: FilterQuality.medium,
                            );
                          } else if (t.isHome) {
                            previewBody = _buildStartPageMiniPreview(p, ink, t.incognito, ctrl.t('Start page'));
                          } else {
                            previewBody = Container(
                              key: ValueKey('fallback_${t.id}'),
                              width: double.infinity,
                              height: double.infinity,
                              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                              decoration: BoxDecoration(
                                gradient: LinearGradient(
                                  begin: Alignment.topLeft,
                                  end: Alignment.bottomRight,
                                  colors: [
                                    ink.withValues(alpha: t.incognito ? 0.22 : (p.dark ? 0.16 : 0.12)),
                                    p.dark ? const Color(0xFF141824) : const Color(0xFFF2F5FB),
                                  ],
                                ),
                              ),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  SiteBadge(
                                    host: host,
                                    size: 42,
                                    letter: t.displayTitle,
                                  ),
                                  const SizedBox(height: 8),
                                  Text(
                                    host,
                                    style: TextStyle(
                                      color: p.textSecondary,
                                      fontSize: 11.5,
                                      fontWeight: FontWeight.w500,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ],
                              ),
                            );
                          }

                          final showBadges = grp != null || t.incognito || t.mediaState.playing;
                          return Stack(
                            fit: StackFit.expand,
                            children: [
                              previewBody,
                              if (!t.isHome && t.progress < 0.999)
                                Positioned(
                                  top: 0,
                                  left: 0,
                                  right: 0,
                                  child: FractionallySizedBox(
                                    alignment: Alignment.centerLeft,
                                    widthFactor: t.progress.clamp(0.06, 1.0),
                                    child: Container(height: 2.2, color: accent),
                                  ),
                                ),
                              if (showBadges)
                                Positioned(
                                  left: 6,
                                  right: 6,
                                  bottom: 6,
                                  child: Row(
                                    children: [
                                      if (grp != null)
                                        Flexible(
                                          child: Container(
                                            padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                                            decoration: BoxDecoration(
                                              color: const Color(0xCC0D111C),
                                              borderRadius: BorderRadius.circular(99),
                                              border: Border.all(color: ink.withValues(alpha: 0.65), width: 0.8),
                                            ),
                                            child: Text(
                                              grp.name,
                                              style: const TextStyle(color: Colors.white, fontSize: 10, fontWeight: FontWeight.w600),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                          ),
                                        )
                                      else if (t.incognito)
                                        Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                                          decoration: BoxDecoration(
                                            color: const Color(0xCC1B1228),
                                            borderRadius: BorderRadius.circular(99),
                                            border: Border.all(color: ink.withValues(alpha: 0.55), width: 0.8),
                                          ),
                                          child: Row(
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              AppleIcon(AppleIcons.incognito, size: 11, color: ink),
                                              const SizedBox(width: 4),
                                              Text(
                                                'Private',
                                                style: TextStyle(color: ink, fontSize: 10, fontWeight: FontWeight.w600),
                                              ),
                                            ],
                                          ),
                                        ),
                                      const Spacer(),
                                      if (t.mediaState.playing)
                                        Container(
                                          width: 22,
                                          height: 22,
                                          decoration: BoxDecoration(
                                            shape: BoxShape.circle,
                                            color: const Color(0xCC0D111C),
                                            border: Border.all(color: Colors.white.withValues(alpha: 0.25), width: 0.7),
                                          ),
                                          alignment: Alignment.center,
                                          child: const AppleIcon(AppleIcons.audiotrack, size: 11.5, color: Color(0xFF32ADE6)),
                                        ),
                                    ],
                                  ),
                                ),
                            ],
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
              if (!_selecting)
                Positioned(
                  top: 0,
                  right: 0,
                  child: Semantics(
                    button: true,
                    label: 'Tab options',
                    child: GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        AurexHaptics.tick();
                        final liveIdx = ctrl.tabs.indexWhere((x) => x.id == t.id);
                        if (liveIdx >= 0) _showTabQuickActionSheet(liveIdx, t);
                      },
                      child: SizedBox(
                        width: 40,
                        height: 34,
                        child: Align(
                          alignment: const Alignment(0.15, -0.1),
                          child: AppleIcon(
                            AppleIcons.moreVert,
                            size: 16,
                            color: p.textSecondary,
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
    );
  }

  Widget _buildStartPageMiniPreview(AurexPalette p, Color ink, bool incognito, String label) {
    final bgTop = incognito
        ? const Color(0xFF1A1328)
        : (p.dark ? const Color(0xFF131826) : const Color(0xFFF3F6FC));
    final bgBot = incognito
        ? const Color(0xFF100C1A)
        : (p.dark ? const Color(0xFF0C0F18) : const Color(0xFFE6ECF7));
    final tileColor = p.dark ? Colors.white.withValues(alpha: 0.08) : Colors.black.withValues(alpha: 0.05);
    final rimColor = p.dark ? Colors.white.withValues(alpha: 0.12) : Colors.black.withValues(alpha: 0.07);
    return Container(
      key: ValueKey('home_mini_${incognito ? 'p' : 'n'}'),
      width: double.infinity,
      height: double.infinity,
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [bgTop, bgBot],
        ),
      ),
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          if (incognito)
            AppleIcon(AppleIcons.incognito, size: 22, color: ink)
          else
            Text(
              'Aurex',
              style: TextStyle(
                color: p.textPrimary.withValues(alpha: 0.85),
                fontSize: 15,
                fontWeight: FontWeight.w700,
                letterSpacing: -0.3,
              ),
            ),
          const SizedBox(height: 10),
          Container(
            height: 22,
            width: double.infinity,
            decoration: BoxDecoration(
              color: tileColor,
              borderRadius: BorderRadius.circular(99),
              border: Border.all(color: rimColor, width: 0.7),
            ),
            padding: const EdgeInsets.symmetric(horizontal: 8),
            alignment: Alignment.centerLeft,
            child: Row(
              children: [
                AppleIcon(AppleIcons.search, size: 10, color: p.textTertiary),
                const SizedBox(width: 5),
                Expanded(
                  child: Text(
                    incognito ? 'Private search' : label,
                    style: TextStyle(color: p.textTertiary, fontSize: 9.5),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: List.generate(
              4,
              (i) => Container(
                width: 22,
                height: 22,
                margin: EdgeInsets.only(left: i == 0 ? 0 : 7),
                decoration: BoxDecoration(
                  color: tileColor,
                  borderRadius: BorderRadius.circular(7),
                  border: Border.all(color: rimColor, width: 0.6),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildTabListRow(int tabIdx, Map<int, TabGroup> groupMap, AurexPalette p, Color accent) {
    final ctrl = widget.ctrl;
    final t = ctrl.tabs[tabIdx];
    final isCurrent = tabIdx == ctrl.currentIndex;
    final isSplitSec = ctrl.splitTabId == t.id;
    final grp = t.groupId != null ? groupMap[t.groupId] : null;
    final isSel = _selectedIds.contains(t.id);
    final host = t.isHome ? '' : hostOfUrl(t.url).replaceFirst('www.', '');

    return DragSelectTarget<int>(
      controller: _dragSelect,
      id: t.id,
      child: SwipeTabCard(
        key: ValueKey('tm_list_${t.id}'),
        enabled: !_selecting && !_dragSelect.isDragging,
        canShare: !t.isHome && t.url.startsWith('http'),
        cornerRadius: kCardRadius,
        onClose: () {
          final idx = ctrl.tabs.indexWhere((x) => x.id == t.id);
          if (idx >= 0) ctrl.closeTab(idx);
        },
        onShare: () => NativeBridge.shareText(t.url),
        onShareBlocked: () => ctrl.notify('Start page cannot be shared'),
        child: AnimatedScale(
          scale: isSel ? 0.97 : 1.0,
          duration: AurexMotion.fast,
          curve: AurexMotion.easeSpring,
          child: Stack(
            children: [
              GlowPress(
                radius: kCardRadius,
                haptic: false,
          onTap: () {
            if (_scrollTapGuard) return;
            AurexHaptics.tick();
            if (_selecting) {
              _toggleSel(t.id);
              return;
            }
            _selectTabWithZoom(tabIdx, t, p);
          },
          onLongPress: () {
            if (_userDraggingScroll) return;
            final pre = Set<int>.from(_selectedIds);
            final adding = !isSel;
            setState(() {
              _selecting = true;
              if (adding) _selectedIds.add(t.id); else _selectedIds.remove(t.id);
            });
            _dragSelect.startStroke(t.id, adding: adding, preStrokeSelected: pre);
          },
          child: Container(
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(kCardRadius),
              border: (isSel || isCurrent || isSplitSec)
                  ? Border.all(
                      color: isSel ? accent : (isSplitSec ? _kSplitTabColor : _kCurrentTabColor),
                      width: isSel ? 2.4 : 2.0,
                    )
                  : null,
            ),
            child: GlassSurface(
              radius: kCardRadius - 1.4,
              variant: GlassVariant.grouped,
              useBlur: false,
              tint: isSel ? accent.withValues(alpha: 0.20) : null,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
              child: Row(
                children: [
                  if (_selecting) ...[
                    SelectDot(selected: isSel, accent: accent, size: 20),
                    const SizedBox(width: 10),
                  ],
                  SiteBadge(
                    host: t.isHome ? 'Aurex' : host,
                    size: 36,
                    letter: t.displayTitle,
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            if ((isCurrent || isSplitSec) && !_selecting) ...[
                              Container(
                                width: 7,
                                height: 7,
                                decoration: BoxDecoration(
                                  shape: BoxShape.circle,
                                  color: isCurrent ? _kCurrentTabColor : _kSplitTabColor,
                                ),
                              ),
                              const SizedBox(width: 6),
                            ],
                            Expanded(
                              child: TabTitleMarquee(
                                text: t.displayTitle,
                                style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600),
                              ),
                            ),
                          ],
                        ),
                        Text(
                          grp != null
                              ? '${t.isHome ? ctrl.t('Start page') : host} · ${grp.name}'
                              : (t.isHome ? ctrl.t('Start page') : host),
                          style: TextStyle(color: p.textSecondary, fontSize: 13),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ],
                    ),
                  ),
                  if (!_selecting)
                    const SizedBox(width: 40),
                ],
              ),
            ),
          ),
        ),
              if (!_selecting)
                Positioned(
                  top: 0,
                  bottom: 0,
                  right: 4,
                  child: Center(
                    child: Semantics(
                      button: true,
                      label: 'Tab options',
                      child: GestureDetector(
                        behavior: HitTestBehavior.opaque,
                        onTap: () {
                          AurexHaptics.tick();
                          final liveIdx = ctrl.tabs.indexWhere((x) => x.id == t.id);
                          if (liveIdx >= 0) _showTabQuickActionSheet(liveIdx, t);
                        },
                        child: SizedBox(
                          width: 42,
                          height: 42,
                          child: Center(
                            child: AppleIcon(
                              AppleIcons.moreVert,
                              size: 18,
                              color: p.textSecondary,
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
    );
  }
}

/// Exact iOS 27 `17×17dp` `5dp`-radius gradient monogram badge (`.th2 .tl`).
class _TabMiniBadge extends StatelessWidget {
  final Color color;
  final String letter;

  const _TabMiniBadge({
    required this.color,
    required this.letter,
  });

  @override
  Widget build(BuildContext context) {
    final lit = Color.lerp(color, Colors.white, 0.24)!;
    return Container(
      width: 17,
      height: 17,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(5),
        gradient: LinearGradient(
          begin: const Alignment(-0.35, -1.0),
          end: const Alignment(0.35, 1.0),
          colors: [lit, color],
        ),
      ),
      alignment: Alignment.center,
      child: Text(
        letter,
        style: const TextStyle(
          color: Colors.white,
          fontSize: 9,
          fontWeight: FontWeight.w700,
          height: 1.0,
        ),
      ),
    );
  }
}

