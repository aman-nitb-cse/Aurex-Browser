import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'glass_theme.dart';

/// Categorized Keyboard Shortcuts & Mobile Gestures Cheat Sheet (`Cmd/Ctrl + /`).
Future<void> showShortcutsSheet(BuildContext context) async {
  final mod = (!kIsWeb && Platform.isMacOS) ? '⌘' : 'Ctrl';

  final groups = <(String, List<(String, String)>)>[
    (
      'TABS & NAVIGATION',
      [
        ('$mod + T', 'New Tab'),
        ('$mod + Shift + T', 'Reopen Last Closed Tab'),
        ('$mod + Shift + N', 'New Private Tab'),
        ('$mod + W', 'Close Active Tab'),
        ('$mod + L', 'Focus Address Bar'),
        ('$mod + R', 'Reload / Stop Page'),
        ('$mod + Shift + [ / ]', 'Previous / Next Tab'),
        ('$mod + \\', 'Toggle Desktop Split View'),
      ],
    ),
    (
      'POWER TOOLS & PRODUCTIVITY',
      [
        ('$mod + K', 'Spotlight Command Palette'),
        ('$mod + F', 'Find in Page'),
        ('$mod + D', 'Bookmark Current Page'),
        ('$mod + P', 'Print / Save Page as PDF'),
        ('$mod + Shift + S', 'Save Article Offline (Reading List)'),
        ('$mod + Shift + M', 'Page Notes & Web Highlighter'),
        ('$mod + Shift + Q', 'QR Link Handoff'),
        ('$mod + Shift + G', 'Smart Page Grabber'),
        ('$mod + Shift + L', 'Saved Tab Sessions'),
        ('$mod + Shift + R', 'RSS & Atom Feeds'),
        ('$mod + Shift + F', 'Focus / Pomodoro Mode'),
        ('$mod + Shift + I', 'Aurex DevTools & Console'),
        ('$mod + = / - / 0', 'Zoom In / Out / Reset 100%'),
        ('$mod + /', 'Show This Cheat Sheet'),
      ],
    ),
    (
      'MOBILE TOUCH GESTURES',
      [
        ('Swipe Address Pill', 'Instant Previous / Next Tab'),
        ('Double-Tap Address Pill', 'Smooth Scroll to Top'),
        ('Long-Press Back Button', 'Full Tab History Picker'),
        ('Long-Press Any Link', 'Peek Preview / New Tab / Download'),
        ('Player Swipe Left / Right', 'Brightness / Volume Control'),
        ('Player Double-Tap', '-10s / +10s Seek'),
      ],
    ),
  ];

  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) {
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
                    SquircleIcon(icon: Icons.keyboard_rounded, color: p.accent, size: 34),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('Shortcuts & Gestures', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w800)),
                          Text('Master Aurex Browser on Desktop & Mobile', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                        ],
                      ),
                    ),
                    GlassIconButton(icon: Icons.close_rounded, size: 34, iconSize: 18, onTap: () => Navigator.pop(ctx)),
                  ],
                ),
                const SizedBox(height: 12),
                Flexible(
                  child: ListView(
                    shrinkWrap: true,
                    children: groups.map((g) {
                      return Padding(
                        padding: const EdgeInsets.only(bottom: 14),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Padding(
                              padding: const EdgeInsets.only(left: 4, bottom: 6),
                              child: Text(
                                g.$1,
                                style: TextStyle(color: p.textSecondary, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 0.6),
                              ),
                            ),
                            GlassCard(
                              radius: 16,
                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                              child: Column(
                                children: g.$2.asMap().entries.map((e) {
                                  final row = e.value;
                                  return Column(
                                    children: [
                                      if (e.key > 0) Divider(height: 0.6, color: p.separator),
                                      Padding(
                                        padding: const EdgeInsets.symmetric(vertical: 8),
                                        child: Row(
                                          children: [
                                            Expanded(
                                              child: Text(row.$2, style: TextStyle(color: p.textPrimary, fontSize: 13.2, fontWeight: FontWeight.w500)),
                                            ),
                                            const SizedBox(width: 8),
                                            Container(
                                              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                              decoration: BoxDecoration(
                                                borderRadius: BorderRadius.circular(8),
                                                color: p.accent.withValues(alpha: p.dark ? 0.18 : 0.11),
                                                border: Border.all(color: p.accent.withValues(alpha: 0.30)),
                                              ),
                                              child: Text(
                                                row.$1,
                                                style: TextStyle(color: p.accent, fontSize: 11.2, fontWeight: FontWeight.w700, fontFamily: 'monospace'),
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  );
                                }).toList(),
                              ),
                            ),
                          ],
                        ),
                      );
                    }).toList(),
                  ),
                ),
              ],
            ),
          ),
        ),
      );
    },
  );
}
