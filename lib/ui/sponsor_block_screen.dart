import 'package:flutter/services.dart';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/sponsor_block.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';

class SponsorBlockScreen extends StatelessWidget {
  final BrowserController ctrl;
  const SponsorBlockScreen({super.key, required this.ctrl});

  String _fmtSaved(double sec) {
    final s = sec.round();
    if (s < 60) return '${s}s';
    final m = s ~/ 60;
    if (m < 60) return '${m}m ${s % 60}s';
    return '${m ~/ 60}h ${m % 60}m';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final sb = ctrl.sponsorBlockEngine;
        final accent = ctrl.accentColor;

        final topPad = AurexGlassScaffold.scrollTopPadding(context, hasSubtitle: true);
        final botPad = MediaQuery.paddingOf(context).bottom + 44;
        return AurexGlassScaffold(
          title: 'SponsorBlock',
          subtitle: sb.enabled ? 'Active on YouTube' : 'Paused',
          onClose: () => Navigator.pop(context),
          dark: p.dark,
          pureOled: ctrl.pureOled,
          wallpaperId: ctrl.wallpaperId,
          trailing: [
            GlassIconButton(
              icon: AppleIcons.delete,
              semanticLabel: 'Reset stats',
              size: 38,
              iconSize: 17,
              filled: false,
              tint: p.badText,
              onTap: () async {
                final ok = await showGlassConfirmDialog(
                  context,
                  title: 'Reset SponsorBlock stats?',
                  message: 'Resets your skipped segments and time-saved counters.',
                  confirmLabel: ctrl.t('Reset'),
                  cancelLabel: ctrl.t('Cancel'),
                  destructive: true,
                );
                if (ok) {
                  sb.resetStats();
                  ctrl.notifyChanged();
                }
              },
            ),
          ],
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(16, topPad, 16, botPad),
              children: [
                        // Exact Kotlin `SbStatCard` 2-Column Row (`SponsorBlockUi.kt` lines 568-578)
                        Row(
                          children: [
                            Expanded(
                              child: _SbStatCard(
                                title: 'Segments skipped',
                                value: '${sb.skippedCount}',
                                color: accent,
                              ),
                            ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: _SbStatCard(
                                title: 'Time saved',
                                value: _fmtSaved(sb.timeSavedSec),
                                color: p.goodText,
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 16),

                        // Master Toggles
                        SettingsGroup(
                          children: [
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14),
                              child: GlassSwitchRow(
                                icon: AppleIcons.bolt,
                                iconColor: accent,
                                title: 'Enable SponsorBlock',
                                value: sb.enabled,
                                onChanged: (v) {
                                  sb.enabled = v;
                                  ctrl.sponsorBlock = v;
                                  sb.save();
                                  ctrl.saveSettings();
                                  ctrl.refreshSponsorBlockOnOpenTabs();
                                },
                              ),
                            ),
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14),
                              child: GlassSwitchRow(
                                icon: AppleIcons.info,
                                iconColor: p.good,
                                title: 'Skip toast with Undo',
                                value: sb.showToast,
                                onChanged: (v) {
                                  sb.showToast = v;
                                  sb.save();
                                  ctrl.notifyChanged();
                                },
                              ),
                            ),
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14),
                              child: GlassSwitchRow(
                                icon: AppleIcons.article,
                                iconColor: const Color(0xFF00D400),
                                title: 'Seekbar markers',
                                value: sb.showSeekbar,
                                onChanged: (v) {
                                  sb.showSeekbar = v;
                                  sb.save();
                                  ctrl.refreshSponsorBlockOnOpenTabs();
                                },
                              ),
                            ),
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14),
                              child: GlassSwitchRow(
                                icon: AppleIcons.refresh,
                                iconColor: const Color(0xFF0A84FF),
                                title: 'Skip once per segment',
                                value: sb.skipOnce,
                                onChanged: (v) {
                                  sb.skipOnce = v;
                                  sb.save();
                                  ctrl.refreshSponsorBlockOnOpenTabs();
                                },
                              ),
                            ),
                            Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 14),
                              child: GlassSwitchRow(
                                icon: AppleIcons.movie,
                                iconColor: const Color(0xFFFF375F),
                                title: 'Skip on Shorts',
                                value: sb.skipShorts,
                                onChanged: (v) {
                                  sb.skipShorts = v;
                                  sb.save();
                                  ctrl.refreshSponsorBlockOnOpenTabs();
                                },
                              ),
                            ),
],
                        ),

                        const SizedBox(height: 18),

                        // 8 Categories Group
                        SettingsGroup(
                          header: 'Categories (tap to cycle action)',
                          dividerIndent: 40,
                          children: SbCategory.all.map((cat) {
                            final act = sb.actionOf(cat.id);
                            final catColor = Color(cat.colorValue);
                            final badgeColor = switch (act) {
                              SbAction.skip => catColor,
                              SbAction.manual => p.warnText,
                              SbAction.show => catColor.withValues(alpha: 0.85),
                              SbAction.off => p.textTertiary,
                            };
                            return GlowPress(
                              radius: 14,
                              haptic: false,
                              onTap: () {
                                AurexHaptics.tick();
                                sb.cycleCategory(cat.id);
                                sb.clearCache();
                                ctrl.refreshSponsorBlockOnOpenTabs();
                              },
                              child: Padding(
                                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
                                child: Row(
                                  children: [
                                    Container(
                                      width: 12,
                                      height: 12,
                                      decoration: BoxDecoration(shape: BoxShape.circle, color: catColor),
                                    ),
                                    const SizedBox(width: 12),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(cat.title, style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600)),
                                          const SizedBox(height: 1),
                                          Text(cat.desc, style: TextStyle(color: p.textSecondary, fontSize: 12)),
                                        ],
                                      ),
                                    ),
                                    const SizedBox(width: 8),
                                    Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                                      decoration: BoxDecoration(
                                        color: badgeColor.withAlpha(36),
                                        borderRadius: BorderRadius.circular(99),
                                        border: Border.all(color: badgeColor.withAlpha(72), width: 0.75),
                                      ),
                                      child: Text(
                                        act.label,
                                        style: TextStyle(color: badgeColor, fontSize: 11.5, fontWeight: FontWeight.w700),
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            );
                          }).toList(),
                        ),
                        const SizedBox(height: 16),
                        SettingsGroup(
                          header: 'Advanced',
                          children: [
                            SettingsRow(
                              icon: AppleIcons.link,
                              iconColor: accent,
                              title: 'API server',
                              value: sb.serverUrl.replaceFirst('https://', ''),
                              chevron: true,
                              onTap: () async {
                                final next = await showGlassInputDialog(
                                  context,
                                  title: 'SponsorBlock Server',
                                  initialValue: sb.serverUrl,
                                  hint: SponsorBlockEngine.defaultServer,
                                  confirmLabel: ctrl.t('Save'),
                                  cancelLabel: ctrl.t('Cancel'),
                                  accent: accent,
                                );
                                if (next != null) {
                                  sb.serverUrl = SponsorBlockEngine.normalizeServerUrl(next);
                                  sb.clearCache();
                                  await sb.save();
                                  ctrl.notifyChanged();
                                }
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.shield,
                              iconColor: p.goodText,
                              title: 'Allowlisted channels',
                              value: sb.allowlistedChannels.isEmpty ? 'None' : '${sb.allowlistedChannels.length}',
                              chevron: true,
                              onTap: () async {
                                final ch = await showGlassInputDialog(
                                  context,
                                  title: 'Allowlist Channel',
                                  hint: '@channel or channel name',
                                  confirmLabel: ctrl.t('Add'),
                                  cancelLabel: ctrl.t('Cancel'),
                                  accent: accent,
                                );
                                if (ch != null && ch.trim().isNotEmpty) {
                                  sb.addAllowlistedChannel(ch);
                                  ctrl.notify('Channel allowlisted');
                                  ctrl.refreshSponsorBlockOnOpenTabs();
                                }
                              },
                            ),
                            if (sb.allowlistedChannels.isNotEmpty)
                              Padding(
                                padding: const EdgeInsets.fromLTRB(14, 4, 14, 10),
                                child: Wrap(
                                  spacing: 6,
                                  runSpacing: 6,
                                  children: sb.allowlistedChannels.map((ch) => GestureDetector(
                                    onTap: () {
                                      AurexHaptics.tick();
                                      sb.removeAllowlistedChannel(ch);
                                      ctrl.notify('Removed @$ch');
                                      ctrl.refreshSponsorBlockOnOpenTabs();
                                    },
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                      decoration: BoxDecoration(
                                        color: accent.withValues(alpha: 0.16),
                                        borderRadius: BorderRadius.circular(99),
                                        border: Border.all(color: accent.withValues(alpha: 0.35), width: 0.8),
                                      ),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Text('@$ch', style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600)),
                                          const SizedBox(width: 4),
                                          AppleIcon(AppleIcons.close, size: 12, color: p.textSecondary),
                                        ],
                                      ),
                                    ),
                                  )).toList(),
                                ),
                              ),
                            SettingsRow(
                              icon: AppleIcons.copy,
                              iconColor: const Color(0xFF12A38F),
                              title: 'Export config (JSON)',
                              onTap: () {
                                Clipboard.setData(ClipboardData(text: sb.exportJson()));
                                ctrl.notify('SponsorBlock config copied');
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.download,
                              iconColor: const Color(0xFF7D5CFF),
                              title: 'Import config from clipboard',
                              onTap: () async {
                                final clip = await Clipboard.getData('text/plain');
                                final ok = clip?.text != null && sb.importJson(clip!.text!);
                                ctrl.notify(ok ? 'SponsorBlock config imported' : 'Invalid config JSON');
                                if (ok) ctrl.notifyChanged();
                              },
                            ),
                            SettingsRow(
                              icon: AppleIcons.refresh,
                              iconColor: p.badText,
                              title: 'Reset to defaults',
                              destructive: true,
                              onTap: () {
                                sb.resetConfig(keepStats: true);
                                ctrl.notify('SponsorBlock rules reset');
                                ctrl.notifyChanged();
                              },
                            ),
                          ],
                        ),
              ],
            ),
          ),
        );
      },
    );
  }
}

class _SbStatCard extends StatelessWidget {
  final String title;
  final String value;
  final Color color;
  const _SbStatCard({required this.title, required this.value, required this.color});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GlassSurface(
      radius: kCardRadius,
      variant: GlassVariant.grouped,
      useBlur: false,
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            value,
            style: TextStyle(
              color: color,
              fontSize: 20,
              fontWeight: FontWeight.w700,
              fontFeatures: const [FontFeature.tabularFigures()],
            ),
            maxLines: 1,
          ),
          const SizedBox(height: 2),
          Text(title, style: TextStyle(color: p.textSecondary, fontSize: 12), maxLines: 1, overflow: TextOverflow.ellipsis),
        ],
      ),
    );
  }
}
