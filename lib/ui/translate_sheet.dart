import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/page_translator.dart';
import 'glass_theme.dart';

/// Daybreak Liquid Glass Webpage Translator Sheet (12 languages + instant Revert to Original).
Future<void> showTranslateSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage first to translate it');
    return;
  }

  String? busyLang;

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        final p = AurexPalette.of(ctx);
        final cur = controller.activeTab;
        final activeLang = cur.translatedLang;

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: GlassCard(
            radius: AurexRadii.window,
            optical: true,
            opacityOverride: p.dark ? 0.92 : 0.96,
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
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
                    SquircleIcon(icon: Icons.translate_rounded, color: p.accent, size: 34),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('Translate Webpage', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                          Text(
                            activeLang.isNotEmpty
                                ? 'Currently translated to ${PageTranslator.labelFor(activeLang)}'
                                : 'Tap any language to translate in-place',
                            style: TextStyle(color: p.textSecondary, fontSize: 11.8),
                          ),
                        ],
                      ),
                    ),
                    if (activeLang.isNotEmpty)
                      TextButton(
                        onPressed: busyLang != null
                            ? null
                            : () async {
                                await controller.revertTranslationActive();
                                if (ctx.mounted) Navigator.pop(ctx);
                                onToast('Restored original language ✓');
                              },
                        child: Text('Original', style: TextStyle(color: p.warnText, fontWeight: FontWeight.w700)),
                      ),
                  ],
                ),
                const SizedBox(height: 14),
                GridView.builder(
                  shrinkWrap: true,
                  physics: const NeverScrollableScrollPhysics(),
                  gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                    crossAxisCount: 3,
                    crossAxisSpacing: 8,
                    mainAxisSpacing: 8,
                    childAspectRatio: 2.05,
                  ),
                  itemCount: PageTranslator.languages.length,
                  itemBuilder: (_, idx) {
                    final lang = PageTranslator.languages[idx];
                    final selected = activeLang == lang.code;
                    final loading = busyLang == lang.code;
                    return GlowPress(
                      onTap: busyLang != null
                          ? null
                          : () async {
                              setSheetState(() => busyLang = lang.code);
                              final ok = await controller.translateActivePage(lang.code);
                              if (ctx.mounted) {
                                Navigator.pop(ctx);
                                onToast(ok
                                    ? 'Page translated to ${lang.name} ✓'
                                    : 'Could not translate this page');
                              }
                            },
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(14),
                          color: selected
                              ? p.accent
                              : (p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05)),
                          border: Border.all(
                            color: selected ? Colors.white38 : p.separator,
                          ),
                        ),
                        alignment: Alignment.center,
                        child: loading
                            ? SizedBox(
                                width: 16,
                                height: 16,
                                child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                  color: selected ? Colors.white : p.accent,
                                ),
                              )
                            : Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Text(
                                    lang.name,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: selected ? Colors.white : p.textPrimary,
                                      fontSize: 12.5,
                                      fontWeight: FontWeight.w700,
                                    ),
                                  ),
                                  Text(
                                    lang.nativeName,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: selected ? Colors.white70 : p.textSecondary,
                                      fontSize: 10.5,
                                    ),
                                  ),
                                ],
                              ),
                      ),
                    );
                  },
                ),
              ],
            ),
          ),
        );
      },
    ),
  );
}
