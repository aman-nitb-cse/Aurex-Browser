import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Quick Scratchpad, Site-Pinned Notes & Web Selection Clipper (synced via AXB4 Google Drive Backup).
Future<void> showPageNotesSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  final hasSite = !controller.activeTab.isStartPage && controller.activeTab.host.isNotEmpty;
  var filterIdx = hasSite ? 0 : 2; // 0 = This Site, 1 = Highlights, 2 = All Notes

  Future<void> openNoteEditor(BuildContext ctx, [PageNote? existing]) async {
    final p = AurexPalette.of(ctx);
    final cur = controller.activeTab;
    final titleCtrl = TextEditingController(
      text: existing?.title ?? (cur.isStartPage ? 'Quick Note' : cur.title),
    );
    final contentCtrl = TextEditingController(text: existing?.content ?? '');

    try {
      await showModalBottomSheet<void>(
        context: ctx,
        isScrollControlled: true,
        useSafeArea: true,
        backgroundColor: Colors.transparent,
        builder: (eCtx) {
          final mq = MediaQuery.of(eCtx);
          return Padding(
            padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 14),
            child: GlassCard(
              radius: AurexRadii.window,
              optical: true,
              opacityOverride: p.dark ? 0.94 : 0.97,
              padding: const EdgeInsets.all(16),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      existing == null ? 'New Page Note' : 'Edit Note',
                      style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w800),
                    ),
                    const SizedBox(height: 12),
                    TextField(
                      controller: titleCtrl,
                      style: TextStyle(color: p.textPrimary, fontSize: 14),
                      decoration: InputDecoration(
                        labelText: 'Title',
                        labelStyle: TextStyle(color: p.textSecondary),
                        border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                      ),
                    ),
                    const SizedBox(height: 10),
                    TextField(
                      controller: contentCtrl,
                      autofocus: true,
                      maxLines: 6,
                      style: TextStyle(color: p.textPrimary, fontSize: 14, height: 1.45),
                      decoration: InputDecoration(
                        labelText: 'Note / snippet / study summary',
                        alignLabelWithHint: true,
                        labelStyle: TextStyle(color: p.textSecondary),
                        border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                      ),
                    ),
                    const SizedBox(height: 14),
                    SizedBox(
                      width: double.infinity,
                      child: TintedGlassButton(
                        label: 'Save Note',
                        icon: Icons.check_rounded,
                        onTap: () async {
                          final body = contentCtrl.text.trim();
                          if (body.isEmpty) return;
                          final now = DateTime.now().millisecondsSinceEpoch;
                          final note = existing != null
                              ? existing.copyWith(
                                  title: titleCtrl.text.trim().isEmpty ? existing.title : titleCtrl.text.trim(),
                                  content: body,
                                  updatedAtMs: now,
                                )
                              : PageNote(
                                  id: const Uuid().v4(),
                                  url: cur.isStartPage ? '' : controller.cleanUrlForPrivacy(cur.url),
                                  host: cur.isStartPage ? '' : cur.host,
                                  title: titleCtrl.text.trim().isEmpty ? 'Quick Note' : titleCtrl.text.trim(),
                                  content: body,
                                  createdAtMs: now,
                                  updatedAtMs: now,
                                );
                          await controller.upsertPageNote(note);
                          if (eCtx.mounted) Navigator.pop(eCtx);
                        },
                      ),
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      );
    } finally {
      titleCtrl.dispose();
      contentCtrl.dispose();
    }
  }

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
            final cur = controller.activeTab;
            final siteNotes = controller.notesForHost(cur.host);
            final highlights = cur.isStartPage ? controller.webHighlights : controller.highlightsForHost(cur.host);
            final list = filterIdx == 0 && !cur.isStartPage ? siteNotes : controller.pageNotes;

            return Padding(
              padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
              child: ConstrainedBox(
                constraints: BoxConstraints(maxHeight: mq.size.height * 0.82),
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
                          SquircleIcon(icon: Icons.sticky_note_2_rounded, color: p.warn, size: 32),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text('Page Notes & Clipper', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                                Text('Encrypted & synced across devices', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                              ],
                            ),
                          ),
                          if (!cur.isStartPage) ...[
                            GlowPress(
                              onTap: () async {
                                final clipped = await controller.clipSelectionToNoteActive();
                                onToast(clipped != null
                                    ? 'Clipped selected text to Notes ✓'
                                    : 'Highlight some text on the webpage first');
                              },
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(999),
                                  color: p.teal.withValues(alpha: 0.18),
                                  border: Border.all(color: p.teal.withValues(alpha: 0.35)),
                                ),
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Icon(Icons.content_cut_rounded, size: 14, color: p.teal),
                                    const SizedBox(width: 4),
                                    Text('Clip', style: TextStyle(color: p.teal, fontSize: 12, fontWeight: FontWeight.w700)),
                                  ],
                                ),
                              ),
                            ),
                            const SizedBox(width: 6),
                          ],
                          GlassIconButton(
                            icon: Icons.add_rounded,
                            size: 38,
                            iconSize: 21,
                            accent: true,
                            onTap: () => openNoteEditor(ctx),
                          ),
                        ],
                      ),
                      if (!cur.isStartPage) ...[
                        const SizedBox(height: 10),
                        Row(
                          children: [
                            Text('Highlight selection:', style: TextStyle(color: p.textSecondary, fontSize: 11.8, fontWeight: FontWeight.w600)),
                            const Spacer(),
                            ...const [
                              ('#FACC15', Color(0xFFFACC15)),
                              ('#38BDF8', Color(0xFF38BDF8)),
                              ('#4ADE80', Color(0xFF4ADE80)),
                              ('#F472B6', Color(0xFFF472B6)),
                            ].map((pair) => Padding(
                                  padding: const EdgeInsets.only(left: 7),
                                  child: GestureDetector(
                                    onTap: () async {
                                      final hl = await controller.highlightSelectionActive(pair.$1);
                                      onToast(hl != null
                                          ? 'Highlighted & saved permanently ✓'
                                          : 'Select text on webpage first');
                                    },
                                    child: Container(
                                      width: 24,
                                      height: 24,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: pair.$2,
                                        border: Border.all(color: Colors.white54, width: 1.2),
                                      ),
                                    ),
                                  ),
                                )),
                          ],
                        ),
                      ],
                      const SizedBox(height: 10),
                      GlassSegmented(
                        options: [
                          'Site (${siteNotes.length})',
                          'Highlights (${highlights.length})',
                          'All (${controller.pageNotes.length})',
                        ],
                        selectedIndex: filterIdx.clamp(0, 2),
                        onSelected: (i) => setSheetState(() => filterIdx = i),
                      ),
                      const SizedBox(height: 10),
                      if (filterIdx == 1)
                        highlights.isEmpty
                            ? Padding(
                                padding: const EdgeInsets.symmetric(vertical: 28),
                                child: Text(
                                  'Select any text on a webpage and tap a color dot above.\nHighlights auto-reappear whenever you revisit the page!',
                                  textAlign: TextAlign.center,
                                  style: TextStyle(color: p.textTertiary, fontSize: 12.5),
                                ),
                              )
                            : Flexible(
                                child: ListView.builder(
                                  shrinkWrap: true,
                                  itemCount: highlights.length,
                                  itemBuilder: (_, idx) {
                                    final h = highlights[idx];
                                    final swatchVal = int.tryParse(h.colorHex.replaceFirst('#', '0xFF')) ?? 0xFFFACC15;
                                    return Padding(
                                      padding: const EdgeInsets.only(bottom: 8),
                                      child: GlassCard(
                                        radius: 16,
                                        padding: const EdgeInsets.all(12),
                                        child: Row(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Container(
                                              width: 4,
                                              height: 44,
                                              decoration: BoxDecoration(
                                                borderRadius: BorderRadius.circular(999),
                                                color: Color(swatchVal),
                                              ),
                                            ),
                                            const SizedBox(width: 10),
                                            Expanded(
                                              child: Column(
                                                crossAxisAlignment: CrossAxisAlignment.start,
                                                children: [
                                                  Text(
                                                    h.text,
                                                    maxLines: 4,
                                                    overflow: TextOverflow.ellipsis,
                                                    style: TextStyle(color: p.textPrimary, fontSize: 13, height: 1.4),
                                                  ),
                                                  const SizedBox(height: 4),
                                                  Text(
                                                    h.host,
                                                    style: TextStyle(color: p.accent, fontSize: 11, fontWeight: FontWeight.w600),
                                                  ),
                                                ],
                                              ),
                                            ),
                                            IconButton(
                                              icon: Icon(Icons.copy_rounded, size: 17, color: p.textSecondary),
                                              constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                              padding: EdgeInsets.zero,
                                              onPressed: () {
                                                Clipboard.setData(ClipboardData(text: h.text));
                                                onToast('Highlight copied ✓');
                                              },
                                            ),
                                            IconButton(
                                              icon: Icon(Icons.delete_outline_rounded, size: 18, color: p.badText),
                                              constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                              padding: EdgeInsets.zero,
                                              onPressed: () => controller.deleteWebHighlight(h.id),
                                            ),
                                          ],
                                        ),
                                      ),
                                    );
                                  },
                                ),
                              )
                      else if (list.isEmpty)
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 30),
                          child: Text(
                            filterIdx == 0 && !cur.isStartPage
                                ? 'No notes for ${cur.host} yet.\nTap + to write a note or Clip highlighted text.'
                                : 'No saved notes yet.',
                            textAlign: TextAlign.center,
                            style: TextStyle(color: p.textTertiary, fontSize: 13),
                          ),
                        )
                      else
                        Flexible(
                          child: ListView.builder(
                            shrinkWrap: true,
                            itemCount: list.length,
                            itemBuilder: (_, idx) {
                              final n = list[idx];
                              return Padding(
                                padding: const EdgeInsets.only(bottom: 8),
                                child: GlassCard(
                                  radius: 16,
                                  padding: const EdgeInsets.all(12),
                                  onTap: () => openNoteEditor(ctx, n),
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        children: [
                                          Expanded(
                                            child: Text(
                                              n.title,
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w700),
                                            ),
                                          ),
                                          if (n.url.isNotEmpty)
                                            IconButton(
                                              icon: Icon(Icons.open_in_new_rounded, size: 17, color: p.accent),
                                              constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                              padding: EdgeInsets.zero,
                                              onPressed: () {
                                                Navigator.pop(ctx);
                                                controller.navigateActive(n.url);
                                              },
                                            ),
                                          IconButton(
                                            icon: Icon(Icons.copy_rounded, size: 17, color: p.textSecondary),
                                            constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                            padding: EdgeInsets.zero,
                                            onPressed: () {
                                              Clipboard.setData(ClipboardData(text: n.content));
                                              onToast('Note copied ✓');
                                            },
                                          ),
                                          IconButton(
                                            icon: Icon(Icons.delete_outline_rounded, size: 18, color: p.badText),
                                            constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                            padding: EdgeInsets.zero,
                                            onPressed: () => controller.deletePageNote(n.id),
                                          ),
                                        ],
                                      ),
                                      const SizedBox(height: 4),
                                      Text(
                                        n.content,
                                        maxLines: 4,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(color: p.textSecondary, fontSize: 12.8, height: 1.4),
                                      ),
                                      if (n.host.isNotEmpty) ...[
                                        const SizedBox(height: 6),
                                        Text(
                                          n.host,
                                          style: TextStyle(color: p.accent, fontSize: 11, fontWeight: FontWeight.w600),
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
        );
      },
    ),
  );
}
