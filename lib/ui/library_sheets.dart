import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/doc_parser.dart';
import '../core/drive_sync.dart';
import '../core/native_bridge.dart';
import '../engine/aurex_web_engine.dart';
import 'aurex_player_screen.dart';
import 'doc_viewer_screen.dart';
import 'glass_theme.dart';
import 'privacy_dashboard_sheet.dart';
import 'private_pin_overlay.dart';
import 'reader_view_screen.dart';
import 'sessions_sheet.dart';
import 'shortcuts_sheet.dart';
import 'userscripts_sheet.dart';

/// Visual Liquid Glass Tab Switcher (Workspaces, Pinned Tabs, Private Tabs & Reopen Closed Tab).
Future<void> showTabSwitcherSheet(BuildContext context, BrowserController controller) async {
  var showPrivate = controller.activeTab.isPrivate;
  final tabSearchCtrl = TextEditingController();
  var tabQuery = '';

  Future<void> promptNewWorkspace(BuildContext ctx) async {
    final p = AurexPalette.of(ctx);
    final nameCtrl = TextEditingController();
    var chosenColor = 0xFF0A84FF;
    const swatches = [0xFF0A84FF, 0xFF30D158, 0xFFAF52DE, 0xFFFF9F0A, 0xFF32ADE6, 0xFFFF453A];
    try {
      await showDialog<void>(
        context: ctx,
        builder: (dCtx) => StatefulBuilder(
          builder: (dCtx, setDlg) => AlertDialog(
            backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
            title: Text('New Workspace', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
            content: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                TextField(
                  controller: nameCtrl,
                  autofocus: true,
                  style: TextStyle(color: p.textPrimary),
                  decoration: InputDecoration(
                    labelText: 'Workspace name (e.g. Research, Work)',
                    labelStyle: TextStyle(color: p.textSecondary),
                  ),
                ),
                const SizedBox(height: 14),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: swatches.map((cVal) {
                    final sel = chosenColor == cVal;
                    return GestureDetector(
                      onTap: () => setDlg(() => chosenColor = cVal),
                      child: Container(
                        width: 28,
                        height: 28,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          color: Color(cVal),
                          border: Border.all(
                            color: sel ? Colors.white : Colors.transparent,
                            width: 2.5,
                          ),
                        ),
                      ),
                    );
                  }).toList(),
                ),
              ],
            ),
            actions: [
              TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
              TextButton(
                onPressed: () {
                  final n = nameCtrl.text.trim();
                  if (n.isNotEmpty) controller.addWorkspace(n, chosenColor);
                  Navigator.pop(dCtx);
                },
                child: Text('Create', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
              ),
            ],
          ),
        ),
      );
    } finally {
      nameCtrl.dispose();
    }
  }

  try {
  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        return AnimatedBuilder(
          animation: controller,
          builder: (ctx, _) {
            final p = AurexPalette.of(ctx);
            final mq = MediaQuery.of(ctx);
            final baseList = showPrivate ? controller.privateTabs : controller.workspaceNormalTabs;
            final list = tabQuery.isEmpty
                ? baseList
                : baseList
                    .where((t) =>
                        t.title.toLowerCase().contains(tabQuery) ||
                        t.url.toLowerCase().contains(tabQuery))
                    .toList(growable: false);

            return Padding(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
              child: ConstrainedBox(
                constraints: BoxConstraints(maxHeight: mq.size.height * 0.84),
                child: GlassCard(
                  radius: AurexRadii.window,
                  optical: true,
                  opacityOverride: p.dark ? 0.90 : 0.95,
                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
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
                      Row(
                        children: [
                          Expanded(
                            child: GlassSegmented(
                              options: [
                                '${controller.activeWorkspace.name} (${controller.workspaceNormalTabs.length})',
                                'Private (${controller.privateTabs.length})',
                              ],
                              selectedIndex: showPrivate ? 1 : 0,
                              onSelected: (i) => setSheetState(() => showPrivate = i == 1),
                            ),
                          ),
                          const SizedBox(width: 6),
                          GlassIconButton(
                            icon: Icons.layers_rounded,
                            size: 40,
                            iconSize: 19,
                            tint: p.indigo,
                            tooltip: 'Saved Sessions',
                            onTap: () {
                              Navigator.pop(ctx);
                              showSavedSessionsSheet(
                                context,
                                controller,
                                onToast: (m) => ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(m))),
                              );
                            },
                          ),
                          const SizedBox(width: 6),
                          GlassIconButton(
                            icon: Icons.add_rounded,
                            size: 40,
                            iconSize: 22,
                            accent: true,
                            onTap: () {
                              controller.openNewTab(isPrivate: showPrivate);
                              Navigator.pop(ctx);
                            },
                          ),
                        ],
                      ),

                      // Workspace Pills (when viewing normal tabs)
                      if (!showPrivate) ...[
                        const SizedBox(height: 10),
                        SizedBox(
                          height: 32,
                          child: ListView(
                            scrollDirection: Axis.horizontal,
                            children: [
                              ...controller.workspaces.map((ws) {
                                final sel = ws.id == controller.activeWorkspaceId;
                                final col = Color(ws.colorValue);
                                return Padding(
                                  padding: const EdgeInsets.only(right: 6),
                                  child: GestureDetector(
                                    onTap: () => controller.selectWorkspace(ws.id),
                                    onLongPress: controller.workspaces.length > 1
                                        ? () => controller.deleteWorkspace(ws.id)
                                        : null,
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 11),
                                      alignment: Alignment.center,
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: sel ? col : col.withValues(alpha: p.dark ? 0.16 : 0.12),
                                        border: Border.all(color: sel ? Colors.white38 : col.withValues(alpha: 0.35)),
                                      ),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Container(
                                            width: 7,
                                            height: 7,
                                            decoration: BoxDecoration(
                                              shape: BoxShape.circle,
                                              color: sel ? Colors.white : col,
                                            ),
                                          ),
                                          const SizedBox(width: 6),
                                          Text(
                                            ws.name,
                                            style: TextStyle(
                                              color: sel ? Colors.white : p.textPrimary,
                                              fontSize: 12,
                                              fontWeight: sel ? FontWeight.w700 : FontWeight.w600,
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                  ),
                                );
                              }),
                              GestureDetector(
                                onTap: () => promptNewWorkspace(ctx),
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 10),
                                  alignment: Alignment.center,
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(999),
                                    border: Border.all(color: p.separator),
                                  ),
                                  child: Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      Icon(Icons.add_rounded, size: 15, color: p.accent),
                                      const SizedBox(width: 3),
                                      Text('Space', style: TextStyle(color: p.accent, fontSize: 11.5, fontWeight: FontWeight.w700)),
                                    ],
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                      ],

                      const SizedBox(height: 9),
                      // Live Tab Search + Smart Deduplicate & Sort Toolbar
                      Row(
                        children: [
                          Expanded(
                            child: Container(
                              height: 36,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(999),
                                color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                border: Border.all(color: p.separator),
                              ),
                              child: TextField(
                                controller: tabSearchCtrl,
                                onChanged: (v) => setSheetState(() => tabQuery = v.trim().toLowerCase()),
                                style: TextStyle(color: p.textPrimary, fontSize: 13),
                                decoration: InputDecoration(
                                  hintText: 'Filter open tabs…',
                                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 12.8),
                                  prefixIcon: Icon(Icons.search_rounded, size: 17, color: p.textTertiary),
                                  border: InputBorder.none,
                                  contentPadding: const EdgeInsets.symmetric(vertical: 8),
                                ),
                              ),
                            ),
                          ),
                          if (!showPrivate && baseList.length >= 2) ...[
                            const SizedBox(width: 6),
                            GlassIconButton(
                              icon: Icons.filter_none_rounded,
                              size: 36,
                              iconSize: 16,
                              tooltip: 'Close Duplicate Tabs',
                              onTap: () {
                                final removed = controller.deduplicateWorkspaceTabs();
                                ScaffoldMessenger.of(ctx).showSnackBar(
                                  SnackBar(
                                    content: Text(removed > 0
                                        ? 'Closed $removed duplicate tab${removed == 1 ? '' : 's'} ✓'
                                        : 'No duplicate tabs found'),
                                  ),
                                );
                              },
                            ),
                            const SizedBox(width: 5),
                            GlassIconButton(
                              icon: Icons.sort_by_alpha_rounded,
                              size: 36,
                              iconSize: 17,
                              tooltip: 'Sort Tabs by Domain',
                              onTap: () {
                                controller.sortWorkspaceTabsByDomain();
                                ScaffoldMessenger.of(ctx).showSnackBar(
                                  const SnackBar(content: Text('Tabs sorted by domain ✓')),
                                );
                              },
                            ),
                          ],
                        ],
                      ),
                      const SizedBox(height: 10),
                      if (list.isEmpty)
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 34),
                          child: Column(
                            children: [
                              SquircleIcon(
                                icon: showPrivate ? Icons.visibility_off_rounded : Icons.tab_rounded,
                                color: showPrivate ? p.purple : p.accent,
                                size: 46,
                              ),
                              const SizedBox(height: 10),
                              Text(
                                showPrivate ? 'No private tabs open' : 'No open tabs',
                                style: TextStyle(color: p.textSecondary, fontSize: 14),
                              ),
                            ],
                          ),
                        )
                      else
                        Flexible(
                          child: GridView.builder(
                            shrinkWrap: true,
                            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                              crossAxisCount: mq.size.width >= 720 ? 3 : 2,
                              crossAxisSpacing: 10,
                              mainAxisSpacing: 10,
                              childAspectRatio: 1.28,
                            ),
                            itemCount: list.length,
                            itemBuilder: (_, idx) {
                              final t = list[idx];
                              final isActive = t.id == controller.activeTabId;
                              return GlowPress(
                                onTap: () {
                                  controller.selectTab(t.id);
                                  Navigator.pop(ctx);
                                },
                                child: Container(
                                  padding: const EdgeInsets.all(11),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(18),
                                    color: isActive
                                        ? (t.isPrivate ? p.purple : p.accent).withValues(alpha: p.dark ? 0.22 : 0.14)
                                        : (p.dark ? Colors.white.withValues(alpha: 0.06) : const Color(0xFF0F172A).withValues(alpha: 0.05)),
                                    border: Border.all(
                                      color: isActive ? (t.isPrivate ? p.purple : p.accent) : p.separator,
                                      width: isActive ? 1.5 : 0.9,
                                    ),
                                  ),
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        children: [
                                          SiteFaviconAvatar(host: t.host, title: t.title, size: 24, radius: 7),
                                          const SizedBox(width: 7),
                                          Expanded(
                                            child: Text(
                                              t.title,
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(color: p.textPrimary, fontSize: 12.8, fontWeight: FontWeight.w700),
                                            ),
                                          ),
                                          if (t.isSleeping)
                                            Padding(
                                              padding: const EdgeInsets.only(right: 4),
                                              child: Icon(Icons.bedtime_rounded, size: 14, color: p.indigo),
                                            ),
                                          if (!t.isStartPage)
                                            GestureDetector(
                                              onTap: () {
                                                controller.duplicateTab(t.id);
                                                Navigator.pop(ctx);
                                              },
                                              child: Padding(
                                                padding: const EdgeInsets.only(right: 4),
                                                child: Icon(Icons.control_point_duplicate_rounded, size: 15, color: p.textTertiary),
                                              ),
                                            ),
                                          if (!t.isPrivate)
                                            GestureDetector(
                                              onTap: () => controller.togglePinTab(t.id),
                                              child: Padding(
                                                padding: const EdgeInsets.only(right: 4),
                                                child: Icon(
                                                  t.isPinned ? Icons.push_pin_rounded : Icons.push_pin_outlined,
                                                  size: 16,
                                                  color: t.isPinned ? p.warn : p.textTertiary,
                                                ),
                                              ),
                                            ),
                                          GestureDetector(
                                            onTap: () => controller.closeTab(t.id),
                                            child: Icon(Icons.close_rounded, size: 17, color: p.textSecondary),
                                          ),
                                        ],
                                      ),
                                      const Spacer(),
                                      if (!t.isPrivate)
                                        Padding(
                                          padding: const EdgeInsets.only(bottom: 4),
                                          child: GestureDetector(
                                            onTap: () {
                                              final presets = TabGroupTag.presets;
                                              final curIdx = presets.indexWhere((g) => g.name == t.groupTag);
                                              final nextTag = presets[(curIdx + 1) % presets.length].name;
                                              controller.setTabGroupTag(t.id, nextTag);
                                            },
                                            child: Container(
                                              padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                                              decoration: BoxDecoration(
                                                borderRadius: BorderRadius.circular(999),
                                                color: t.groupTag.isEmpty
                                                    ? p.separator
                                                    : Color(TabGroupTag.colorFor(t.groupTag)).withValues(alpha: 0.24),
                                              ),
                                              child: Text(
                                                t.groupTag.isEmpty ? '+ Tag' : t.groupTag,
                                                style: TextStyle(
                                                  color: t.groupTag.isEmpty
                                                      ? p.textTertiary
                                                      : Color(TabGroupTag.colorFor(t.groupTag)),
                                                  fontSize: 9.8,
                                                  fontWeight: FontWeight.w800,
                                                ),
                                              ),
                                            ),
                                          ),
                                        ),
                                      Text(
                                        t.isStartPage ? 'Aurex Start Page' : (t.host.isNotEmpty ? t.host : t.url),
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(color: p.textSecondary, fontSize: 11.2),
                                      ),
                                    ],
                                  ),
                                ),
                              );
                            },
                          ),
                        ),
                      const SizedBox(height: 8),
                      Row(
                        children: [
                          if (list.isNotEmpty)
                            TextButton(
                              onPressed: () {
                                controller.closeAllTabs(privateOnly: showPrivate);
                                Navigator.pop(ctx);
                              },
                              child: Text('Close All', style: TextStyle(color: p.badText, fontWeight: FontWeight.w700)),
                            ),
                          if (!showPrivate && controller.recentlyClosedTabs.isNotEmpty)
                            TextButton.icon(
                              icon: Icon(Icons.restore_rounded, size: 16, color: p.accent),
                              label: Text('Reopen (${controller.recentlyClosedTabs.length})', style: TextStyle(color: p.accent, fontSize: 12.5, fontWeight: FontWeight.w700)),
                              onPressed: () {
                                controller.reopenLastClosedTab();
                                Navigator.pop(ctx);
                              },
                            ),
                          const Spacer(),
                          TextButton(
                            onPressed: () => Navigator.pop(ctx),
                            child: Text('Done', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
            );
          },
        );
      },
    ),
  );
  } finally {
    tabSearchCtrl.dispose();
  }
}

