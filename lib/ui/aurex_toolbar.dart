import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/perf_tools.dart';
import '../theme/apple_icons.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import '../theme/aurex_theme.dart';

/// Shared icon, concentric squircle geometry & responsive sizing spec so the live browser
/// toolbar and Toolbar Customizer render the exact same Safari-inspired Liquid Glass floating dock.
class AurexToolbarSpec {
  static const double shellRadiusSingle = 20.0;
  static const double shellRadiusTwoRow = 22.0;
  static const double shellPaddingSingle = 6.0;
  static const double shellPaddingTwoRow = 7.0;
  static const double innerRadius = 14.0;

  static double keyRadiusFor(double slotSize) =>
      (slotSize * 0.34).clamp(11.0, 14.0);

  static double addressHeightFor({double? screenWidth}) {
    final w = screenWidth ?? 390.0;
    if (w < 360.0) return 42.0;
    if (w >= 412.0) return 46.0;
    return 44.0;
  }

  static double slotSizeFor(int itemCount, int toolbarRows, {double? screenWidth}) {
    final w = screenWidth ?? 390.0;
    if (toolbarRows == 2) {
      if (w < 360.0) return 38.0;
      if (w >= 412.0) return 42.0;
      return 40.0;
    }
    final double base;
    if (itemCount <= 3) {
      base = 42.0;
    } else if (itemCount == 4) {
      base = 39.0;
    } else if (itemCount == 5) {
      base = 36.0;
    } else {
      base = 34.0;
    }
    if (w < 360.0) return (base - 2.0).clamp(32.0, 40.0);
    if (w >= 412.0) return (base + 2.0).clamp(36.0, 44.0);
    return base;
  }

  static double slotGapFor(int itemCount, {double? screenWidth}) {
    final w = screenWidth ?? 390.0;
    if (w < 360.0) return itemCount <= 3 ? 4.0 : 3.0;
    if (w >= 412.0) return itemCount <= 3 ? 6.0 : (itemCount <= 5 ? 5.0 : 4.0);
    return itemCount <= 3 ? 5.0 : (itemCount <= 5 ? 4.5 : 3.5);
  }

  /// Integer-snapped icon size so Material Rounded glyphs render dead-center with zero subpixel drift.
  static double iconSizeFor(double slotSize) =>
      (slotSize * 0.49).roundToDouble().clamp(16.0, 22.0);

  /// Effective floating dock height (1-row 54–58dp, 2-row 102–110dp) for WebView & overlay clearance.
  static double capsuleHeight(int toolbarRows, {double? screenWidth}) {
    final addrH = addressHeightFor(screenWidth: screenWidth);
    if (toolbarRows == 2) {
      final keyH = slotSizeFor(4, 2, screenWidth: screenWidth);
      return addrH + 8.0 + keyH + shellPaddingTwoRow * 2;
    }
    return addrH + shellPaddingSingle * 2;
  }

  /// Ergonomic bottom clearance for the floating bottom dock across screen sizes,
  /// orientations, and Android navigation modes (gesture pill vs 3-button nav).
  static double bottomMarginFor(BuildContext context) {
    final size = MediaQuery.sizeOf(context);
    final rawNavBottom = MediaQuery.viewPaddingOf(context).bottom;
    if (size.width > size.height) {
      return rawNavBottom + 8.0;
    }
    // Smoothly scale thumb lift by portrait screen height:
    // compact (<=680dp) -> 8dp, standard (~780dp) -> 13dp, tall/Pro (>=880dp) -> 17dp.
    final t = ((size.height - 680.0) / 200.0).clamp(0.0, 1.0);
    final thumbLift = 8.0 + 9.0 * t;

    if (rawNavBottom > 32.0) {
      // 3-button navigation bar: crisp, balanced gap above the system bar.
      return rawNavBottom + 10.0;
    }
    if (rawNavBottom > 0.0) {
      // Gesture navigation indicator (~16-24dp): float cleanly above the pill in natural thumb arc.
      return rawNavBottom + thumbLift;
    }
    // Zero system bottom inset: float comfortably off the bottom bezel.
    return (thumbLift + 4.0).clamp(12.0, 18.0);
  }

  /// Ergonomic horizontal side margin for the floating dock (centered max 560dp on tablets/landscape).
  static double horizontalMarginFor(BuildContext context) {
    final width = MediaQuery.sizeOf(context).width;
    if (width >= 600.0) {
      return ((width - 560.0) * 0.5).clamp(18.0, 260.0);
    }
    if (width >= 412.0) return 15.0;
    if (width >= 360.0) return 12.0;
    return 10.0;
  }

  static AppleIconData iconFor(String id) => switch (id) {
        'back' => AppleIcons.arrowBack,
        'forward' => AppleIcons.arrowForward,
        'home' => AppleIcons.home,
        'download' => AppleIcons.download,
        'bookmark' => AppleIcons.bookmark,
        'share' => AppleIcons.share,
        'newtab' => AppleIcons.add,
        'private' => AppleIcons.incognito,
        'history' => AppleIcons.history,
        'close_tab' => AppleIcons.close,
        'find' => AppleIcons.search,
        'darksite' => AppleIcons.darkMode,
        'desktop' => AppleIcons.desktopWindows,
        'reader' => AppleIcons.article,
        'tts' => AppleIcons.audiotrack,
        'split' => AppleIcons.fitScreen,
        'media_hub' => AppleIcons.movie,
        'screenshot' => AppleIcons.screenshot,
        'tabs' => AppleIcons.tabs,
        'menu' => AppleIcons.moreVert,
        _ => AppleIcons.moreVert,
      };
}

