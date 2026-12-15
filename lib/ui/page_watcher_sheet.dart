import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Live Website Change Monitor — track exam results, placement portals, GitHub releases & price pages
/// via SHA-256 normalized text fingerprints + line-level diff summaries (synced in AXB4).
Future<void> showPageWatcherSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  Future<void> promptAddUrl(BuildContext ctx) async {
    final p = AurexPalette.of(ctx);
    final urlCtrl = TextEditingController(text: 'https://');
    final titleCtrl = TextEditingController();
    try {
      await showDialog<void>(
        context: ctx,
        builder: (dCtx) => AlertDialog(
          backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
          title: Text('Watch Webpage for Changes', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(
                controller: urlCtrl,
                autofocus: true,
                style: TextStyle(color: p.textPrimary),
                decoration: InputDecoration(
                  labelText: 'Website URL',
                  labelStyle: TextStyle(color: p.textSecondary),
                ),
              ),
              const SizedBox(height: 8),
              TextField(
                controller: titleCtrl,
                style: TextStyle(color: p.textPrimary),
                decoration: InputDecoration(
                  labelText: 'Label (optional, e.g. Results Portal)',
                  labelStyle: TextStyle(color: p.textSecondary),
                ),
              ),
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
            TextButton(
              onPressed: () async {
                final u = urlCtrl.text.trim();
                if (u.isEmpty) return;
                Navigator.pop(dCtx);
                onToast('Capturing baseline snapshot…');
                final w = await controller.addWatchedUrl(u, title: titleCtrl.text);
                onToast(w != null ? 'Watching "${w.title}" ✓' : 'Could not watch URL');
              },
              child: Text('Watch', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
            ),
          ],
        ),
      );
    } finally {
      urlCtrl.dispose();
      titleCtrl.dispose();
    }
  }

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => AnimatedBuilder(
      animation: controller,
      builder: (ctx, _) {
        final p = AurexPalette.of(ctx);
        final mq = MediaQuery.of(ctx);
        final list = controller.watchedPages;
        final cur = controller.activeTab;

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: mq.size.height * 0.84),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.92 : 0.96,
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
                      SquircleIcon(icon: Icons.track_changes_rounded, color: p.teal, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Page Watcher', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text(
                              controller.changedWatchedCount > 0
                                  ? '${controller.changedWatchedCount} watched page(s) updated!'
                                  : 'Track results, releases & price updates',
                              style: TextStyle(
                                color: controller.changedWatchedCount > 0 ? p.goodText : p.textSecondary,
                                fontSize: 11.5,
                                fontWeight: controller.changedWatchedCount > 0 ? FontWeight.w700 : FontWeight.w400,
                              ),
                            ),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: Icons.refresh_rounded,
                        size: 36,
                        iconSize: 19,
                        tooltip: 'Check All Now',
                        onTap: (controller.checkingWatchedPages || list.isEmpty)
                            ? null
                            : () async {
                                onToast('Checking ${list.length} watched pages…');
                                final changed = await controller.checkAllWatchedPages();
                                onToast(changed > 0
                                    ? '$changed watched page(s) changed!'
                                    : 'All watched pages unchanged ✓');
                              },
                      ),
                      const SizedBox(width: 6),
                      GlassIconButton(
                        icon: Icons.add_rounded,
                        size: 36,
                        iconSize: 20,
                        accent: true,
                        tooltip: 'Add URL to Watch',
                        onTap: () => promptAddUrl(ctx),
                      ),
                    ],
                  ),
                  if (!cur.isStartPage) ...[
                    const SizedBox(height: 10),
                    SizedBox(
                      width: double.infinity,
                      child: TintedGlassButton(
                        label: 'Watch Current Page (${cur.host})',
                        icon: Icons.visibility_rounded,
                        color: p.teal,
                        height: 38,
                        onTap: () async {
                          onToast('Capturing snapshot of ${cur.host}…');
                          final w = await controller.watchActivePage();
                          if (w != null) onToast('Now watching ${w.host} ✓');
                        },
                      ),
                    ),
                  ],
                  const SizedBox(height: 12),
                  if (controller.checkingWatchedPages)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 10),
                      child: ClipRRect(
                        borderRadius: BorderRadius.circular(999),
                        child: LinearProgressIndicator(minHeight: 3, color: p.teal, backgroundColor: p.separator),
                      ),
                    ),
                  if (list.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 28),
                      child: Text(
                        'No pages being watched yet.\nWatch any notice board, GitHub release page, or product listing to detect text changes in 1 tap.',
                        textAlign: TextAlign.center,
                        style: TextStyle(color: p.textTertiary, fontSize: 12.8),
                      ),
                    )
                  else
                    Flexible(
                      child: ListView.builder(
                        shrinkWrap: true,
                        itemCount: list.length,
                        itemBuilder: (_, idx) {
                          final w = list[idx];
                          return Padding(
                            padding: const EdgeInsets.only(bottom: 8),
                            child: GlassCard(
                              radius: 16,
                              padding: const EdgeInsets.all(12),
                              onTap: () {
                                if (w.hasChanged) controller.markWatchedPageSeen(w.id);
                                Navigator.pop(ctx);
                                controller.openNewTab(url: w.url, isPrivate: cur.isPrivate);
                              },
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Row(
                                    children: [
                                      SiteFaviconAvatar(host: w.host, title: w.title, size: 30, radius: 8),
                                      const SizedBox(width: 9),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Row(
                                              children: [
                                                Expanded(
                                                  child: Text(
                                                    w.title,
                                                    maxLines: 1,
                                                    overflow: TextOverflow.ellipsis,
                                                    style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700),
                                                  ),
                                                ),
                                                if (w.hasChanged)
                                                  Container(
                                                    padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                                                    decoration: BoxDecoration(
                                                      borderRadius: BorderRadius.circular(999),
                                                      color: p.good.withValues(alpha: 0.22),
                                                    ),
                                                    child: Text('UPDATED', style: TextStyle(color: p.goodText, fontSize: 9.8, fontWeight: FontWeight.w800)),
                                                  ),
                                              ],
                                            ),
                                            Text(w.host, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.2)),
                                          ],
                                        ),
                                      ),
                                      IconButton(
                                        icon: Icon(Icons.sync_rounded, color: p.accent, size: 18),
                                        constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                                        padding: EdgeInsets.zero,
                                        tooltip: 'Check now',
                                        onPressed: () async {
                                          final r = await controller.checkWatchedPage(w.id);
                                          onToast(!r.ok
                                              ? 'Check failed: ${r.error}'
                                              : (r.changed ? 'Change detected on ${w.host}!' : 'No changes on ${w.host}'));
                                        },
                                      ),
                                      IconButton(
                                        icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 18),
                                        constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                                        padding: EdgeInsets.zero,
                                        onPressed: () => controller.deleteWatchedPage(w.id),
                                      ),
                                    ],
                                  ),
                                  if (w.diffSummary.isNotEmpty) ...[
                                    const SizedBox(height: 6),
                                    Text(
                                      w.diffSummary,
                                      maxLines: 2,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        color: w.hasChanged ? p.goodText : p.textSecondary,
                                        fontSize: 11.8,
                                        fontWeight: w.hasChanged ? FontWeight.w600 : FontWeight.w400,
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
              ),
            ),
          ),
        );
      },
    ),
  );
}
