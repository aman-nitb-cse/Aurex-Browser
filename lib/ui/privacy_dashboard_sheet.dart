import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../engine/aurex_web_engine.dart';
import 'glass_theme.dart';

/// Aurex Privacy & Storage Audit Dashboard:
/// - Real-time Telemetry Overview
/// - Live Blocked Domains Inspector (last 60 blocked ad/tracker requests)
/// - Granular Clear Data selector (History, Watch History, Cache/Cookies, Favicons, Console)
Future<void> showPrivacyDashboardSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  var seg = 0; // 0 = Shield Log, 1 = Granular Clear Data
  var clrHistory = true;
  var clrWatch = false;
  var clrWebCache = true;
  var clrFavicons = false;
  var clrConsole = true;

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) => AnimatedBuilder(
        animation: controller,
        builder: (ctx, _) {
          final p = AurexPalette.of(ctx);
          final mq = MediaQuery.of(ctx);
          final logs = controller.recentBlockedLogs;

          return Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
            child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: mq.size.height * 0.85),
              child: GlassCard(
                radius: AurexRadii.window,
                optical: true,
                opacityOverride: p.dark ? 0.93 : 0.97,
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
                        SquircleIcon(icon: Icons.verified_user_rounded, color: p.good, size: 34),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Privacy & Storage Audit', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                              Text('Real-time Aurex Shield log & selective data cleanup', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),

                    // Compact 4-metric banner
                    GlassCard(
                      radius: 18,
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 11),
                      child: Row(
                        children: [
                          Expanded(child: _AuditStat('${controller.totalAdsBlocked}', 'Blocked', p.goodText)),
                          Container(width: 0.7, height: 26, color: p.separator),
                          Expanded(child: _AuditStat('${controller.totalTrackersStripped}', 'Cleaned', p.teal)),
                          Container(width: 0.7, height: 26, color: p.separator),
                          Expanded(child: _AuditStat('${controller.totalHttpsUpgrades}', 'HTTPS', p.accent)),
                          Container(width: 0.7, height: 26, color: p.separator),
                          Expanded(child: _AuditStat('${controller.customBlockHosts.length}', 'Rules', p.warnText)),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),

                    GlassSegmented(
                      options: ['Blocked Log (${logs.length})', 'Clear Data'],
                      selectedIndex: seg,
                      onSelected: (i) => setSheetState(() => seg = i),
                    ),
                    const SizedBox(height: 10),

                    if (seg == 0)
                      Flexible(
                        child: logs.isEmpty
                            ? Padding(
                                padding: const EdgeInsets.symmetric(vertical: 30),
                                child: Text(
                                  'No blocked requests recorded in this session yet.\nBrowse any website with Aurex Shield ON to inspect live blocks.',
                                  textAlign: TextAlign.center,
                                  style: TextStyle(color: p.textTertiary, fontSize: 12.5),
                                ),
                              )
                            : Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Align(
                                    alignment: Alignment.centerRight,
                                    child: TextButton(
                                      onPressed: () => controller.clearBlockedLogs(),
                                      child: Text('Clear Log', style: TextStyle(color: p.badText, fontSize: 12, fontWeight: FontWeight.w700)),
                                    ),
                                  ),
                                  Flexible(
                                    child: ListView.separated(
                                      shrinkWrap: true,
                                      itemCount: logs.length,
                                      separatorBuilder: (_, __) => Divider(height: 0.6, color: p.separator),
                                      itemBuilder: (_, idx) {
                                        final item = logs[idx];
                                        return Padding(
                                          padding: const EdgeInsets.symmetric(vertical: 7, horizontal: 2),
                                          child: Row(
                                            children: [
                                              Icon(Icons.block_rounded, size: 16, color: p.badText),
                                              const SizedBox(width: 9),
                                              Expanded(
                                                child: Column(
                                                  crossAxisAlignment: CrossAxisAlignment.start,
                                                  children: [
                                                    Text(
                                                      item.host,
                                                      maxLines: 1,
                                                      overflow: TextOverflow.ellipsis,
                                                      style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600, fontFamily: 'monospace'),
                                                    ),
                                                    if (item.pageHost.isNotEmpty)
                                                      Text(
                                                        'on ${item.pageHost}',
                                                        maxLines: 1,
                                                        overflow: TextOverflow.ellipsis,
                                                        style: TextStyle(color: p.textSecondary, fontSize: 11),
                                                      ),
                                                  ],
                                                ),
                                              ),
                                              IconButton(
                                                icon: Icon(Icons.copy_rounded, size: 16, color: p.textSecondary),
                                                constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                                                padding: EdgeInsets.zero,
                                                onPressed: () {
                                                  Clipboard.setData(ClipboardData(text: item.host));
                                                  onToast('Copied ${item.host} ✓');
                                                },
                                              ),
                                            ],
                                          ),
                                        );
                                      },
                                    ),
                                  ),
                                ],
                              ),
                      )
                    else
                      Flexible(
                        child: SingleChildScrollView(
                          child: Column(
                            children: [
                              GlassCard(
                                radius: 18,
                                padding: EdgeInsets.zero,
                                child: Column(
                                  children: [
                                    _ClearOptionRow(
                                      title: 'Browsing History',
                                      subtitle: '${controller.history.length} saved visits',
                                      value: clrHistory,
                                      onChanged: (v) => setSheetState(() => clrHistory = v),
                                    ),
                                    Divider(height: 0.6, indent: 16, color: p.separator),
                                    _ClearOptionRow(
                                      title: 'Web Cache & Cookies',
                                      subtitle: 'Logs out of websites & frees cache space',
                                      value: clrWebCache,
                                      onChanged: (v) => setSheetState(() => clrWebCache = v),
                                    ),
                                    Divider(height: 0.6, indent: 16, color: p.separator),
                                    _ClearOptionRow(
                                      title: 'Video Watch History',
                                      subtitle: '${controller.watchHistory.length} saved video positions',
                                      value: clrWatch,
                                      onChanged: (v) => setSheetState(() => clrWatch = v),
                                    ),
                                    Divider(height: 0.6, indent: 16, color: p.separator),
                                    _ClearOptionRow(
                                      title: 'Cached Site Favicons',
                                      subtitle: 'Re-downloads fresh icons on next visit',
                                      value: clrFavicons,
                                      onChanged: (v) => setSheetState(() => clrFavicons = v),
                                    ),
                                    Divider(height: 0.6, indent: 16, color: p.separator),
                                    _ClearOptionRow(
                                      title: 'DevTools Console Logs',
                                      subtitle: 'Clears captured JS logs across all tabs',
                                      value: clrConsole,
                                      onChanged: (v) => setSheetState(() => clrConsole = v),
                                    ),
                                  ],
                                ),
                              ),
                              const SizedBox(height: 12),
                              SizedBox(
                                width: double.infinity,
                                child: TintedGlassButton(
                                  label: 'Clear Selected Data',
                                  icon: Icons.cleaning_services_rounded,
                                  color: p.bad,
                                  onTap: (!clrHistory && !clrWatch && !clrWebCache && !clrFavicons && !clrConsole)
                                      ? null
                                      : () async {
                                          if (clrHistory) await controller.clearHistory();
                                          if (clrWatch) await controller.clearWatchHistory();
                                          if (clrWebCache) await AurexWebEngineView.clearAllWebData();
                                          if (clrFavicons) await controller.clearFaviconCache();
                                          if (clrConsole) controller.clearAllConsoleLogs();
                                          if (ctx.mounted) Navigator.pop(ctx);
                                          onToast('Selected browsing data cleared ✓');
                                        },
                                ),
                              ),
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
    ),
  );
}

class _AuditStat extends StatelessWidget {
  final String value;
  final String label;
  final Color color;

  const _AuditStat(this.value, this.label, this.color);

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(value, style: TextStyle(color: color, fontSize: 16, fontWeight: FontWeight.w800)),
        Text(label, style: TextStyle(color: p.textSecondary, fontSize: 10.5, fontWeight: FontWeight.w600)),
      ],
    );
  }
}

class _ClearOptionRow extends StatelessWidget {
  final String title;
  final String subtitle;
  final bool value;
  final ValueChanged<bool> onChanged;

  const _ClearOptionRow({
    required this.title,
    required this.subtitle,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return InkWell(
      onTap: () => onChanged(!value),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(title, style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600)),
                  Text(subtitle, style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                ],
              ),
            ),
            const SizedBox(width: 8),
            GlassToggle(value: value, onChanged: onChanged),
          ],
        ),
      ),
    );
  }
}