/// Floating Liquid Glass outer capsule matching Aurex Vault's `LiquidGlassBar`:
/// airy translucent gradient, concentric specular edge rim, and subtle top glass sheen.
class AurexToolbarShell extends StatelessWidget {
  final Widget child;
  final bool incognito;
  final bool useBlur;
  final bool twoRow;
  final EdgeInsetsGeometry? padding;

  const AurexToolbarShell({
    super.key,
    required this.child,
    this.incognito = false,
    this.useBlur = false,
    this.twoRow = false,
    this.padding,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final radius = twoRow ? AurexToolbarSpec.shellRadiusTwoRow : AurexToolbarSpec.shellRadiusSingle;
    final pad = padding ?? EdgeInsets.all(twoRow ? AurexToolbarSpec.shellPaddingTwoRow : AurexToolbarSpec.shellPaddingSingle);
    final canBlur = useBlur &&
        scope.blurSigma > 0.5 &&
        !AurexPerfTier.instance.low &&
        !AurexPerfTier.instance.reducedMotion;

    final Widget scopedChild = lgw.InheritedGlassSurfaceStyle(
      surfaceStyle: lgw.GlassSurfaceStyle.solid,
      child: AurexGlassScope(
        glassStrength: scope.glassStrength,
        compactUi: scope.compactUi,
        accent: scope.accent,
        suppressBackdropBlur: true,
        child: child,
      ),
    );

    Widget buildFallback(Widget cachedChild, {bool lightweight = false}) {
      final double g = scope.glassStrength.clamp(0.0, 1.0);
      final double dTop = (0.84 - 0.34 * g).clamp(0.48, 0.86);
      final double dBot = (0.90 - 0.32 * g).clamp(0.56, 0.92);
      final double lTop = (0.92 - 0.28 * g).clamp(0.62, 0.94);
      final double lBot = (0.88 - 0.30 * g).clamp(0.56, 0.90);
      final gradColors = lightweight
          ? (p.dark
              ? (incognito
                  ? [
                      const Color(0xFF362558).withValues(alpha: 0.44),
                      const Color(0xFF181128).withValues(alpha: 0.50),
                    ]
                  : [
                      const Color(0xFF20283E).withValues(alpha: 0.36),
                      const Color(0xFF141926).withValues(alpha: 0.44),
                    ])
              : (incognito
                  ? [
                      const Color(0xFFF7F1FE).withValues(alpha: 0.56),
                      const Color(0xFFEDE4FA).withValues(alpha: 0.48),
                    ]
                  : [
                      Colors.white.withValues(alpha: 0.52),
                      const Color(0xFFEEF3FF).withValues(alpha: 0.44),
                    ]))
          : (p.dark
              ? (incognito
                  ? [
                      const Color(0xFF362558).withValues(alpha: dTop),
                      const Color(0xFF181128).withValues(alpha: dBot),
                    ]
                  : [
                      const Color(0xFF283148).withValues(alpha: dTop),
                      const Color(0xFF141928).withValues(alpha: dBot),
                    ])
              : (incognito
                  ? [
                      const Color(0xFFF7F1FE).withValues(alpha: lTop),
                      const Color(0xFFEDE4FA).withValues(alpha: lBot),
                    ]
                  : [
                      Colors.white.withValues(alpha: lTop),
                      const Color(0xFFEEF3FF).withValues(alpha: lBot),
                    ]));
      return Container(
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(radius),
          boxShadow: lightweight
              ? null
              : [
                  BoxShadow(
                    color: Colors.black.withAlpha(p.dark ? 96 : 28),
                    blurRadius: p.dark ? 24 : 18,
                    spreadRadius: p.dark ? -3 : -2,
                    offset: const Offset(0, 7),
                  ),
                ],
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(radius),
          child: CustomPaint(
            foregroundPainter: _ToolbarGlassEdgePainter(
              dark: p.dark,
              radius: radius,
              incognito: incognito,
            ),
            child: Container(
              padding: pad,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(radius),
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: gradColors,
                ),
              ),
              child: cachedChild,
            ),
          ),
        ),
      );
    }

    if (!canBlur) {
      return RepaintBoundary(child: buildFallback(scopedChild));
    }

    final lgwSettings = AurexGlassEngine.chromeSettings(
      context,
      tint: incognito ? const Color(0xFF7B42F6) : null,
    );

    return RepaintBoundary(
      child: lgw.AdaptiveGlass(
        useOwnLayer: true,
        quality: AurexGlassEngine.qualityFor(context, premium: false),
        shape: lgw.LiquidRoundedSuperellipse(borderRadius: radius),
        settings: lgwSettings,
        child: Container(
          padding: pad,
          decoration: incognito
              ? BoxDecoration(
                  borderRadius: BorderRadius.circular(radius),
                  border: Border.all(
                    color: const Color(0xFFD9B2FF).withValues(alpha: p.dark ? 0.42 : 0.50),
                    width: 0.9,
                  ),
                )
              : null,
          child: scopedChild,
        ),
      ),
    );
  }
}