/// Unified Library Sheet:
/// - Bookmarks (Folders + Multi-Select batch delete/move + Drag-to-Reorder)
/// - History (Web History + Video Watch History sub-toggle)
/// - Multi-Part Chunked Downloads (4/16/32 parts)
/// - 1DM-Style Media Sniffer (Play in Aurex Player + Download)
Future<void> showLibrarySheet(
  BuildContext context,
  BrowserController controller, {
  int initialTab = 0, // 0=Bookmarks, 1=History, 2=Downloads, 3=Media
}) async {
  var seg = initialTab.clamp(0, 3);
  var bmSubTab = 0; // 0=Bookmarks, 1=Offline Reading List
  var histSubTab = 0; // 0=Web, 1=Watch History
  var selectedFolder = 'All';
  var multiSelect = false;
  final selectedIds = <String>{};
  final searchCtrl = TextEditingController();
  var q = '';

  Future<void> promptMoveFolder(BuildContext ctx, StateSetter setSheetState) async {
    final p = AurexPalette.of(ctx);
    final ctrl = TextEditingController();
    try {
      final chosen = await showDialog<String>(
        context: ctx,
        builder: (dCtx) => AlertDialog(
          backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
          title: Text('Move ${selectedIds.length} Bookmarks', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
          content: TextField(
            controller: ctrl,
            style: TextStyle(color: p.textPrimary),
            decoration: InputDecoration(
              labelText: 'Folder name (e.g. Work, Dev, Media)',
              labelStyle: TextStyle(color: p.textSecondary),
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
            TextButton(
              onPressed: () => Navigator.pop(dCtx, ctrl.text.trim()),
              child: Text('Move', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
            ),
          ],
        ),
      );
      if (chosen != null && chosen.isNotEmpty) {
        await controller.moveBookmarksToFolder(selectedIds, chosen);
        setSheetState(() {
          selectedIds.clear();
          multiSelect = false;
        });
      }
    } finally {
      ctrl.dispose();
    }
  }

  try {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheetState) {
          return AnimatedBuilder(
            animation: controller,
            builder: (ctx, _) {
              final p = AurexPalette.of(ctx);
              final mq = MediaQuery.of(ctx);
              final availH = (mq.size.height - mq.padding.top - mq.viewInsets.bottom - 24)
                  .clamp(280.0, mq.size.height * 0.86);

              return Padding(
                padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 12),
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: availH),
                  child: GlassCard(
                    radius: AurexRadii.window,
                    optical: true,
                    opacityOverride: p.dark ? 0.90 : 0.95,
                    padding: const EdgeInsets.fromLTRB(16, 12, 16, 14),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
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
                        GlassSegmented(
                          options: const ['Bookmarks', 'History', 'Downloads', 'Media'],
                          selectedIndex: seg,
                          onSelected: (i) => setSheetState(() {
                            seg = i;
                            multiSelect = false;
                            selectedIds.clear();
                          }),
                        ),
                        if (seg == 0 || seg == 1) ...[
                          const SizedBox(height: 10),
                          Container(
                            height: 40,
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                              border: Border.all(color: p.separator),
                            ),
                            child: TextField(
                              controller: searchCtrl,
                              onChanged: (v) => setSheetState(() => q = v.trim().toLowerCase()),
                              style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                              decoration: InputDecoration(
                                hintText: seg == 0 ? 'Search bookmarks…' : 'Search history…',
                                hintStyle: TextStyle(color: p.textTertiary, fontSize: 13.5),
                                prefixIcon: Icon(Icons.search_rounded, size: 18, color: p.textTertiary),
                                border: InputBorder.none,
                                contentPadding: const EdgeInsets.symmetric(vertical: 10),
                              ),
                            ),
                          ),
                        ],

                        // Bookmarks vs Offline Reading List sub-toggle
                        if (seg == 0) ...[
                          const SizedBox(height: 8),
                          GlassSegmented(
                            options: [
                              'Bookmarks (${controller.bookmarks.length})',
                              'Reading List (${controller.readingList.length})',
                            ],
                            selectedIndex: bmSubTab,
                            onSelected: (i) => setSheetState(() {
                              bmSubTab = i;
                              multiSelect = false;
                              selectedIds.clear();
                            }),
                          ),
                        ],

                        // Bookmark Folders + Multi-select toolbar
                        if (seg == 0 && bmSubTab == 0) ...[
                          const SizedBox(height: 8),
                          SizedBox(
                            height: 32,
                            child: ListView(
                              scrollDirection: Axis.horizontal,
                              children: [
                                ...controller.bookmarkFolders.map((folder) {
                                  final sel = selectedFolder == folder;
                                  return Padding(
                                    padding: const EdgeInsets.only(right: 6),
                                    child: GestureDetector(
                                      onTap: () => setSheetState(() => selectedFolder = folder),
                                      child: Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 11),
                                        alignment: Alignment.center,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: sel ? p.accent : p.glass.withValues(alpha: 0.65),
                                          border: Border.all(color: sel ? Colors.white.withValues(alpha: 0.35) : p.separator),
                                        ),
                                        child: Text(
                                          folder,
                                          style: TextStyle(
                                            color: sel ? Colors.white : p.textSecondary,
                                            fontSize: 11.5,
                                            fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                          ),
                                        ),
                                      ),
                                    ),
                                  );
                                }),
                                if (selectedFolder != 'All')
                                  Padding(
                                    padding: const EdgeInsets.only(right: 6),
                                    child: GestureDetector(
                                      onTap: () {
                                        final cnt = controller.openBookmarkFolderInTabs(selectedFolder);
                                        Navigator.pop(ctx);
                                        ScaffoldMessenger.of(context).showSnackBar(
                                          SnackBar(content: Text('Opened $cnt tabs from "$selectedFolder" ✓')),
                                        );
                                      },
                                      child: Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 11),
                                        alignment: Alignment.center,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.good.withValues(alpha: p.dark ? 0.22 : 0.14),
                                          border: Border.all(color: p.good.withValues(alpha: 0.38)),
                                        ),
                                        child: Text(
                                          'Open All',
                                          style: TextStyle(color: p.goodText, fontSize: 11.5, fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                    ),
                                  ),
                                GestureDetector(
                                  onTap: () => setSheetState(() {
                                    multiSelect = !multiSelect;
                                    if (!multiSelect) selectedIds.clear();
                                  }),
                                  child: Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 11),
                                    alignment: Alignment.center,
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(999),
                                      color: multiSelect ? p.warn : Colors.transparent,
                                      border: Border.all(color: multiSelect ? Colors.white38 : p.separator),
                                    ),
                                    child: Text(
                                      multiSelect ? 'Done (${selectedIds.length})' : 'Select',
                                      style: TextStyle(
                                        color: multiSelect ? Colors.white : p.accent,
                                        fontSize: 11.5,
                                        fontWeight: FontWeight.w700,
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          if (multiSelect && selectedIds.isNotEmpty) ...[
                            const SizedBox(height: 8),
                            Row(
                              children: [
                                Expanded(
                                  child: TintedGlassButton(
                                    label: 'Move Folder',
                                    icon: Icons.drive_file_move_rounded,
                                    height: 36,
                                    onTap: () => promptMoveFolder(ctx, setSheetState),
                                  ),
                                ),
                                const SizedBox(width: 8),
                                Expanded(
                                  child: TintedGlassButton(
                                    label: 'Delete (${selectedIds.length})',
                                    icon: Icons.delete_outline_rounded,
                                    color: p.bad,
                                    height: 36,
                                    onTap: () async {
                                      await controller.deleteBookmarksBatch(selectedIds);
                                      setSheetState(() {
                                        selectedIds.clear();
                                        multiSelect = false;
                                      });
                                    },
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ],

                        if (seg == 1) ...[
                          const SizedBox(height: 8),
                          GlassSegmented(
                            options: ['Web (${controller.history.length})', 'Watch History (${controller.watchHistory.length})'],
                            selectedIndex: histSubTab,
                            onSelected: (i) => setSheetState(() => histSubTab = i),
                          ),
                        ],

                        const SizedBox(height: 10),
                        Flexible(
                          child: _buildLibraryTabBody(
                            ctx,
                            controller,
                            seg,
                            bmSubTab,
                            histSubTab,
                            selectedFolder,
                            multiSelect,
                            selectedIds,
                            q,
                            setSheetState,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              );
            },
          );
        },
      ),
    );
  } finally {
    searchCtrl.dispose();
  }
}

Widget _buildLibraryTabBody(
  BuildContext ctx,
  BrowserController controller,
  int seg,
  int bmSubTab,
  int histSubTab,
  String selectedFolder,
  bool multiSelect,
  Set<String> selectedIds,
  String q,
  StateSetter setSheetState,
) {
  final p = AurexPalette.of(ctx);

  // 0: BOOKMARKS & OFFLINE READING LIST
  if (seg == 0 && bmSubTab == 1) {
    final items = controller.readingList.where((r) {
      if (q.isEmpty) return true;
      return r.title.toLowerCase().contains(q) || r.siteName.toLowerCase().contains(q);
    }).toList();
    if (items.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: 30),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            SquircleIcon(icon: Icons.menu_book_rounded, color: p.teal, size: 46),
            const SizedBox(height: 10),
            Text('Reading List is empty', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700)),
            const SizedBox(height: 4),
            Text(
              'Tap "Read Later" in the Site Shield or Menu to save articles 100% offline.',
              textAlign: TextAlign.center,
              style: TextStyle(color: p.textSecondary, fontSize: 12),
            ),
          ],
        ),
      );
    }
    return ListView.builder(
      shrinkWrap: true,
      itemCount: items.length,
      itemBuilder: (_, idx) {
        final r = items[idx];
        return Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: GlassCard(
            radius: 16,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
            onTap: () {
              Navigator.pop(ctx);
              Navigator.push(
                ctx,
                MaterialPageRoute(
                  builder: (_) => ReaderViewScreen(
                    article: r.toArticle(),
                    glowStrength: controller.bgGlow,
                  ),
                ),
              );
            },
            child: Row(
              children: [
                SquircleIcon(
                  icon: r.isRead ? Icons.check_circle_rounded : Icons.menu_book_rounded,
                  color: r.isRead ? p.good : p.teal,
                  size: 34,
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        r.title,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: r.isRead ? p.textSecondary : p.textPrimary,
                          fontSize: 13.8,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                      Text(
                        '${r.siteName.isNotEmpty ? '${r.siteName} · ' : ''}${r.readMinutes} min · Offline',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  icon: Icon(
                    r.isRead ? Icons.mark_email_unread_outlined : Icons.done_rounded,
                    color: p.accent,
                    size: 19,
                  ),
                  tooltip: r.isRead ? 'Mark Unread' : 'Mark Read',
                  onPressed: () => controller.toggleReadingListRead(r.id),
                ),
                IconButton(
                  icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 19),
                  onPressed: () => controller.deleteReadingListItem(r.id),
                ),
              ],
            ),
          ),
        );
      },
    );
  }

  if (seg == 0) {
    final items = controller.bookmarks.where((b) {
      if (selectedFolder != 'All' && b.folder != selectedFolder) return false;
      if (q.isEmpty) return true;
      return b.title.toLowerCase().contains(q) || b.url.toLowerCase().contains(q) || b.folder.toLowerCase().contains(q);
    }).toList();
    if (items.isEmpty) {
      return Center(child: Text('No bookmarks here', style: TextStyle(color: p.textTertiary)));
    }
    final canReorder = q.isEmpty && selectedFolder == 'All' && !multiSelect;
    return ReorderableListView.builder(
      shrinkWrap: true,
      buildDefaultDragHandles: canReorder,
      itemCount: items.length,
      onReorder: (o, n) {
        if (canReorder) controller.reorderBookmarks(o, n);
      },
      itemBuilder: (_, idx) {
        final b = items[idx];
        final checked = selectedIds.contains(b.id);
        return Padding(
          key: ValueKey('bm_${b.id}'),
          padding: const EdgeInsets.only(bottom: 8),
          child: GlassCard(
            radius: 16,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
            onLongPress: () => setSheetState(() {
              multiSelect = true;
              selectedIds.add(b.id);
            }),
            onTap: () {
              if (multiSelect) {
                setSheetState(() {
                  if (checked) {
                    selectedIds.remove(b.id);
                  } else {
                    selectedIds.add(b.id);
                  }
                });
                return;
              }
              controller.navigateActive(b.url);
              Navigator.pop(ctx);
            },
            child: Row(
              children: [
                if (multiSelect) ...[
                  Icon(
                    checked ? Icons.check_circle_rounded : Icons.radio_button_unchecked_rounded,
                    color: checked ? p.accent : p.textTertiary,
                    size: 22,
                  ),
                  const SizedBox(width: 10),
                ],
                SiteFaviconAvatar(host: b.host, title: b.title, size: 34, radius: 10),
                const SizedBox(width: 10),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(b.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600)),
                      Text('${b.folder} · ${b.host}', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                    ],
                  ),
                ),
                if (!multiSelect)
                  IconButton(
                    icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 19),
                    onPressed: () => controller.deleteBookmark(b.id),
                  ),
              ],
            ),
          ),
        );
      },
    );
  }

  // 1: HISTORY & VIDEO WATCH HISTORY
  if (seg == 1) {
    if (histSubTab == 1) {
      final wItems = controller.watchHistory.where((w) {
        if (q.isEmpty) return true;
        return w.title.toLowerCase().contains(q) || w.url.toLowerCase().contains(q);
      }).toList();
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (controller.watchHistory.isNotEmpty)
            Align(
              alignment: Alignment.centerRight,
              child: TextButton(
                onPressed: () => controller.clearWatchHistory(),
                child: Text('Clear Watch History', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
              ),
            ),
          if (wItems.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 28),
              child: Text('No watched videos yet', style: TextStyle(color: p.textTertiary)),
            )
          else
            Flexible(
              child: ListView.builder(
                shrinkWrap: true,
                itemCount: wItems.length,
                itemBuilder: (_, idx) {
                  final w = wItems[idx];
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 8),
                    child: GlassCard(
                      radius: 16,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                      onTap: () {
                        Navigator.pop(ctx);
                        Navigator.push(
                          ctx,
                          MaterialPageRoute(
                            builder: (_) => AurexPlayerScreen(
                              controller: controller,
                              mediaUrl: w.url,
                              title: w.title,
                              kind: w.kind,
                              isPrivate: controller.activeTab.isPrivate,
                              startPositionSec: w.positionSec,
                            ),
                          ),
                        );
                      },
                      child: Row(
                        children: [
                          SquircleIcon(icon: Icons.play_arrow_rounded, color: p.purple, size: 34),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(w.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600)),
                                const SizedBox(height: 4),
                                ClipRRect(
                                  borderRadius: BorderRadius.circular(999),
                                  child: LinearProgressIndicator(
                                    value: w.progress,
                                    minHeight: 4,
                                    backgroundColor: p.separator,
                                    valueColor: AlwaysStoppedAnimation(p.purple),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 8),
                          Icon(Icons.play_circle_outline_rounded, color: p.accent, size: 22),
                        ],
                      ),
                    ),
                  );
                },
              ),
            ),
        ],
      );
    }

    final items = controller.history.where((h) {
      if (q.isEmpty) return true;
      return h.title.toLowerCase().contains(q) || h.url.toLowerCase().contains(q);
    }).toList();
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (controller.history.isNotEmpty)
          Align(
            alignment: Alignment.centerRight,
            child: TextButton(
              onPressed: () => controller.clearHistory(),
              child: Text('Clear History', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
            ),
          ),
        if (items.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 28),
            child: Text('No browsing history', style: TextStyle(color: p.textTertiary)),
          )
        else
          Flexible(
            child: ListView.builder(
              shrinkWrap: true,
              itemCount: items.length,
              itemBuilder: (_, idx) {
                final h = items[idx];
                return Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: GlassCard(
                    radius: 16,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                    onTap: () {
                      controller.navigateActive(h.url);
                      Navigator.pop(ctx);
                    },
                    child: Row(
                      children: [
                        SiteFaviconAvatar(host: h.host, title: h.title, size: 32, radius: 9),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(h.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600)),
                              Text(h.url, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                        IconButton(
                          icon: Icon(Icons.close_rounded, color: p.textTertiary, size: 18),
                          onPressed: () => controller.removeHistoryEntry(h.id),
                        ),
                      ],
                    ),
                  ),
                );
              },
            ),
          ),
      ],
    );
  }

  // 2: MULTI-PART CHUNKED DOWNLOADS (+ Manual Direct URL Downloader)
  if (seg == 2) {
    final items = controller.downloads;
    Future<void> promptDirectUrlDownload() async {
      final urlCtrl = TextEditingController(text: 'https://');
      final nameCtrl = TextEditingController();
      try {
        await showDialog<void>(
          context: ctx,
          builder: (dCtx) => AlertDialog(
            backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
            title: Text('Add Chunked Download', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
            content: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                TextField(
                  controller: urlCtrl,
                  autofocus: true,
                  style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                  decoration: InputDecoration(
                    labelText: 'Direct File URL (ISO, ZIP, MP4, APK…)',
                    labelStyle: TextStyle(color: p.textSecondary),
                  ),
                ),
                const SizedBox(height: 8),
                TextField(
                  controller: nameCtrl,
                  style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                  decoration: InputDecoration(
                    labelText: 'Custom Filename (optional)',
                    labelStyle: TextStyle(color: p.textSecondary),
                  ),
                ),
              ],
            ),
            actions: [
              TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
              TextButton(
                onPressed: () {
                  final u = urlCtrl.text.trim();
                  if (u.startsWith('http://') || u.startsWith('https://')) {
                    controller.startDownload(
                      u,
                      suggestedName: nameCtrl.text.trim().isNotEmpty ? nameCtrl.text.trim() : null,
                    );
                    Navigator.pop(dCtx);
                    ScaffoldMessenger.of(ctx).showSnackBar(
                      const SnackBar(content: Text('Multi-part chunked download started ✓')),
                    );
                  }
                },
                child: Text('Download', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
              ),
            ],
          ),
        );
      } finally {
        urlCtrl.dispose();
        nameCtrl.dispose();
      }
    }

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Align(
          alignment: Alignment.centerRight,
          child: TextButton.icon(
            icon: Icon(Icons.add_link_rounded, size: 17, color: p.accent),
            label: Text('Add Download URL', style: TextStyle(color: p.accent, fontSize: 12.5, fontWeight: FontWeight.w700)),
            onPressed: promptDirectUrlDownload,
          ),
        ),
        if (items.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 22),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                SquircleIcon(icon: Icons.download_rounded, color: p.accent, size: 46),
                const SizedBox(height: 10),
                Text('No downloads yet', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700)),
                const SizedBox(height: 4),
                Text(
                  'Auto-accelerates files using 4 / 16 / 32 parallel HTTP Range chunks',
                  textAlign: TextAlign.center,
                  style: TextStyle(color: p.textSecondary, fontSize: 12),
                ),
              ],
            ),
          )
        else
          Flexible(
            child: ListView.builder(
              shrinkWrap: true,
              itemCount: items.length,
              itemBuilder: (_, idx) {
        final d = items[idx];
        final isRunning = d.status == DownloadStatus.downloading || d.status == DownloadStatus.queued;
        final isPaused = d.status == DownloadStatus.paused;
        final isDone = d.status == DownloadStatus.completed;
        final speedStr = d.speedBytesPerSec > 0 ? ' · ${DownloadTask.formatBytes(d.speedBytesPerSec.round())}/s' : '';
        final sizeStr = d.totalBytes > 0
            ? '${DownloadTask.formatBytes(d.downloadedBytes)} / ${DownloadTask.formatBytes(d.totalBytes)}'
            : DownloadTask.formatBytes(d.downloadedBytes);

        return Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: GlassCard(
            radius: 16,
            padding: const EdgeInsets.all(12),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    SquircleIcon(
                      icon: isDone ? Icons.check_rounded : Icons.download_rounded,
                      color: isDone ? p.good : p.accent,
                      size: 32,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(d.fileName, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600)),
                          Text('$sizeStr$speedStr · ${d.chunks}x chunks', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                        ],
                      ),
                    ),
                    if (isDone && d.savePath.isNotEmpty) ...[
                      if (RegExp(r'\.(pdf|docx|pptx|xlsx|csv|txt|md)$', caseSensitive: false).hasMatch(d.fileName))
                        IconButton(
                          icon: Icon(Icons.description_rounded, color: p.teal, size: 19),
                          tooltip: 'Open in Offline Doc Viewer',
                          onPressed: () async {
                            try {
                              final f = File(d.savePath);
                              if (!await f.exists()) return;
                              final bytes = await f.readAsBytes();
                              final parsed = OfflineDocParser.parse(d.fileName, bytes);
                              if (!ctx.mounted) return;
                              Navigator.pop(ctx);
                              await Navigator.push(
                                ctx,
                                MaterialPageRoute(
                                  builder: (_) => OfflineDocViewerScreen(
                                    document: parsed,
                                    glowStrength: controller.bgGlow,
                                  ),
                                ),
                              );
                            } catch (_) {}
                          },
                        ),
                      IconButton(
                        icon: Icon(Icons.verified_rounded, color: p.accent, size: 19),
                        tooltip: 'Verify SHA-256 Checksum',
                        onPressed: () async {
                          final hash = await controller.computeDownloadedFileSha256(d.savePath);
                          if (!ctx.mounted) return;
                          if (hash == null) {
                            ScaffoldMessenger.of(ctx).showSnackBar(
                              const SnackBar(content: Text('File not found on disk')),
                            );
                            return;
                          }
                          final expCtrl = TextEditingController();
                          try {
                            await showDialog<void>(
                              context: ctx,
                              builder: (dCtx) => StatefulBuilder(
                                builder: (dCtx, setDlg) {
                                  final exp = expCtrl.text.trim().toLowerCase();
                                  final hasExp = exp.isNotEmpty;
                                  final matched = hasExp && exp == hash.toLowerCase();
                                  return AlertDialog(
                                    backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
                                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
                                    title: Text('SHA-256 Integrity', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
                                    content: Column(
                                      mainAxisSize: MainAxisSize.min,
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(d.fileName, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 12)),
                                        const SizedBox(height: 8),
                                        Container(
                                          padding: const EdgeInsets.all(10),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(12),
                                            color: Colors.black.withValues(alpha: p.dark ? 0.35 : 0.06),
                                          ),
                                          child: SelectableText(
                                            hash,
                                            style: TextStyle(color: p.textPrimary, fontSize: 11.2, fontFamily: 'monospace'),
                                          ),
                                        ),
                                        const SizedBox(height: 10),
                                        TextField(
                                          controller: expCtrl,
                                          onChanged: (_) => setDlg(() {}),
                                          style: TextStyle(color: p.textPrimary, fontSize: 12, fontFamily: 'monospace'),
                                          decoration: InputDecoration(
                                            labelText: 'Paste expected SHA-256 (optional)',
                                            labelStyle: TextStyle(color: p.textSecondary, fontSize: 12),
                                          ),
                                        ),
                                        if (hasExp) ...[
                                          const SizedBox(height: 8),
                                          Text(
                                            matched ? 'VERIFIED MATCH ✓' : 'HASH MISMATCH ✕',
                                            style: TextStyle(
                                              color: matched ? p.goodText : p.badText,
                                              fontSize: 12.5,
                                              fontWeight: FontWeight.w800,
                                            ),
                                          ),
                                        ],
                                      ],
                                    ),
                                    actions: [
                                      TextButton(
                                        onPressed: () {
                                          Clipboard.setData(ClipboardData(text: hash));
                                          ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('SHA-256 copied ✓')));
                                        },
                                        child: Text('Copy Hash', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                                      ),
                                      TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Close')),
                                    ],
                                  );
                                },
                              ),
                            );
                          } finally {
                            expCtrl.dispose();
                          }
                        },
                      ),
                    ],
                    if (isRunning)
                      IconButton(icon: Icon(Icons.pause_rounded, color: p.warn, size: 20), onPressed: () => controller.pauseDownload(d.id))
                    else if (isPaused || d.status == DownloadStatus.failed)
                      IconButton(icon: Icon(Icons.play_arrow_rounded, color: p.good, size: 22), onPressed: () => controller.resumeDownload(d.id)),
                    IconButton(icon: Icon(Icons.close_rounded, color: p.badText, size: 19), onPressed: () => controller.cancelDownload(d.id)),
                  ],
                ),
                if (!isDone) ...[
                  const SizedBox(height: 8),
                  ClipRRect(
                    borderRadius: BorderRadius.circular(999),
                    child: LinearProgressIndicator(
                      value: d.totalBytes > 0 ? d.progress : null,
                      minHeight: 5,
                      backgroundColor: p.separator,
                      valueColor: AlwaysStoppedAnimation(isPaused ? p.warn : p.accent),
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
      ],
    );
  }

  // 3: 1DM-STYLE MEDIA SNIFFER -> PLAY IN AUREX PLAYER OR CHUNKED DOWNLOAD
  final media = controller.activeTab.media;
  if (media.isEmpty) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 32),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          SquircleIcon(icon: Icons.play_circle_outline_rounded, color: p.purple, size: 46),
          const SizedBox(height: 10),
          Text('No video/audio streams detected', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700)),
          const SizedBox(height: 4),
          Text(
            'Play a video on the webpage — Aurex Sniffer detects MP4 / HLS / DASH streams for Aurex Player & Chunked Downloads.',
            textAlign: TextAlign.center,
            style: TextStyle(color: p.textSecondary, fontSize: 12),
          ),
        ],
      ),
    );
  }
  return ListView.builder(
    shrinkWrap: true,
    itemCount: media.length,
    itemBuilder: (_, idx) {
      final m = media[idx];
      return Padding(
        padding: const EdgeInsets.only(bottom: 8),
        child: GlassCard(
          radius: 16,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
          onTap: () {
            Navigator.pop(ctx);
            Navigator.push(
              ctx,
              MaterialPageRoute(
                builder: (_) => AurexPlayerScreen(
                  controller: controller,
                  mediaUrl: m.url,
                  title: m.title,
                  kind: m.kind,
                  isPrivate: controller.activeTab.isPrivate,
                ),
              ),
            );
          },
          child: Row(
            children: [
              SquircleIcon(icon: Icons.play_arrow_rounded, color: p.purple, size: 34),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('${m.kind.toUpperCase()} · ${m.title}', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600)),
                    Text(m.url, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11)),
                  ],
                ),
              ),
              IconButton(
                icon: Icon(Icons.copy_rounded, color: p.textSecondary, size: 18),
                tooltip: 'Copy stream URL',
                onPressed: () {
                  Clipboard.setData(ClipboardData(text: m.url));
                  ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Stream URL copied')));
                },
              ),
              IconButton(
                icon: Icon(Icons.download_rounded, color: p.accent, size: 20),
                tooltip: 'Chunked Download',
                onPressed: () {
                  controller.startDownload(m.url);
                  ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Chunked download started')));
                },
              ),
            ],
          ),
        ),
      );
    },
  );
}

