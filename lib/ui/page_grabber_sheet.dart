import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Smart Page Grabber — inspects & filters every Image, Video, Downloadable File & Link on the current webpage
/// with 1-tap Chunked Download, Batch Download, and Copy All URLs.
Future<void> showPageGrabberSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage first to grab links & media');
    return;
  }

  var loading = true;
  List<GrabbedResource> resources = const [];
  var filterKind = 'all'; // all | file | video | image | link
  final searchCtrl = TextEditingController();
  var query = '';
  var fetchedOnce = false;

  try {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setSheetState) {
          if (!fetchedOnce) {
            fetchedOnce = true;
            controller.extractPageResourcesActive().then((list) {
              if (!ctx.mounted) return;
              setSheetState(() {
                resources = list;
                loading = false;
              });
            });
          }

          final p = AurexPalette.of(ctx);
          final mq = MediaQuery.of(ctx);
          final availH = (mq.size.height - mq.padding.top - mq.viewInsets.bottom - 20)
              .clamp(280.0, mq.size.height * 0.86);

          int countOf(String k) => k == 'all' ? resources.length : resources.where((r) => r.kind == k).length;
          final filtered = resources.where((r) {
            if (filterKind != 'all' && r.kind != filterKind) return false;
            if (query.isEmpty) return true;
            return r.label.toLowerCase().contains(query) || r.url.toLowerCase().contains(query);
          }).toList(growable: false);

          return Padding(
            padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 12),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: availH),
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
                        SquircleIcon(icon: Icons.radar_rounded, color: p.teal, size: 34),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Page Grabber', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                              Text('${filtered.length} resources on ${controller.activeTab.host}', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                        if (filtered.isNotEmpty)
                          TextButton.icon(
                            icon: Icon(Icons.copy_all_rounded, size: 16, color: p.accent),
                            label: Text('Copy All', style: TextStyle(color: p.accent, fontSize: 12, fontWeight: FontWeight.w700)),
                            onPressed: () {
                              final allText = filtered.map((r) => r.url).join('\n');
                              Clipboard.setData(ClipboardData(text: allText));
                              onToast('Copied ${filtered.length} URLs ✓');
                            },
                          ),
                      ],
                    ),
                    const SizedBox(height: 10),
                    Container(
                      height: 38,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                        border: Border.all(color: p.separator),
                      ),
                      child: TextField(
                        controller: searchCtrl,
                        onChanged: (v) => setSheetState(() => query = v.trim().toLowerCase()),
                        style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                        decoration: InputDecoration(
                          hintText: 'Filter by filename, extension or URL…',
                          hintStyle: TextStyle(color: p.textTertiary, fontSize: 13),
                          prefixIcon: Icon(Icons.search_rounded, size: 18, color: p.textTertiary),
                          border: InputBorder.none,
                          contentPadding: const EdgeInsets.symmetric(vertical: 9),
                        ),
                      ),
                    ),
                    const SizedBox(height: 8),
                    SizedBox(
                      height: 32,
                      child: ListView(
                        scrollDirection: Axis.horizontal,
                        children: [
                          ('all', 'All', p.accent),
                          ('file', 'Files', p.good),
                          ('video', 'Videos', p.purple),
                          ('image', 'Images', p.warn),
                          ('link', 'Links', p.teal),
                        ].map((entry) {
                          final sel = filterKind == entry.$1;
                          final cnt = countOf(entry.$1);
                          return Padding(
                            padding: const EdgeInsets.only(right: 6),
                            child: GestureDetector(
                              onTap: () => setSheetState(() => filterKind = entry.$1),
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 11),
                                alignment: Alignment.center,
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(999),
                                  color: sel ? entry.$3 : entry.$3.withValues(alpha: p.dark ? 0.16 : 0.11),
                                  border: Border.all(color: sel ? Colors.white38 : entry.$3.withValues(alpha: 0.35)),
                                ),
                                child: Text(
                                  '${entry.$2} ($cnt)',
                                  style: TextStyle(
                                    color: sel ? Colors.white : p.textPrimary,
                                    fontSize: 11.5,
                                    fontWeight: sel ? FontWeight.w700 : FontWeight.w600,
                                  ),
                                ),
                              ),
                            ),
                          );
                        }).toList(),
                      ),
                    ),
                    const SizedBox(height: 10),
                    if (loading)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 34),
                        child: CircularProgressIndicator(color: p.accent),
                      )
                    else if (filtered.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 30),
                        child: Text('No matching resources found', style: TextStyle(color: p.textTertiary)),
                      )
                    else
                      Flexible(
                        child: ListView.builder(
                          shrinkWrap: true,
                          itemCount: filtered.length,
                          itemBuilder: (_, idx) {
                            final r = filtered[idx];
                            final IconData ic;
                            final Color col;
                            switch (r.kind) {
                              case 'video':
                                ic = Icons.movie_rounded;
                                col = p.purple;
                                break;
                              case 'image':
                                ic = Icons.image_rounded;
                                col = p.warn;
                                break;
                              case 'file':
                                ic = Icons.insert_drive_file_rounded;
                                col = p.good;
                                break;
                              default:
                                ic = Icons.link_rounded;
                                col = p.teal;
                            }
                            return Padding(
                              padding: const EdgeInsets.only(bottom: 7),
                              child: GlassCard(
                                radius: 15,
                                padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 8),
                                onTap: () {
                                  Navigator.pop(ctx);
                                  controller.openNewTab(url: r.url, isPrivate: controller.activeTab.isPrivate);
                                },
                                child: Row(
                                  children: [
                                    SquircleIcon(icon: ic, color: col, size: 30),
                                    const SizedBox(width: 10),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(r.label, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600)),
                                          Text(r.url, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11)),
                                        ],
                                      ),
                                    ),
                                    IconButton(
                                      icon: Icon(Icons.copy_rounded, size: 17, color: p.textSecondary),
                                      constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                                      padding: EdgeInsets.zero,
                                      onPressed: () {
                                        Clipboard.setData(ClipboardData(text: r.url));
                                        onToast('URL copied ✓');
                                      },
                                    ),
                                    IconButton(
                                      icon: Icon(Icons.download_rounded, size: 19, color: p.accent),
                                      constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                                      padding: EdgeInsets.zero,
                                      tooltip: 'Chunked Download',
                                      onPressed: () {
                                        controller.startDownload(r.url);
                                        onToast('Chunked download started ✓');
                                      },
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
  } finally {
    searchCtrl.dispose();
  }
}