/// Concentric Liquid Glass capsule rim + soft top gloss sheen (Vault `LiquidGlassBar` parity).
class _ToolbarGlassEdgePainter extends CustomPainter {
  final bool dark;
  final double radius;
  final bool incognito;

  const _ToolbarGlassEdgePainter({
    required this.dark,
    required this.radius,
    required this.incognito,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 12 || size.height <= 8) return;
    final rect = Offset.zero & size;
    final effR = math.min(radius, size.height * 0.5);
    final rrect = RRect.fromRectAndRadius(rect, Radius.circular(effR));

    // Subtle upper-half liquid glass gloss
    canvas.save();
    canvas.clipRRect(rrect);
    final glossRect = Rect.fromLTWH(0, 0, size.width, size.height * 0.48);
    canvas.drawRect(
      glossRect,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            Colors.white.withValues(alpha: dark ? 0.14 : 0.34),
            Colors.transparent,
          ],
        ).createShader(glossRect),
    );
    canvas.restore();

    // Concentric hairline gradient border
    final strokeRect = rect.deflate(0.475);
    final strokeRR = RRect.fromRectAndRadius(
      strokeRect,
      Radius.circular(math.max(0.0, effR - 0.475)),
    );
    final topRim = incognito
        ? const Color(0xFFD9B2FF).withValues(alpha: dark ? 0.62 : 0.76)
        : Colors.white.withValues(alpha: dark ? 0.48 : 0.94);
    final midRim = incognito
        ? const Color(0xFFBF5AF2).withValues(alpha: dark ? 0.26 : 0.30)
        : (dark ? Colors.white.withValues(alpha: 0.16) : const Color(0xFF1E2952).withValues(alpha: 0.10));
    final botRim = incognito
        ? const Color(0xFFD6A8FF).withValues(alpha: dark ? 0.28 : 0.36)
        : (dark ? const Color(0xFF9BE8FF).withValues(alpha: 0.26) : const Color(0xFF1E2952).withValues(alpha: 0.14));

    canvas.drawRRect(
      strokeRR,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.95
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: const [0.0, 0.52, 1.0],
          colors: [topRim, midRim, botRim],
        ).createShader(rect),
    );
  }

  @override
  bool shouldRepaint(covariant _ToolbarGlassEdgePainter old) =>
      old.dark != dark || old.radius != radius || old.incognito != incognito;
}

/// Concentric Liquid Glass squircle key rim + soft top sheen for toolbar buttons.
class _GlassKeyEdgePainter extends CustomPainter {
  final bool dark;
  final double radius;
  final bool accent;

  const _GlassKeyEdgePainter({
    required this.dark,
    required this.radius,
    this.accent = false,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final effR = math.min(radius, size.shortestSide * 0.5);
    final rrect = RRect.fromRectAndRadius(rect, Radius.circular(effR));

    // Subtle upper-half glass sheen
    canvas.save();
    canvas.clipRRect(rrect);
    final glossRect = Rect.fromLTWH(0, 0, size.width, size.height * 0.50);
    canvas.drawRect(
      glossRect,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            Colors.white.withValues(alpha: accent ? (dark ? 0.24 : 0.34) : (dark ? 0.08 : 0.30)),
            Colors.transparent,
          ],
        ).createShader(glossRect),
    );
    canvas.restore();

    // Crisp concentric hairline border (lighter on regular keys to avoid double-bezel noise)
    final strokeRect = rect.deflate(0.42);
    final strokeRR = RRect.fromRectAndRadius(
      strokeRect,
      Radius.circular(math.max(0.0, effR - 0.42)),
    );
    canvas.drawRRect(
      strokeRR,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = accent ? 0.90 : 0.75
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: const [0.0, 0.55, 1.0],
          colors: accent
              ? [
                  Colors.white.withValues(alpha: dark ? 0.52 : 0.70),
                  Colors.white.withValues(alpha: 0.14),
                  Colors.white.withValues(alpha: 0.22),
                ]
              : (dark
                  ? [
                      Colors.white.withValues(alpha: 0.18),
                      Colors.white.withValues(alpha: 0.05),
                      Colors.white.withValues(alpha: 0.09),
                    ]
                  : [
                      Colors.white.withValues(alpha: 0.82),
                      const Color(0xFF0F172A).withValues(alpha: 0.05),
                      const Color(0xFF0F172A).withValues(alpha: 0.08),
                    ]),
        ).createShader(rect),
    );
  }

  @override
  bool shouldRepaint(covariant _GlassKeyEdgePainter old) =>
      old.dark != dark || old.radius != radius || old.accent != accent;
}

