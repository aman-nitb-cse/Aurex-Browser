import 'package:flutter/material.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Built-in Userscripts & Custom CSS Extensions Manager (auto-injected per matched domain & synced via AXB4).
Future<void> showUserscriptsSheet(BuildContext context, BrowserController controller) async {
  Future<void> openScriptEditor(BuildContext ctx, [AurexUserscript? existing]) async {
    final p = AurexPalette.of(ctx);
    final nameCtrl = TextEditingController(text: existing?.name ?? '');
    final matchCtrl = TextEditingController(text: existing?.matchPattern ?? '*');
    final codeCtrl = TextEditingController(text: existing?.code ?? '');
    var isCss = existing?.isCss ?? false;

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
                        existing == null ? 'New Userscript' : 'Edit Userscript',
                        style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w800),
                      ),
                      const SizedBox(height: 12),
                      GlassSegmented(
                        options: const ['JavaScript', 'Custom CSS'],
                        selectedIndex: isCss ? 1 : 0,
                        onSelected: (i) => setEd(() => isCss = i == 1),
                      ),
                      const SizedBox(height: 10),
                      TextField(
                        controller: nameCtrl,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(
                          labelText: 'Script Name',
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      TextField(
                        controller: matchCtrl,
                        style: TextStyle(color: p.textPrimary, fontSize: 14),
                        decoration: InputDecoration(
                          labelText: 'Match Domains (* or github.com, youtube.com)',
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 10),
                      TextField(
                        controller: codeCtrl,
                        maxLines: 6,
                        style: TextStyle(color: p.textPrimary, fontSize: 12.5, fontFamily: 'monospace'),
                        decoration: InputDecoration(
                          labelText: isCss ? 'CSS Rules' : 'JavaScript Code',
                          alignLabelWithHint: true,
                          labelStyle: TextStyle(color: p.textSecondary),
                          border: OutlineInputBorder(borderRadius: BorderRadius.circular(14)),
                        ),
                      ),
                      const SizedBox(height: 14),
                      SizedBox(
                        width: double.infinity,
                        child: TintedGlassButton(
                          label: 'Save Userscript',
                          icon: Icons.check_rounded,
                          onTap: () async {
                            final name = nameCtrl.text.trim();
                            final code = codeCtrl.text.trim();
                            if (name.isEmpty || code.isEmpty) return;
                            await controller.upsertUserscript(
                              AurexUserscript(
                                id: existing?.id ?? const Uuid().v4(),
                                name: name,
                                matchPattern: matchCtrl.text.trim().isEmpty ? '*' : matchCtrl.text.trim(),
                                code: code,
                                isCss: isCss,
                                enabled: existing?.enabled ?? true,
                                builtIn: existing?.builtIn ?? false,
                              ),
                            );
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
      nameCtrl.dispose();
      matchCtrl.dispose();
      codeCtrl.dispose();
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

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: mq.size.height * 0.80),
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
                      SquircleIcon(icon: Icons.extension_rounded, color: p.purple, size: 32),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Userscripts & CSS', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text('Auto-injected into matching webpages', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: Icons.add_rounded,
                        size: 38,
                        iconSize: 21,
                        accent: true,
                        onTap: () => openScriptEditor(ctx),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  Flexible(
                    child: ListView.builder(
                      shrinkWrap: true,
                      itemCount: controller.userscripts.length,
                      itemBuilder: (_, idx) {
                        final s = controller.userscripts[idx];
                        return Padding(
                          padding: const EdgeInsets.only(bottom: 8),
                          child: GlassCard(
                            radius: 16,
                            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                            onTap: () => openScriptEditor(ctx, s),
                            child: Row(
                              children: [
                                SquircleIcon(
                                  icon: s.isCss ? Icons.palette_rounded : Icons.code_rounded,
                                  color: s.isCss ? p.teal : p.purple,
                                  size: 32,
                                ),
                                const SizedBox(width: 10),
                                Expanded(
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Text(s.name, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w700)),
                                      Text('${s.isCss ? 'CSS' : 'JS'} · Matches: ${s.matchPattern}', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                                    ],
                                  ),
                                ),
                                if (!s.builtIn)
                                  IconButton(
                                    icon: Icon(Icons.delete_outline_rounded, color: p.badText, size: 19),
                                    onPressed: () => controller.deleteUserscript(s.id),
                                  ),
                                GlassToggle(
                                  value: s.enabled,
                                  onChanged: (_) => controller.toggleUserscript(s.id),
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
