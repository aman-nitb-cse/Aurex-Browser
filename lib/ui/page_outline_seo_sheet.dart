import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Page Outline (H1–H4 Table of Contents with 1-tap smooth jump) + SEO & OpenGraph Inspector.
Future<void> showPageOutlineSeoSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage first to view Outline & SEO metadata');
    return;
  }

  var seg = 0; // 0 = Outline (TOC), 1 = SEO & Meta
  var loading = true;
  var fetchedOnce = false;
  PageSeoMetadata meta = const PageSeoMetadata();

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        if (!fetchedOnce) {
          fetchedOnce = true;
          controller.extractOutlineAndSeoActive().then((m) {
            if (!ctx.mounted) return;
            setSheetState(() {
              meta = m;
              loading = false;
            });
          });
        }

        final p = AurexPalette.of(ctx);
        final mq = MediaQuery.of(ctx);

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
                      SquircleIcon(icon: Icons.toc_rounded, color: p.accent, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Outline & SEO', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text(
                              '${meta.headings.length} headings · ${meta.wordCount} words',
                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  GlassSegmented(
                    options: ['Outline (${meta.headings.length})', 'SEO & OpenGraph'],
                    selectedIndex: seg,
                    onSelected: (i) => setSheetState(() => seg = i),
                  ),
                  const SizedBox(height: 10),
                  if (loading)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 34),
                      child: CircularProgressIndicator(color: p.accent),
                    )
                  else if (seg == 0)
                    meta.headings.isEmpty
                        ? Padding(
                            padding: const EdgeInsets.symmetric(vertical: 28),
                            child: Text('No H1–H4 headings found on this page', style: TextStyle(color: p.textTertiary)),
                          )
                        : Flexible(
                            child: ListView.builder(
                              shrinkWrap: true,
                              itemCount: meta.headings.length,
                              itemBuilder: (_, idx) {
                                final h = meta.headings[idx];
                                final indent = ((h.level - 1) * 14.0).clamp(0.0, 42.0);
                                return InkWell(
                                  borderRadius: BorderRadius.circular(12),
                                  onTap: () async {
                                    Navigator.pop(ctx);
                                    await controller.scrollToHeadingActive(h.id);
                                  },
                                  child: Padding(
                                    padding: EdgeInsets.fromLTRB(6 + indent, 8, 6, 8),
                                    child: Row(
                                      children: [
                                        Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(6),
                                            color: p.accent.withValues(alpha: h.level == 1 ? 0.24 : 0.13),
                                          ),
                                          child: Text(
                                            'H${h.level}',
                                            style: TextStyle(color: p.accent, fontSize: 10, fontWeight: FontWeight.w800),
                                          ),
                                        ),
                                        const SizedBox(width: 9),
                                        Expanded(
                                          child: Text(
                                            h.text,
                                            maxLines: 2,
                                            overflow: TextOverflow.ellipsis,
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: h.level == 1 ? 14 : 13,
                                              fontWeight: h.level <= 2 ? FontWeight.w700 : FontWeight.w500,
                                            ),
                                          ),
                                        ),
                                        Icon(Icons.arrow_forward_ios_rounded, size: 12, color: p.textTertiary),
                                      ],
                                    ),
                                  ),
                                );
                              },
                            ),
                          )
                  else
                    Flexible(
                      child: SingleChildScrollView(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            GlassCard(
                              radius: 16,
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                              child: Row(
                                children: [
                                  Expanded(child: _SeoStat('${meta.wordCount}', 'Words', p.accent)),
                                  Container(width: 0.7, height: 24, color: p.separator),
                                  Expanded(child: _SeoStat('${meta.linkCount}', 'Links', p.teal)),
                                  Container(width: 0.7, height: 24, color: p.separator),
                                  Expanded(child: _SeoStat('${meta.imageCount}', 'Images', p.warnText)),
                                  Container(width: 0.7, height: 24, color: p.separator),
                                  Expanded(child: _SeoStat(meta.lang.isEmpty ? '—' : meta.lang.toUpperCase(), 'Lang', p.goodText)),
                                ],
                              ),
                            ),
                            const SizedBox(height: 10),
                            ...[
                              ('Title', meta.title),
                              ('Meta Description', meta.description),
                              ('Canonical URL', meta.canonical),
                              ('og:title', meta.ogTitle),
                              ('og:description', meta.ogDescription),
                              ('og:image', meta.ogImage),
                            ].where((pair) => pair.$2.isNotEmpty).map((pair) => Padding(
                                  padding: const EdgeInsets.only(bottom: 8),
                                  child: GlassCard(
                                    radius: 14,
                                    padding: const EdgeInsets.all(11),
                                    onTap: () {
                                      Clipboard.setData(ClipboardData(text: pair.$2));
                                      onToast('Copied ${pair.$1} ✓');
                                    },
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Text(pair.$1, style: TextStyle(color: p.accent, fontSize: 11, fontWeight: FontWeight.w700)),
                                        const SizedBox(height: 3),
                                        SelectableText(
                                          pair.$2,
                                          style: TextStyle(color: p.textPrimary, fontSize: 12.6, height: 1.38),
                                        ),
                                      ],
                                    ),
                                  ),
                                )),
                          ],
                        ),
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

class _SeoStat extends StatelessWidget {
  final String value;
  final String label;
  final Color color;

  const _SeoStat(this.value, this.label, this.color);

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(value, style: TextStyle(color: color, fontSize: 15, fontWeight: FontWeight.w800)),
        Text(label, style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w600)),
      ],
    );
  }
}