/// Recessed frosted Liquid Glass field decoration for the address/search bar inside [AurexToolbarShell].
BoxDecoration aurexInnerAddressDecoration(
  AurexPalette p, {
  bool incognito = false,
  bool focused = false,
  Color? accent,
}) {
  final gradColors = p.dark
      ? (incognito
          ? [
              Colors.white.withValues(alpha: focused ? 0.16 : 0.11),
              const Color(0xFF1E1433).withValues(alpha: focused ? 0.64 : 0.36),
            ]
          : [
              Colors.white.withValues(alpha: focused ? 0.16 : 0.12),
              const Color(0xFF1A2236).withValues(alpha: focused ? 0.62 : 0.34),
            ])
      : (incognito
          ? [
              Colors.white.withValues(alpha: focused ? 0.90 : 0.74),
              const Color(0xFFEBE2F8).withValues(alpha: focused ? 0.84 : 0.66),
            ]
          : [
              Colors.white.withValues(alpha: focused ? 0.92 : 0.76),
              const Color(0xFFE9EFFA).withValues(alpha: focused ? 0.84 : 0.66),
            ]);
  final borderColor = focused && accent != null
      ? accent.withValues(alpha: p.dark ? 0.84 : 0.74)
      : (p.dark ? Colors.white.withValues(alpha: 0.22) : const Color(0xFF0F172A).withValues(alpha: 0.08));
  return BoxDecoration(
    gradient: LinearGradient(
      begin: Alignment.topCenter,
      end: Alignment.bottomCenter,
      colors: gradColors,
    ),
    borderRadius: BorderRadius.circular(AurexToolbarSpec.innerRadius),
    border: Border.all(color: borderColor, width: focused ? 1.2 : 0.8),
    boxShadow: focused && accent != null
        ? [
            BoxShadow(
              color: accent.withValues(alpha: p.dark ? 0.24 : 0.16),
              blurRadius: 10,
              spreadRadius: -2,
            ),
          ]
        : null,
  );
}

/// Concentric Liquid Glass squircle toolbar key.
/// When [solidAccent] is non-null (used for the `•••` menu button), renders a 3-stop
/// glossy accent squircle key with upper specular sheen, concentric rim, and soft glow.
class AurexToolbarCircleButton extends StatelessWidget {
  final AppleIconData icon;
  final String semanticLabel;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final double size;
  final double iconSize;
  final Color? tint;
  final Color? solidAccent;
  final String? badge;
  final bool enabled;

  const AurexToolbarCircleButton({
    super.key,
    required this.icon,
    required this.semanticLabel,
    required this.onTap,
    this.onLongPress,
    this.size = 40,
    this.iconSize = 18,
    this.tint,
    this.solidAccent,
    this.badge,
    this.enabled = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = AurexGlassScope.of(context).accent;
    final isSolid = solidAccent != null;
    final fg = isSolid ? Colors.white : (tint ?? p.textPrimary);
    final snappedIcon = iconSize.roundToDouble();
    final keyR = AurexToolbarSpec.keyRadiusFor(size);

    final BoxDecoration keyDeco;
    if (isSolid) {
      final lit = Color.lerp(solidAccent!, Colors.white, p.dark ? 0.26 : 0.30)!;
      final deep = Color.lerp(solidAccent!, Colors.black, p.dark ? 0.14 : 0.08)!;
      keyDeco = BoxDecoration(
        borderRadius: BorderRadius.circular(keyR),
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: const [0.0, 0.55, 1.0],
          colors: [lit, solidAccent!, deep],
        ),
        boxShadow: [
          BoxShadow(
            color: solidAccent!.withValues(alpha: p.dark ? 0.40 : 0.28),
            blurRadius: 12,
            spreadRadius: -2,
            offset: const Offset(0, 3),
          ),
        ],
      );
    } else {
      keyDeco = BoxDecoration(
        borderRadius: BorderRadius.circular(keyR),
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: p.dark
              ? [
                  Colors.white.withValues(alpha: 0.17),
                  Colors.white.withValues(alpha: 0.07),
                ]
              : [
                  Colors.white.withValues(alpha: 0.74),
                  const Color(0xFFE7EEF9).withValues(alpha: 0.52),
                ],
        ),
      );
    }

