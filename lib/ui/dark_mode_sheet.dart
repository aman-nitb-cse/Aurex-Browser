import 'dart:async';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/dark_engine.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import 'settings_screen.dart';

const List<DarkWebPreset> _kCleanPresets = [
  DarkWebPreset.charcoal,
  DarkWebPreset.oled,
  DarkWebPreset.sepia,
];

String _presetShortLabel(DarkWebPreset preset) => switch (preset) {
      DarkWebPreset.oled => 'AMOLED',
      DarkWebPreset.sepia => 'Warm',
      _ => 'Dark',
    };

void _setGlobalDarkWeb(BrowserController ctrl, bool on) {
  ctrl.darkWeb = on;
  if (on && ctrl.darkWebConfig.mode == DarkWebMode.off) {
    ctrl.updateDarkConfig(ctrl.darkWebConfig.copyWith(mode: DarkWebMode.smart));
  } else {
    ctrl.refreshDarkEngine();
    unawaited(ctrl.saveSettings());
    ctrl.notifyChanged();
  }
}

/// Ultra-clean, minimal Apple Liquid Glass Dark Mode quick sheet.
class QuickDarkModeSheet extends StatelessWidget {
  final BrowserController ctrl;
  final BrowserTab tab;

  const QuickDarkModeSheet({
    super.key,
    required this.ctrl,
    required this.tab,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;

    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final rawHost = hostOfUrl(tab.url);
        final hostKey = DarkEngine.hostKey(rawHost);
        final hasHost = !tab.isHome && hostKey.isNotEmpty;
        final cfg = ctrl.darkWebConfig;
        final rule = ctrl.darkSiteRuleFor(tab);
        final siteExcluded = hasHost && rule?.mode == DarkWebMode.off;
        final isOn = ctrl.darkWeb && !siteExcluded;
        final activePreset = (hasHost ? rule?.preset : null) ?? cfg.preset;
        final dimImages = cfg.dimImages;

        void toggleMaster(bool on) {
          AurexHaptics.tap();
          if (on && siteExcluded) {
            ctrl.removeDarkSiteRule(hostKey);
          }
          _setGlobalDarkWeb(ctrl, on);
        }

        void toggleExcludeSite(bool excluded) {
          if (!hasHost) return;
          AurexHaptics.tap();
          if (excluded) {
            ctrl.setDarkRuleForTab(
              tab,
              (rule ?? const DarkSiteRule()).copyWith(mode: DarkWebMode.off),
            );
          } else {
            ctrl.removeDarkSiteRule(hostKey);
            if (!ctrl.darkWeb) _setGlobalDarkWeb(ctrl, true);
          }
        }

        return SafeArea(
          top: false,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 14),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Center(child: SheetHandle()),
                  const SizedBox(height: 10),
                  // Header + Master Toggle
                  Row(
                    children: [
                      Container(
                        width: 34,
                        height: 34,
                        decoration: BoxDecoration(
                          color: (isOn ? accent : p.textSecondary).withAlpha(28),
                          borderRadius: BorderRadius.circular(11),
                        ),
                        alignment: Alignment.center,
                        child: AppleIcon(
                          AppleIcons.darkMode,
                          size: 17,
                          color: isOn ? accent : p.textSecondary,
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              'Dark Mode',
                              style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700, letterSpacing: -0.2),
                            ),
                            if (hasHost)
                              Text(
                                siteExcluded ? '$hostKey · Off for this site' : hostKey,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textSecondary, fontSize: 12),
                              ),
                          ],
                        ),
                      ),
                      GlassToggle(
                        value: ctrl.darkWeb,
                        onChanged: toggleMaster,
                      ),
                    ],
                  ),
                  const SizedBox(height: 14),

                  // 3 Clean Themes: Dark / AMOLED / Warm
                  Row(
                    children: [
                      for (int i = 0; i < _kCleanPresets.length; i++) ...[
                        if (i > 0) const SizedBox(width: 8),
                        Expanded(
                          child: _CleanThemeTile(
                            preset: _kCleanPresets[i],
                            label: _presetShortLabel(_kCleanPresets[i]),
                            selected: isOn &&
                                (activePreset == _kCleanPresets[i] ||
                                    (_kCleanPresets[i] == DarkWebPreset.charcoal &&
                                        activePreset != DarkWebPreset.oled &&
                                        activePreset != DarkWebPreset.sepia)),
                            accent: accent,
                            enabled: isOn,
                            onTap: () {
                              AurexHaptics.tap();
                              if (!ctrl.darkWeb) _setGlobalDarkWeb(ctrl, true);
                              if (siteExcluded) ctrl.removeDarkSiteRule(hostKey);
                              ctrl.updateDarkConfig(cfg.copyWith(preset: _kCleanPresets[i]));
                            },
                          ),
                        ),
                      ],
                    ],
                  ),
                  const SizedBox(height: 12),

                  // Minimal useful toggles
                  SettingsGroup(
                    nested: true,
                    children: [
                      GlassSwitchRow(
                        icon: AppleIcons.sun,
                        iconColor: accent,
                        title: 'Dim images',
                        value: dimImages,
                        onChanged: (v) {
                          AurexHaptics.tap();
                          ctrl.updateDarkConfig(cfg.copyWith(
                            dimImages: v,
                            imageBrightness: v ? 0.88 : 1.0,
                          ));
                        },
                      ),
                      if (hasHost)
                        GlassSwitchRow(
                          icon: AppleIcons.darkMode,
                          iconColor: siteExcluded ? p.badText : p.textSecondary,
                          title: 'Exclude $hostKey',
                          value: siteExcluded,
                          onChanged: toggleExcludeSite,
                        ),
                    ],
                  ),
                  const SizedBox(height: 10),

                  // Compact Settings link
                  Align(
                    alignment: Alignment.centerRight,
                    child: GlowPress(
                      onTap: () {
                        AurexHaptics.tap();
                        Navigator.pop(context);
                        Navigator.push(context, AurexPageRoute.push(AppearanceSettingsScreen(ctrl: ctrl)));
                      },
                      radius: 10,
                      child: Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              'Settings',
                              style: TextStyle(color: accent, fontSize: 13, fontWeight: FontWeight.w600),
                            ),
                            const SizedBox(width: 3),
                            AppleIcon(AppleIcons.chevronRight, size: 13, color: accent),
                          ],
                        ),
                      ),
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
}

