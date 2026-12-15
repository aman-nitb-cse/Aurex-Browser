import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Smart Web Snippets & Form Quick-Fill Vault:
/// 1-tap inject reusable text (emails, links, code templates, form answers) into the active webpage input
/// or copy cleanly to clipboard (non-private snippets sync via AXB4).
Future<void> showSnippetsSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  Future<void> openEditor(BuildContext ctx, [TextSnippet? existing]) async {
    final p = AurexPalette.of(ctx);
    final labelCtrl = TextEditingController(text: existing?.label ?? '');
    final shortCtrl = TextEditingController(text: existing?.shortcut ?? '');
    final bodyCtrl = TextEditingController(text: existing?.content ?? '');
    var isPrivate = existing?.isPrivate ?? false;

    try {
      await showModalBottomSheet<void>(
        context: ctx,
        isScrollControlled: true,
        useSafeArea: true,
        backgroundColor: Colors.transparent,
        builder: (eCtx) => StatefulBuilder(
          builder: (eCtx, setEd) {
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
                        existing == null ? 'New Quick-Fill Snippet' : 'Edit Snippet',
                        style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w800),
                      ),
                      const SizedBox(height: 12),
                      TextField(
                        controller: labelCtrl,
                        autofocus: true,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(
                          labelText: 'Label (e.g. Portfolio URL, Bio, Email)',
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      TextField(
                        controller: shortCtrl,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(
                          labelText: 'Tag / Shortcut (optional, e.g. /bio)',
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      TextField(
                        controller: bodyCtrl,
                        maxLines: 5,
                        style: TextStyle(color: p.textPrimary, fontSize: 13.5, height: 1.4),
                        decoration: InputDecoration(
                          labelText: 'Snippet Content',
                          alignLabelWithHint: true,
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              'Local-only (exclude from Drive backup)',
                              style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                            ),
                          ),
                          GlassToggle(value: isPrivate, onChanged: (v) => setEd(() => isPrivate = v)),
                        ],
                      ),
                      const SizedBox(height: 14),
                      SizedBox(
                        width: double.infinity,
                        child: TintedGlassButton(
                          label: 'Save Snippet',
                          icon: Icons.check_rounded,
                          onTap: () async {
                            final lbl = labelCtrl.text.trim();
                            final body = bodyCtrl.text;
                            if (lbl.isEmpty || body.trim().isEmpty) return;
                            await controller.upsertTextSnippet(TextSnippet(
                              id: existing?.id ?? const Uuid().v4(),
                              label: lbl,
                              shortcut: shortCtrl.text.trim(),
                              content: body,
                              isPrivate: isPrivate,
                              createdAtMs: existing?.createdAtMs ?? DateTime.now().millisecondsSinceEpoch,
                            ));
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
        ),
      );
    } finally {
      labelCtrl.dispose();
      shortCtrl.dispose();
      bodyCtrl.dispose();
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
        final list = controller.textSnippets;
        final canInject = !controller.activeTab.isStartPage;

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
                      SquircleIcon(icon: Icons.content_paste_rounded, color: p.indigo, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Snippets & Quick-Fill', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text(
                              canInject ? 'Tap Insert to fill the active webpage form' : 'Reusable text & code templates',
                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                            ),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: Icons.add_rounded,
                        size: 36,
                        iconSize: 20,
                        accent: true,
                        onTap: () => openEditor(ctx),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  if (list.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 28),
                      child: Text('No snippets saved yet. Tap + to create one.', style: TextStyle(color: p.textTertiary)),
                    )
                  else
                    Flexible(
                      child: ListView.builder(
                        shrinkWrap: true,
                        itemCount: list.length,
                        itemBuilder: (_, idx) {
                          final s = list[idx];
                          return Padding(
                            padding: const EdgeInsets.only(bottom: 8),
                            child: GlassCard(
                              radius: 16,
                              padding: const EdgeInsets.all(12),
                              onTap: () => openEditor(ctx, s),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Row(
                                    children: [
                                      Expanded(
                                        child: Text(
                                          s.shortcut.isNotEmpty ? '${s.label}  ${s.shortcut}' : s.label,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                      if (s.isPrivate)
                                        Padding(
                                          padding: const EdgeInsets.only(right: 4),
                                          child: Icon(Icons.lock_outline_rounded, size: 14, color: p.purple),
                                        ),
                                      if (canInject)
                                        GlowPress(
                                          onTap: () async {
                                            Navigator.pop(ctx);
                                            final ok = await controller.injectSnippetActive(s.content);
                                            if (ok) {
                                              onToast('Inserted "${s.label}" into form ✓');
                                            } else {
                                              Clipboard.setData(ClipboardData(text: s.content));
                                              onToast('No active input — copied "${s.label}" ✓');
                                            }
                                          },
                                          child: Container(
                                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(999),
                                              color: p.accent.withValues(alpha: 0.20),
                                            ),
                                            child: Text('Insert', style: TextStyle(color: p.accent, fontSize: 11.5, fontWeight: FontWeight.w800)),
                                          ),
                                        ),
                                      IconButton(
                                        icon: Icon(Icons.copy_rounded, size: 17, color: p.textSecondary),
                                        constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                        padding: EdgeInsets.zero,
                                        onPressed: () {
                                          Clipboard.setData(ClipboardData(text: s.content));
                                          onToast('Copied "${s.label}" ✓');
                                        },
                                      ),
                                      IconButton(
                                        icon: Icon(Icons.delete_outline_rounded, size: 18, color: p.badText),
                                        constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                        padding: EdgeInsets.zero,
                                        onPressed: () => controller.deleteTextSnippet(s.id),
                                      ),
                                    ],
                                  ),
                                  const SizedBox(height: 4),
                                  Text(
                                    s.content,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(color: p.textSecondary, fontSize: 12, fontFamily: 'monospace'),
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
