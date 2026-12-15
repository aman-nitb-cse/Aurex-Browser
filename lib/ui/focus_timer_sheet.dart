import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Focus / Pomodoro Timer & Distraction Blocker Sheet.
Future<void> showFocusTimerSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  Future<void> promptAddBlockedHost(BuildContext ctx) async {
    final p = AurexPalette.of(ctx);
    final ctrl = TextEditingController();
    try {
      final dom = await showDialog<String>(
        context: ctx,
        builder: (dCtx) => AlertDialog(
          backgroundColor: p.dark ? const Color(0xFF1A2030) : Colors.white,
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
          title: Text('Block Distraction Site', style: TextStyle(color: p.textPrimary, fontWeight: FontWeight.bold)),
          content: TextField(
            controller: ctrl,
            autofocus: true,
            style: TextStyle(color: p.textPrimary),
            decoration: InputDecoration(
              labelText: 'Domain (e.g. youtube.com)',
              labelStyle: TextStyle(color: p.textSecondary),
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dCtx), child: const Text('Cancel')),
            TextButton(
              onPressed: () => Navigator.pop(dCtx, ctrl.text.trim()),
              child: Text('Add', style: TextStyle(color: p.accent, fontWeight: FontWeight.w700)),
            ),
          ],
        ),
      );
      if (dom != null && dom.isNotEmpty) {
        await controller.addFocusBlockedHost(dom);
        onToast('Will block $dom during Focus sessions ✓');
      }
    } finally {
      ctrl.dispose();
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
        final active = controller.focusActive;
        final progress = (controller.focusTotalSeconds > 0 && active)
            ? (1.0 - controller.focusRemainingSeconds / controller.focusTotalSeconds).clamp(0.0, 1.0)
            : 0.0;

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: GlassCard(
            radius: AurexRadii.window,
            optical: true,
            opacityOverride: p.dark ? 0.92 : 0.96,
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
            child: SingleChildScrollView(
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
                      SquircleIcon(icon: Icons.self_improvement_rounded, color: active ? p.good : p.indigo, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Focus Mode', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text(
                              active ? '${controller.focusLabel} · Distractions paused' : 'Pomodoro timer + distraction shield',
                              style: TextStyle(color: active ? p.goodText : p.textSecondary, fontSize: 11.8),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 16),

                  if (active) ...[
                    Center(
                      child: Column(
                        children: [
                          Text(
                            controller.focusTimeFormatted,
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 44,
                              fontWeight: FontWeight.w800,
                              fontFamily: 'monospace',
                              letterSpacing: 1.2,
                            ),
                          ),
                          const SizedBox(height: 10),
                          ClipRRect(
                            borderRadius: BorderRadius.circular(999),
                            child: LinearProgressIndicator(
                              value: progress,
                              minHeight: 6,
                              backgroundColor: p.separator,
                              valueColor: AlwaysStoppedAnimation(p.good),
                            ),
                          ),
                          const SizedBox(height: 14),
                          SizedBox(
                            width: double.infinity,
                            child: TintedGlassButton(
                              label: 'End Focus Session',
                              icon: Icons.stop_rounded,
                              color: p.bad,
                              height: 42,
                              onTap: () {
                                controller.stopFocusTimer();
                                Navigator.pop(ctx);
                                onToast('Focus session ended');
                              },
                            ),
                          ),
                        ],
                      ),
                    ),
                  ] else ...[
                    GridView.count(
                      shrinkWrap: true,
                      physics: const NeverScrollableScrollPhysics(),
                      crossAxisCount: 2,
                      crossAxisSpacing: 8,
                      mainAxisSpacing: 8,
                      childAspectRatio: 2.35,
                      children: [
                        ('15m Sprint', 15, p.teal),
                        ('25m Pomodoro', 25, p.accent),
                        ('50m Deep Work', 50, p.indigo),
                        ('5m Break', 5, p.good),
                      ].map((preset) {
                        return GlowPress(
                          onTap: () {
                            controller.startFocusTimer(minutes: preset.$2, label: preset.$1);
                            Navigator.pop(ctx);
                            onToast('${preset.$1} started — stay locked in ✓');
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 12),
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(16),
                              color: preset.$3.withValues(alpha: p.dark ? 0.22 : 0.13),
                              border: Border.all(color: preset.$3.withValues(alpha: 0.42)),
                            ),
                            child: Row(
                              mainAxisAlignment: MainAxisAlignment.center,
                              children: [
                                Icon(Icons.play_arrow_rounded, color: preset.$3, size: 20),
                                const SizedBox(width: 5),
                                Text(preset.$1, style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w700)),
                              ],
                            ),
                          ),
                        );
                      }).toList(),
                    ),
                  ],

                  const SizedBox(height: 16),
                  Row(
                    children: [
                      Text('BLOCKED DURING FOCUS', style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.5)),
                      const Spacer(),
                      GestureDetector(
                        onTap: () => promptAddBlockedHost(ctx),
                        child: Text('+ Add Site', style: TextStyle(color: p.accent, fontSize: 12, fontWeight: FontWeight.w700)),
                      ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 6,
                    runSpacing: 6,
                    children: controller.focusBlockedHosts.map((h) {
                      return Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(999),
                          color: p.bad.withValues(alpha: p.dark ? 0.20 : 0.11),
                          border: Border.all(color: p.bad.withValues(alpha: 0.34)),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(h, style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600)),
                            const SizedBox(width: 5),
                            GestureDetector(
                              onTap: () => controller.removeFocusBlockedHost(h),
                              child: Icon(Icons.close_rounded, size: 14, color: p.badText),
                            ),
                          ],
                        ),
                      );
                    }).toList(),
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

