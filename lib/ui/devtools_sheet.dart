import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import 'glass_theme.dart';

/// Built-in Mobile & Desktop Web Inspector (Console Logs + Interactive JS REPL + Storage/Cookies + HTML Source).
Future<void> showDevToolsSheet(BuildContext context, BrowserController controller) async {
  var tab = 0; // 0 = Console, 1 = DOM, 2 = Perf, 3 = Design Palette/Fonts, 4 = HTML
  final jsCtrl = TextEditingController();
  final liveCssCtrl = TextEditingController();
  var hideSticky = false;
  List<(String, String)> lsEntries = const [];
  List<(String, String)> cookieEntries = const [];
  bool storageLoaded = false;
  String perfReport = '';
  String htmlSource = '';
  List<String> designColors = const [];
  List<String> designFonts = const [];
  bool designLoaded = false;
  bool loadingExtra = false;

  Future<void> loadExtra(int targetTab, StateSetter setSheetState) async {
    setSheetState(() => loadingExtra = true);
    if (targetTab == 1) {
      final raw = await controller.readEditableStorageActive();
      var ls = <(String, String)>[];
      var ck = <(String, String)>[];
      try {
        final decoded = jsonDecode(raw);
        if (decoded is Map) {
          for (final e in ((decoded['localStorage'] as List?) ?? const []).whereType<Map>()) {
            ls.add(((e['k'] as String?) ?? '', (e['v'] as String?) ?? ''));
          }
          for (final e in ((decoded['cookies'] as List?) ?? const []).whereType<Map>()) {
            ck.add(((e['k'] as String?) ?? '', (e['v'] as String?) ?? ''));
          }
        }
      } catch (_) {}
      setSheetState(() {
        lsEntries = ls;
        cookieEntries = ck;
        storageLoaded = true;
        loadingExtra = false;
      });
    } else if (targetTab == 2) {
      final perf = await controller.collectPerfMetricsActive();
      setSheetState(() {
        perfReport = perf;
        loadingExtra = false;
      });
    } else if (targetTab == 3) {
      final raw = await controller.extractDesignPaletteActive();
      var cols = <String>[];
      var fnts = <String>[];
      try {
        final decoded = jsonDecode(raw);
        if (decoded is Map) {
          cols = ((decoded['colors'] as List?) ?? const []).whereType<String>().toList(growable: false);
          fnts = ((decoded['fonts'] as List?) ?? const []).whereType<String>().toList(growable: false);
        }
      } catch (_) {}
      setSheetState(() {
        designColors = cols;
        designFonts = fnts;
        designLoaded = true;
        loadingExtra = false;
      });
    } else if (targetTab == 4) {
      final html = await controller.getPageHtmlActive() ?? '(Unable to read page HTML)';
      setSheetState(() {
        htmlSource = html.length > 24000 ? '${html.substring(0, 24000)}\n\n… (truncated at 24 KB)' : html;
        loadingExtra = false;
      });
    }
  }

  try {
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
              final logs = controller.consoleLogsFor(cur.id);
              final availH = (mq.size.height - mq.padding.top - mq.viewInsets.bottom - 20)
                  .clamp(260.0, mq.size.height * 0.85);

              return Padding(
                padding: EdgeInsets.only(left: 12, right: 12, top: 8, bottom: mq.viewInsets.bottom + 12),
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: availH),
                  child: GlassCard(
                    radius: AurexRadii.window,
                    optical: true,
                    opacityOverride: p.dark ? 0.92 : 0.96,
                    padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Center(
                          child: Container(
                            width: 38,
                            height: 4.5,
                            margin: const EdgeInsets.only(bottom: 10),
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: p.textTertiary.withValues(alpha: 0.4),
                            ),
                          ),
                        ),
                        Row(
                          children: [
                            SquircleIcon(icon: Icons.terminal_rounded, color: p.good, size: 30),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text('Aurex DevTools', style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w800)),
                                  Text(cur.host.isNotEmpty ? cur.host : 'No page loaded', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                                ],
                              ),
                            ),
                            if (tab == 0 && logs.isNotEmpty)
                              TextButton(
                                onPressed: () => controller.clearConsoleLogs(cur.id),
                                child: Text('Clear', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
                              ),
                          ],
                        ),
                        const SizedBox(height: 10),
                        GlassSegmented(
                          options: ['Console', 'Storage', 'Perf', 'Design', 'HTML'],
                          selectedIndex: tab,
                          onSelected: (i) {
                            setSheetState(() => tab = i);
                            if (i == 1 && !storageLoaded) loadExtra(1, setSheetState);
                            if (i == 2 && perfReport.isEmpty) loadExtra(2, setSheetState);
                            if (i == 3 && !designLoaded) loadExtra(3, setSheetState);
                            if (i == 4 && htmlSource.isEmpty) loadExtra(4, setSheetState);
                          },
                        ),
                        const SizedBox(height: 10),
                        Expanded(
                          child: tab == 0
                              ? Column(
                                  children: [
                                    Expanded(
                                      child: Container(
                                        width: double.infinity,
                                        padding: const EdgeInsets.all(10),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(14),
                                          color: Colors.black.withValues(alpha: p.dark ? 0.45 : 0.06),
                                          border: Border.all(color: p.separator),
                                        ),
                                        child: logs.isEmpty
                                            ? Center(
                                                child: Text(
                                                  'Console output & JS evaluation results appear here.\nTry: document.title',
                                                  textAlign: TextAlign.center,
                                                  style: TextStyle(color: p.textTertiary, fontSize: 12.5, fontFamily: 'monospace'),
                                                ),
                                              )
                                            : ListView.separated(
                                                itemCount: logs.length,
                                                separatorBuilder: (_, __) => Divider(height: 8, color: p.separator),
                                                itemBuilder: (_, idx) {
                                                  final entry = logs[idx];
                                                  final col = entry.level == 'error'
                                                      ? p.badText
                                                      : (entry.level == 'warn'
                                                          ? p.warnText
                                                          : (entry.level == 'eval' ? p.accent : p.textPrimary));
                                                  return SelectableText(
                                                    entry.message,
                                                    style: TextStyle(color: col, fontSize: 12, fontFamily: 'monospace', height: 1.35),
                                                  );
                                                },
                                              ),
                                      ),
                                    ),
                                    const SizedBox(height: 8),
                                    Row(
                                      children: [
                                        Expanded(
                                          child: Container(
                                            height: 40,
                                            padding: const EdgeInsets.symmetric(horizontal: 12),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(999),
                                              color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                              border: Border.all(color: p.separator),
                                            ),
                                            child: TextField(
                                              controller: jsCtrl,
                                              style: TextStyle(color: p.textPrimary, fontSize: 13, fontFamily: 'monospace'),
                                              textInputAction: TextInputAction.send,
                                              onSubmitted: (code) async {
                                                if (code.trim().isEmpty) return;
                                                final src = code.trim();
                                                jsCtrl.clear();
                                                await controller.evalJsActive(src);
                                              },
                                              decoration: InputDecoration(
                                                hintText: 'Run JS (e.g. document.links.length)',
                                                hintStyle: TextStyle(color: p.textTertiary, fontSize: 12.5, fontFamily: 'monospace'),
                                                border: InputBorder.none,
                                                isDense: true,
                                              ),
                                            ),
                                          ),
                                        ),
                                        const SizedBox(width: 8),
                                        GlassIconButton(
                                          icon: Icons.play_arrow_rounded,
                                          size: 40,
                                          iconSize: 22,
                                          accent: true,
                                          onTap: () async {
                                            final src = jsCtrl.text.trim();
                                            if (src.isEmpty) return;
                                            jsCtrl.clear();
                                            await controller.evalJsActive(src);
                                          },
                                        ),
                                      ],
                                    ),
                                  ],
                                )
                              : loadingExtra
                                  ? Center(child: CircularProgressIndicator(color: p.accent))
                                  : tab == 1
                                      ? Column(
                                          children: [
                                            Row(
                                              children: [
                                                Text('localStorage (${lsEntries.length}) · Cookies (${cookieEntries.length})', style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w700)),
                                                const Spacer(),
                                                TextButton.icon(
                                                  icon: Icon(Icons.add_rounded, size: 15, color: p.accent),
                                                  label: Text('+ Key', style: TextStyle(color: p.accent, fontSize: 12, fontWeight: FontWeight.w700)),
                                                  onPressed: () async {
                                                    final kCtrl = TextEditingController();
                                                    final vCtrl = TextEditingController();
                                                    var isCookie = false;
                                                    try {
                                                      await showDialog<void>(
                                                        context: ctx,
                                                        builder: (dCtx) => StatefulBuilder(
                                                          builder: (dCtx, setDlg) => AlertDialog(
                                                            backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
                                                            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
                                                            title: Text('Add Storage Entry', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
                                                            content: Column(
                                                              mainAxisSize: MainAxisSize.min,
                                                              children: [
                                                                GlassSegmented(
                                                                  options: const ['localStorage', 'Cookie'],
                                                                  selectedIndex: isCookie ? 1 : 0,
                                                                  onSelected: (i) => setDlg(() => isCookie = i == 1),
                                                                ),
                                                                const SizedBox(height: 10),
                                                                TextField(controller: kCtrl, autofocus: true, style: TextStyle(color: p.textPrimary), decoration: InputDecoration(labelText: 'Key', labelStyle: TextStyle(color: p.textSecondary))),
                                                                const SizedBox(height: 8),
                                                                TextField(controller: vCtrl, style: TextStyle(color: p.textPrimary), decoration: InputDecoration(labelText: 'Value', labelStyle: TextStyle(color: p.textSecondary))),
                                                              ],
                                                            ),
                                                            actions: [
                                                              TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
                                                              TextButton(
                                                                onPressed: () async {
                                                                  final k = kCtrl.text.trim();
                                                                  if (k.isNotEmpty) {
                                                                    if (isCookie) {
                                                                      await controller.setCookieActive(k, vCtrl.text);
                                                                    } else {
                                                                      await controller.setLocalStorageActive(k, vCtrl.text);
                                                                    }
                                                                  }
                                                                  if (dCtx.mounted) Navigator.pop(dCtx);
                                                                },
                                                                child: Text('Save', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
                                                              ),
                                                            ],
                                                          ),
                                                        ),
                                                      );
                                                      await loadExtra(1, setSheetState);
                                                    } finally {
                                                      kCtrl.dispose();
                                                      vCtrl.dispose();
                                                    }
                                                  },
                                                ),
                                                IconButton(
                                                  icon: Icon(Icons.refresh_rounded, size: 17, color: p.textSecondary),
                                                  constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                                  padding: EdgeInsets.zero,
                                                  onPressed: () => loadExtra(1, setSheetState),
                                                ),
                                              ],
                                            ),
                                            Expanded(
                                              child: (lsEntries.isEmpty && cookieEntries.isEmpty)
                                                  ? Center(child: Text('No localStorage items or accessible cookies', style: TextStyle(color: p.textTertiary, fontSize: 12.5)))
                                                  : ListView(
                                                      children: [
                                                        ...lsEntries.map((e) => Padding(
                                                              padding: const EdgeInsets.only(bottom: 6),
                                                              child: GlassCard(
                                                                radius: 13,
                                                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                                                child: Row(
                                                                  children: [
                                                                    Container(
                                                                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                                                      decoration: BoxDecoration(borderRadius: BorderRadius.circular(6), color: p.accent.withValues(alpha: 0.18)),
                                                                      child: Text('LS', style: TextStyle(color: p.accent, fontSize: 10, fontWeight: FontWeight.w800)),
                                                                    ),
                                                                    const SizedBox(width: 8),
                                                                    Expanded(
                                                                      child: Column(
                                                                        crossAxisAlignment: CrossAxisAlignment.start,
                                                                        children: [
                                                                          Text(e.$1, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 12.2, fontFamily: 'monospace', fontWeight: FontWeight.w700)),
                                                                          Text(e.$2, maxLines: 2, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11, fontFamily: 'monospace')),
                                                                        ],
                                                                      ),
                                                                    ),
                                                                    IconButton(
                                                                      icon: Icon(Icons.delete_outline_rounded, size: 17, color: p.badText),
                                                                      constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                                                      padding: EdgeInsets.zero,
                                                                      onPressed: () async {
                                                                        await controller.removeLocalStorageActive(e.$1);
                                                                        await loadExtra(1, setSheetState);
                                                                      },
                                                                    ),
                                                                  ],
                                                                ),
                                                              ),
                                                            )),
                                                        ...cookieEntries.map((e) => Padding(
                                                              padding: const EdgeInsets.only(bottom: 6),
                                                              child: GlassCard(
                                                                radius: 13,
                                                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                                                child: Row(
                                                                  children: [
                                                                    Container(
                                                                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                                                      decoration: BoxDecoration(borderRadius: BorderRadius.circular(6), color: p.warn.withValues(alpha: 0.20)),
                                                                      child: Text('CK', style: TextStyle(color: p.warnText, fontSize: 10, fontWeight: FontWeight.w800)),
                                                                    ),
                                                                    const SizedBox(width: 8),
                                                                    Expanded(
                                                                      child: Column(
                                                                        crossAxisAlignment: CrossAxisAlignment.start,
                                                                        children: [
                                                                          Text(e.$1, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textPrimary, fontSize: 12.2, fontFamily: 'monospace', fontWeight: FontWeight.w700)),
                                                                          Text(e.$2, maxLines: 2, overflow: TextOverflow.ellipsis, style: TextStyle(color: p.textSecondary, fontSize: 11, fontFamily: 'monospace')),
                                                                        ],
                                                                      ),
                                                                    ),
                                                                    IconButton(
                                                                      icon: Icon(Icons.delete_outline_rounded, size: 17, color: p.badText),
                                                                      constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                                                      padding: EdgeInsets.zero,
                                                                      onPressed: () async {
                                                                        await controller.deleteCookieActive(e.$1);
                                                                        await loadExtra(1, setSheetState);
                                                                      },
                                                                    ),
                                                                  ],
                                                                ),
                                                              ),
                                                            )),
                                                      ],
                                                    ),
                                            ),
                                          ],
                                        )
                                  : tab == 3
                                      ? SingleChildScrollView(
                                          child: Column(
                                            crossAxisAlignment: CrossAxisAlignment.start,
                                            children: [
                                              Text('BRAND COLORS (TAP TO COPY HEX)', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                                              const SizedBox(height: 8),
                                              if (designColors.isEmpty)
                                                Text('No colors detected on this page', style: TextStyle(color: p.textTertiary, fontSize: 12.5))
                                              else
                                                Wrap(
                                                  spacing: 8,
                                                  runSpacing: 8,
                                                  children: designColors.map((hex) {
                                                    final cInt = int.tryParse(hex.replaceFirst('#', '0xFF')) ?? 0xFF0A84FF;
                                                    return GlowPress(
                                                      onTap: () {
                                                        Clipboard.setData(ClipboardData(text: hex));
                                                        ScaffoldMessenger.of(ctx).showSnackBar(SnackBar(content: Text('Copied $hex ✓')));
                                                      },
                                                      child: Container(
                                                        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
                                                        decoration: BoxDecoration(
                                                          borderRadius: BorderRadius.circular(12),
                                                          color: p.dark ? Colors.white.withValues(alpha: 0.07) : const Color(0xFF0F172A).withValues(alpha: 0.05),
                                                          border: Border.all(color: p.separator),
                                                        ),
                                                        child: Row(
                                                          mainAxisSize: MainAxisSize.min,
                                                          children: [
                                                            Container(
                                                              width: 16,
                                                              height: 16,
                                                              decoration: BoxDecoration(
                                                                borderRadius: BorderRadius.circular(5),
                                                                color: Color(cInt),
                                                                border: Border.all(color: Colors.white38, width: 0.8),
                                                              ),
                                                            ),
                                                            const SizedBox(width: 6),
                                                            Text(hex, style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontFamily: 'monospace', fontWeight: FontWeight.w700)),
                                                          ],
                                                        ),
                                                      ),
                                                    );
                                                  }).toList(),
                                                ),
                                              const SizedBox(height: 16),
                                              Text('LAYOUT & BOX MODEL DEBUG', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                                              const SizedBox(height: 8),
                                              Row(
                                                children: [
                                                  Expanded(
                                                    child: TintedGlassButton(
                                                      label: cur.layoutOutlineActive ? 'Outlines ON' : 'CSS Outlines',
                                                      icon: Icons.grid_on_rounded,
                                                      color: cur.layoutOutlineActive ? p.good : p.accent,
                                                      height: 36,
                                                      onTap: () => controller.toggleLayoutOutlineActive(),
                                                    ),
                                                  ),
                                                  const SizedBox(width: 8),
                                                  Expanded(
                                                    child: TintedGlassButton(
                                                      label: cur.boxInspectorActive ? 'Inspector ON' : 'Inspect Box',
                                                      icon: Icons.ads_click_rounded,
                                                      color: cur.boxInspectorActive ? p.warn : p.indigo,
                                                      height: 36,
                                                      onTap: () {
                                                        controller.toggleBoxInspectorActive();
                                                        Navigator.pop(ctx);
                                                      },
                                                    ),
                                                  ),
                                                ],
                                              ),
                                              const SizedBox(height: 14),
                                              Text('LIVE CSS TWEAKER', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                                              const SizedBox(height: 8),
                                              Row(
                                                children: [
                                                  Expanded(
                                                    child: Text('Hide Sticky Headers / Overlays', style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600)),
                                                  ),
                                                  GlassToggle(
                                                    value: hideSticky,
                                                    onChanged: (v) async {
                                                      setSheetState(() => hideSticky = v);
                                                      final stickyCss = v
                                                          ? 'header, nav, [style*="position: fixed"], [style*="position:sticky"] { position: static !important; }\n'
                                                          : '';
                                                      await controller.applyLiveCssActive('$stickyCss${liveCssCtrl.text}');
                                                    },
                                                  ),
                                                ],
                                              ),
                                              const SizedBox(height: 8),
                                              TextField(
                                                controller: liveCssCtrl,
                                                maxLines: 3,
                                                style: TextStyle(color: p.textPrimary, fontSize: 12, fontFamily: 'monospace'),
                                                decoration: InputDecoration(
                                                  hintText: 'body { max-width: 820px !important; margin: auto !important; }',
                                                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 11.5, fontFamily: 'monospace'),
                                                  filled: true,
                                                  fillColor: Colors.black.withValues(alpha: p.dark ? 0.35 : 0.05),
                                                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(12), borderSide: BorderSide(color: p.separator)),
                                                ),
                                              ),
                                              const SizedBox(height: 8),
                                              Row(
                                                children: [
                                                  Expanded(
                                                    child: TintedGlassButton(
                                                      label: 'Apply Live CSS',
                                                      icon: Icons.bolt_rounded,
                                                      height: 36,
                                                      onTap: () async {
                                                        final stickyCss = hideSticky
                                                            ? 'header, nav, [style*="position: fixed"], [style*="position:sticky"] { position: static !important; }\n'
                                                            : '';
                                                        await controller.applyLiveCssActive('$stickyCss${liveCssCtrl.text}');
                                                        if (ctx.mounted) {
                                                          ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Live CSS applied ✓')));
                                                        }
                                                      },
                                                    ),
                                                  ),
                                                  const SizedBox(width: 8),
                                                  Expanded(
                                                    child: TintedGlassButton(
                                                      label: 'Save Userscript',
                                                      icon: Icons.extension_rounded,
                                                      color: p.purple,
                                                      height: 36,
                                                      onTap: () async {
                                                        final stickyCss = hideSticky
                                                            ? 'header, nav, [style*="position: fixed"], [style*="position:sticky"] { position: static !important; }\n'
                                                            : '';
                                                        final fullCss = '$stickyCss${liveCssCtrl.text}'.trim();
                                                        if (fullCss.isEmpty) return;
                                                        final h = cur.host.isNotEmpty ? cur.host : '*';
                                                        await controller.upsertUserscript(AurexUserscript(
                                                          id: const Uuid().v4(),
                                                          name: 'Style Tweak ($h)',
                                                          matchPattern: h,
                                                          code: fullCss,
                                                          isCss: true,
                                                          enabled: true,
                                                        ));
                                                        if (ctx.mounted) {
                                                          ScaffoldMessenger.of(ctx).showSnackBar(SnackBar(content: Text('Saved CSS Userscript for $h ✓')));
                                                        }
                                                      },
                                                    ),
                                                  ),
                                                ],
                                              ),
                                              const SizedBox(height: 16),
                                              Text('DETECTED TYPOGRAPHY', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                                              const SizedBox(height: 8),
                                              if (designFonts.isEmpty)
                                                Text('No computed fonts detected', style: TextStyle(color: p.textTertiary, fontSize: 12.5))
                                              else
                                                ...designFonts.map((f) => Padding(
                                                      padding: const EdgeInsets.only(bottom: 6),
                                                      child: Row(
                                                        children: [
                                                          Icon(Icons.font_download_rounded, size: 15, color: p.accent),
                                                          const SizedBox(width: 8),
                                                          Expanded(
                                                            child: SelectableText(
                                                              f,
                                                              style: TextStyle(color: p.textPrimary, fontSize: 12.5, fontFamily: 'monospace'),
                                                            ),
                                                          ),
                                                        ],
                                                      ),
                                                    )),
                                            ],
                                          ),
                                        )
                                      : Column(
                                      children: [
                                        Align(
                                          alignment: Alignment.centerRight,
                                          child: TextButton.icon(
                                            icon: Icon(Icons.copy_rounded, size: 15, color: p.accent),
                                            label: Text('Copy', style: TextStyle(color: p.accent, fontSize: 12.5, fontWeight: FontWeight.w700)),
                                            onPressed: () {
                                              final copyBody = tab == 2 ? perfReport : htmlSource;
                                              Clipboard.setData(ClipboardData(text: copyBody));
                                              ScaffoldMessenger.of(ctx).showSnackBar(const SnackBar(content: Text('Copied to clipboard ✓')));
                                            },
                                          ),
                                        ),
                                        Expanded(
                                          child: Container(
                                            width: double.infinity,
                                            padding: const EdgeInsets.all(10),
                                            decoration: BoxDecoration(
                                              borderRadius: BorderRadius.circular(14),
                                              color: Colors.black.withValues(alpha: p.dark ? 0.45 : 0.06),
                                              border: Border.all(color: p.separator),
                                            ),
                                            child: SingleChildScrollView(
                                              child: SelectableText(
                                                tab == 2 ? perfReport : htmlSource,
                                                style: TextStyle(color: p.textPrimary, fontSize: 11.8, fontFamily: 'monospace', height: 1.4),
                                              ),
                                            ),
                                          ),
                                        ),
                                      ],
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
  } finally {
    jsCtrl.dispose();
    liveCssCtrl.dispose();
  }
}
