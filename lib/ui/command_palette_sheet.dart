import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/omnibar_calculator.dart';
import '../core/omnibar_suggestions.dart';
import 'glass_theme.dart';
import 'reader_view_screen.dart';

class _PaletteEntry {
  final String category;
  final String title;
  final String subtitle;
  final IconData icon;
  final Color color;
  final String host;
  final VoidCallback onRun;

  const _PaletteEntry({
    required this.category,
    required this.title,
    required this.subtitle,
    required this.icon,
    required this.color,
    this.host = '',
    required this.onRun,
  });
}

/// Spotlight / Arc-style Liquid Glass Command Palette (`Cmd/Ctrl + K` on Desktop, Menu on Mobile):
/// Instant fuzzy search across Open Tabs, Reading List, Bookmarks, Workspaces, Actions & Quick-Bangs.
Future<void> showCommandPalette(
  BuildContext context,
  BrowserController controller, {
  required VoidCallback onOpenReader,
  required VoidCallback onSaveReadingList,
  required VoidCallback onOpenFind,
  required VoidCallback onOpenDevTools,
  required VoidCallback onOpenUserscripts,
  required VoidCallback onTakeScrollShot,
  required VoidCallback onOpenDoc,
  required VoidCallback onOpenSettings,
  required VoidCallback onPrintPage,
  required VoidCallback onToggleSplit,
  required VoidCallback onOpenTranslate,
  required VoidCallback onOpenQrHandoff,
  required VoidCallback onOpenPageNotes,
  required VoidCallback onClipSelection,
  required VoidCallback onOpenSessions,
  required VoidCallback onOpenGrabber,
  required VoidCallback onCycleAutoScroll,
  required VoidCallback onOpenFeeds,
  required VoidCallback onOpenFocus,
  required VoidCallback onHighlightYellow,
  required VoidCallback onListenPage,
  required VoidCallback onToggleBionic,
  required VoidCallback onRequestPip,
  required VoidCallback onCaptureVideoFrame,
  required VoidCallback onOpenShortcuts,
  required VoidCallback onOpenPrivacyDash,
  required VoidCallback onOpenAiAssistant,
  required VoidCallback onOpenTableExporter,
  required VoidCallback onOpenOutlineSeo,
  required VoidCallback onOpenPageWatcher,
  required VoidCallback onOpenSnippets,
  required VoidCallback onOpenAudioStudio,
  required VoidCallback onOpenSecurityAudit,
  required VoidCallback onPanicBurn,
  required void Function(String msg) onToast,
}) async {
  final queryCtrl = TextEditingController();
  var selectedIdx = 0;

  try {
    await showDialog<void>(
      context: context,
      barrierColor: Colors.black.withValues(alpha: 0.45),
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlgState) {
          final p = AurexPalette.of(ctx);
          final q = queryCtrl.text.trim().toLowerCase();
          final tab = controller.activeTab;

          final calc = OmnibarCalculator.evaluate(queryCtrl.text);

          final all = <_PaletteEntry>[
            if (calc != null)
              _PaletteEntry(
                category: 'CALCULATOR',
                title: '= ${calc.formattedAnswer}',
                subtitle: '${calc.expression} · ${calc.detailLabel}',
                icon: Icons.calculate_rounded,
                color: p.good,
                onRun: () {
                  Clipboard.setData(ClipboardData(text: calc.formattedAnswer));
                  onToast('Copied "${calc.formattedAnswer}" ✓');
                },
              ),
            // Core Browser Actions
            _PaletteEntry(
              category: 'ACTION',
              title: 'New Tab',
              subtitle: 'Open a fresh Start Page tab',
              icon: Icons.add_rounded,
              color: p.accent,
              onRun: () => controller.openNewTab(),
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'New Private Tab',
              subtitle: 'Zero history · Ephemeral cookies',
              icon: Icons.visibility_off_rounded,
              color: p.purple,
              onRun: () => controller.openNewTab(isPrivate: true),
            ),
            if (!tab.isStartPage) ...[
              _PaletteEntry(
                category: 'AI',
                title: 'Aurex AI — Summarize & Ask Page',
                subtitle: '0ms Offline TL;DR or BYOK Gemini / Claude / OpenAI / Ollama',
                icon: Icons.auto_awesome_rounded,
                color: p.purple,
                onRun: onOpenAiAssistant,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.audioGainPercent > 100
                    ? 'Audio Studio & Booster (${tab.audioGainPercent}%)'
                    : 'Audio Studio & Volume Booster (up to 300%)',
                subtitle: 'Web Audio 3-band EQ, Bass Boost & Lecture Voice boost',
                icon: Icons.graphic_eq_rounded,
                color: p.purple,
                onRun: onOpenAudioStudio,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'HTTP Security Headers Audit (A+..D)',
                subtitle: 'Inspect HSTS, CSP, X-Frame-Options & TLS grade',
                icon: Icons.verified_user_rounded,
                color: p.good,
                onRun: onOpenSecurityAudit,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.layoutOutlineActive ? 'Disable CSS Layout Outlines' : 'CSS Layout Debug Outlines',
                subtitle: 'Highlight DOM containers, flex & grid boxes',
                icon: Icons.grid_on_rounded,
                color: p.accent,
                onRun: () => controller.toggleLayoutOutlineActive(),
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.boxInspectorActive ? 'Disable Element Box Inspector' : 'Interactive Element Box Inspector',
                subtitle: 'Tap/hover any element to inspect tag, W×H & styles',
                icon: Icons.ads_click_rounded,
                color: p.indigo,
                onRun: () => controller.toggleBoxInspectorActive(),
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Page Outline (TOC) & SEO Inspector',
                subtitle: 'Jump to H1–H4 headings + inspect OpenGraph tags',
                icon: Icons.toc_rounded,
                color: p.accent,
                onRun: onOpenOutlineSeo,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Export HTML Tables (CSV / Markdown)',
                subtitle: 'Extract data tables from this webpage',
                icon: Icons.table_chart_rounded,
                color: p.good,
                onRun: onOpenTableExporter,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Reader Mode',
                subtitle: 'Clean distraction-free article view',
                icon: Icons.article_rounded,
                color: p.good,
                onRun: onOpenReader,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Save to Offline Reading List',
                subtitle: 'Read anytime without internet',
                icon: Icons.bookmark_add_rounded,
                color: p.teal,
                onRun: onSaveReadingList,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Find in Page',
                subtitle: 'Highlight & jump to text matches',
                icon: Icons.find_in_page_rounded,
                color: p.accent,
                onRun: onOpenFind,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Scrolling Full-Page Screenshot',
                subtitle: 'Save full webpage as PNG',
                icon: Icons.screenshot_rounded,
                color: p.teal,
                onRun: onTakeScrollShot,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Print / Save as PDF',
                subtitle: 'Export current webpage via system print',
                icon: Icons.print_rounded,
                color: p.indigo,
                onRun: onPrintPage,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Translate Webpage (12 Languages)',
                subtitle: 'Instant in-page DOM translation + Original revert',
                icon: Icons.translate_rounded,
                color: p.accent,
                onRun: onOpenTranslate,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'QR Link Handoff',
                subtitle: 'Generate scannable QR code for this page',
                icon: Icons.qr_code_2_rounded,
                color: p.teal,
                onRun: onOpenQrHandoff,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.bionicReading ? 'Disable Bionic Reading' : 'Enable Bionic Reading',
                subtitle: 'Bold word prefixes for faster reading on live pages',
                icon: Icons.format_bold_rounded,
                color: p.purple,
                onRun: onToggleBionic,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'HTML5 Video Picture-in-Picture',
                subtitle: 'Pop out current webpage video into floating PiP',
                icon: Icons.picture_in_picture_alt_rounded,
                color: p.accent,
                onRun: onRequestPip,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Capture Video Frame (PNG)',
                subtitle: 'Save clean PNG snapshot of active HTML5 video',
                icon: Icons.camera_alt_rounded,
                color: p.teal,
                onRun: onCaptureVideoFrame,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.autoRefreshSec > 0 ? 'Stop Tab Auto-Refresh' : 'Auto-Refresh Tab (Every 30s)',
                subtitle: 'Keep live scores, portals & dashboards fresh',
                icon: Icons.autorenew_rounded,
                color: p.good,
                onRun: () {
                  final next = tab.autoRefreshSec > 0 ? 0 : 30;
                  controller.setAutoRefreshActive(next);
                  onToast(next == 0 ? 'Auto-Refresh stopped' : 'Auto-Refreshing every 30s ✓');
                },
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Highlight Selected Text (Persistent)',
                subtitle: 'Yellow highlight saved & auto-reapplied on reload',
                icon: Icons.border_color_rounded,
                color: p.warn,
                onRun: onHighlightYellow,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: controller.isSpeaking ? 'Stop Listening (TTS)' : 'Listen to Webpage (TTS)',
                subtitle: 'Read article aloud hands-free',
                icon: Icons.record_voice_over_rounded,
                color: p.teal,
                onRun: onListenPage,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Clip Highlighted Text to Notes',
                subtitle: 'Save selected webpage quote with source link',
                icon: Icons.content_cut_rounded,
                color: p.warn,
                onRun: onClipSelection,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Page Grabber (Files / Images / Links)',
                subtitle: 'Extract & batch-download page resources',
                icon: Icons.radar_rounded,
                color: p.teal,
                onRun: onOpenGrabber,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.autoScrollSpeed > 0 ? 'Auto-Scroll (${tab.autoScrollSpeed}x -> Cycle/Off)' : 'Hands-Free Auto-Scroll',
                subtitle: 'Smooth teleprompter scrolling for long pages',
                icon: Icons.swap_vert_circle_rounded,
                color: p.purple,
                onRun: onCycleAutoScroll,
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: tab.colorFilter == PageColorFilter.grayscale ? 'Disable Grayscale / E-Ink Mode' : 'Grayscale / E-Ink Mode',
                subtitle: 'Monochrome distraction-free reading filter',
                icon: Icons.contrast_rounded,
                color: p.indigo,
                onRun: () {
                  final next = tab.colorFilter == PageColorFilter.grayscale
                      ? PageColorFilter.none
                      : PageColorFilter.grayscale;
                  controller.setPageColorFilterActive(next);
                  onToast(next == PageColorFilter.grayscale ? 'Grayscale E-Ink Mode ON ✓' : 'Normal Colors restored');
                },
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Duplicate Current Tab',
                subtitle: 'Clone this webpage into a new tab',
                icon: Icons.control_point_duplicate_rounded,
                color: p.accent,
                onRun: () => controller.duplicateTab(tab.id),
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Scroll to Top of Page',
                subtitle: 'Smoothly jump back to top',
                icon: Icons.vertical_align_top_rounded,
                color: p.indigo,
                onRun: () => controller.scrollToTopActive(),
              ),
              _PaletteEntry(
                category: 'ACTION',
                title: 'Aurex DevTools & JS Console',
                subtitle: 'Inspect logs, storage, DOM & HTML',
                icon: Icons.terminal_rounded,
                color: p.good,
                onRun: onOpenDevTools,
              ),
            ],
            _PaletteEntry(
              category: 'ACTION',
              title: controller.changedWatchedCount > 0
                  ? 'Page Watcher (${controller.changedWatchedCount} updated!)'
                  : 'Page Watcher (Website Change Monitor)',
              subtitle: '${controller.watchedPages.length} watched pages · SHA-256 diff tracking',
              icon: Icons.track_changes_rounded,
              color: p.teal,
              onRun: onOpenPageWatcher,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Snippets & Form Quick-Fill Vault',
              subtitle: '${controller.textSnippets.length} reusable text & code snippets',
              icon: Icons.content_paste_rounded,
              color: p.indigo,
              onRun: onOpenSnippets,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'RSS & Atom Feeds',
              subtitle: '${controller.feedSubscriptions.length} subscriptions · Auto-discover feeds',
              icon: Icons.rss_feed_rounded,
              color: p.warn,
              onRun: onOpenFeeds,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: controller.focusActive ? 'Focus Mode (${controller.focusTimeFormatted} left)' : 'Start Focus / Pomodoro Mode',
              subtitle: 'Timer + distraction site blocker',
              icon: Icons.self_improvement_rounded,
              color: p.good,
              onRun: onOpenFocus,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Saved Tab Sessions',
              subtitle: '${controller.savedSessions.length} saved collections (AXB4 synced)',
              icon: Icons.layers_rounded,
              color: p.indigo,
              onRun: onOpenSessions,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Page Notes & Scratchpad',
              subtitle: '${controller.pageNotes.length} saved notes (synced in AXB4)',
              icon: Icons.sticky_note_2_rounded,
              color: p.warn,
              onRun: onOpenPageNotes,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Userscripts & Custom CSS',
              subtitle: '${controller.userscripts.where((s) => s.enabled).length} active page scripts',
              icon: Icons.extension_rounded,
              color: p.purple,
              onRun: onOpenUserscripts,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: controller.splitTab != null ? 'Close Split View' : 'Open Split View',
              subtitle: 'View two tabs side-by-side (Desktop)',
              icon: Icons.vertical_split_rounded,
              color: p.accent,
              onRun: onToggleSplit,
            ),
            if (controller.recentlyClosedTabs.isNotEmpty)
              _PaletteEntry(
                category: 'ACTION',
                title: 'Reopen Last Closed Tab',
                subtitle: controller.recentlyClosedTabs.first.title,
                icon: Icons.restore_rounded,
                color: p.warn,
                onRun: () => controller.reopenLastClosedTab(),
              ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Sleep Idle Tabs Now',
              subtitle: '${controller.awakeWebTabsCount} awake · ${controller.sleepingTabsCount} sleeping',
              icon: Icons.bedtime_rounded,
              color: p.indigo,
              onRun: () {
                controller.sleepAllInactiveTabsNow();
                onToast('Idle tabs put to sleep to free RAM ✓');
              },
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Open Offline Document (PDF/DOCX/PPTX/XLSX)',
              subtitle: 'Open local Office files & PDFs',
              icon: Icons.description_rounded,
              color: p.warn,
              onRun: onOpenDoc,
            ),
            _PaletteEntry(
              category: 'PRIVACY',
              title: 'Panic Burn Private Session',
              subtitle: 'Close all private tabs, stop audio & lock private vault',
              icon: Icons.local_fire_department_rounded,
              color: p.bad,
              onRun: onPanicBurn,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Privacy Audit & Clear Data',
              subtitle: '${controller.recentBlockedLogs.length} blocked domains logged · selective clear',
              icon: Icons.verified_user_rounded,
              color: p.good,
              onRun: onOpenPrivacyDash,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Deduplicate Workspace Tabs',
              subtitle: 'Auto-close duplicate URLs (keeps pinned & active safe)',
              icon: Icons.filter_none_rounded,
              color: p.teal,
              onRun: () {
                final removed = controller.deduplicateWorkspaceTabs();
                onToast(removed > 0 ? 'Closed $removed duplicate tabs ✓' : 'No duplicate tabs found');
              },
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Sort Workspace Tabs by Domain',
              subtitle: 'Tidy open tabs alphabetically A-Z',
              icon: Icons.sort_by_alpha_rounded,
              color: p.accent,
              onRun: () {
                controller.sortWorkspaceTabsByDomain();
                onToast('Workspace tabs sorted A-Z ✓');
              },
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Keyboard Shortcuts & Gestures',
              subtitle: 'Complete Desktop + Mobile cheat sheet (Cmd/Ctrl+/)',
              icon: Icons.keyboard_rounded,
              color: p.accent,
              onRun: onOpenShortcuts,
            ),
            _PaletteEntry(
              category: 'ACTION',
              title: 'Browser Settings',
              subtitle: 'Sync, Wallpapers, Shield, Memory Saver',
              icon: Icons.settings_rounded,
              color: p.accent,
              onRun: onOpenSettings,
            ),

            // Open Tabs across all workspaces
            ...controller.tabs.map((t) => _PaletteEntry(
                  category: t.isPrivate ? 'PRIVATE TAB' : 'OPEN TAB',
                  title: t.title,
                  subtitle: t.isStartPage ? 'Start Page' : (t.host.isNotEmpty ? t.host : t.url),
                  icon: t.isPrivate ? Icons.visibility_off_rounded : Icons.tab_rounded,
                  color: t.isPrivate ? p.purple : p.accent,
                  host: t.host,
                  onRun: () {
                    if (!t.isPrivate && t.workspaceId != controller.activeWorkspaceId) {
                      controller.selectWorkspace(t.workspaceId);
                    }
                    controller.selectTab(t.id);
                  },
                )),

            // Workspaces
            ...controller.workspaces.map((ws) => _PaletteEntry(
                  category: 'WORKSPACE',
                  title: 'Switch to ${ws.name}',
                  subtitle: 'Workspace',
                  icon: Icons.workspaces_rounded,
                  color: Color(ws.colorValue),
                  onRun: () => controller.selectWorkspace(ws.id),
                )),

            // Offline Reading List
            ...controller.readingList.map((r) => _PaletteEntry(
                  category: 'READING LIST',
                  title: r.title,
                  subtitle: '${r.siteName} · ${r.readMinutes} min · Offline',
                  icon: Icons.menu_book_rounded,
                  color: p.teal,
                  host: r.siteName,
                  onRun: () {
                    Navigator.push(
                      context,
                      MaterialPageRoute(
                        builder: (_) => ReaderViewScreen(
                          article: r.toArticle(),
                          glowStrength: controller.bgGlow,
                        ),
                      ),
                    );
                  },
                )),

            // Bookmarks
            ...controller.bookmarks.map((b) => _PaletteEntry(
                  category: 'BOOKMARK',
                  title: b.title,
                  subtitle: '${b.folder} · ${b.host}',
                  icon: Icons.star_rounded,
                  color: p.warn,
                  host: b.host,
                  onRun: () => controller.navigateActive(b.url),
                )),
          ];

          final filtered = q.isEmpty
              ? all.take(12).toList(growable: false)
              : all
                  .where((e) =>
                      e.category == 'CALCULATOR' ||
                      e.title.toLowerCase().contains(q) ||
                      e.subtitle.toLowerCase().contains(q) ||
                      e.category.toLowerCase().contains(q))
                  .take(14)
                  .toList(growable: false);

          // Also support direct URL / Quick-Bang execution if user types a query
          final canDirectGo = q.isNotEmpty && filtered.isEmpty;
          final effectiveSel = filtered.isEmpty ? 0 : selectedIdx.clamp(0, filtered.length - 1);

          void executeCurrent() {
            if (filtered.isNotEmpty) {
              final chosen = filtered[effectiveSel];
              Navigator.pop(ctx);
              chosen.onRun();
            } else if (canDirectGo) {
              final raw = queryCtrl.text.trim();
              Navigator.pop(ctx);
              controller.navigateActive(raw);
            }
          }

          return Dialog(
            backgroundColor: Colors.transparent,
            insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 28),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 560, maxHeight: 500),
              child: CallbackShortcuts(
                bindings: {
                  const SingleActivator(LogicalKeyboardKey.arrowDown): () {
                    if (filtered.isNotEmpty) {
                      setDlgState(() => selectedIdx = (effectiveSel + 1) % filtered.length);
                    }
                  },
                  const SingleActivator(LogicalKeyboardKey.arrowUp): () {
                    if (filtered.isNotEmpty) {
                      setDlgState(() => selectedIdx = (effectiveSel - 1 + filtered.length) % filtered.length);
                    }
                  },
                  const SingleActivator(LogicalKeyboardKey.escape): () => Navigator.pop(ctx),
                },
                child: GlassCard(
                  radius: AurexRadii.window,
                  optical: true,
                  opacityOverride: p.dark ? 0.93 : 0.97,
                  padding: const EdgeInsets.all(14),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      // Search Command Input
                      Container(
                        height: 46,
                        padding: const EdgeInsets.symmetric(horizontal: 14),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.dark ? Colors.white.withValues(alpha: 0.08) : const Color(0xFF0F172A).withValues(alpha: 0.06),
                          border: Border.all(color: p.accent.withValues(alpha: 0.48), width: 1.1),
                        ),
                        child: Row(
                          children: [
                            Icon(Icons.bolt_rounded, color: p.accent, size: 20),
                            const SizedBox(width: 9),
                            Expanded(
                              child: TextField(
                                controller: queryCtrl,
                                autofocus: true,
                                onChanged: (_) => setDlgState(() => selectedIdx = 0),
                                onSubmitted: (_) => executeCurrent(),
                                style: TextStyle(color: p.textPrimary, fontSize: 15),
                                decoration: InputDecoration(
                                  hintText: 'Jump to tab, bookmark, action, or !bang…',
                                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                                  border: InputBorder.none,
                                  isDense: true,
                                ),
                              ),
                            ),
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(6),
                                color: p.separator,
                              ),
                              child: Text('ESC', style: TextStyle(color: p.textSecondary, fontSize: 10, fontWeight: FontWeight.w700)),
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(height: 10),
                      Flexible(
                        child: filtered.isEmpty
                            ? InkWell(
                                borderRadius: BorderRadius.circular(14),
                                onTap: executeCurrent,
                                child: Padding(
                                  padding: const EdgeInsets.all(16),
                                  child: Row(
                                    children: [
                                      SquircleIcon(icon: Icons.search_rounded, color: p.accent, size: 32),
                                      const SizedBox(width: 12),
                                      Expanded(
                                        child: Text(
                                          OmnibarSuggestionsEngine.resolveBangUrl(queryCtrl.text, customBangs: controller.customBangs) != null
                                              ? 'Run Quick-Bang: "${queryCtrl.text.trim()}"'
                                              : 'Search / Open "${queryCtrl.text.trim()}"',
                                          style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600),
                                        ),
                                      ),
                                      Icon(Icons.arrow_forward_rounded, color: p.accent, size: 18),
                                    ],
                                  ),
                                ),
                              )
                            : ListView.builder(
                                shrinkWrap: true,
                                itemCount: filtered.length,
                                itemBuilder: (_, idx) {
                                  final item = filtered[idx];
                                  final sel = idx == effectiveSel;
                                  return InkWell(
                                    borderRadius: BorderRadius.circular(14),
                                    onTap: () {
                                      Navigator.pop(ctx);
                                      item.onRun();
                                    },
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 9),
                                      margin: const EdgeInsets.only(bottom: 3),
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(14),
                                        color: sel ? p.accent.withValues(alpha: p.dark ? 0.22 : 0.12) : Colors.transparent,
                                        border: Border.all(
                                          color: sel ? p.accent.withValues(alpha: 0.45) : Colors.transparent,
                                        ),
                                      ),
                                      child: Row(
                                        children: [
                                          if (item.host.isNotEmpty)
                                            SiteFaviconAvatar(host: item.host, title: item.title, size: 30, radius: 8)
                                          else
                                            SquircleIcon(icon: item.icon, color: item.color, size: 30),
                                          const SizedBox(width: 11),
                                          Expanded(
                                            child: Column(
                                              crossAxisAlignment: CrossAxisAlignment.start,
                                              children: [
                                                Text(
                                                  item.title,
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                  style: TextStyle(color: p.textPrimary, fontSize: 13.8, fontWeight: FontWeight.w600),
                                                ),
                                                Text(
                                                  item.subtitle,
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                  style: TextStyle(color: p.textSecondary, fontSize: 11.4),
                                                ),
                                              ],
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          Container(
                                            padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(999),
                                              color: item.color.withValues(alpha: 0.16),
                                            ),
                                            child: Text(
                                              item.category,
                                              style: TextStyle(color: item.color, fontSize: 9.8, fontWeight: FontWeight.w800),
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
                  ),
                ),
              ),
            ),
          );
        },
      ),
    );
  } finally {
    queryCtrl.dispose();
  }
}