/// Daybreak Liquid Glass Settings Screen (Cloud Backup & Sync, Wallpapers, Toolbar, Privacy, Appearance).
class BrowserSettingsScreen extends StatelessWidget {
  final BrowserController controller;
  const BrowserSettingsScreen({super.key, required this.controller});

  void _toast(BuildContext context, String msg) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(msg),
        behavior: SnackBarBehavior.floating,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        duration: const Duration(seconds: 2),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: controller,
      builder: (context, _) {
        final p = AurexPalette.of(context);
        final connected = controller.isDriveConnected;

        return Scaffold(
          backgroundColor: Colors.transparent,
          body: DaybreakBackdrop(
            glowStrength: controller.bgGlow,
            child: SafeArea(
              bottom: false,
              child: Center(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 680),
                  child: Column(
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
                        child: Row(
                          children: [
                            GlassIconButton(
                              icon: Icons.chevron_left_rounded,
                              size: 42,
                              iconSize: 24,
                              onTap: () => Navigator.pop(context),
                            ),
                            const SizedBox(width: 12),
                            Text(
                              'Settings',
                              style: TextStyle(color: p.textPrimary, fontSize: 23, fontWeight: FontWeight.bold),
                            ),
                          ],
                        ),
                      ),
                      Expanded(
                        child: ListView(
                          padding: const EdgeInsets.fromLTRB(16, 4, 16, 36),
                          physics: const BouncingScrollPhysics(),
                          children: [
                            // GOOGLE DRIVE AXB4 BACKUP & SYNC
                            _Head('GOOGLE DRIVE SYNC & BACKUP (AXB4)'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.all(15),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Row(
                                    children: [
                                      SquircleIcon(
                                        icon: connected ? Icons.cloud_done_rounded : Icons.cloud_queue_rounded,
                                        color: connected ? p.good : p.accent,
                                        size: 38,
                                      ),
                                      const SizedBox(width: 12),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Text(
                                              connected
                                                  ? (controller.syncDisplayName.isNotEmpty ? controller.syncDisplayName : 'Google Drive Connected')
                                                  : 'Google Drive Backup',
                                              style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.bold),
                                            ),
                                            Text(
                                              connected
                                                  ? '${controller.syncEmail} · AES-256-GCM encrypted'
                                                  : 'Sync bookmarks, history & watch history across devices',
                                              style: TextStyle(color: p.textSecondary, fontSize: 12),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ),
                                  const SizedBox(height: 12),
                                  if (!connected)
                                    SizedBox(
                                      width: double.infinity,
                                      child: TintedGlassButton(
                                        label: BrowserDriveSync.isSignInSupported
                                            ? 'Continue with Google'
                                            : 'Use Local .axb4 Backup Below',
                                        icon: Icons.login_rounded,
                                        height: 42,
                                        onTap: BrowserDriveSync.isSignInSupported
                                            ? () async {
                                                final ok = await controller.connectGoogleDrive();
                                                if (context.mounted) {
                                                  _toast(context, ok ? 'Connected & synced with Google Drive ✓' : 'Sign-in cancelled');
                                                }
                                              }
                                            : null,
                                      ),
                                    )
                                  else ...[
                                    Text('Backup Frequency', style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600)),
                                    const SizedBox(height: 6),
                                    GlassSegmented(
                                      options: const ['Live', 'Daily', 'Weekly', 'Manual'],
                                      selectedIndex: BackupFrequency.values.indexOf(controller.backupFrequency),
                                      onSelected: (i) => controller.setBackupFrequency(BackupFrequency.values[i]),
                                    ),
                                    const SizedBox(height: 10),
                                    Row(
                                      children: [
                                        Expanded(
                                          child: TintedGlassButton(
                                            label: controller.isSyncing ? 'Syncing…' : 'Backup',
                                            icon: Icons.cloud_upload_rounded,
                                            height: 40,
                                            onTap: controller.isSyncing
                                                ? null
                                                : () async {
                                                    await controller.drive.ensureAuthorizedInteractive();
                                                    final ok = await controller.backupToDrive();
                                                    if (context.mounted) _toast(context, ok ? 'Backup uploaded ✓' : 'Backup failed');
                                                  },
                                          ),
                                        ),
                                        const SizedBox(width: 8),
                                        Expanded(
                                          child: TintedGlassButton(
                                            label: 'Restore',
                                            icon: Icons.cloud_download_rounded,
                                            color: p.indigo,
                                            height: 40,
                                            onTap: controller.isSyncing
                                                ? null
                                                : () async {
                                                    await controller.drive.ensureAuthorizedInteractive();
                                                    final ok = await controller.restoreFromDrive(force: true);
                                                    if (context.mounted) _toast(context, ok ? 'Restored & merged ✓' : 'No cloud backup found');
                                                  },
                                          ),
                                        ),
                                      ],
                                    ),
                                    const SizedBox(height: 8),
                                    Row(
                                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                      children: [
                                        TextButton(
                                          onPressed: () async {
                                            final ok = await controller.deleteCloudBackup();
                                            if (context.mounted) _toast(context, ok ? 'Cloud backup deleted' : 'Could not delete');
                                          },
                                          child: Text('Delete Cloud Backup', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
                                        ),
                                        TextButton(
                                          onPressed: () async {
                                            await controller.disconnectGoogleDrive();
                                            if (context.mounted) _toast(context, 'Signed out');
                                          },
                                          child: Text('Sign Out', style: TextStyle(color: p.textSecondary, fontSize: 12.5)),
                                        ),
                                      ],
                                    ),
                                  ],
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('START PAGE WALLPAPER'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.all(12),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Wrap(
                                    spacing: 8,
                                    runSpacing: 8,
                                    children: StartWallpaperPreset.values
                                        .where((w) => w != StartWallpaperPreset.custom)
                                        .map((wp) {
                                      final sel = controller.wallpaperPreset == wp;
                                      return GlowPress(
                                        onTap: () => controller.setWallpaperPreset(wp),
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(999),
                                            color: sel ? p.accent : p.glass.withValues(alpha: 0.7),
                                            border: Border.all(color: sel ? Colors.white38 : p.separator),
                                          ),
                                          child: Text(
                                            wp.label,
                                            style: TextStyle(
                                              color: sel ? Colors.white : p.textPrimary,
                                              fontSize: 12.5,
                                              fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                            ),
                                          ),
                                        ),
                                      );
                                    }).toList(),
                                  ),
                                  const SizedBox(height: 10),
                                  SizedBox(
                                    width: double.infinity,
                                    child: GlowPress(
                                      onTap: () async {
                                        final picked = await NativeBridge.pickFile(mime: 'image/*');
                                        if (picked == null) return;
                                        await controller.setCustomWallpaper(picked.bytes);
                                        if (context.mounted) _toast(context, 'Custom wallpaper applied ✓');
                                      },
                                      child: Container(
                                        height: 38,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.accent.withValues(alpha: 0.16),
                                        ),
                                        alignment: Alignment.center,
                                        child: Text(
                                          controller.wallpaperPreset == StartWallpaperPreset.custom
                                              ? 'Change Custom Wallpaper Photo'
                                              : 'Pick Custom Photo Wallpaper',
                                          style: TextStyle(color: p.accent, fontSize: 13, fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('PRIVACY TELEMETRY'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
                              child: Row(
                                children: [
                                  Expanded(
                                    child: _MetricStat(
                                      value: '${controller.totalAdsBlocked}',
                                      label: 'Ads Blocked',
                                      color: p.goodText,
                                    ),
                                  ),
                                  Container(width: 0.7, height: 34, color: p.separator),
                                  Expanded(
                                    child: _MetricStat(
                                      value: '${controller.totalTrackersStripped}',
                                      label: 'URLs Cleaned',
                                      color: p.teal,
                                    ),
                                  ),
                                  Container(width: 0.7, height: 34, color: p.separator),
                                  Expanded(
                                    child: _MetricStat(
                                      value: '${controller.totalHttpsUpgrades}',
                                      label: 'HTTPS Upgrades',
                                      color: p.accent,
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('PRIVACY, PLAYER & TOOLBAR'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  _RowTile(
                                    icon: Icons.shield_rounded,
                                    color: p.good,
                                    title: 'Aurex Ad & Tracker Shield',
                                    subtitle: '${controller.totalAdsBlocked} ads & trackers blocked',
                                    trailing: GlassToggle(
                                      value: controller.adBlockEnabled,
                                      onChanged: (v) => controller.setAdBlockEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.https_rounded,
                                    color: p.accent,
                                    title: 'HTTPS-Only Auto Upgrade',
                                    subtitle: 'Upgrades public http:// links to https:// (skips localhost/LAN)',
                                    trailing: GlassToggle(
                                      value: controller.httpsOnlyMode,
                                      onChanged: (v) => controller.setHttpsOnlyMode(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      if (controller.hasPrivateLock) {
                                        await controller.clearPrivatePin();
                                        if (context.mounted) _toast(context, 'Private Tabs PIN lock disabled');
                                      } else {
                                        await showPrivatePinSetupDialog(
                                          context,
                                          controller,
                                          onToast: (m) => _toast(context, m),
                                        );
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.lock_rounded,
                                      color: p.purple,
                                      title: 'Private Tabs PIN Lock',
                                      subtitle: controller.hasPrivateLock
                                          ? 'Active · Auto-locks when leaving Private tabs'
                                          : 'Protect Private tabs with a 4-6 digit PIN',
                                      trailingText: controller.hasPrivateLock ? 'Disable' : 'Set PIN',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.fingerprint_rounded,
                                    color: p.purple,
                                    title: 'Anti-Fingerprinting & GPC',
                                    subtitle: 'Hardens hardware/battery/beacon tracking APIs',
                                    trailing: GlassToggle(
                                      value: controller.antiFingerprintEnabled,
                                      onChanged: (v) => controller.setAntiFingerprintEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.link_off_rounded,
                                    color: p.teal,
                                    title: 'Strip URL Tracking Params',
                                    subtitle: 'Auto-removes utm_*, fbclid, gclid & si trackers',
                                    trailing: GlassToggle(
                                      value: controller.stripTrackingParamsEnabled,
                                      onChanged: (v) => controller.setStripTrackingParamsEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.bedtime_rounded,
                                    color: p.indigo,
                                    title: 'Tab Memory Saver',
                                    subtitle: '${controller.awakeWebTabsCount} awake · ${controller.sleepingTabsCount} sleeping tabs',
                                    trailing: GlassToggle(
                                      value: controller.memorySaverEnabled,
                                      onChanged: (v) => controller.setMemorySaverEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () => showUserscriptsSheet(context, controller),
                                    child: _RowTile(
                                      icon: Icons.extension_rounded,
                                      color: p.purple,
                                      title: 'Userscripts & Custom CSS',
                                      subtitle: '${controller.userscripts.where((s) => s.enabled).length} enabled page scripts',
                                      trailingText: 'Manage',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.auto_awesome_rounded,
                                    color: p.accent,
                                    title: 'Smart Search Suggestions',
                                    subtitle: 'Live autocomplete in Omnibar (never in Private tabs)',
                                    trailing: GlassToggle(
                                      value: controller.searchSuggestionsEnabled,
                                      onChanged: (v) => controller.setSearchSuggestionsEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.dark_mode_rounded,
                                    color: p.indigo,
                                    title: 'Force Dark Mode on Websites',
                                    subtitle: 'Smart dark CSS preserving photos & videos',
                                    trailing: GlassToggle(
                                      value: controller.forceDarkWeb,
                                      onChanged: (v) => controller.setForceDarkWeb(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.play_circle_fill_rounded,
                                    color: p.purple,
                                    title: 'Built-in Aurex Media Player',
                                    subtitle: 'Gesture brightness/volume/seek & PiP',
                                    trailing: GlassToggle(
                                      value: controller.builtInPlayerEnabled,
                                      onChanged: (v) => controller.setBuiltInPlayerEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.home_rounded,
                                    color: p.teal,
                                    title: 'Show Home Button in Pill',
                                    subtitle: 'Quick 1-tap return to Start Page',
                                    trailing: GlassToggle(
                                      value: controller.showHomeButton,
                                      onChanged: (v) => controller.setShowHomeButton(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.compress_rounded,
                                    color: p.accent,
                                    title: 'Compact Navigation Pill',
                                    subtitle: 'Slimmer address bar for maximum viewport',
                                    trailing: GlassToggle(
                                      value: controller.compactNavPill,
                                      onChanged: (v) => controller.setCompactNavPill(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.vertical_align_top_rounded,
                                    color: p.teal,
                                    title: 'Top Address Bar (Mobile)',
                                    subtitle: 'Switch between classic Top bar & floating Bottom pill',
                                    trailing: GlassToggle(
                                      value: controller.topAddressBarMobile,
                                      onChanged: (v) => controller.setTopAddressBarMobile(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.widgets_rounded,
                                    color: p.accent,
                                    title: 'Start Page Widgets',
                                    subtitle: 'Greeting, Clipboard URL detector & Shield stats',
                                    trailing: GlassToggle(
                                      value: controller.startPageWidgetsEnabled,
                                      onChanged: (v) => controller.setStartPageWidgetsEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () => showShortcutsSheet(context),
                                    child: _RowTile(
                                      icon: Icons.keyboard_rounded,
                                      color: p.indigo,
                                      title: 'Shortcuts & Gestures',
                                      subtitle: 'View all 20+ desktop shortcuts & touch gestures',
                                      trailingText: 'View',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final ok = await controller.openAurexVault();
                                      if (context.mounted && !ok) {
                                        _toast(context, 'Install Aurex Vault app for 1-tap autofill');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.key_rounded,
                                      color: p.indigo,
                                      title: 'Aurex Vault Password Manager',
                                      subtitle: controller.aurexVaultInstalled
                                          ? 'Installed · Tap to open Vault'
                                          : 'Uses Android Autofill / Desktop Extension',
                                      trailingText: controller.aurexVaultInstalled ? 'Connected' : 'Ready',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () => showPrivacyDashboardSheet(
                                      context,
                                      controller,
                                      onToast: (m) => _toast(context, m),
                                    ),
                                    child: _RowTile(
                                      icon: Icons.verified_user_rounded,
                                      color: p.good,
                                      title: 'Privacy Audit & Clear Data',
                                      subtitle: 'Blocked domains log & selective cache/history wipe',
                                      trailingText: '${controller.recentBlockedLogs.length} log',
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('CUSTOM ADBLOCK FILTER DOMAINS'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.all(12),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  if (controller.customBlockHosts.isEmpty)
                                    Text(
                                      'Block any extra ad or distraction domain across all tabs (synced in AXB4 backup).',
                                      style: TextStyle(color: p.textSecondary, fontSize: 12.2),
                                    )
                                  else
                                    Wrap(
                                      spacing: 6,
                                      runSpacing: 6,
                                      children: controller.customBlockHosts.map((dom) {
                                        return Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(999),
                                            color: p.bad.withValues(alpha: p.dark ? 0.22 : 0.12),
                                            border: Border.all(color: p.bad.withValues(alpha: 0.35)),
                                          ),
                                          child: Row(
                                            mainAxisSize: MainAxisSize.min,
                                            children: [
                                              Text(dom, style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600)),
                                              const SizedBox(width: 5),
                                              GestureDetector(
                                                onTap: () => controller.removeCustomBlockHost(dom),
                                                child: Icon(Icons.close_rounded, size: 14, color: p.badText),
                                              ),
                                            ],
                                          ),
                                        );
                                      }).toList(),
                                    ),
                                  const SizedBox(height: 10),
                                  SizedBox(
                                    width: double.infinity,
                                    child: GlowPress(
                                      onTap: () async {
                                        final domCtrl = TextEditingController();
                                        try {
                                          final added = await showDialog<String>(
                                            context: context,
                                            builder: (dCtx) => AlertDialog(
                                              backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
                                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
                                              title: Text('Add Blocked Domain', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
                                              content: TextField(
                                                controller: domCtrl,
                                                autofocus: true,
                                                style: TextStyle(color: p.textPrimary),
                                                decoration: InputDecoration(
                                                  labelText: 'e.g. ads.example.com',
                                                  labelStyle: TextStyle(color: p.textSecondary),
                                                ),
                                              ),
                                              actions: [
                                                TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
                                                TextButton(
                                                  onPressed: () => Navigator.pop(dCtx, domCtrl.text.trim()),
                                                  child: Text('Block', style: TextStyle(color: p.badText, fontWeight: FontWeight.w700)),
                                                ),
                                              ],
                                            ),
                                          );
                                          if (added != null && added.isNotEmpty) {
                                            await controller.addCustomBlockHost(added);
                                            if (context.mounted) _toast(context, 'Added $added to custom blocklist ✓');
                                          }
                                        } finally {
                                          domCtrl.dispose();
                                        }
                                      },
                                      child: Container(
                                        height: 36,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.accent.withValues(alpha: 0.16),
                                        ),
                                        alignment: Alignment.center,
                                        child: Text(
                                          '+ Add Domain to Blocklist',
                                          style: TextStyle(color: p.accent, fontSize: 12.8, fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('CUSTOM QUICK-BANGS (!SHORTCUTS)'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.all(12),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Wrap(
                                    spacing: 6,
                                    runSpacing: 6,
                                    children: controller.customBangs.map((cb) {
                                      return Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.accent.withValues(alpha: p.dark ? 0.20 : 0.12),
                                          border: Border.all(color: p.accent.withValues(alpha: 0.35)),
                                        ),
                                        child: Row(
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            Text('${cb.trigger} · ${cb.label}', style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600)),
                                            const SizedBox(width: 5),
                                            GestureDetector(
                                              onTap: () => controller.deleteCustomBang(cb.id),
                                              child: Icon(Icons.close_rounded, size: 14, color: p.textSecondary),
                                            ),
                                          ],
                                        ),
                                      );
                                    }).toList(),
                                  ),
                                  const SizedBox(height: 10),
                                  SizedBox(
                                    width: double.infinity,
                                    child: GlowPress(
                                      onTap: () async {
                                        final trigCtrl = TextEditingController();
                                        final lblCtrl = TextEditingController();
                                        final urlCtrl = TextEditingController(text: 'https://');
                                        try {
                                          await showDialog<void>(
                                            context: context,
                                            builder: (dCtx) => AlertDialog(
                                              backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
                                              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
                                              title: Text('Add Custom !Bang', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
                                              content: Column(
                                                mainAxisSize: MainAxisSize.min,
                                                children: [
                                                  TextField(
                                                    controller: trigCtrl,
                                                    autofocus: true,
                                                    style: TextStyle(color: p.textPrimary),
                                                    decoration: InputDecoration(labelText: 'Trigger (e.g. !npm)', labelStyle: TextStyle(color: p.textSecondary)),
                                                  ),
                                                  const SizedBox(height: 8),
                                                  TextField(
                                                    controller: lblCtrl,
                                                    style: TextStyle(color: p.textPrimary),
                                                    decoration: InputDecoration(labelText: 'Name (e.g. npmjs)', labelStyle: TextStyle(color: p.textSecondary)),
                                                  ),
                                                  const SizedBox(height: 8),
                                                  TextField(
                                                    controller: urlCtrl,
                                                    style: TextStyle(color: p.textPrimary),
                                                    decoration: InputDecoration(labelText: 'URL Template with {q}', labelStyle: TextStyle(color: p.textSecondary)),
                                                  ),
                                                ],
                                              ),
                                              actions: [
                                                TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
                                                TextButton(
                                                  onPressed: () async {
                                                    await controller.addCustomBang(
                                                      trigger: trigCtrl.text,
                                                      label: lblCtrl.text,
                                                      urlTemplate: urlCtrl.text,
                                                    );
                                                    if (dCtx.mounted) Navigator.pop(dCtx);
                                                  },
                                                  child: Text('Add', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                                                ),
                                              ],
                                            ),
                                          );
                                        } finally {
                                          trigCtrl.dispose();
                                          lblCtrl.dispose();
                                          urlCtrl.dispose();
                                        }
                                      },
                                      child: Container(
                                        height: 36,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.accent.withValues(alpha: 0.16),
                                        ),
                                        alignment: Alignment.center,
                                        child: Text(
                                          '+ Add Custom !Bang Shortcut',
                                          style: TextStyle(color: p.accent, fontSize: 12.8, fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('SEARCH ENGINE'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: const EdgeInsets.all(12),
                              child: Wrap(
                                spacing: 8,
                                runSpacing: 8,
                                children: SearchEngine.values.map((se) {
                                  final sel = controller.searchEngine == se;
                                  return GlowPress(
                                    onTap: () => controller.setSearchEngine(se),
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: sel ? p.accent : p.glass.withValues(alpha: p.dark ? 0.6 : 0.8),
                                        border: Border.all(color: sel ? Colors.white.withValues(alpha: 0.35) : p.separator),
                                      ),
                                      child: Text(
                                        se.label,
                                        style: TextStyle(
                                          color: sel ? Colors.white : p.textPrimary,
                                          fontSize: 13,
                                          fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                        ),
                                      ),
                                    ),
                                  );
                                }).toList(),
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('APPEARANCE & LOCAL BACKUP'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text('Theme', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                        const SizedBox(height: 8),
                                        GlassSegmented(
                                          options: const ['Auto', 'Light', 'Dark'],
                                          selectedIndex: controller.themeMode,
                                          onSelected: (i) => controller.setThemeMode(i),
                                        ),
                                      ],
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text('Accent Color', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                        const SizedBox(height: 9),
                                        Row(
                                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                          children: AurexAccentPreset.presets.map((preset) {
                                            final sel = controller.accentColorValue == preset.colorValue;
                                            final col = Color(preset.colorValue);
                                            return GestureDetector(
                                              onTap: () => controller.setAccentColorValue(preset.colorValue),
                                              child: Column(
                                                mainAxisSize: MainAxisSize.min,
                                                children: [
                                                  Container(
                                                    width: 32,
                                                    height: 32,
                                                    decoration: BoxDecoration(
                                                      shape: BoxShape.circle,
                                                      color: col,
                                                      border: Border.all(
                                                        color: sel ? Colors.white : Colors.transparent,
                                                        width: 2.6,
                                                      ),
                                                      boxShadow: sel
                                                          ? [BoxShadow(color: col.withValues(alpha: 0.55), blurRadius: 10)]
                                                          : null,
                                                    ),
                                                    child: sel ? const Icon(Icons.check_rounded, size: 17, color: Colors.white) : null,
                                                  ),
                                                  const SizedBox(height: 4),
                                                  Text(
                                                    preset.name,
                                                    style: TextStyle(
                                                      color: sel ? p.textPrimary : p.textSecondary,
                                                      fontSize: 10.5,
                                                      fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                                    ),
                                                  ),
                                                ],
                                              ),
                                            );
                                          }).toList(),
                                        ),
                                      ],
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text('Blue-Light Night Filter', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                        const SizedBox(height: 8),
                                        GlassSegmented(
                                          options: const ['Off', 'Subtle', 'Warm', 'Deep'],
                                          selectedIndex: NightFilterPreset.values.indexOf(controller.nightFilterPreset),
                                          onSelected: (i) => controller.setNightFilterPreset(NightFilterPreset.values[i]),
                                        ),
                                      ],
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(16, 10, 16, 8),
                                    child: Column(
                                      children: [
                                        Row(
                                          children: [
                                            SquircleIcon(icon: Icons.auto_awesome_rounded, color: p.purple),
                                            const SizedBox(width: 12),
                                            Expanded(child: Text('Daybreak Glow', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500))),
                                            Text(
                                              controller.bgGlow <= 0.01 ? 'OLED Black' : '${(controller.bgGlow * 100).round()}%',
                                              style: TextStyle(color: p.accent, fontSize: 13.5, fontWeight: FontWeight.w600),
                                            ),
                                          ],
                                        ),
                                        Slider(
                                          value: controller.bgGlow,
                                          min: 0.0,
                                          max: 1.0,
                                          activeColor: p.accent,
                                          inactiveColor: p.separator,
                                          onChanged: (v) => controller.setBgGlow(v),
                                        ),
                                      ],
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final blob = await controller.exportLocalAxb4Backup();
                                      final saved = await NativeBridge.saveFileBytes(
                                        fileName: 'aurex_browser_backup.axb4',
                                        bytes: blob,
                                      );
                                      if (context.mounted && saved != null) {
                                        _toast(context, 'Encrypted .axb4 backup saved ✓');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.upload_file_rounded,
                                      color: p.accent,
                                      title: 'Export Encrypted Backup (.axb4)',
                                      subtitle: 'Bookmarks, history & watch history',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final picked = await NativeBridge.pickFile();
                                      if (picked == null) return;
                                      final ok = await controller.importLocalAxb4Backup(picked.bytes);
                                      if (context.mounted) {
                                        _toast(context, ok ? 'Backup restored & merged ✓' : 'Invalid or mismatched .axb4 file');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.download_rounded,
                                      color: p.good,
                                      title: 'Import Encrypted Backup (.axb4)',
                                      subtitle: 'Merge bookmarks, notes, scripts & watch history',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final html = controller.exportBookmarksHtml();
                                      final saved = await NativeBridge.saveFileBytes(
                                        fileName: 'aurex_bookmarks.html',
                                        bytes: Uint8List.fromList(utf8.encode(html)),
                                        mime: 'text/html',
                                      );
                                      if (context.mounted && saved != null) {
                                        _toast(context, 'Bookmarks HTML exported (${controller.bookmarks.length} items) ✓');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.bookmarks_rounded,
                                      color: p.teal,
                                      title: 'Export Bookmarks (HTML)',
                                      subtitle: 'Standard format for Chrome, Safari, Brave & Firefox',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final picked = await NativeBridge.pickFile(mime: 'text/html');
                                      if (picked == null) return;
                                      final html = utf8.decode(picked.bytes, allowMalformed: true);
                                      final added = await controller.importBookmarksHtml(html);
                                      if (context.mounted) {
                                        _toast(context, added > 0 ? 'Imported $added bookmarks ✓' : 'No new bookmarks found in file');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.file_download_done_rounded,
                                      color: p.indigo,
                                      title: 'Import Bookmarks (HTML)',
                                      subtitle: 'Import Chrome, Brave, Edge, Safari or Firefox HTML',
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('ABOUT'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  const _RowTile(title: 'Version', trailingText: '13.0.0 (Flutter Cross-Platform)'),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  const _RowTile(title: 'Encryption', trailingText: 'AXB4 · AES-256-GCM'),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  const _RowTile(title: 'Creator', trailingText: 'Aman Kumar Patel'),
                                ],
                              ),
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
        );
      },
    );
  }
}

class _MetricStat extends StatelessWidget {
  final String value;
  final String label;
  final Color color;

  const _MetricStat({required this.value, required this.label, required this.color});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(value, style: TextStyle(color: color, fontSize: 19, fontWeight: FontWeight.w800, letterSpacing: -0.4)),
        const SizedBox(height: 2),
        Text(label, style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w600)),
      ],
    );
  }
}

class _Head extends StatelessWidget {
  final String label;
  const _Head(this.label);

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Padding(
      padding: const EdgeInsets.only(left: 14, bottom: 7),
      child: Text(label, style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
    );
  }
}

class _RowTile extends StatelessWidget {
  final IconData? icon;
  final Color? color;
  final String title;
  final String? subtitle;
  final Widget? trailing;
  final String? trailingText;

  const _RowTile({
    this.icon,
    this.color,
    required this.title,
    this.subtitle,
    this.trailing,
    this.trailingText,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
      child: Row(
        children: [
          if (icon != null && color != null) ...[
            SquircleIcon(icon: icon!, color: color!),
            const SizedBox(width: 12),
          ],
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                if (subtitle != null) Text(subtitle!, style: TextStyle(color: p.textSecondary, fontSize: 12)),
              ],
            ),
          ),
          if (trailingText != null) Text(trailingText!, style: TextStyle(color: p.textSecondary, fontSize: 13.5)),
          if (trailing != null) trailing!,
        ],
      ),
    );
  }
}
