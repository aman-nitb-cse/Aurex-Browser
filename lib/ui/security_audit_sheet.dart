import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/security_auditor.dart';
import 'glass_theme.dart';

/// Live HTTP Security Headers & Transport Grade (`A+` to `D`) Inspector Sheet.
Future<void> showSecurityAuditSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a website first to audit its security headers');
    return;
  }

  var loading = true;
  var fetchedOnce = false;
  SecurityAuditReport? report;

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheetState) {
        if (!fetchedOnce) {
          fetchedOnce = true;
          controller.auditActiveSecurityHeaders().then((rep) {
            if (!ctx.mounted) return;
            setSheetState(() {
              report = rep;
              loading = false;
            });
          });
        }

        final p = AurexPalette.of(ctx);
        final mq = MediaQuery.of(ctx);
        final rep = report;
        final gradeCol = rep == null
            ? p.accent
            : (rep.score >= 78 ? p.good : (rep.score >= 60 ? p.warn : p.bad));

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: ConstrainedBox(
            constraints: BoxConstraints(maxHeight: mq.size.height * 0.84),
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
                      Container(
                        width: 46,
                        height: 46,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(14),
                          color: gradeCol.withValues(alpha: 0.20),
                          border: Border.all(color: gradeCol.withValues(alpha: 0.55), width: 1.4),
                        ),
                        alignment: Alignment.center,
                        child: loading
                            ? SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: p.accent))
                            : Text(
                                rep?.grade ?? '—',
                                style: TextStyle(color: gradeCol, fontSize: 20, fontWeight: FontWeight.w900),
                              ),
                      ),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('HTTP Security Audit', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text(
                              loading
                                  ? 'Probing ${controller.activeTab.host}…'
                                  : (rep?.error != null
                                      ? 'Probe error: ${rep!.error}'
                                      : '${controller.activeTab.host} · HTTP ${rep?.statusCode ?? 0} · ${rep?.score ?? 0}/100'),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: p.textSecondary, fontSize: 11.8),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  if (loading)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 34),
                      child: CircularProgressIndicator(color: p.accent),
                    )
                  else if (rep != null && rep.error == null)
                    Flexible(
                      child: SingleChildScrollView(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            ClipRRect(
                              borderRadius: BorderRadius.circular(999),
                              child: LinearProgressIndicator(
                                value: (rep.score / 100.0).clamp(0.0, 1.0),
                                minHeight: 6,
                                backgroundColor: p.separator,
                                valueColor: AlwaysStoppedAnimation(gradeCol),
                              ),
                            ),
                            if (rep.serverHeader.isNotEmpty || rep.contentType.isNotEmpty) ...[
                              const SizedBox(height: 10),
                              Text(
                                [
                                  if (rep.serverHeader.isNotEmpty) 'Server: ${rep.serverHeader}',
                                  if (rep.contentType.isNotEmpty) 'Type: ${rep.contentType}',
                                ].join('  ·  '),
                                style: TextStyle(color: p.textSecondary, fontSize: 11.2, fontFamily: 'monospace'),
                              ),
                            ],
                            const SizedBox(height: 12),
                            ...rep.checks.map((ck) => Padding(
                                  padding: const EdgeInsets.only(bottom: 8),
                                  child: GlassCard(
                                    radius: 14,
                                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                                    child: Row(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        Icon(
                                          ck.present ? Icons.check_circle_rounded : Icons.warning_amber_rounded,
                                          size: 19,
                                          color: ck.present ? p.goodText : p.warnText,
                                        ),
                                        const SizedBox(width: 10),
                                        Expanded(
                                          child: Column(
                                            crossAxisAlignment: CrossAxisAlignment.start,
                                            children: [
                                              Text(ck.name, style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w700)),
                                              Text(
                                                ck.present && ck.value.isNotEmpty ? ck.value : ck.tip,
                                                maxLines: 2,
                                                overflow: TextOverflow.ellipsis,
                                                style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                                              ),
                                            ],
                                          ),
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
