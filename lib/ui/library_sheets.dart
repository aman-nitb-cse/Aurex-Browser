import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import '../engine/aurex_web_engine.dart';
import 'aurex_player_screen.dart';
import 'glass_theme.dart';

/// Tab Switcher Sheet (Normal & Private tabs — crisp Liquid Glass cards).
Future<void> showTabSwitcherSheet(BuildContext context, BrowserController controller) async {
  var showPrivate = controller.activeTab.isPrivate;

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
            final list = showPrivate ? controller.privateTabs : controller.normalTabs;

            return Padding(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
              child: ConstrainedBox(
                constraints: BoxConstraints(maxHeight: mq.size.height * 0.82),
                child: GlassCard(
                  radius: AurexRadii.window,
                  optical: true,
                  opacityOverride: p.dark ? 0.90 : 0.95,
                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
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
                                'Tabs (${controller.normalTabs.length})',
                                'Private (${controller.privateTabs.length})',
                              ],
                              selectedIndex: showPrivate ? 1 : 0,
                              onSelected: (i) => setSheetState(() => showPrivate = i == 1),
                            ),
                          ),
                          const SizedBox(width: 8),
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
                      const SizedBox(height: 12),
                      if (list.isEmpty)
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 34),
                          child: Column(
                            children: [
                              SquircleIcon(icon: Icons.visibility_off_rounded, color: p.purple, size: 46),
                              const SizedBox(height: 10),
                              Text(
                                'No Private Tabs Open',
                                style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.bold),
                              ),
                              const SizedBox(height: 6),
                              Text(
                                'Private tabs never save history or cookies.',
                                style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                              ),
                              const SizedBox(height: 14),
                              TintedGlassButton(
                                label: 'New Private Tab',
                                icon: Icons.add_rounded,
                                color: p.purple,
                                onTap: () {
                                  controller.openNewTab(isPrivate: true);
                                  Navigator.pop(ctx);
                                },
                              ),
                            ],
                          ),
                        )
                      else
                        Flexible(
                          child: GridView.builder(
                            shrinkWrap: true,
                            gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                              crossAxisCount: 2,
                              crossAxisSpacing: 10,
                              mainAxisSpacing: 10,
                              childAspectRatio: 1.25,
                            ),
                            itemCount: list.length,
                            itemBuilder: (_, idx) {
                              final t = list[idx];
                              final active = t.id == controller.activeTabId;
                              return GlassCard(
                                radius: 18,
                                padding: const EdgeInsets.all(11),
                                onTap: () {
                                  controller.selectTab(t.id);
                                  Navigator.pop(ctx);
                                },
                                child: Container(
                                  decoration: active
                                      ? BoxDecoration(
                                          borderRadius: BorderRadius.circular(12),
                                          border: Border.all(
                                            color: (t.isPrivate ? p.purple : p.accent).withValues(alpha: 0.7),
                                            width: 1.4,
                                          ),
                                        )
                                      : null,
                                  padding: active ? const EdgeInsets.all(5) : EdgeInsets.zero,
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
                                              style: TextStyle(
                                                color: p.textPrimary,
                                                fontSize: 13,
                                                fontWeight: FontWeight.w700,
                                              ),
                                            ),
                                          ),
                                          GestureDetector(
                                            onTap: () => controller.closeTab(t.id),
                                            child: Icon(Icons.close_rounded, size: 17, color: p.textTertiary),
                                          ),
                                        ],
                                      ),
                                      const Spacer(),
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
                      if (list.isNotEmpty) ...[
                        const SizedBox(height: 10),
                        Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            TextButton(
                              onPressed: () {
                                controller.closeAllTabs(privateOnly: showPrivate);
                                Navigator.pop(ctx);
                              },
                              child: Text(
                                showPrivate ? 'Close All Private' : 'Close All Tabs',
                                style: TextStyle(color: p.badText, fontWeight: FontWeight.w700),
                              ),
                            ),
                            TextButton(
                              onPressed: () => Navigator.pop(ctx),
                              child: Text('Done', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                            ),
                          ],
                        ),
                      ],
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
}

