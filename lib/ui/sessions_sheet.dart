import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Saved Tab Sessions & Collections Manager (1-tap snapshot, restore append/replace, AXB4 cloud synced).
Future<void> showSavedSessionsSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  Future<void> promptSaveSession(BuildContext ctx) async {
    final p = AurexPalette.of(ctx);
    final nameCtrl = TextEditingController(text: '${controller.activeWorkspace.name} Session');
    var allSpaces = false;
    try {
      await showDialog<void>(
        context: ctx,
        builder: (dCtx) => StatefulBuilder(
          builder: (dCtx, setDlg) {
            final count = (allSpaces ? controller.normalTabs : controller.workspaceNormalTabs)
                .where((t) => !t.isStartPage)
                .length;
            return AlertDialog(
              backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
              title: Text('Save Tab Session', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
              content: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  TextField(
                    controller: nameCtrl,
                    autofocus: true,
                    style: TextStyle(color: p.textPrimary),
                    decoration: InputDecoration(
                      labelText: 'Session Name (e.g. DSA Prep, Docs)',
                      labelStyle: TextStyle(color: p.textSecondary),
                    ),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: Text(
                          'Include all workspaces ($count web tabs)',
                          style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                        ),
                      ),
                      GlassToggle(value: allSpaces, onChanged: (v) => setDlg(() => allSpaces = v)),
                    ],
                  ),
                ],
              ),
              actions: [
                TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
                TextButton(
                  onPressed: count == 0
                      ? null
                      : () async {
                          final saved = await controller.saveCurrentSession(
                            name: nameCtrl.text,
                            allWorkspaces: allSpaces,
                          );
                          if (dCtx.mounted) Navigator.pop(dCtx);
                          if (saved != null) {
                            onToast('Saved "${saved.name}" (${saved.tabs.length} tabs) ✓');
                          }
                        },
                  child: Text('Save', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                ),
              ],
            );
          },
        ),
      );
    } finally {
      nameCtrl.dispose();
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
        final sessions = controller.savedSessions;

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: mq.size.height * 0.82),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.92 : 0.96,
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
                      SquircleIcon(icon: Icons.layers_rounded, color: p.indigo, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Saved Sessions', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text('Snapshot & restore groups of tabs anytime', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                          ],
                        ),
                      ),
                      TintedGlassButton(
                        label: 'Save Open',
                        icon: Icons.add_rounded,
                        height: 36,
                        onTap: () => promptSaveSession(ctx),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  if (sessions.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 34),
                      child: Column(
                        children: [
                          SquircleIcon(icon: Icons.collections_bookmark_rounded, color: p.accent, size: 46),
                          const SizedBox(height: 10),
                          Text('No saved tab sessions yet', style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700)),
                          const SizedBox(height: 4),
                          Text(
                            'Tap "Save Open" to snapshot your current workspace tabs into a reusable collection.',
                            textAlign: TextAlign.center,
                            style: TextStyle(color: p.textSecondary, fontSize: 12.2),
                          ),
                        ],
                      ),
                    )
                  else
                    Flexible(
                      child: ListView.builder(
                        shrinkWrap: true,
                        itemCount: sessions.length,
                        itemBuilder: (_, idx) {
                          final s = sessions[idx];
                          return Padding(
                            padding: const EdgeInsets.only(bottom: 10),
                            child: GlassCard(
                              radius: 18,
                              padding: const EdgeInsets.all(13),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Row(
                                    children: [
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Text(s.name, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 14.5, fontWeight: FontWeight.w700)),
                                            Text(
                                              '${s.tabs.length} tabs · ${s.workspaceName}',
                                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                                            ),
                                          ],
                                        ),
                                      ),
                                      IconButton(
                                        icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 19),
                                        onPressed: () => controller.deleteSavedSession(s.id),
                                      ),
                                    ],
                                  ),
                                  const SizedBox(height: 8),
                                  Wrap(
                                    spacing: 6,
                                    runSpacing: 5,
                                    children: s.tabs.take(5).map((t) {
                                      return Container(
                                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(999),
                                          color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                        ),
                                        child: Text(
                                          t.host.isNotEmpty ? t.host : t.title,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(color: p.textSecondary, fontSize: 11),
                                        ),
                                      );
                                    }).toList(),
                                  ),
                                  const SizedBox(height: 10),
                                  Row(
                                    children: [
                                      Expanded(
                                        child: TintedGlassButton(
                                          label: 'Open Tabs',
                                          icon: Icons.open_in_new_rounded,
                                          height: 36,
                                          onTap: () {
                                            controller.restoreSession(s, replaceCurrentWorkspace: false);
                                            Navigator.pop(ctx);
                                            onToast('Opened ${s.tabs.length} tabs from "${s.name}" ✓');
                                          },
                                        ),
                                      ),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: TintedGlassButton(
                                          label: 'Replace Space',
                                          icon: Icons.swap_horiz_rounded,
                                          color: p.indigo,
                                          height: 36,
                                          onTap: () {
                                            controller.restoreSession(s, replaceCurrentWorkspace: true);
                                            Navigator.pop(ctx);
                                            onToast('Restored session "${s.name}" ✓');
                                          },
                                        ),
                                      ),
                                    ],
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
      },
    ),
  );
}
