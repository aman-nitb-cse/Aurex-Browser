import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import 'glass_theme.dart';

/// Per-Tab Web Audio Equalizer & Volume Booster (100%–300% gain + 3-Band EQ + 5 Presets).
Future<void> showAudioStudioSheet(
  BuildContext context,
  BrowserController controller, {
  required void Function(String msg) onToast,
}) async {
  if (controller.activeTab.isStartPage) {
    onToast('Open a webpage with video or audio first');
    return;
  }

  const presets = <(String, int, double, double, double)>[
    ('Flat', 100, 0.0, 0.0, 0.0),
    ('Bass Boost', 135, 8.5, 0.0, 2.0),
    ('Voice / Lecture', 165, -2.5, 5.5, 3.0),
    ('Cinema', 140, 5.0, -1.0, 4.5),
    ('Late Night', 110, -4.0, 2.5, -2.0),
  ];

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => AnimatedBuilder(
      animation: controller,
      builder: (ctx, _) {
        final p = AurexPalette.of(ctx);
        final tab = controller.activeTab;

        return Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 14),
          child: GlassCard(
            radius: AurexRadii.window,
            optical: true,
            opacityOverride: p.dark ? 0.93 : 0.97,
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
                      SquircleIcon(icon: Icons.graphic_eq_rounded, color: p.purple, size: 34),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text('Audio Studio & Booster', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                            Text('${tab.host} · Web Audio DSP', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: tab.isMuted ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                        size: 36,
                        iconSize: 18,
                        tint: tab.isMuted ? p.badText : p.textPrimary,
                        tooltip: tab.isMuted ? 'Unmute Tab' : 'Mute Tab',
                        onTap: () => controller.toggleMuteActive(),
                      ),
                      const SizedBox(width: 6),
                      TextButton(
                        onPressed: () {
                          controller.resetAudioEqActive();
                          onToast('Audio EQ reset to Flat (100%)');
                        },
                        child: Text('Reset', style: TextStyle(color: p.accent, fontSize: 12.5, fontWeight: FontWeight.w700)),
                      ),
                    ],
                  ),
                  const SizedBox(height: 12),

                  // Presets
                  SizedBox(
                    height: 34,
                    child: ListView(
                      scrollDirection: Axis.horizontal,
                      children: presets.map((pr) {
                        final active = tab.audioGainPercent == pr.$2 &&
                            (tab.bassDb - pr.$3).abs() < 0.2 &&
                            (tab.midDb - pr.$4).abs() < 0.2 &&
                            (tab.trebleDb - pr.$5).abs() < 0.2;
                        return Padding(
                          padding: const EdgeInsets.only(right: 7),
                          child: GestureDetector(
                            onTap: () async {
                              await controller.applyAudioEqActive(
                                gainPercent: pr.$2,
                                bassDb: pr.$3,
                                midDb: pr.$4,
                                trebleDb: pr.$5,
                              );
                              onToast('EQ Preset: ${pr.$1} ✓');
                            },
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 12),
                              alignment: Alignment.center,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(999),
                                color: active ? p.purple : p.glass.withValues(alpha: 0.72),
                                border: Border.all(color: active ? Colors.white38 : p.separator),
                              ),
                              child: Text(
                                pr.$1,
                                style: TextStyle(
                                  color: active ? Colors.white : p.textPrimary,
                                  fontSize: 12,
                                  fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                                ),
                              ),
                            ),
                          ),
                        );
                      }).toList(),
                    ),
                  ),

                  const SizedBox(height: 14),
                  GlassCard(
                    radius: 18,
                    padding: const EdgeInsets.fromLTRB(14, 12, 14, 8),
                    child: Column(
                      children: [
                        _EqSliderRow(
                          label: 'Volume Boost',
                          valueLabel: '${tab.audioGainPercent}%',
                          value: tab.audioGainPercent.toDouble(),
                          min: 100,
                          max: 300,
                          accent: tab.audioGainPercent > 200 ? p.warn : p.purple,
                          onChanged: (v) => controller.applyAudioEqActive(gainPercent: v.round()),
                        ),
                        Divider(height: 6, color: p.separator),
                        _EqSliderRow(
                          label: 'Bass (180 Hz)',
                          valueLabel: '${tab.bassDb >= 0 ? '+' : ''}${tab.bassDb.toStringAsFixed(1)} dB',
                          value: tab.bassDb,
                          min: -12,
                          max: 12,
                          accent: p.accent,
                          onChanged: (v) => controller.applyAudioEqActive(bassDb: v),
                        ),
                        _EqSliderRow(
                          label: 'Mid / Voice (1 kHz)',
                          valueLabel: '${tab.midDb >= 0 ? '+' : ''}${tab.midDb.toStringAsFixed(1)} dB',
                          value: tab.midDb,
                          min: -12,
                          max: 12,
                          accent: p.teal,
                          onChanged: (v) => controller.applyAudioEqActive(midDb: v),
                        ),
                        _EqSliderRow(
                          label: 'Treble (4.2 kHz)',
                          valueLabel: '${tab.trebleDb >= 0 ? '+' : ''}${tab.trebleDb.toStringAsFixed(1)} dB',
                          value: tab.trebleDb,
                          min: -12,
                          max: 12,
                          accent: p.good,
                          onChanged: (v) => controller.applyAudioEqActive(trebleDb: v),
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
    ),
  );
}

class _EqSliderRow extends StatelessWidget {
  final String label;
  final String valueLabel;
  final double value;
  final double min;
  final double max;
  final Color accent;
  final ValueChanged<double> onChanged;

  const _EqSliderRow({
    required this.label,
    required this.valueLabel,
    required this.value,
    required this.min,
    required this.max,
    required this.accent,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Column(
      children: [
        Row(
          children: [
            Text(label, style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600)),
            const Spacer(),
            Text(valueLabel, style: TextStyle(color: accent, fontSize: 12.5, fontWeight: FontWeight.w800, fontFamily: 'monospace')),
          ],
        ),
        Slider(
          value: value.clamp(min, max),
          min: min,
          max: max,
          activeColor: accent,
          inactiveColor: p.separator,
          onChanged: onChanged,
        ),
      ],
    );
  }
}