/// Unified Library Sheet: Bookmarks (Folders + Multi-select + Reorder), History & Watch History, Downloads, Media Sniffer.
Future<void> showLibrarySheet(
  BuildContext context,
  BrowserController controller, {
  int initialTab = 0,
}) async {
  var seg = initialTab.clamp(0, 3);
  var selectedFolder = 'All';
  var multiSelect = false;
  final selectedIds = <String>{};
  var histSubTab = 0; // 0 = Web History, 1 = Watch History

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
            final availH = (mq.size.height - mq.padding.top - mq.viewInsets.bottom - 20)
                .clamp(280.0, mq.size.height * 0.85);

            return Padding(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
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

                      if (seg == 0) ...[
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
                                      padding: const EdgeInsets.symmetric(horizontal: 12),
                                      alignment: Alignment.center,
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(999),
                                        color: sel ? p.accent : p.glass.withValues(alpha: 0.65),
                                        border: Border.all(color: sel ? Colors.white38 : p.separator),
                                      ),
                                      child: Text(
                                        folder,
                                        style: TextStyle(
                                          color: sel ? Colors.white : p.textSecondary,
                                          fontSize: 12,
                                          fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                        ),
                                      ),
                                    ),
                                  ),
                                );
                              }),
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
                                    color: multiSelect ? p.warn : p.glass.withValues(alpha: 0.65),
                                    border: Border.all(color: p.separator),
                                  ),
                                  child: Text(
                                    multiSelect ? 'Done' : 'Select',
                                    style: TextStyle(
                                      color: multiSelect ? Colors.white : p.accent,
                                      fontSize: 12,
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
                              Text(
                                '${selectedIds.length} selected',
                                style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w700),
                              ),
                              const Spacer(),
                              TextButton.icon(
                                icon: Icon(Icons.drive_file_move_rounded, size: 17, color: p.accent),
                                label: Text('Move Folder', style: TextStyle(color: p.accent, fontSize: 12.5)),
                                onPressed: () async {
                                  final ctrl = TextEditingController();
                                  try {
                                    final folder = await showDialog<String>(
                                      context: ctx,
                                      builder: (dCtx) => AlertDialog(
                                        backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
                                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
                                        title: Text('Move to Folder', style: TextStyle(color: p.textPrimary)),
                                        content: TextField(
                                          controller: ctrl,
                                          autofocus: true,
                                          style: TextStyle(color: p.textPrimary),
                                          decoration: InputDecoration(
                                            hintText: 'Folder name (e.g. Work, Study)',
                                            hintStyle: TextStyle(color: p.textTertiary),
                                          ),
                                        ),
                                        actions: [
                                          TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
                                          TextButton(onPressed: () => Navigator.pop(dCtx, ctrl.text.trim()), child: const Text('Move')),
                                        ],
                                      ),
                                    );
                                    if (folder != null && folder.isNotEmpty) {
                                      await controller.moveBookmarksToFolder(Set<String>.from(selectedIds), folder);
                                      setSheetState(() {
                                        selectedIds.clear();
                                        multiSelect = false;
                                      });
                                    }
                                  } finally {
                                    ctrl.dispose();
                                  }
                                },
                              ),
                              TextButton.icon(
                                icon: Icon(Icons.delete_outline_rounded, size: 17, color: p.badText),
                                label: Text('Delete', style: TextStyle(color: p.badText, fontSize: 12.5)),
                                onPressed: () async {
                                  await controller.deleteBookmarksBatch(Set<String>.from(selectedIds));
                                  setSheetState(() {
                                    selectedIds.clear();
                                    multiSelect = false;
                                  });
                                },
                              ),
                            ],
                          ),
                        ],
                      ],

                      if (seg == 1) ...[
                        const SizedBox(height: 8),
                        GlassSegmented(
                          options: ['Web History (${controller.history.length})', 'Watch History (${controller.watchHistory.length})'],
                          selectedIndex: histSubTab,
                          onSelected: (i) => setSheetState(() => histSubTab = i),
                        ),
                      ],

                      const SizedBox(height: 10),
                      Flexible(
                        child: _buildLibraryTabBody(
                          ctx,
                          p,
                          controller,
                          seg,
                          selectedFolder: selectedFolder,
                          multiSelect: multiSelect,
                          selectedIds: selectedIds,
                          histSubTab: histSubTab,
                          onToggleSelect: (id) => setSheetState(() {
                            if (selectedIds.contains(id)) {
                              selectedIds.remove(id);
                            } else {
                              selectedIds.add(id);
                            }
                          }),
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
}

Widget _buildLibraryTabBody(
  BuildContext ctx,
  AurexPalette p,
  BrowserController controller,
  int seg, {
  required String selectedFolder,
  required bool multiSelect,
  required Set<String> selectedIds,
  required int histSubTab,
  required ValueChanged<String> onToggleSelect,
}) {
  // 0: BOOKMARKS (with folder filter, multi-select & drag-to-reorder)
  if (seg == 0) {
    final all = controller.bookmarks;
    final items = selectedFolder == 'All'
        ? all
        : all.where((b) => b.folder.trim() == selectedFolder).toList(growable: false);

    if (items.isEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 28),
          child: Text('No bookmarks in "$selectedFolder"', style: TextStyle(color: p.textTertiary)),
        ),
      );
    }

    if (selectedFolder == 'All' && !multiSelect) {
      return ReorderableListView.builder(
        shrinkWrap: true,
        buildDefaultDragHandles: false,
        itemCount: items.length,
        onReorder: (o, n) => controller.reorderBookmarks(o, n),
        itemBuilder: (_, idx) {
          final b = items[idx];
          return Padding(
            key: ValueKey('bm_${b.id}'),
            padding: const EdgeInsets.only(bottom: 8),
            child: GlassCard(
              radius: 16,
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
              onTap: () {
                Navigator.pop(ctx);
                controller.navigateActive(b.url);
              },
              child: Row(
                children: [
                  ReorderableDragStartListener(
                    index: idx,
                    child: Padding(
                      padding: const EdgeInsets.only(right: 6),
                      child: Icon(Icons.drag_indicator_rounded, size: 18, color: p.textTertiary),
                    ),
                  ),
                  SiteFaviconAvatar(host: b.host, title: b.title, size: 32, radius: 9),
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
                  IconButton(
                    icon: Icon(b.showOnStartPage ? Icons.star_rounded : Icons.star_outline_rounded, size: 19, color: b.showOnStartPage ? p.warn : p.textTertiary),
                    onPressed: () => controller.upsertBookmark(b.copyWith(showOnStartPage: !b.showOnStartPage)),
                  ),
                  IconButton(
                    icon: Icon(Icons.delete_outline_rounded, size: 19, color: p.badText),
                    onPressed: () => controller.deleteBookmark(b.id),
                  ),
                ],
              ),
            ),
          );
        },
      );
    }

    return ListView.builder(
      shrinkWrap: true,
      itemCount: items.length,
      itemBuilder: (_, idx) {
        final b = items[idx];
        final checked = selectedIds.contains(b.id);
        return Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: GlassCard(
            radius: 16,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
            onTap: () {
              if (multiSelect) {
                onToggleSelect(b.id);
              } else {
                Navigator.pop(ctx);
                controller.navigateActive(b.url);
              }
            },
            child: Row(
              children: [
                if (multiSelect)
                  Padding(
                    padding: const EdgeInsets.only(right: 8),
                    child: Icon(
                      checked ? Icons.check_circle_rounded : Icons.radio_button_unchecked_rounded,
                      color: checked ? p.accent : p.textTertiary,
                      size: 21,
                    ),
                  ),
                SiteFaviconAvatar(host: b.host, title: b.title, size: 32, radius: 9),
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
                    icon: Icon(Icons.delete_outline_rounded, size: 19, color: p.badText),
                    onPressed: () => controller.deleteBookmark(b.id),
                  ),
              ],
            ),
          ),
        );
      },
    );
  }

  // 1: HISTORY & WATCH HISTORY
  if (seg == 1) {
    if (histSubTab == 1) {
      final wh = controller.watchHistory;
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (wh.isNotEmpty)
            Align(
              alignment: Alignment.centerRight,
              child: TextButton(
                onPressed: () => controller.clearWatchHistory(),
                child: Text('Clear Watch History', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
              ),
            ),
          if (wh.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 28),
              child: Text('No watched videos saved yet', style: TextStyle(color: p.textTertiary)),
            )
          else
            Flexible(
              child: ListView.builder(
                shrinkWrap: true,
                itemCount: wh.length,
                itemBuilder: (_, idx) {
                  final w = wh[idx];
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 8),
                    child: GlassCard(
                      radius: 16,
                      padding: const EdgeInsets.all(11),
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
                          SquircleIcon(icon: Icons.play_arrow_rounded, color: p.purple, size: 32),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(w.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600)),
                                const SizedBox(height: 5),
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

    final items = controller.history;
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (items.isNotEmpty)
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
            child: Text('Browsing history is empty', style: TextStyle(color: p.textTertiary)),
          )
        else
          Flexible(
            child: ListView.builder(
              shrinkWrap: true,
              itemCount: items.length,
              itemBuilder: (_, idx) {
                final h = items[idx];
                return Padding(
                  padding: const EdgeInsets.only(bottom: 7),
                  child: GlassCard(
                    radius: 16,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                    onTap: () {
                      Navigator.pop(ctx);
                      controller.navigateActive(h.url);
                    },
                    child: Row(
                      children: [
                        SiteFaviconAvatar(host: h.host, title: h.title, size: 30, radius: 8),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(h.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600)),
                              Text(h.host, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                        IconButton(
                          icon: Icon(Icons.close_rounded, size: 17, color: p.textTertiary),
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

  // 2: MULTI-PART CHUNKED DOWNLOADS
  if (seg == 2) {
    final items = controller.downloads;
    if (items.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: 32),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            SquircleIcon(icon: Icons.download_rounded, color: p.accent, size: 46),
            const SizedBox(height: 10),
            Text('No downloads yet', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700)),
            const SizedBox(height: 4),
            Text(
              'Auto-splits files into 4 / 16 / 32 parallel HTTP Range chunks',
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
                      minHeight: 4.5,
                      backgroundColor: p.separator,
                      valueColor: AlwaysStoppedAnimation(d.status == DownloadStatus.failed ? p.bad : p.accent),
                    ),
                  ),
                ],
                if (d.error != null) ...[
                  const SizedBox(height: 4),
                  Text(d.error!, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.badText, fontSize: 11)),
                ],
              ],
            ),
          ),
        );
      },
    );
  }

  // 3: 1DM-STYLE MEDIA SNIFFER
  final media = controller.activeTab.media;
  if (media.isEmpty) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 30),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          SquircleIcon(icon: Icons.movie_rounded, color: p.purple, size: 46),
          const SizedBox(height: 10),
          Text('No video/audio streams detected yet', style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w700)),
          const SizedBox(height: 4),
          Text(
            'Play any video on the active webpage — MP4, HLS (.m3u8) & audio links appear here automatically.',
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
          child: Row(
            children: [
              SquircleIcon(icon: Icons.play_circle_fill_rounded, color: p.purple, size: 32),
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
              if (controller.builtInPlayerEnabled)
                IconButton(
                  icon: Icon(Icons.play_arrow_rounded, color: p.good, size: 22),
                  tooltip: 'Play in Aurex Player',
                  onPressed: () {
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
                ),
              IconButton(
                icon: Icon(Icons.copy_rounded, color: p.textSecondary, size: 17),
                onPressed: () {
                  Clipboard.setData(ClipboardData(text: m.url));
                  ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Media link copied')));
                },
              ),
              IconButton(
                icon: Icon(Icons.download_rounded, color: p.accent, size: 20),
                onPressed: () {
                  controller.startDownload(m.url);
                  ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Download started')));
                },
              ),
            ],
          ),
        ),
      );
    },
  );
}

