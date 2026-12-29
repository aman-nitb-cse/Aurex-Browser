import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';
import 'dart:ui' as ui;
import '../core/aurex_prefs.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/scheduler.dart';
import 'apple_icons.dart';
import '../core/engines/perf_tools.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import 'aurex_theme.dart';
import 'glass_fx.dart';

part 'components/glass_inputs.dart';
part 'components/settings_rows.dart';
part 'components/google_account_widgets.dart';
part 'components/glass_overlays_and_dock.dart';

final Paint _kLensShadowPaint = Paint();
final Paint _kLensBodyPaint = Paint();
final Paint _kLensStreakPaint = Paint();
final Paint _kLensChromaPaint = Paint()..style = PaintingStyle.stroke..strokeWidth = 1.2;
final Paint _kLensRimPaint = Paint()..style = PaintingStyle.stroke..strokeWidth = 0.9;

/// Shared Aurex Browser `drawGlassLens` refractive clear glass capsule used by `GlassToggle` & `GlassSlider`.
void _drawAurexGlassLens(
  Canvas canvas, {
  required double cx,
  required double cy,
  required double w,
  required double h,
  required double amount,
  required bool dark,
}) {
  final a = amount.clamp(0.0, 1.0);
  if (a < 0.01) return;
  final l = cx - w * 0.5;
  final t = cy - h * 0.5;
  final rect = Rect.fromLTWH(l, t, w, h);
  final r = h * 0.5;
  final rrect = RRect.fromRectAndRadius(rect, Radius.circular(r));
  final lensPath = Path()..addRRect(rrect);

  canvas.save();
  canvas.clipPath(
    Path.combine(
      PathOperation.difference,
      Path()..addRect(rect.inflate(16)),
      lensPath,
    ),
  );
  final baseShadow = dark ? 0.20 : 0.085;
  for (var i = 1; i <= 3; i++) {
    final g = i * 1.6;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(l - g, t - g + 2.2, w + g * 2, h + g * 2),
        Radius.circular(r + g),
      ),
      _kLensShadowPaint..color = Colors.black.withValues(alpha: (baseShadow / i) * a),
    );
  }
  canvas.restore();

  _kLensBodyPaint.shader = LinearGradient(
      begin: Alignment.topCenter,
      end: Alignment.bottomCenter,
      colors: [
        Colors.white.withValues(alpha: (dark ? 0.20 : 0.55) * a),
        const Color(0xFF8E8E93).withValues(alpha: (dark ? 0.02 : 0.05) * a),
        Colors.white.withValues(alpha: (dark ? 0.14 : 0.32) * a),
      ],
      stops: const [0.0, 0.45, 1.0],
    ).createShader(rect);
  canvas.drawRRect(rrect, _kLensBodyPaint);

  final streakW = (w - h * 0.92).clamp(1.0, w);
  canvas.drawRRect(
    RRect.fromRectAndRadius(
      Rect.fromLTWH(l + h * 0.46, t + 1.6, streakW, 1.4),
      const Radius.circular(1.0),
    ),
    _kLensStreakPaint..color = Colors.white.withValues(alpha: (dark ? 0.42 : 0.85) * a),
  );

  const f = 1.1;
  final warmRect = Rect.fromLTWH(l + f * 0.7, t - f * 0.4, w, h);
  canvas.drawRRect(
    RRect.fromRectAndRadius(warmRect, Radius.circular(r)),
    _kLensChromaPaint
      ..shader = LinearGradient(
        begin: Alignment.centerLeft,
        end: Alignment.centerRight,
        colors: [
          Colors.transparent,
          const Color(0xFFFFB02E).withValues(alpha: 0.55 * a),
          const Color(0xFFFF4D7D).withValues(alpha: 0.45 * a),
        ],
      ).createShader(warmRect),
  );
  final coolRect = Rect.fromLTWH(l - f * 0.7, t + f * 0.4, w, h);
  canvas.drawRRect(
    RRect.fromRectAndRadius(coolRect, Radius.circular(r)),
    _kLensChromaPaint
      ..shader = LinearGradient(
        begin: Alignment.centerLeft,
        end: Alignment.centerRight,
        colors: [
          const Color(0xFF2EC8FF).withValues(alpha: 0.50 * a),
          const Color(0xFF7A6CFF).withValues(alpha: 0.30 * a),
          Colors.transparent,
        ],
      ).createShader(coolRect),
  );

  canvas.drawRRect(
    rrect,
    _kLensRimPaint
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        colors: [
          Colors.white.withValues(alpha: (dark ? 0.60 : 0.98) * a),
          (dark ? Colors.white : const Color(0xFF8E8E93)).withValues(alpha: (dark ? 0.14 : 0.42) * a),
        ],
      ).createShader(rect),
  );
}