/// Well-organized App Theme + Dark Websites cards embedded inside Appearance
/// settings so App OLED and Webpage Dark Mode stay cleanly separated.
class DarkWebsitesThemeGroup extends StatelessWidget {
  final BrowserController ctrl;
  const DarkWebsitesThemeGroup({super.key, required this.ctrl});

  static String _presetDesc(DarkWebPreset preset) => switch (preset) {
        DarkWebPreset.oled => 'True black',
        DarkWebPreset.sepia => 'Warm reading',
        _ => 'Deep charcoal',
      };

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedBuilder(
      animation: ctrl,
      builder: (context, _) {
        final cfg = ctrl.darkWebConfig;
        final accent = ctrl.accentColor;
        final isForceMode = cfg.mode == DarkWebMode.filter;
        final activePreset = cfg.preset == DarkWebPreset.oled || cfg.preset == DarkWebPreset.sepia
            ? cfg.preset
            : DarkWebPreset.charcoal;
        final excludedSites = cfg.siteRules.entries
            .where((e) => e.value.mode == DarkWebMode.off)
            .toList()
          ..sort((a, b) => a.key.compareTo(b.key));

        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            // 1. App Theme Card (dedicated to app chrome)
            SettingsGroup(
              header: 'APP THEME',
              children: [
                GlassSwitchRow(
                  icon: AppleIcons.contrast,
                  iconColor: const Color(0xFF2C2C2E),
                  title: 'Pure OLED black',
                  subtitle: 'True black surfaces for OLED displays',
                  value: ctrl.pureOled,
                  onChanged: (v) {
                    ctrl.pureOled = v;
                    ctrl.saveSettings();
                    ctrl.notifyThemeChanged();
                  },
                ),
              ],
            ),
            const SizedBox(height: 16),

            // 2. Dark Websites Card (dedicated to webpage darkening)
            AnimatedSize(
              duration: const Duration(milliseconds: 200),
              curve: AurexMotion.easeOutStrong,
              alignment: Alignment.topCenter,
              child: SettingsGroup(
                header: 'DARK WEBSITES',
                children: [
                  GlassSwitchRow(
                    icon: AppleIcons.darkMode,
                    iconColor: const Color(0xFF5E5CE6),
                    title: ctrl.t('Dark websites'),
                    subtitle: ctrl.darkWeb
                        ? '${_presetShortLabel(activePreset)} · ${isForceMode ? 'Force Dark' : 'Smart'}'
                        : 'Darken light websites automatically',
                    value: ctrl.darkWeb,
                    onChanged: (v) {
                      AurexHaptics.tap();
                      _setGlobalDarkWeb(ctrl, v);
                    },
                  ),
                  if (ctrl.darkWeb) ...[
                    Padding(
                      padding: const EdgeInsets.fromLTRB(14, 11, 14, 12),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          Row(
                            children: [
                              Text(
                                'STYLE',
                                style: TextStyle(
                                  color: p.textTertiary,
                                  fontSize: 10.5,
                                  fontWeight: FontWeight.w700,
                                  letterSpacing: 0.5,
                                ),
                              ),
                              const Spacer(),
                              Text(
                                _presetDesc(activePreset),
                                style: TextStyle(
                                  color: p.textSecondary,
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w500,
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 7),
                          Row(
                            children: [
                              for (int i = 0; i < _kCleanPresets.length; i++) ...[
                                if (i > 0) const SizedBox(width: 8),
                                Expanded(
                                  child: _CleanThemeTile(
                                    preset: _kCleanPresets[i],
                                    label: _presetShortLabel(_kCleanPresets[i]),
                                    selected: activePreset == _kCleanPresets[i],
                                    accent: accent,
                                    enabled: true,
                                    compact: true,
                                    onTap: () {
                                      AurexHaptics.tap();
                                      ctrl.updateDarkConfig(cfg.copyWith(preset: _kCleanPresets[i]));
                                    },
                                  ),
                                ),
                              ],
                            ],
                          ),
                          const SizedBox(height: 12),
                          Row(
                            children: [
                              Text(
                                'MODE',
                                style: TextStyle(
                                  color: p.textTertiary,
                                  fontSize: 10.5,
                                  fontWeight: FontWeight.w700,
                                  letterSpacing: 0.5,
                                ),
                              ),
                              const Spacer(),
                              Text(
                                isForceMode ? 'Darkens every page' : 'Skips native dark sites',
                                style: TextStyle(
                                  color: p.textSecondary,
                                  fontSize: 11.5,
                                  fontWeight: FontWeight.w500,
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 7),
                          GlassSegmented(
                            options: const ['Smart', 'Force Dark'],
                            selected: isForceMode ? 1 : 0,
                            accent: accent,
                            height: 35,
                            compact: true,
                            onSelect: (idx) {
                              AurexHaptics.tap();
                              ctrl.updateDarkConfig(cfg.copyWith(
                                mode: idx == 1 ? DarkWebMode.filter : DarkWebMode.smart,
                              ));
                            },
                          ),
                          if (excludedSites.isNotEmpty) ...[
                            const SizedBox(height: 11),
                            Wrap(
                              spacing: 6,
                              runSpacing: 6,
                              crossAxisAlignment: WrapCrossAlignment.center,
                              children: [
                                Text(
                                  'EXCLUDED',
                                  style: TextStyle(
                                    color: p.textTertiary,
                                    fontSize: 10.5,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: 0.5,
                                  ),
                                ),
                                for (final entry in excludedSites)
                                  GlowPress(
                                    onTap: () {
                                      AurexHaptics.tap();
                                      ctrl.removeDarkSiteRule(entry.key);
                                    },
                                    radius: 10,
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                                      decoration: BoxDecoration(
                                        color: p.nestedFill,
                                        borderRadius: BorderRadius.circular(10),
                                        border: Border.all(color: p.separator, width: 0.7),
                                      ),
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Text(
                                            entry.key,
                                            style: TextStyle(color: p.textPrimary, fontSize: 11.5, fontWeight: FontWeight.w500),
                                          ),
                                          const SizedBox(width: 4),
                                          AppleIcon(AppleIcons.close, size: 11, color: p.textSecondary),
                                        ],
                                      ),
                                    ),
                                  ),
                              ],
                            ),
                          ],
                        ],
                      ),
                    ),
                    GlassSwitchRow(
                      icon: AppleIcons.sun,
                      iconColor: accent,
                      title: 'Dim images',
                      subtitle: 'Soften bright photos in dark mode',
                      value: cfg.dimImages,
                      onChanged: (v) {
                        AurexHaptics.tap();
                        ctrl.updateDarkConfig(cfg.copyWith(
                          dimImages: v,
                          imageBrightness: v ? 0.88 : 1.0,
                        ));
                      },
                    ),
                  ],
                ],
              ),
            ),
          ],
        );
      },
    );
  }
}