/// Clean Settings Screen (Appearance, Shield/Player/Toolbar, Search Engine, Google Drive AXB4 Backup, About).
class BrowserSettingsScreen extends StatelessWidget {
  final BrowserController controller;
  const BrowserSettingsScreen({super.key, required this.controller});

  void _toast(BuildContext context, String msg) {
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(msg), duration: const Duration(seconds: 2)));
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: controller,
      builder: (context, _) {
        final p = AurexPalette.of(context);
        final lastSyncText = controller.lastSyncedAtMs > 0
            ? 'Synced ${DateTime.fromMillisecondsSinceEpoch(controller.lastSyncedAtMs).toLocal().toString().substring(0, 16)}'
            : 'Not backed up yet';

        return Scaffold(
          backgroundColor: Colors.transparent,
          body: DaybreakBackdrop(
            glowStrength: controller.bgGlow,
            child: SafeArea(
              child: Column(
                children: [
                  Padding(
                    padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
                    child: Row(
                      children: [
                        GlassIconButton(
                          icon: Icons.chevron_left_rounded,
                          size: 40,
                          iconSize: 24,
                          onTap: () => Navigator.pop(context),
                        ),
                        const SizedBox(width: 10),
                        Text('Settings', style: TextStyle(color: p.textPrimary, fontSize: 22, fontWeight: FontWeight.w800)),
                      ],
                    ),
                  ),
                  Expanded(
                    child: Center(
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 680),
                        child: ListView(
                          padding: const EdgeInsets.fromLTRB(16, 10, 16, 36),
                          physics: const BouncingScrollPhysics(),
                          children: [
                            _Head('APPEARANCE & START PAGE'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(14, 12, 14, 10),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text('App Theme', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                        const SizedBox(height: 8),
                                        GlassSegmented(
                                          options: const ['Auto', 'Light', 'Dark'],
                                          selectedIndex: controller.themeMode.clamp(0, 2),
                                          onSelected: (i) => controller.setThemeMode(i),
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
                                            Expanded(
                                              child: Text('Daybreak Glass Glow', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                            ),
                                            Text('${(controller.bgGlow * 100).round()}%', style: TextStyle(color: p.textSecondary, fontSize: 13)),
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
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  Padding(
                                    padding: const EdgeInsets.fromLTRB(14, 10, 14, 12),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text('Start Page Wallpaper', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w500)),
                                        const SizedBox(height: 8),
                                        Wrap(
                                          spacing: 7,
                                          runSpacing: 7,
                                          children: StartWallpaperPreset.values.map((preset) {
                                            final sel = controller.wallpaperPreset == preset;
                                            return GestureDetector(
                                              onTap: () async {
                                                if (preset == StartWallpaperPreset.custom) {
                                                  final picked = await NativeBridge.pickFile(mime: 'image/*');
                                                  if (picked != null && picked.bytes.isNotEmpty) {
                                                    await controller.setCustomWallpaper(picked.bytes);
                                                    if (context.mounted) _toast(context, 'Custom wallpaper applied');
                                                  }
                                                } else {
                                                  await controller.setWallpaperPreset(preset);
                                                }
                                              },
                                              child: Container(
                                                padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                                                decoration: BoxDecoration(
                                                  borderRadius: BorderRadius.circular(999),
                                                  color: sel ? p.accent : p.glass.withValues(alpha: 0.65),
                                                  border: Border.all(color: sel ? Colors.white38 : p.separator),
                                                ),
                                                child: Text(
                                                  preset.label,
                                                  style: TextStyle(
                                                    color: sel ? Colors.white : p.textPrimary,
                                                    fontSize: 12,
                                                    fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                                                  ),
                                                ),
                                              ),
                                            );
                                          }).toList(),
                                        ),
                                      ],
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('SHIELD, PLAYER & TOOLBAR'),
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
                                    icon: Icons.dark_mode_rounded,
                                    color: p.indigo,
                                    title: 'Zero-Flash Web Dark Mode',
                                    subtitle: 'Darken bright websites with natural media',
                                    trailing: GlassToggle(
                                      value: controller.forceDarkWeb,
                                      onChanged: (v) => controller.setForceDarkWeb(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.play_circle_fill_rounded,
                                    color: p.purple,
                                    title: 'Built-in Aurex Player',
                                    subtitle: 'Gesture volume/brightness (separate Private levels)',
                                    trailing: GlassToggle(
                                      value: controller.builtInPlayerEnabled,
                                      onChanged: (v) => controller.setBuiltInPlayerEnabled(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.compress_rounded,
                                    color: p.accent,
                                    title: 'Compact Navigation Pill',
                                    subtitle: 'Slimmer bottom bar on mobile',
                                    trailing: GlassToggle(
                                      value: controller.compactNavPill,
                                      onChanged: (v) => controller.setCompactNavPill(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () => Navigator.push(
                                      context,
                                      MaterialPageRoute(
                                        builder: (_) => CustomizeToolbarScreen(controller: controller),
                                      ),
                                    ),
                                    child: _RowTile(
                                      icon: Icons.tune_rounded,
                                      color: p.accent,
                                      title: 'Customize Toolbar',
                                      subtitle: 'Drag :: handles to reorder & toggle buttons (Android & macOS)',
                                      trailingText: '${controller.toolbarItems.where((e) => e.visible).length} active',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  _RowTile(
                                    icon: Icons.vertical_align_top_rounded,
                                    color: p.teal,
                                    title: 'Auto-Hide Toolbar (macOS)',
                                    subtitle: 'Hides top bar & tabs when cursor moves onto webpage',
                                    trailing: GlassToggle(
                                      value: controller.autoHideDesktopToolbar,
                                      onChanged: (v) => controller.setAutoHideDesktopToolbar(v),
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      await AurexWebEngineView.clearAllWebData();
                                      await controller.clearHistory();
                                      if (context.mounted) {
                                        _toast(context, 'Cache, cookies & browsing history cleared');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.cleaning_services_rounded,
                                      color: p.bad,
                                      title: 'Clear Browsing Data',
                                      subtitle: 'Wipe web cache, cookies & history',
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('SEARCH ENGINE'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: SearchEngine.values.asMap().entries.map((entry) {
                                  final se = entry.value;
                                  final selected = controller.searchEngine == se;
                                  return Column(
                                    children: [
                                      if (entry.key > 0) Divider(height: 0.6, indent: 56, color: p.separator),
                                      InkWell(
                                        onTap: () => controller.setSearchEngine(se),
                                        child: _RowTile(
                                          icon: Icons.search_rounded,
                                          color: selected ? p.accent : p.textTertiary,
                                          title: se.label,
                                          trailing: selected ? Icon(Icons.check_rounded, color: p.accent, size: 20) : null,
                                        ),
                                      ),
                                    ],
                                  );
                                }).toList(),
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('GOOGLE DRIVE BACKUP & SYNC (AXB4)'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  _RowTile(
                                    icon: controller.isDriveConnected ? Icons.cloud_done_rounded : Icons.cloud_queue_rounded,
                                    color: controller.isDriveConnected ? p.good : p.accent,
                                    title: controller.isDriveConnected
                                        ? (controller.syncEmail.isNotEmpty ? controller.syncEmail : 'Google Drive Connected')
                                        : 'Connect Google Drive',
                                    subtitle: controller.isDriveConnected
                                        ? lastSyncText
                                        : 'End-to-end AES-256-GCM encrypted backup',
                                    trailing: TintedGlassButton(
                                      label: controller.isDriveConnected ? 'Disconnect' : 'Connect',
                                      color: controller.isDriveConnected ? p.bad : p.accent,
                                      height: 34,
                                      onTap: () async {
                                        if (controller.isDriveConnected) {
                                          await controller.disconnectGoogleDrive();
                                        } else {
                                          final ok = await controller.connectGoogleDrive();
                                          if (context.mounted) {
                                            _toast(context, ok ? 'Google Drive connected' : 'Sign-in cancelled or unavailable');
                                          }
                                        }
                                      },
                                    ),
                                  ),
                                  if (controller.isDriveConnected) ...[
                                    Divider(height: 0.6, indent: 16, color: p.separator),
                                    Padding(
                                      padding: const EdgeInsets.fromLTRB(14, 10, 14, 10),
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text('Backup Frequency', style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w600)),
                                          const SizedBox(height: 7),
                                          GlassSegmented(
                                            options: const ['Live', 'Daily', 'Weekly', 'Manual'],
                                            selectedIndex: BackupFrequency.values.indexOf(controller.backupFrequency),
                                            onSelected: (i) => controller.setBackupFrequency(BackupFrequency.values[i]),
                                          ),
                                        ],
                                      ),
                                    ),
                                    Divider(height: 0.6, indent: 56, color: p.separator),
                                    InkWell(
                                      onTap: controller.isSyncing
                                          ? null
                                          : () async {
                                              final ok = await controller.backupToDrive();
                                              if (context.mounted) _toast(context, ok ? 'Encrypted backup uploaded' : 'Backup failed');
                                            },
                                      child: _RowTile(
                                        icon: Icons.cloud_upload_rounded,
                                        color: p.accent,
                                        title: controller.isSyncing ? 'Syncing…' : 'Back Up Now',
                                        subtitle: 'Bookmarks, history, watch history & settings',
                                      ),
                                    ),
                                    Divider(height: 0.6, indent: 56, color: p.separator),
                                    InkWell(
                                      onTap: controller.isSyncing
                                          ? null
                                          : () async {
                                              final ok = await controller.restoreFromDrive(force: true);
                                              if (context.mounted) _toast(context, ok ? 'Cloud backup restored & merged' : 'No cloud backup found');
                                            },
                                      child: _RowTile(
                                        icon: Icons.cloud_download_rounded,
                                        color: p.good,
                                        title: 'Restore from Google Drive',
                                        subtitle: 'Decrypt & merge your saved data',
                                      ),
                                    ),
                                    Divider(height: 0.6, indent: 56, color: p.separator),
                                    InkWell(
                                      onTap: () async {
                                        final ok = await controller.deleteCloudBackup();
                                        if (context.mounted) _toast(context, ok ? 'Cloud backup deleted' : 'Nothing to delete');
                                      },
                                      child: _RowTile(
                                        icon: Icons.delete_outline_rounded,
                                        color: p.bad,
                                        title: 'Delete Cloud Backup',
                                        subtitle: 'Removes encrypted file from Google Drive',
                                      ),
                                    ),
                                  ],
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final blob = await controller.exportLocalAxb4Backup();
                                      final saved = await NativeBridge.saveFileBytes(
                                        fileName: 'aurex_browser_backup.axb4',
                                        bytes: blob,
                                        mime: 'application/octet-stream',
                                      );
                                      if (context.mounted && saved != null) {
                                        _toast(context, 'Encrypted backup saved: $saved');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.upload_file_rounded,
                                      color: p.indigo,
                                      title: 'Export Encrypted Backup (.axb4)',
                                      subtitle: 'Offline encrypted snapshot',
                                    ),
                                  ),
                                  Divider(height: 0.6, indent: 56, color: p.separator),
                                  InkWell(
                                    onTap: () async {
                                      final picked = await NativeBridge.pickFile();
                                      if (picked == null) return;
                                      final ok = await controller.importLocalAxb4Backup(picked.bytes);
                                      if (context.mounted) {
                                        _toast(context, ok ? 'Backup restored & merged' : 'Invalid or mismatched .axb4 file');
                                      }
                                    },
                                    child: _RowTile(
                                      icon: Icons.download_rounded,
                                      color: p.good,
                                      title: 'Import Encrypted Backup (.axb4)',
                                      subtitle: 'Merge bookmarks, history & watch history',
                                    ),
                                  ),
                                ],
                              ),
                            ),

                            const SizedBox(height: 18),
                            _Head('ABOUT AUREX BROWSER'),
                            GlassCard(
                              radius: AurexRadii.card,
                              padding: EdgeInsets.zero,
                              child: Column(
                                children: [
                                  const _RowTile(title: 'Version', trailingText: '5.0.0 (Flutter)'),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  const _RowTile(title: 'Platforms', trailingText: 'Android · macOS'),
                                  Divider(height: 0.6, indent: 16, color: p.separator),
                                  const _RowTile(title: 'License', trailingText: 'GNU GPLv3'),
                                ],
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
        );
      },
    );
  }
}

/// Unified Drag-and-Drop Toolbar Customizer (synced across Android & macOS).
class CustomizeToolbarScreen extends StatelessWidget {
  final BrowserController controller;
  const CustomizeToolbarScreen({super.key, required this.controller});

  static IconData iconFor(ToolbarAction a) {
    switch (a) {
      case ToolbarAction.back:
        return Icons.chevron_left_rounded;
      case ToolbarAction.forward:
        return Icons.chevron_right_rounded;
      case ToolbarAction.addressBar:
        return Icons.search_rounded;
      case ToolbarAction.tabs:
        return Icons.tab_rounded;
      case ToolbarAction.menu:
        return Icons.more_horiz_rounded;
      case ToolbarAction.home:
        return Icons.home_rounded;
      case ToolbarAction.reload:
        return Icons.refresh_rounded;
      case ToolbarAction.bookmarks:
        return Icons.bookmarks_rounded;
      case ToolbarAction.history:
        return Icons.history_rounded;
      case ToolbarAction.downloads:
        return Icons.download_rounded;
      case ToolbarAction.newTab:
        return Icons.add_rounded;
      case ToolbarAction.privateMode:
        return Icons.visibility_off_rounded;
      case ToolbarAction.darkWeb:
        return Icons.dark_mode_rounded;
      case ToolbarAction.hideItems:
        return Icons.auto_fix_high_rounded;
      case ToolbarAction.settings:
        return Icons.settings_rounded;
    }
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: controller,
      builder: (context, _) {
        final p = AurexPalette.of(context);
        final items = controller.toolbarItems;
        final visibleItems = items.where((e) => e.visible).toList(growable: false);

        return Scaffold(
          backgroundColor: Colors.transparent,
          body: DaybreakBackdrop(
            glowStrength: controller.bgGlow,
            child: SafeArea(
              child: Column(
                children: [
                  Padding(
                    padding: const EdgeInsets.fromLTRB(12, 8, 12, 6),
                    child: Row(
                      children: [
                        GlassIconButton(
                          icon: Icons.chevron_left_rounded,
                          size: 40,
                          iconSize: 24,
                          onTap: () => Navigator.pop(context),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            'Customize Toolbar',
                            style: TextStyle(color: p.textPrimary, fontSize: 20, fontWeight: FontWeight.w800),
                          ),
                        ),
                        TextButton(
                          onPressed: () => controller.resetToolbarDefaults(),
                          child: Text('Reset', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                        ),
                      ],
                    ),
                  ),

                  // Live Unified Toolbar Preview
                  Center(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 680),
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(16, 4, 16, 12),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Padding(
                              padding: const EdgeInsets.only(left: 8, bottom: 6),
                              child: Text(
                                'LIVE PREVIEW',
                                style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.6),
                              ),
                            ),
                            GlassCard(
                              radius: AurexRadii.capsule,
                              optical: true,
                              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                              child: Row(
                                children: visibleItems.map((it) {
                                  if (it.action == ToolbarAction.addressBar) {
                                    return Expanded(
                                      child: Container(
                                        height: 32,
                                        margin: const EdgeInsets.symmetric(horizontal: 4),
                                        padding: const EdgeInsets.symmetric(horizontal: 10),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.dark
                                              ? Colors.white.withValues(alpha: 0.08)
                                              : const Color(0xFF0F172A).withValues(alpha: 0.06),
                                        ),
                                        alignment: Alignment.centerLeft,
                                        child: Text(
                                          'aurex.browser',
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(color: p.textSecondary, fontSize: 12),
                                        ),
                                      ),
                                    );
                                  }
                                  return Padding(
                                    padding: const EdgeInsets.symmetric(horizontal: 2),
                                    child: Container(
                                      width: 30,
                                      height: 30,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: p.dark
                                            ? Colors.white.withValues(alpha: 0.08)
                                            : const Color(0xFF0F172A).withValues(alpha: 0.06),
                                      ),
                                      alignment: Alignment.center,
                                      child: Icon(iconFor(it.action), size: 16, color: p.textPrimary),
                                    ),
                                  );
                                }).toList(),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),

                  // Reorderable List with :: Drag Handles
                  Expanded(
                    child: Center(
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 680),
                        child: ReorderableListView.builder(
                          padding: const EdgeInsets.fromLTRB(16, 0, 16, 28),
                          buildDefaultDragHandles: false,
                          itemCount: items.length,
                          onReorder: (o, n) => controller.reorderToolbarItems(o, n),
                          itemBuilder: (_, idx) {
                            final item = items[idx];
                            final locked = item.action.locked;
                            return Padding(
                              key: ValueKey('tb_${item.action.name}'),
                              padding: const EdgeInsets.only(bottom: 8),
                              child: GlassCard(
                                radius: 16,
                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                                child: Row(
                                  children: [
                                    ReorderableDragStartListener(
                                      index: idx,
                                      child: Padding(
                                        padding: const EdgeInsets.only(right: 8),
                                        child: Icon(Icons.drag_indicator_rounded, size: 20, color: p.textTertiary),
                                      ),
                                    ),
                                    SquircleIcon(
                                      icon: iconFor(item.action),
                                      color: item.visible ? p.accent : p.textTertiary,
                                      size: 32,
                                    ),
                                    const SizedBox(width: 11),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(
                                            item.action.label,
                                            style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w600),
                                          ),
                                          if (locked)
                                            Text(
                                              'Always visible · Drag to reposition',
                                              style: TextStyle(color: p.textSecondary, fontSize: 11.2),
                                            ),
                                        ],
                                      ),
                                    ),
                                    if (locked)
                                      Icon(Icons.lock_outline_rounded, size: 17, color: p.textTertiary)
                                    else
                                      GlassToggle(
                                        value: item.visible,
                                        onChanged: (_) => controller.toggleToolbarItem(item.action),
                                      ),
                                  ],
                                ),
                              ),
                            );
                          },
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}

class _Head extends StatelessWidget {
  final String text;
  const _Head(this.text);

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Padding(
      padding: const EdgeInsets.only(left: 14, bottom: 7),
      child: Text(
        text,
        style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w700, letterSpacing: 0.6),
      ),
    );
  }
}

class _RowTile extends StatelessWidget {
  final IconData? icon;
  final Color? color;
  final String title;
  final String? subtitle;
  final String? trailingText;
  final Widget? trailing;

  const _RowTile({
    this.icon,
    this.color,
    required this.title,
    this.subtitle,
    this.trailingText,
    this.trailing,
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
                if (subtitle != null) ...[
                  const SizedBox(height: 2),
                  Text(subtitle!, style: TextStyle(color: p.textSecondary, fontSize: 12)),
                ],
              ],
            ),
          ),
          if (trailing != null)
            trailing!
          else if (trailingText != null)
            Text(trailingText!, style: TextStyle(color: p.textSecondary, fontSize: 13)),
        ],
      ),
    );
  }
}