class GlassPrimaryButton extends StatelessWidget {
  final String text;
  final VoidCallback onTap;
  final AppleIconData? icon;
  final Widget? leading;
  final bool isGlass;
  final Color? accentColor;
  final bool enabled;

  const GlassPrimaryButton({
    super.key,
    required this.text,
    required this.onTap,
    this.icon,
    this.leading,
    this.isGlass = false,
    this.accentColor,
    this.enabled = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = accentColor ?? AurexGlassScope.of(context).accent;
    final fg = isGlass ? p.textPrimary : Colors.white;

    return SizedBox(
      height: 50,
      width: double.infinity,
      child: GlowPress(
        onTap: enabled ? onTap : null,
        enabled: enabled,
        radius: 25,
        swell: !isGlass,
        child: GlassSurface(
          radius: 25,
          variant: isGlass ? GlassVariant.nested : GlassVariant.tinted,
          tint: isGlass ? null : acc,
          useBlur: false,
          child: Center(
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (leading != null) ...[
                  leading!,
                  const SizedBox(width: 9),
                ] else if (icon != null) ...[
                  AppleIcon(icon!, size: 17, color: fg),
                  const SizedBox(width: 7),
                ],
                Text(
                  text,
                  style: TextStyle(color: fg, fontSize: 16, fontWeight: FontWeight.w600),
                  maxLines: 1,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Exact iOS 27 Circular Liquid Glass Button (`.cb`): 36dp header / 42dp toolbar + optional 16dp accent count pill.
class GlassCircleButton extends StatelessWidget {
  final AppleIconData icon;
  final String semanticLabel;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final double size;
  final double iconSize;
  final Color? tint;
  final Color? accentFill;
  final String? badge;
  final bool enabled;
  final bool useBlur;
  final bool haptic;

  const GlassCircleButton({
    super.key,
    required this.icon,
    required this.semanticLabel,
    required this.onTap,
    this.onLongPress,
    this.size = 40,
    this.iconSize = 18,
    this.tint,
    this.accentFill,
    this.badge,
    this.enabled = true,
    this.useBlur = true,
    this.haptic = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = AurexGlassScope.of(context).accent;
    final fg = accentFill != null ? Colors.white : (tint ?? p.textPrimary);

    return Semantics(
      button: true,
      label: semanticLabel,
      child: GlowPress(
        onTap: enabled ? onTap : null,
        onLongPress: enabled ? onLongPress : null,
        enabled: enabled,
        haptic: haptic,
        radius: size / 2,
        swell: accentFill != null,
        child: SizedBox(
          width: size,
          height: size,
          child: Stack(
            alignment: Alignment.center,
            clipBehavior: Clip.none,
            children: [
              GlassSurface(
                radius: size / 2,
                variant: accentFill != null ? GlassVariant.tinted : GlassVariant.bar,
                tint: accentFill,
                useBlur: useBlur,
                child: SizedBox(
                  width: size,
                  height: size,
                  child: Center(child: AppleIcon(icon, size: iconSize, color: fg)),
                ),
              ),
              if (badge != null && badge!.isNotEmpty)
                Positioned(
                  top: -1,
                  right: -1,
                  child: Container(
                    constraints: const BoxConstraints(minWidth: 16, minHeight: 16),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    decoration: BoxDecoration(
                      color: acc,
                      borderRadius: BorderRadius.circular(8),
                    ),
                    alignment: Alignment.center,
                    child: Text(
                      badge!,
                      style: const TextStyle(color: Colors.white, fontSize: 10, fontWeight: FontWeight.w700, height: 1.0),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Backwards-compatible `GlassIconButton` using `AppleIcon` and iOS 27 `GlassVariant.tile`/`tinted`.
class GlassIconButton extends StatelessWidget {
  final AppleIconData icon;
  final String semanticLabel;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final double size;
  final double iconSize;
  final bool filled;
  final bool enabled;
  final Color? tint;
  final Color? accentFill;
  final String? badge;

  const GlassIconButton({
    super.key,
    required this.icon,
    required this.semanticLabel,
    required this.onTap,
    this.onLongPress,
    this.size = 38,
    this.iconSize = 18,
    this.filled = true,
    this.enabled = true,
    this.tint,
    this.accentFill,
    this.badge,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = AurexGlassScope.of(context).accent;
    final fg = accentFill != null ? Colors.white : (tint ?? p.textPrimary);

    final core = SizedBox(
      width: size,
      height: size,
      child: Center(child: AppleIcon(icon, size: iconSize, color: fg)),
    );

    return Semantics(
      button: true,
      enabled: enabled,
      label: semanticLabel,
      child: GlowPress(
        onTap: onTap,
        onLongPress: onLongPress,
        radius: size / 2,
        enabled: enabled,
        swell: accentFill != null,
        child: Stack(
          alignment: Alignment.center,
          clipBehavior: Clip.none,
          children: [
            if (accentFill != null)
              GlassSurface(
                radius: size / 2,
                variant: GlassVariant.tinted,
                tint: accentFill,
                useBlur: false,
                child: core,
              )
            else if (filled)
              GlassSurface(
                radius: size / 2,
                variant: GlassVariant.tile,
                useBlur: false,
                child: core,
              )
            else
              core,
            if (badge != null && badge!.isNotEmpty)
              Positioned(
                top: -1,
                right: -1,
                child: Container(
                  constraints: const BoxConstraints(minWidth: 16, minHeight: 16),
                  padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
                  decoration: BoxDecoration(
                    color: acc,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  alignment: Alignment.center,
                  child: Text(
                    badge!,
                    style: const TextStyle(color: Colors.white, fontSize: 9.5, fontWeight: FontWeight.w700, height: 1.0),
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// Compact capsule pill button (accent or frosted glass).
class GlassPillButton extends StatelessWidget {
  final String text;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final AppleIconData? icon;
  final Widget? leading;
  final bool accent;
  final Color? accentColor;
  final bool enabled;
  final EdgeInsetsGeometry? padding;

  const GlassPillButton({
    super.key,
    required this.text,
    required this.onTap,
    this.onLongPress,
    this.icon,
    this.leading,
    this.accent = false,
    this.accentColor,
    this.enabled = true,
    this.padding,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final filledAccent = accent || accentColor != null;
    final col = accentColor ?? AurexGlassScope.of(context).accent;
    final fg = filledAccent ? Colors.white : p.textPrimary;

    return GlowPress(
      onTap: enabled ? onTap : null,
      onLongPress: enabled ? onLongPress : null,
      enabled: enabled,
      radius: 25,
      swell: filledAccent,
      child: GlassSurface(
        radius: 25,
        variant: filledAccent ? GlassVariant.tinted : GlassVariant.nested,
        tint: filledAccent ? col : null,
        useBlur: false,
        padding: padding ?? const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            if (leading != null) ...[
              leading!,
              const SizedBox(width: 7),
            ] else if (icon != null) ...[
              AppleIcon(icon!, size: 16, color: fg),
              const SizedBox(width: 7),
            ],
            Flexible(
              child: Text(
                text,
                style: TextStyle(color: fg, fontSize: 15, fontWeight: FontWeight.w600),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Canonical fixed inner row height and padding shared by every primary header
/// and [UnifiedSelectionHeader] so switching modes (Normal <-> Selection,
/// subtitle <-> none, active <-> idle, root <-> drilled-in) produces 0.0px vertical resize.
const double kAurexHeaderRowHeight = 46.0;
const EdgeInsets kAurexHeaderRowPadding = EdgeInsets.fromLTRB(10, 6, 10, 6);

/// Aurex Vault-grade Screen Header: 44dp circular glass `<` back button + bold tight title + clean trailing controls.
class AurexScreenHeader extends StatelessWidget {
  final String title;
  final String? subtitle;
  final VoidCallback onClose;
  final List<Widget>? trailing;
  final bool frosted;
  final bool includeTopSafeArea;

  const AurexScreenHeader({
    super.key,
    required this.title,
    this.subtitle,
    required this.onClose,
    this.trailing,
    this.frosted = false,
    this.includeTopSafeArea = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final hasSub = subtitle != null && subtitle!.isNotEmpty;
    final row = SizedBox(
      height: kAurexHeaderRowHeight,
      child: Row(
        children: [
          GlassCircleButton(
            icon: AppleIcons.arrowBack,
            semanticLabel: 'Back',
            haptic: false,
            onTap: () {
              AurexHaptics.back();
              onClose();
            },
            size: 44,
            iconSize: 21,
            useBlur: true,
          ),
          const SizedBox(width: 13),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisAlignment: MainAxisAlignment.center,
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  title,
                  style: TextStyle(
                    color: p.textPrimary,
                    fontSize: hasSub ? 22.0 : 25.0,
                    fontWeight: FontWeight.w700,
                    letterSpacing: hasSub ? -0.50 : -0.62,
                    height: 1.06,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
                if (hasSub) ...[
                  const SizedBox(height: 1.5),
                  Text(
                    subtitle!,
                    style: TextStyle(color: p.textSecondary, fontSize: 12.0, height: 1.15),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ],
            ),
          ),
          if (trailing != null && trailing!.isNotEmpty) ...[
            const SizedBox(width: 8),
            Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (int i = 0; i < trailing!.length; i++) ...[
                  if (i > 0) const SizedBox(width: 6),
                  trailing![i],
                ],
              ],
            ),
          ],
        ],
      ),
    );
    if (frosted) {
      return AurexGlassHeaderBar(
        includeTopSafeArea: includeTopSafeArea,
        padding: const EdgeInsets.fromLTRB(16, 10, 16, 12),
        child: row,
      );
    }
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      child: row,
    );
  }
}

/// Canonical Aurex Vault full-screen layout: `DaybreakBackdrop` -> scroll-under `body` -> floating `AurexGlassHeaderBar`.
class AurexGlassScaffold extends StatelessWidget {
  final String title;
  final String? subtitle;
  final VoidCallback onClose;
  final List<Widget>? trailing;
  final Widget? headerExtra;
  final Widget body;
  final bool dark;
  final bool pureOled;
  final bool privateMode;
  final String wallpaperId;
  final String customImagePath;
  final double customDim;
  final double customBlur;
  final int wallpaperRev;
  final Widget? bottomOverlay;

  const AurexGlassScaffold({
    super.key,
    required this.title,
    this.subtitle,
    required this.onClose,
    this.trailing,
    this.headerExtra,
    required this.body,
    required this.dark,
    this.pureOled = false,
    this.privateMode = false,
    this.wallpaperId = 'daybreak',
    this.customImagePath = '',
    this.customDim = 0.25,
    this.customBlur = 0.0,
    this.wallpaperRev = 0,
    this.bottomOverlay,
  });

  static double scrollTopPadding(
    BuildContext context, {
    bool hasSubtitle = false,
    double extraHeight = 0.0,
  }) =>
      MediaQuery.paddingOf(context).top + (hasSubtitle ? 98.0 : 84.0) + extraHeight;

  @override
  Widget build(BuildContext context) {
    final header = headerExtra == null
        ? AurexScreenHeader(
            title: title,
            subtitle: subtitle,
            onClose: onClose,
            trailing: trailing,
            frosted: true,
          )
        : AurexGlassHeaderBar(
            includeTopSafeArea: true,
            padding: const EdgeInsets.fromLTRB(0, 2, 0, 10),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                AurexScreenHeader(
                  title: title,
                  subtitle: subtitle,
                  onClose: onClose,
                  trailing: trailing,
                  frosted: false,
                  includeTopSafeArea: false,
                ),
                headerExtra!,
              ],
            ),
          );

    final bgColor = pureOled ? Colors.black : AurexPalette.of(context).bg;
    return Scaffold(
      backgroundColor: bgColor,
      resizeToAvoidBottomInset: false,
      body: DaybreakBackdrop(
        dark: dark,
        pureOled: pureOled,
        privateMode: privateMode,
        wallpaperId: wallpaperId,
        customImagePath: customImagePath,
        customDim: customDim,
        customBlur: customBlur,
        wallpaperRev: wallpaperRev,
        child: lgw.GlassBackdropGroup(
          child: Stack(
            fit: StackFit.expand,
            children: [
              RepaintBoundary(child: body),
              Positioned(
                top: 0,
                left: 0,
                right: 0,
                child: RepaintBoundary(child: header),
              ),
              if (bottomOverlay != null) bottomOverlay!,
            ],
          ),
        ),
      ),
    );
  }
}

/// Accent-tinted compact action pill (`Show all ›`, `Done`, `+ Add`).
class AurexSectionActionPill extends StatelessWidget {
  final String label;
  final VoidCallback onTap;
  final bool showChevron;
  final Color accent;

  const AurexSectionActionPill({
    super.key,
    required this.label,
    required this.onTap,
    this.showChevron = true,
    required this.accent,
  });

  @override
  Widget build(BuildContext context) {
    final dark = AurexPalette.of(context).dark;
    return GlowPress(
      onTap: onTap,
      radius: 99,
      child: Container(
        padding: EdgeInsets.fromLTRB(10, 4, showChevron ? 6 : 10, 4),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(99),
          color: accent.withAlpha(dark ? 41 : 28),
          border: Border.all(color: accent.withAlpha(dark ? 72 : 52), width: 0.7),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              label,
              style: TextStyle(color: accent, fontSize: 13, fontWeight: FontWeight.w600, letterSpacing: -0.1),
              maxLines: 1,
            ),
            if (showChevron) ...[
              const SizedBox(width: 1),
              AppleIcon(AppleIcons.chevronRight, size: 13, color: accent),
            ],
          ],
        ),
      ),
    );
  }
}

/// Exact iOS 27 section header (`h3`: 13sp w600 secondary ink, or 16.5sp primary when emphasized).
class AurexSectionHeader extends StatelessWidget {
  final String title;
  final bool compact;
  final String? actionLabel;
  final bool actionChevron;
  final Color? accent;
  final VoidCallback? onAction;
  final Widget? trailing;

  const AurexSectionHeader({
    super.key,
    required this.title,
    this.compact = false,
    this.actionLabel,
    this.actionChevron = true,
    this.accent,
    this.onAction,
    this.trailing,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = accent ?? AurexGlassScope.of(context).accent;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 4),
      child: Row(
        children: [
          Expanded(
            child: Text(
              title,
              style: TextStyle(
                color: compact ? p.textSecondary : p.textPrimary,
                fontSize: compact ? 14.5 : 18.0,
                fontWeight: FontWeight.w600,
                letterSpacing: -0.15,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
          if (trailing != null) ...[
            const SizedBox(width: 8),
            trailing!,
          ] else if (actionLabel != null && onAction != null) ...[
            const SizedBox(width: 8),
            AurexSectionActionPill(
              label: actionLabel!,
              onTap: onAction!,
              showChevron: actionChevron,
              accent: acc,
            ),
          ],
        ],
      ),
    );
  }
}

/// Exact iOS 27 Switch Row (`.rw` + `.sw`, 39/42dp height, 26dp colored gradient icon tile).
class GlassSwitchRow extends StatelessWidget {
  final String title;
  final String? subtitle;
  final AppleIconData? icon;
  final Widget? leading;
  final Color? iconColor;
  final bool value;
  final ValueChanged<bool> onChanged;

  const GlassSwitchRow({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.leading,
    this.iconColor,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    return GlowPress(
      radius: 0,
      scaleOnPress: false,
      haptic: false,
      onTap: () {
        AurexHaptics.toggle(!value);
        onChanged(!value);
      },
      child: ConstrainedBox(
        constraints: BoxConstraints(minHeight: scope.rowHeight),
        child: Padding(
          padding: EdgeInsets.symmetric(horizontal: 16, vertical: subtitle != null ? 11.5 : 10.5),
          child: Row(
            children: [
              if (leading != null) ...[
                leading!,
                const SizedBox(width: 12),
              ] else if (icon != null) ...[
                SettingsSquircle(icon: icon!, color: iconColor ?? scope.accent, size: 34),
                const SizedBox(width: 12),
              ],
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      title,
                      style: TextStyle(
                        color: p.textPrimary,
                        fontSize: 15.4,
                        fontWeight: FontWeight.w500,
                        letterSpacing: -0.2,
                        height: 1.18,
                      ),
                    ),
                    if (subtitle != null && subtitle!.isNotEmpty) ...[
                      const SizedBox(height: 2),
                      Text(
                        subtitle!,
                        style: TextStyle(
                          color: p.textSecondary.withValues(alpha: p.dark ? 0.74 : 0.80),
                          fontSize: 12.2,
                          height: 1.2,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              const SizedBox(width: 10),
              GlassToggle(value: value, onChanged: onChanged),
            ],
          ),
        ),
      ),
    );
  }
}

class GlassDivider extends StatelessWidget {
  final double indent;
  final double endIndent;
  const GlassDivider({super.key, this.indent = 0, this.endIndent = 0});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.only(left: indent, right: endIndent),
      child: Divider(height: 0.55, thickness: 0.55, color: AurexPalette.of(context).separator),
    );
  }
}

class SheetHandle extends StatelessWidget {
  const SheetHandle({super.key});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Container(
        width: 36,
        height: 5,
        margin: const EdgeInsets.only(bottom: 8),
        decoration: BoxDecoration(
          color: p.track,
          borderRadius: BorderRadius.circular(3),
        ),
      ),
    );
  }
}

/// Centered Apple iOS 27 Liquid Glass Confirm Dialog backed by `lgw.GlassDialog`.
Future<bool> showGlassConfirmDialog(
  BuildContext context, {
  required String title,
  required String message,
  String confirmLabel = 'Confirm',
  String cancelLabel = 'Cancel',
  bool destructive = false,
  Color? accent,
}) async {
  DaybreakBackdrop.pushModalPause();
  AurexHaptics.windowOpen();
  try {
    final res = await lgw.GlassDialog.show<bool>(
      context: context,
      title: title,
      message: message,
      barrierDismissible: true,
      quality: AurexGlassEngine.qualityFor(context, premium: true),
      settings: AurexGlassEngine.settingsFor(context, isWindow: true),
      actions: [
        lgw.GlassDialogAction(
          label: cancelLabel,
          onPressed: () {
            AurexHaptics.back();
            Navigator.of(context, rootNavigator: true).pop(false);
          },
        ),
        lgw.GlassDialogAction(
          label: confirmLabel,
          isPrimary: !destructive,
          isDestructive: destructive,
          tintColor: destructive ? null : accent,
          onPressed: () {
            if (destructive) {
              AurexHaptics.destructive();
            } else {
              AurexHaptics.success();
            }
            Navigator.of(context, rootNavigator: true).pop(true);
          },
        ),
      ],
    );
    return res == true;
  } finally {
    DaybreakBackdrop.popModalPause();
  }
}

class SelectDot extends StatelessWidget {
  final bool selected;
  final Color accent;
  final double size;

  const SelectDot({
    super.key,
    required this.selected,
    required this.accent,
    this.size = 22,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return AnimatedContainer(
      duration: const Duration(milliseconds: 150),
      curve: AurexMotion.easeApple,
      width: size,
      height: size,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: selected ? accent : Colors.transparent,
        border: Border.all(
          color: selected ? accent : p.textTertiary.withAlpha(155),
          width: selected ? 1.8 : 1.6,
        ),
      ),
      alignment: Alignment.center,
      child: selected ? AppleIcon(AppleIcons.check, size: size * 0.58, color: Colors.white) : null,
    );
  }
}

class UnifiedSelectionHeader extends StatelessWidget {
  final int count;
  final int total;
  final bool allSelected;
  final VoidCallback onCancel;
  final VoidCallback onToggleSelectAll;
  final Color accent;
  final String Function(String)? t;
  final EdgeInsetsGeometry padding;
  final double rowHeight;

  const UnifiedSelectionHeader({
    super.key,
    required this.count,
    required this.total,
    required this.allSelected,
    required this.onCancel,
    required this.onToggleSelectAll,
    required this.accent,
    this.t,
    this.padding = kAurexHeaderRowPadding,
    this.rowHeight = kAurexHeaderRowHeight,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final pillBg = allSelected ? accent : accent.withAlpha(p.dark ? 41 : 28);
    final pillFg = allSelected ? Colors.white : accent;

    return Padding(
      padding: padding,
      child: SizedBox(
        height: rowHeight,
        child: Row(
          children: [
            GlassCircleButton(
              icon: AppleIcons.close,
              semanticLabel: 'Cancel selection',
              onTap: onCancel,
              size: 40,
              iconSize: 18,
              useBlur: false,
            ),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisAlignment: MainAxisAlignment.center,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    '$count selected',
                    style: TextStyle(
                      color: p.textPrimary,
                      fontSize: 20,
                      fontWeight: FontWeight.w700,
                      letterSpacing: -0.4,
                      height: 1.08,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  if (total > 0) ...[
                    const SizedBox(height: 1),
                    Text(
                      'of $total',
                      style: TextStyle(color: p.textSecondary, fontSize: 12, height: 1.15),
                      maxLines: 1,
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(width: 8),
            GlowPress(
              onTap: onToggleSelectAll,
              radius: 99,
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6.5),
                decoration: BoxDecoration(
                  color: pillBg,
                  borderRadius: BorderRadius.circular(99),
                  border: Border.all(color: accent.withAlpha(allSelected ? 115 : 66), width: 0.7),
                ),
                child: Text(
                  allSelected ? (t?.call('Deselect all') ?? 'Deselect all') : (t?.call('Select all') ?? 'Select all'),
                  style: TextStyle(color: pillFg, fontSize: 12, fontWeight: FontWeight.w600),
                  maxLines: 1,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class UnifiedSelectionActionBar extends StatelessWidget {
  final List<Widget> children;
  const UnifiedSelectionActionBar({super.key, required this.children});

  @override
  Widget build(BuildContext context) {
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 520),
      child: GlassSurface(
        radius: 99,
        variant: GlassVariant.liquid,
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
        child: Row(mainAxisAlignment: MainAxisAlignment.spaceEvenly, children: children),
      ),
    );
  }
}

class UnifiedSelectionAction extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final Color tint;
  final bool enabled;
  final VoidCallback onTap;

  const UnifiedSelectionAction({
    super.key,
    required this.icon,
    required this.label,
    required this.tint,
    this.enabled = true,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Expanded(
      child: GlowPress(
        onTap: enabled ? onTap : null,
        enabled: enabled,
        radius: 99,
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 5),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              AppleIcon(icon, size: 18, color: tint),
              const SizedBox(height: 2),
              Text(label, style: TextStyle(color: tint, fontSize: 12, fontWeight: FontWeight.w600), maxLines: 1, overflow: TextOverflow.ellipsis),
            ],
          ),
        ),
      ),
    );
  }
}

class AurexEmptyState extends StatelessWidget {
  final AppleIconData icon;
  final String title;
  final String subtitle;

  const AurexEmptyState({
    super.key,
    required this.icon,
    required this.title,
    required this.subtitle,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 32),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            GlassSurface(
              radius: 28,
              variant: GlassVariant.grouped,
              useBlur: false,
              child: SizedBox(
                width: 56,
                height: 56,
                child: Center(child: AppleIcon(icon, size: 25, color: p.textSecondary)),
              ),
            ),
            const SizedBox(height: 14),
            Text(title, style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.w700), textAlign: TextAlign.center),
            const SizedBox(height: 4),
            Text(subtitle, style: TextStyle(color: p.textSecondary, fontSize: 13), textAlign: TextAlign.center),
          ],
        ),
      ),
    );
  }
}

/// Disposes dialog-owned [ChangeNotifier]s (such as [TextEditingController])
/// after the modal route's exit animation finishes, preventing rebuilds during
/// keyboard dismissal from reading an already-disposed controller.
void disposeAfterRouteExit(List<ChangeNotifier> notifiers) {
  Future<void>.delayed(const Duration(milliseconds: 450), () {
    for (final n in notifiers) {
      n.dispose();
    }
  });
}

Future<String?> showGlassInputDialog(
  BuildContext context, {
  required String title,
  String subtitle = '',
  String hint = '',
  String initialValue = '',
  String confirmLabel = 'Save',
  String cancelLabel = 'Cancel',
  bool obscureText = false,
  Color? accent,
}) async {
  return showAurexDialog<String>(
    context: context,
    builder: (_) => _GlassInputDialog(
      title: title,
      subtitle: subtitle,
      hint: hint,
      initialValue: initialValue,
      confirmLabel: confirmLabel,
      cancelLabel: cancelLabel,
      obscureText: obscureText,
      accent: accent,
    ),
  );
}

class _GlassInputDialog extends StatefulWidget {
  final String title;
  final String subtitle;
  final String hint;
  final String initialValue;
  final String confirmLabel;
  final String cancelLabel;
  final bool obscureText;
  final Color? accent;

  const _GlassInputDialog({
    required this.title,
    required this.subtitle,
    required this.hint,
    required this.initialValue,
    required this.confirmLabel,
    required this.cancelLabel,
    required this.obscureText,
    required this.accent,
  });

  @override
  State<_GlassInputDialog> createState() => _GlassInputDialogState();
}

class _GlassInputDialogState extends State<_GlassInputDialog> {
  late final TextEditingController _tc = TextEditingController(text: widget.initialValue);

  @override
  void dispose() {
    _tc.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Center(
      child: Material(
        type: MaterialType.transparency,
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 336),
            child: GlassSurface(
              radius: kHeroRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.all(18),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(widget.title, style: TextStyle(color: p.textPrimary, fontSize: 18.5, fontWeight: FontWeight.w700, letterSpacing: -0.2)),
                  if (widget.subtitle.isNotEmpty) ...[
                    const SizedBox(height: 6),
                    Text(widget.subtitle, style: TextStyle(color: p.textSecondary, fontSize: 12.5, height: 1.38)),
                  ],
                  const SizedBox(height: 12),
                  GlassSurface(
                    radius: 14,
                    variant: GlassVariant.nested,
                    useBlur: false,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                    child: TextField(
                      controller: _tc,
                      autofocus: true,
                      obscureText: widget.obscureText,
                      style: TextStyle(color: p.textPrimary, fontSize: 15.5),
                      decoration: InputDecoration(hintText: widget.hint, hintStyle: TextStyle(color: p.textTertiary), border: InputBorder.none),
                      onSubmitted: (v) { AurexHaptics.success(); Navigator.pop(context, v.trim()); },
                    ),
                  ),
                  const SizedBox(height: 16),
                  Row(
                    mainAxisAlignment: MainAxisAlignment.end,
                    children: [
                      GlassPillButton(text: widget.cancelLabel, onTap: () => Navigator.pop(context)),
                      const SizedBox(width: 8),
                      GlassPillButton(
                        text: widget.confirmLabel,
                        accent: true,
                        accentColor: widget.accent,
                        onTap: () { AurexHaptics.success(); Navigator.pop(context, _tc.text.trim()); },
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

