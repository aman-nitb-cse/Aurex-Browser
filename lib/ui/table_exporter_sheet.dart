import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/native_bridge.dart';
import '../core/table_exporter.dart';
import 'glass_theme.dart';

/// HTML Table -> CSV & Markdown Exporter Sheet.
Future<void> showTableExporterSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage with data tables first');
    return;
  }

  var loading = true;
  var fetchedOnce = false;
  List<ExtractedTable> tables = const [];

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        if (!fetchedOnce) {
          fetchedOnce = true;
          controller.extractHtmlTablesActive().then((list) {
            if (!ctx.mounted) return;
            setSheetState(() {
              tables = list;
              loading = false;
            });
          });
        }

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
                      SquircleIcon(icon: Icons.table_chart_rounded, color: p.good, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Table to CSV / Markdown', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text('${tables.length} HTML tables found on ${controller.activeTab.host}', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                          ],
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  if (loading)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 34),
                      child: CircularProgressIndicator(color: p.good),
                    )
                  else if (tables.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 30),
                      child: Text(
                        'No structured HTML <table> elements detected on this page.',
                        textAlign: TextAlign.center,
                        style: TextStyle(color: p.textTertiary, fontSize: 13),
                      ),
                    )
                  else
                    Flexible(
                      child: ListView.builder(
                        shrinkWrap: true,
                        itemCount: tables.length,
                        itemBuilder: (_, idx) {
                          final t = tables[idx];
                          final previewHeader = t.rows.isNotEmpty ? t.rows.first.take(4).join(' | ') : '';
                          return Padding(
                            padding: const EdgeInsets.only(bottom: 10),
                            child: GlassCard(
                              radius: 16,
                              padding: const EdgeInsets.all(12),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    '${t.caption} (${t.rowCount} rows × ${t.colCount} cols)',
                                    style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w700),
                                  ),
                                  if (previewHeader.isNotEmpty) ...[
                                    const SizedBox(height: 4),
                                    Text(
                                      previewHeader,
                                      maxLines: 2,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontFamily: 'monospace'),
                                    ),
                                  ],
                                  const SizedBox(height: 10),
                                  Row(
                                    children: [
                                      Expanded(
                                        child: TintedGlassButton(
                                          label: 'Export .CSV',
                                          icon: Icons.download_rounded,
                                          color: p.good,
                                          height: 36,
                                          onTap: () async {
                                            final slug = (controller.activeTab.host.isNotEmpty ? controller.activeTab.host : 'table')
                                                .replaceAll(RegExp(r'[^a-z0-9]'), '_');
                                            final saved = await NativeBridge.saveFileBytes(
                                              fileName: 'aurex_${slug}_table${t.index}.csv',
                                              bytes: Uint8List.fromList(utf8.encode(t.toCsv())),
                                              mime: 'text/csv',
                                            );
                                            if (saved != null) onToast('Saved CSV: $saved ✓');
                                          },
                                        ),
                                      ),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: TintedGlassButton(
                                          label: 'Copy Markdown',
                                          icon: Icons.copy_rounded,
                                          height: 36,
                                          onTap: () {
                                            Clipboard.setData(ClipboardData(text: t.toMarkdown()));
                                            onToast('Markdown table copied ✓');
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