    return Semantics(
      button: true,
      enabled: enabled,
      label: semanticLabel,
      child: GlowPress(
        onTap: enabled ? onTap : null,
        onLongPress: enabled ? onLongPress : null,
        enabled: enabled,
        radius: keyR,
        swell: isSolid,
        child: SizedBox(
          width: size,
          height: size,
          child: Stack(
            alignment: Alignment.center,
            clipBehavior: Clip.none,
            children: [
              CustomPaint(
                foregroundPainter: _GlassKeyEdgePainter(dark: p.dark, radius: keyR, accent: isSolid),
                child: Container(
                  width: size,
                  height: size,
                  decoration: keyDeco,
                  alignment: Alignment.center,
                  child: AppleIcon(icon, size: snappedIcon, color: fg),
                ),
              ),
              if (badge != null && badge!.isNotEmpty)
                Positioned(
                  top: -2,
                  right: -2,
                  child: Container(
                    constraints: const BoxConstraints(minWidth: 16, minHeight: 16),
                    padding: const EdgeInsets.symmetric(horizontal: 4),
                    decoration: BoxDecoration(
                      color: acc,
                      borderRadius: BorderRadius.circular(8),
                      border: Border.all(
                        color: p.dark ? const Color(0xFF0E1015) : Colors.white,
                        width: 1.2,
                      ),
                    ),
                    alignment: Alignment.center,
                    child: Text(
                      badge!,
                      style: const TextStyle(
                        color: Colors.white,
                        fontSize: 9.5,
                        fontWeight: FontWeight.w800,
                        height: 1.0,
                      ),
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

/// Liquid Glass Tab Counter squircle key inside the floating dock:
/// airy translucent key + crisp rounded rectangle with live tab count dead-center.
class AurexTabCounterButton extends StatefulWidget {
  final int count;
  final double size;
  final bool useBlur;
  final bool enabled;
  final Color? tint;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final VoidCallback? onSwipeUp;

  const AurexTabCounterButton({
    super.key,
    required this.count,
    required this.onTap,
    this.onLongPress,
    this.onSwipeUp,
    this.size = 40,
    this.useBlur = false,
    this.enabled = true,
    this.tint,
  });

  @override
  State<AurexTabCounterButton> createState() => _AurexTabCounterButtonState();
}

class _AurexTabCounterButtonState extends State<AurexTabCounterButton> {
  double _dragY = 0.0;

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final fg = widget.tint ?? p.textPrimary;
    final count = widget.count;
    final size = widget.size;
    final keyR = AurexToolbarSpec.keyRadiusFor(size);
    final label = count > 99 ? '99+' : '$count';
    final boxW = (size * 0.48).roundToDouble().clamp(16.0, 21.0);
    final boxH = (size * 0.44).roundToDouble().clamp(15.0, 19.0);
    final fontSize = count > 99
        ? (size * 0.19).clamp(7.5, 9.0)
        : (count > 9 ? (size * 0.24).clamp(9.5, 11.0) : (size * 0.27).clamp(10.5, 12.5));

    Widget btn = GlowPress(
      onTap: widget.enabled ? widget.onTap : null,
      onLongPress: widget.enabled ? widget.onLongPress : null,
      enabled: widget.enabled,
      radius: keyR,
      child: CustomPaint(
        foregroundPainter: _GlassKeyEdgePainter(dark: p.dark, radius: keyR),
        child: Container(
          width: size,
          height: size,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(keyR),
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: p.dark
                  ? [
                      Colors.white.withValues(alpha: 0.09),
                      Colors.white.withValues(alpha: 0.04),
                    ]
                  : [
                      Colors.white.withValues(alpha: 0.68),
                      const Color(0xFFE7EEF9).withValues(alpha: 0.46),
                    ],
            ),
          ),
          alignment: Alignment.center,
          child: Container(
            width: boxW,
            height: boxH,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(5.2),
              border: Border.all(color: fg, width: 1.8),
            ),
            alignment: Alignment.center,
            child: Text(
              label,
              style: TextStyle(
                color: fg,
                fontSize: fontSize,
                fontWeight: FontWeight.w800,
                height: 1.0,
                letterSpacing: count > 99 ? -0.4 : -0.1,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ),
        ),
      ),
    );

    if (widget.enabled && widget.onSwipeUp != null) {
      btn = GestureDetector(
        behavior: HitTestBehavior.translucent,
        onVerticalDragStart: (_) => _dragY = 0.0,
        onVerticalDragUpdate: (d) => _dragY += d.delta.dy,
        onVerticalDragCancel: () => _dragY = 0.0,
        onVerticalDragEnd: (d) {
          final vy = d.velocity.pixelsPerSecond.dy;
          final triggered = _dragY < -24.0 || vy < -240.0;
          _dragY = 0.0;
          if (triggered) widget.onSwipeUp?.call();
        },
        child: btn,
      );
    }

    return Semantics(
      button: true,
      label: 'Tabs, $count open',
      child: btn,
    );
  }
}

/// Interactive live toolbar used inside Toolbar Customization settings.
/// Renders the exact floating capsule toolbar and treats icons as physical objects:
/// dragging an icon over another slot smoothly shifts neighboring icons left/right
/// out of the way with spring physics and crisp haptic ticks, and pulling an icon
/// vertically outside the toolbar arms "Release to remove".
class AurexInteractiveToolbar extends StatefulWidget {
  final BrowserController ctrl;
  final Color accent;
  final ValueChanged<String?>? onToolbarDragChanged;

  const AurexInteractiveToolbar({
    super.key,
    required this.ctrl,
    required this.accent,
    this.onToolbarDragChanged,
  });

  @override
  State<AurexInteractiveToolbar> createState() => _AurexInteractiveToolbarState();
}

class _AurexInteractiveToolbarState extends State<AurexInteractiveToolbar> {
  final GlobalKey _shellKey = GlobalKey();
  final Map<String, GlobalKey> _slotKeys = {};
  final GlobalKey _pillKey = GlobalKey();

  String? _draggingId;
  int _dragStartIndex = -1;
  bool _dragFromInside = false;
  int? _hoverIndex;
  bool? _hoverLeftSide;
  bool _removeArmed = false;

  GlobalKey _keyForSlot(String id) => _slotKeys.putIfAbsent(id, () => GlobalKey());

  void _clearDragState() {
    if (_draggingId != null || _hoverIndex != null || _removeArmed) {
      setState(() {
        _draggingId = null;
        _dragStartIndex = -1;
        _dragFromInside = false;
        _hoverIndex = null;
        _hoverLeftSide = null;
        _removeArmed = false;
      });
    }
  }

  /// Visual-only button matching the real browser toolbar 1:1.
  Widget _buildVisualButton(String id, double slotSize, AurexPalette p, {bool highlight = false}) {
    final ctrl = widget.ctrl;
    final tabCount = ctrl.tabs.where((t) => !t.incognito).length;
    final isMenu = id == 'menu';
    return IgnorePointer(
      child: id == 'tabs'
          ? AurexTabCounterButton(
              count: tabCount > 0 ? tabCount : 1,
              size: slotSize,
              tint: highlight ? widget.accent : null,
              onTap: () {},
            )
          : AurexToolbarCircleButton(
              icon: AurexToolbarSpec.iconFor(id),
              semanticLabel: id,
              size: slotSize,
              iconSize: AurexToolbarSpec.iconSizeFor(slotSize),
              tint: highlight && !isMenu ? widget.accent : null,
              solidAccent: isMenu ? widget.accent : null,
              onTap: () {},
            ),
    );
  }

  /// Computes the target slot index and left/right side of the address pill from
  /// the global drag pointer position, and fires a haptic tick whenever the target changes.
  void _updateHoverFromGlobal(Offset globalCenter, String draggedId) {
    final shellBox = _shellKey.currentContext?.findRenderObject() as RenderBox?;
    if (shellBox == null || !shellBox.hasSize) return;
    final local = shellBox.globalToLocal(globalCenter);
    final ctrl = widget.ctrl;
    final items = ctrl.toolbarItems.contains('menu') ? ctrl.toolbarItems : [...ctrl.toolbarItems, 'menu'];
    final existingIdx = items.indexOf(draggedId);
    final isFromInside = existingIdx >= 0;

    // Pulling an existing non-menu icon downward below the toolbar arms removal.
    final outBelow = local.dy > shellBox.size.height + 24.0;
    if (isFromInside && draggedId != 'menu' && outBelow) {
      if (!_removeArmed) {
        AurexHaptics.threshold();
        setState(() {
          _removeArmed = true;
          _hoverIndex = null;
          _hoverLeftSide = null;
        });
      }
      return;
    }

    if (_removeArmed) {
      setState(() => _removeArmed = false);
    }

    // Measure current slot center X positions in shell local coordinates
    final slotCenters = <double>[];
    for (final id in items) {
      final box = _slotKeys[id]?.currentContext?.findRenderObject() as RenderBox?;
      if (box != null && box.hasSize) {
        final topLeft = shellBox.globalToLocal(box.localToGlobal(Offset.zero));
        slotCenters.add(topLeft.dx + box.size.width * 0.5);
      } else {
        slotCenters.add(-1.0);
      }
    }

    int targetIdx = items.length;
    bool? targetLeftSide;

    if (ctrl.toolbarRows == 2) {
      // 2-row mode: simple horizontal ordering across all slots
      targetIdx = isFromInside ? existingIdx : items.length;
      if (isFromInside) {
        int best = existingIdx;
        double bestDist = double.infinity;
        for (var i = 0; i < slotCenters.length; i++) {
          if (slotCenters[i] < 0) continue;
          final d = (local.dx - slotCenters[i]).abs();
          if (d < bestDist) {
            bestDist = d;
            best = i;
          }
        }
        targetIdx = best;
      } else {
        int ins = items.length;
        for (var i = 0; i < slotCenters.length; i++) {
          if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
            ins = i;
            break;
          }
        }
        targetIdx = ins;
      }
    } else {
      // 1-row mode: determine whether pointer is on the left side or right side of the address pill
      final pillBox = _pillKey.currentContext?.findRenderObject() as RenderBox?;
      double pillMidX = shellBox.size.width * 0.45;
      if (pillBox != null && pillBox.hasSize) {
        final pillTopLeft = shellBox.globalToLocal(pillBox.localToGlobal(Offset.zero));
        pillMidX = pillTopLeft.dx + pillBox.size.width * 0.5;
      }
      final isLeft = local.dx < pillMidX;
      targetLeftSide = isLeft;
      final leftCount = ctrl.toolbarLeft.clamp(0, items.length);

      if (isLeft) {
        if (isFromInside) {
          // Find closest slot in left group or end of left group
          int best = leftCount;
          if (leftCount == 0) {
            best = 0;
          } else {
            best = leftCount - 1;
            for (var i = 0; i < leftCount; i++) {
              if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
                best = i;
                break;
              }
            }
          }
          // If dragging from right side into left side, insert at `best` (or leftCount if past last left icon)
          if (existingIdx >= leftCount) {
            int ins = leftCount;
            for (var i = 0; i < leftCount; i++) {
              if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
                ins = i;
                break;
              }
            }
            targetIdx = ins;
          } else {
            targetIdx = best.clamp(0, math.max(0, leftCount - 1));
          }
        } else {
          int ins = leftCount;
          for (var i = 0; i < leftCount; i++) {
            if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
              ins = i;
              break;
            }
          }
          targetIdx = ins;
        }
      } else {
        // Right side of the address pill
        if (isFromInside) {
          if (existingIdx < leftCount) {
            // Dragging from left side to right side
            int ins = items.length - 1;
            for (var i = leftCount; i < items.length; i++) {
              if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
                ins = i - 1;
                break;
              }
            }
            targetIdx = ins.clamp(0, items.length - 1);
          } else {
            int best = items.length - 1;
            for (var i = leftCount; i < items.length; i++) {
              if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
                best = i;
                break;
              }
            }
            targetIdx = best.clamp(leftCount, items.length - 1);
          }
        } else {
          int ins = items.length;
          for (var i = leftCount; i < items.length; i++) {
            if (slotCenters[i] >= 0 && local.dx < slotCenters[i]) {
              ins = i;
              break;
            }
          }
          targetIdx = ins;
        }
      }
    }

    if (targetIdx != _hoverIndex || targetLeftSide != _hoverLeftSide || _draggingId != draggedId) {
      if (_hoverIndex != null && (targetIdx != _hoverIndex || targetLeftSide != _hoverLeftSide)) {
        AurexHaptics.tick();
      }
      setState(() {
        _draggingId = draggedId;
        _dragStartIndex = existingIdx;
        _dragFromInside = isFromInside;
        _hoverIndex = targetIdx;
        _hoverLeftSide = targetLeftSide;
      });
    }
  }

  void _commitDrop(String dragged, {Offset? dropOffset}) {
    final ctrl = widget.ctrl;
    final items = ctrl.toolbarItems.contains('menu') ? ctrl.toolbarItems : [...ctrl.toolbarItems, 'menu'];
    final existingIdx = items.indexOf(dragged);

    if (dropOffset != null && (_hoverIndex == null || _removeArmed)) {
      _updateHoverFromGlobal(dropOffset, dragged);
    }

    if (_removeArmed && existingIdx >= 0 && dragged != 'menu') {
      AurexHaptics.destructive();
      ctrl.removeToolbarControl(dragged);
      _clearDragState();
      return;
    }

    final targetIdx = _hoverIndex ?? (existingIdx >= 0 ? existingIdx : items.length);

    var nextLeft = ctrl.toolbarLeft.clamp(0, items.length);
    if (ctrl.toolbarRows == 1 && _hoverLeftSide != null) {
      final isLeft = _hoverLeftSide!;
      if (existingIdx >= 0) {
        final wasLeft = existingIdx < nextLeft;
        if (wasLeft && !isLeft) {
          nextLeft = (nextLeft - 1).clamp(0, items.length);
        } else if (!wasLeft && isLeft) {
          nextLeft = (nextLeft + 1).clamp(0, items.length);
        }
      } else if (isLeft) {
        nextLeft = (nextLeft + 1).clamp(0, kToolbarMaxItems);
      }
    }

    AurexHaptics.pageSnap();
    ctrl.placeToolbarControlAt(
      dragged,
      targetIdx,
      nextLeftCount: ctrl.toolbarRows == 1 ? nextLeft : null,
      isGap: existingIdx < 0,
    );
    _clearDragState();
  }

  /// Computes the smooth physical horizontal offset (in logical px) for the icon at [itemIndex]
  /// so existing icons physically slide left or right out of the way when another icon hovers over them.
  double _physicalShiftFor(int itemIndex, double slotSize, double slotGap, bool isLeftGroup) {
    final hover = _hoverIndex;
    if (hover == null || _removeArmed) return 0.0;
    final step = slotSize + slotGap;

    if (_dragFromInside && _dragStartIndex >= 0) {
      if (itemIndex == _dragStartIndex) return 0.0;
      if (_dragStartIndex < hover) {
        // Dragging right: icons between start+1 .. hover shift LEFT
        if (itemIndex > _dragStartIndex && itemIndex <= hover) {
          return -step;
        }
      } else if (_dragStartIndex > hover) {
        // Dragging left: icons between hover .. start-1 shift RIGHT
        if (itemIndex >= hover && itemIndex < _dragStartIndex) {
          return step;
        }
      }
      return 0.0;
    }

    // Dragging a NEW icon from the Available Icons tray: part icons left & right around the insertion point
    if (widget.ctrl.toolbarRows == 1 && _hoverLeftSide != null && _hoverLeftSide != isLeftGroup) {
      return 0.0;
    }
    final partDist = slotSize * 0.36;
    if (itemIndex >= hover) return partDist;
    return -partDist * 0.55;
  }

  Widget _buildPhysicalSlot({
    required String id,
    required int itemIndex,
    required bool isLeftSide,
    required double slotSize,
    required double slotGap,
    required AurexPalette p,
  }) {
    final shiftX = _physicalShiftFor(itemIndex, slotSize, slotGap, isLeftSide);
    final reduce = MediaQuery.disableAnimationsOf(context);
    final keyR = AurexToolbarSpec.keyRadiusFor(slotSize);
    final buttonCore = _buildVisualButton(id, slotSize, p);

    final draggable = Draggable<String>(
      data: id,
      maxSimultaneousDrags: 1,
      dragAnchorStrategy: pointerDragAnchorStrategy,
      onDragStarted: () {
        AurexHaptics.dragStart();
        setState(() {
          _draggingId = id;
          _dragStartIndex = itemIndex;
          _dragFromInside = true;
          _hoverIndex = itemIndex;
          _hoverLeftSide = isLeftSide;
          _removeArmed = false;
        });
        widget.onToolbarDragChanged?.call(id);
      },
      onDragUpdate: (d) => _updateHoverFromGlobal(d.globalPosition, id),
      onDragEnd: (details) {
        widget.onToolbarDragChanged?.call(null);
        if (!details.wasAccepted && _removeArmed && id != 'menu') {
          _commitDrop(id);
        } else {
          _clearDragState();
        }
      },
      feedback: Material(
        color: Colors.transparent,
        child: Transform.translate(
          offset: Offset(-slotSize * 0.55, -slotSize * 0.78),
          child: Transform.scale(
            scale: 1.16,
            child: Container(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(keyR),
                boxShadow: [
                  BoxShadow(
                    color: (_removeArmed ? p.bad : widget.accent).withAlpha(140),
                    blurRadius: 16,
                    spreadRadius: 1,
                    offset: const Offset(0, 6),
                  ),
                ],
              ),
              child: _buildVisualButton(id, slotSize, p, highlight: true),
            ),
          ),
        ),
      ),
      childWhenDragging: AnimatedOpacity(
        duration: const Duration(milliseconds: 120),
        opacity: 0.16,
        child: buttonCore,
      ),
      child: buttonCore,
    );

    return KeyedSubtree(
      key: _keyForSlot(id),
      child: TweenAnimationBuilder<double>(
        tween: Tween<double>(end: shiftX),
        duration: reduce ? Duration.zero : const Duration(milliseconds: 220),
        curve: AurexMotion.easeSpring,
        builder: (_, dx, child) => Transform.translate(
          offset: Offset(dx, 0),
          child: child,
        ),
        child: draggable,
      ),
    );
  }