/// Calm Full-Viewport Interstitial shown when user visits a blocked distraction site during Focus Mode.
class FocusBlockedOverlay extends StatelessWidget {
  final BrowserController controller;
  final String blockedHost;

  const FocusBlockedOverlay({
    super.key,
    required this.controller,
    required this.blockedHost,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 420),
          child: GlassCard(
            radius: AurexRadii.window,
            optical: true,
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                SquircleIcon(icon: Icons.self_improvement_rounded, color: p.good, size: 54),
                const SizedBox(height: 14),
                Text(
                  'Stay in Focus Mode',
                  style: TextStyle(color: p.textPrimary, fontSize: 21, fontWeight: FontWeight.w800),
                ),
                const SizedBox(height: 6),
                Text(
                  '$blockedHost is paused while "${controller.focusLabel}" is active.',
                  textAlign: TextAlign.center,
                  style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.4),
                ),
                const SizedBox(height: 16),
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 8),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: p.good.withValues(alpha: 0.18),
                    border: Border.all(color: p.good.withValues(alpha: 0.35)),
                  ),
                  child: Text(
                    '${controller.focusTimeFormatted} remaining',
                    style: TextStyle(color: p.goodText, fontSize: 15, fontWeight: FontWeight.w800, fontFamily: 'monospace'),
                  ),
                ),
                const SizedBox(height: 18),
                SizedBox(
                  width: double.infinity,
                  child: TintedGlassButton(
                    label: 'Back to Start Page',
                    icon: Icons.home_rounded,
                    onTap: () => controller.goHomeActive(),
                  ),
                ),
                const SizedBox(height: 10),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    TextButton(
                      onPressed: () => controller.allowFocusHostOnce(blockedHost),
                      child: Text('Allow Once', style: TextStyle(color: p.textSecondary, fontSize: 12.5)),
                    ),
                    TextButton(
                      onPressed: () => controller.stopFocusTimer(),
                      child: Text('End Focus', style: TextStyle(color: p.badText, fontSize: 12.5, fontWeight: FontWeight.w700)),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