class _CleanThemeTile extends StatelessWidget {
  final DarkWebPreset preset;
  final String label;
  final bool selected;
  final Color accent;
  final bool enabled;
  final bool compact;
  final VoidCallback onTap;

  const _CleanThemeTile({
    required this.preset,
    required this.label,
    required this.selected,
    required this.accent,
    required this.enabled,
    this.compact = false,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final bg = Color(preset.bgArgb);
    final fg = preset == DarkWebPreset.sepia ? const Color(0xFFF0E6D6) : const Color(0xFFECEFF4);
    final radius = compact ? 12.0 : 14.0;
    final circleSize = compact ? 24.0 : 30.0;

    final chip = GlowPress(
      onTap: onTap,
      radius: radius,
      child: AnimatedContainer(
          duration: const Duration(milliseconds: 140),
          curve: AurexMotion.easeSpring,
          padding: EdgeInsets.symmetric(
            vertical: compact ? 7 : 10,
            horizontal: compact ? 6 : 8,
          ),
          decoration: BoxDecoration(
            color: selected ? accent.withAlpha(p.dark ? 42 : 24) : p.nestedFill,
            borderRadius: BorderRadius.circular(radius),
            border: Border.all(
              color: selected ? accent : p.separator,
              width: selected ? 1.5 : 0.7,
            ),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Container(
                width: circleSize,
                height: circleSize,
                decoration: BoxDecoration(
                  color: bg,
                  shape: BoxShape.circle,
                  border: Border.all(
                    color: selected ? accent : Colors.white.withAlpha(42),
                    width: selected ? 1.5 : 0.9,
                  ),
                ),
                alignment: Alignment.center,
                child: Text(
                  'Aa',
                  style: TextStyle(
                    color: fg,
                    fontSize: compact ? 10.5 : 12,
                    fontWeight: FontWeight.w700,
                    height: 1.0,
                  ),
                ),
              ),
              SizedBox(height: compact ? 4 : 6),
              Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: selected ? accent : p.textPrimary,
                  fontSize: compact ? 11.5 : 12,
                  fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                ),
              ),
            ],
          ),
        ),
      );
    return enabled ? chip : Opacity(opacity: 0.45, child: chip);
  }
}