  Widget _buildLiveAddressPill(AurexPalette p, double addrHeight) {
    final ctrl = widget.ctrl;
    final showDropHint = _draggingId != null && !_removeArmed && _hoverIndex != null && !_dragFromInside;
    return Container(
      key: _pillKey,
      height: addrHeight,
      padding: const EdgeInsets.symmetric(horizontal: 12),
      decoration: aurexInnerAddressDecoration(
        p,
        focused: showDropHint,
        accent: widget.accent,
      ),
      child: Row(
        children: [
          AppleIcon(AppleIcons.search, size: 16, color: p.textSecondary),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              ctrl.t('Search or enter website'),
              style: TextStyle(
                color: p.textSecondary,
                fontSize: 14,
                fontWeight: FontWeight.w500,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
        ],
      ),
    );
  }



  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final ctrl = widget.ctrl;
    final screenW = MediaQuery.sizeOf(context).width;
    final items = ctrl.toolbarItems.contains('menu') ? ctrl.toolbarItems : [...ctrl.toolbarItems, 'menu'];
    final itemCount = items.length;
    final slotSize = AurexToolbarSpec.slotSizeFor(itemCount, ctrl.toolbarRows, screenWidth: screenW);
    final slotGap = AurexToolbarSpec.slotGapFor(itemCount, screenWidth: screenW);
    final addrH = AurexToolbarSpec.addressHeightFor(screenWidth: screenW);
    final leftCount = ctrl.toolbarLeft.clamp(0, itemCount);
    final leftIds = items.take(leftCount).toList();
    final rightIds = items.skip(leftCount).toList();

    final Widget innerBar;
    if (ctrl.toolbarRows == 2) {
      innerBar = Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          _buildLiveAddressPill(p, addrH),
          const SizedBox(height: 8),
          Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              for (var i = 0; i < items.length; i++) ...[
                if (i > 0) const SizedBox(width: 8),
                _buildPhysicalSlot(
                  id: items[i],
                  itemIndex: i,
                  isLeftSide: false,
                  slotSize: slotSize,
                  slotGap: 8.0,
                  p: p,
                ),
              ],
            ],
          ),
        ],
      );
    } else {
      innerBar = Row(
        children: [
          for (var i = 0; i < leftIds.length; i++)
            Padding(
              padding: EdgeInsets.only(right: slotGap),
              child: _buildPhysicalSlot(
                id: leftIds[i],
                itemIndex: i,
                isLeftSide: true,
                slotSize: slotSize,
                slotGap: slotGap,
                p: p,
              ),
            ),
          Expanded(child: _buildLiveAddressPill(p, addrH)),
          for (var j = 0; j < rightIds.length; j++)
            Padding(
              padding: EdgeInsets.only(left: slotGap),
              child: _buildPhysicalSlot(
                id: rightIds[j],
                itemIndex: leftCount + j,
                isLeftSide: false,
                slotSize: slotSize,
                slotGap: slotGap,
                p: p,
              ),
            ),
        ],
      );
    }

    return DragTarget<String>(
      onWillAcceptWithDetails: (_) => true,
      onMove: (details) => _updateHoverFromGlobal(details.offset, details.data),
      onLeave: (_) {
        if (!_dragFromInside) {
          _clearDragState();
        }
      },
      onAcceptWithDetails: (details) => _commitDrop(details.data, dropOffset: details.offset),
      builder: (_, __, ___) => KeyedSubtree(
        key: _shellKey,
        child: AurexToolbarShell(
          twoRow: ctrl.toolbarRows == 2,
          useBlur: false,
          child: innerBar,
        ),
      ),
    );
  }
}
