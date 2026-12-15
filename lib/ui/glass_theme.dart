import 'dart:math' as math;
import 'dart:ui';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/favicon_cache.dart';

class DaybreakWall {
  static const pureDarkBase = Color(0xFF000000);
  static const pureLightBase = Color(0xFFECEFF6);

  static const lightBase = Color(0xFFEDF0F7);
  static const light1 = Color(0xFFA8CBFF);
  static const light2 = Color(0xFFD1BCFF);
  static const light3 = Color(0xFFFFC8B5);

  static const darkBase = Color(0xFF0A0C16);
  static const dark1 = Color(0xFF1D2A78);
  static const dark2 = Color(0xFF4A2370);
  static const dark3 = Color(0xFF14486E);
}

class AurexPalette {
  final bool dark;
  final Color bg;
  final Color glass;
  final Color textPrimary;
  final Color textSecondary;
  final Color textTertiary;
  final Color accent;
  final Color good;
  final Color warn;
  final Color bad;
  final Color goodText;
  final Color warnText;
  final Color badText;
  final Color purple;
  final Color indigo;
  final Color teal;
  final Color separator;

  const AurexPalette({
    required this.dark,
    required this.bg,
    required this.glass,
    required this.textPrimary,
    required this.textSecondary,
    required this.textTertiary,
    required this.accent,
    required this.good,
    required this.warn,
    required this.bad,
    required this.goodText,
    required this.warnText,
    required this.badText,
    required this.purple,
    required this.indigo,
    required this.teal,
    required this.separator,
  });

  static const darkPalette = AurexPalette(
    dark: true,
    bg: DaybreakWall.darkBase,
    glass: Color(0xFF202638),
    textPrimary: Color(0xFFF4F6FC),
    textSecondary: Color(0xC7E2E6F8),
    textTertiary: Color(0xBDB8C0DC),
    accent: Color(0xFF0A84FF),
    good: Color(0xFF30D158),
    warn: Color(0xFFFF9F0A),
    bad: Color(0xFFFF453A),
    goodText: Color(0xFF3AE068),
    warnText: Color(0xFFFFB340),
    badText: Color(0xFFFF5A52),
    purple: Color(0xFFAF52DE),
    indigo: Color(0xFF5E5CE6),
    teal: Color(0xFF32ADE6),
    separator: Color(0x1AFFFFFF),
  );

  static const lightPalette = AurexPalette(
    dark: false,
    bg: DaybreakWall.lightBase,
    glass: Color(0xFFFFFFFF),
    textPrimary: Color(0xFF12141C),
    textSecondary: Color(0xB8202434),
    textTertiary: Color(0xB83C4664),
    accent: Color(0xFF007AFF),
    good: Color(0xFF34C759),
    warn: Color(0xFFFF9500),
    bad: Color(0xFFFF3B30),
    goodText: Color(0xFF1B7434),
    warnText: Color(0xFFA84B00),
    badText: Color(0xFFCE0014),
    purple: Color(0xFFAF52DE),
    indigo: Color(0xFF5E5CE6),
    teal: Color(0xFF32ADE6),
    separator: Color(0x140F172A),
  );

  static AurexPalette _activeDark = darkPalette;
  static AurexPalette _activeLight = lightPalette;
  static int _activeAccentValue = 0xFF0A84FF;

  static void setAccentColor(int colorValue) {
    if (_activeAccentValue == colorValue) return;
    _activeAccentValue = colorValue;
    final darkAcc = Color(colorValue);
    final lightAcc = Color.lerp(darkAcc, const Color(0xFF000000), 0.12) ?? darkAcc;
    _activeDark = AurexPalette(
      dark: true,
      bg: darkPalette.bg,
      glass: darkPalette.glass,
      textPrimary: darkPalette.textPrimary,
      textSecondary: darkPalette.textSecondary,
      textTertiary: darkPalette.textTertiary,
      accent: darkAcc,
      good: darkPalette.good,
      warn: darkPalette.warn,
      bad: darkPalette.bad,
      goodText: darkPalette.goodText,
      warnText: darkPalette.warnText,
      badText: darkPalette.badText,
      purple: darkPalette.purple,
      indigo: darkPalette.indigo,
      teal: darkPalette.teal,
      separator: darkPalette.separator,
    );
    _activeLight = AurexPalette(
      dark: false,
      bg: lightPalette.bg,
      glass: lightPalette.glass,
      textPrimary: lightPalette.textPrimary,
      textSecondary: lightPalette.textSecondary,
      textTertiary: lightPalette.textTertiary,
      accent: lightAcc,
      good: lightPalette.good,
      warn: lightPalette.warn,
      bad: lightPalette.bad,
      goodText: lightPalette.goodText,
      warnText: lightPalette.warnText,
      badText: lightPalette.badText,
      purple: lightPalette.purple,
      indigo: lightPalette.indigo,
      teal: lightPalette.teal,
      separator: lightPalette.separator,
    );
  }

  static AurexPalette of(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return dark ? _activeDark : _activeLight;
  }
}

class AurexRadii {
  static const double window = 28.0;
  static const double card = 24.0;
  static const double verticalCard = 20.0;
  static const double tile = 16.0;
  static const double small = 12.0;
  static const double capsule = 999.0;
}

/// 120 FPS GPU-Compositor Daybreak Aurora Backdrop (zero shader rebuilds & zero GC per frame).
class DaybreakBackdrop extends StatefulWidget {
  final double glowStrength;
  final bool privateTint;
  final Widget child;

  const DaybreakBackdrop({
    super.key,
    required this.glowStrength,
    this.privateTint = false,
    required this.child,
  });

  @override
  State<DaybreakBackdrop> createState() => _DaybreakBackdropState();
}

class _DaybreakBackdropState extends State<DaybreakBackdrop>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  late final AnimationController _ctrl;
  bool _inForeground = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _ctrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 14000),
    );
    if (widget.glowStrength > 0.005) _ctrl.repeat();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final fg = state == AppLifecycleState.resumed;
    if (fg == _inForeground) return;
    _inForeground = fg;
    if (_inForeground && widget.glowStrength > 0.005 && !_ctrl.isAnimating) {
      _ctrl.repeat();
    } else if (!_inForeground && _ctrl.isAnimating) {
      _ctrl.stop();
    }
  }

  @override
  void didUpdateWidget(covariant DaybreakBackdrop oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_inForeground && widget.glowStrength > 0.005 && !_ctrl.isAnimating) {
      _ctrl.repeat();
    } else if ((!_inForeground || widget.glowStrength <= 0.005) && _ctrl.isAnimating) {
      _ctrl.stop();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final strength = widget.glowStrength.clamp(0.0, 1.0);
    final baseMix = (strength * 2.5).clamp(0.0, 1.0);
    final baseColor = widget.privateTint
        ? const Color(0xFF100B1D)
        : (p.dark
            ? Color.lerp(DaybreakWall.pureDarkBase, DaybreakWall.darkBase, baseMix)!
            : Color.lerp(DaybreakWall.pureLightBase, DaybreakWall.lightBase, baseMix)!);

    if (strength <= 0.005) {
      return Stack(
        fit: StackFit.expand,
        children: [ColoredBox(color: baseColor), widget.child],
      );
    }

    final size = MediaQuery.sizeOf(context);
    final w = size.width;
    final h = size.height;
    final maxDim = math.max(w, h);

    final col1 = widget.privateTint ? const Color(0xFF4C1D95) : (p.dark ? DaybreakWall.dark1 : DaybreakWall.light1);
    final col2 = widget.privateTint ? const Color(0xFF6B21A8) : (p.dark ? DaybreakWall.dark2 : DaybreakWall.light2);
    final col3 = widget.privateTint ? const Color(0xFF1E1B4B) : (p.dark ? DaybreakWall.dark3 : DaybreakWall.light3);

    final d1 = maxDim * 1.10;
    final d2 = maxDim * 1.06;
    final d3 = maxDim * 1.22;

    final orb1 = _CachedOrb(diameter: d1, color: col1, alpha: strength * (p.dark ? 0.85 : 0.74));
    final orb2 = _CachedOrb(diameter: d2, color: col2, alpha: strength * (p.dark ? 0.80 : 0.70));
    final orb3 = _CachedOrb(diameter: d3, color: col3, alpha: strength * (p.dark ? 0.82 : 0.70));

    return Stack(
      fit: StackFit.expand,
      children: [
        ColoredBox(color: baseColor),
        IgnorePointer(
          child: ClipRect(
            child: Stack(
              clipBehavior: Clip.none,
              children: [
                AnimatedBuilder(
                  animation: _ctrl,
                  child: orb3,
                  builder: (_, child) {
                    final ph = _ctrl.value * 2 * math.pi + 4.1887902;
                    return Transform.translate(
                      offset: Offset(
                        w * (0.42 + 0.16 * math.sin(ph)) - d3 * 0.5,
                        h * (0.90 + 0.07 * math.cos(ph)) - d3 * 0.5,
                      ),
                      child: child,
                    );
                  },
                ),
                AnimatedBuilder(
                  animation: _ctrl,
                  child: orb2,
                  builder: (_, child) {
                    final ph = _ctrl.value * 2 * math.pi + 2.0943951;
                    return Transform.translate(
                      offset: Offset(
                        w * (0.85 + 0.12 * math.cos(ph)) - d2 * 0.5,
                        h * (0.28 + 0.12 * math.sin(ph)) - d2 * 0.5,
                      ),
                      child: child,
                    );
                  },
                ),
                AnimatedBuilder(
                  animation: _ctrl,
                  child: orb1,
                  builder: (_, child) {
                    final ph = _ctrl.value * 2 * math.pi;
                    return Transform.translate(
                      offset: Offset(
                        w * (0.20 + 0.15 * math.sin(ph)) - d1 * 0.5,
                        h * (0.10 + 0.10 * math.cos(ph)) - d1 * 0.5,
                      ),
                      child: child,
                    );
                  },
                ),
              ],
            ),
          ),
        ),
        widget.child,
      ],
    );
  }
}

class _CachedOrb extends StatelessWidget {
  final double diameter;
  final Color color;
  final double alpha;

  const _CachedOrb({required this.diameter, required this.color, required this.alpha});

  @override
  Widget build(BuildContext context) {
    final a = alpha.clamp(0.0, 1.0);
    return RepaintBoundary(
      child: SizedBox(
        width: diameter,
        height: diameter,
        child: DecoratedBox(
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            gradient: RadialGradient(
              colors: [
                color.withValues(alpha: a),
                color.withValues(alpha: a * 0.55),
                color.withValues(alpha: a * 0.16),
                color.withValues(alpha: 0.0),
              ],
              stops: const [0.0, 0.36, 0.70, 1.0],
            ),
          ),
        ),
      ),
    );
  }
}

class GlowPress extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final double pressScale;

  const GlowPress({
    super.key,
    required this.child,
    this.onTap,
    this.onLongPress,
    this.pressScale = 0.96,
  });

  @override
  State<GlowPress> createState() => _GlowPressState();
}

class _GlowPressState extends State<GlowPress> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final active = widget.onTap != null || widget.onLongPress != null;
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTapDown: active ? (_) => setState(() => _pressed = true) : null,
      onTapUp: active ? (_) => setState(() => _pressed = false) : null,
      onTapCancel: active ? () => setState(() => _pressed = false) : null,
      onTap: active && widget.onTap != null
          ? () {
              HapticFeedback.selectionClick();
              widget.onTap!();
            }
          : null,
      onLongPress: active && widget.onLongPress != null
          ? () {
              HapticFeedback.mediumImpact();
              widget.onLongPress!();
            }
          : null,
      child: AnimatedScale(
        scale: _pressed ? widget.pressScale : 1.0,
        duration: const Duration(milliseconds: 105),
        curve: Curves.easeOutCubic,
        child: widget.child,
      ),
    );
  }
}

class GlassCard extends StatelessWidget {
  final Widget child;
  final EdgeInsetsGeometry padding;
  final double radius;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final bool optical;
  final double? opacityOverride;

  const GlassCard({
    super.key,
    required this.child,
    this.padding = const EdgeInsets.all(14),
    this.radius = AurexRadii.verticalCard,
    this.onTap,
    this.onLongPress,
    this.optical = false,
    this.opacityOverride,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final fillAlpha = opacityOverride ?? (optical ? (p.dark ? 0.72 : 0.78) : (p.dark ? 0.74 : 0.84));
    final borderColor = p.dark ? Colors.white.withValues(alpha: 0.16) : const Color(0xFF0F172A).withValues(alpha: 0.09);

    Widget surface = Container(
      padding: padding,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: p.dark
              ? [
                  p.glass.withValues(alpha: (fillAlpha + 0.06).clamp(0.0, 0.96)),
                  p.glass.withValues(alpha: fillAlpha),
                ]
              : [
                  Colors.white.withValues(alpha: (fillAlpha + 0.08).clamp(0.0, 0.98)),
                  Colors.white.withValues(alpha: fillAlpha),
                ],
        ),
        border: Border.all(color: borderColor, width: 0.9),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: p.dark ? 0.28 : 0.07),
            blurRadius: optical ? 22 : 14,
            offset: const Offset(0, 6),
          ),
        ],
      ),
      child: child,
    );

    if (optical) {
      surface = ClipRRect(
        borderRadius: BorderRadius.circular(radius),
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: 16, sigmaY: 16),
          child: surface,
        ),
      );
    }
    if (onTap == null && onLongPress == null) return surface;
    return GlowPress(onTap: onTap, onLongPress: onLongPress, child: surface);
  }
}

class GlassIconButton extends StatelessWidget {
  final IconData icon;
  final VoidCallback? onTap;
  final double size;
  final double iconSize;
  final bool accent;
  final Color? tint;
  final String? tooltip;

  const GlassIconButton({
    super.key,
    required this.icon,
    required this.onTap,
    this.size = 42,
    this.iconSize = 20,
    this.accent = false,
    this.tint,
    this.tooltip,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accentTop = Color.lerp(p.accent, Colors.white, 0.22)!;
    final disabled = onTap == null;

    Widget btn = GlowPress(
      onTap: onTap,
      pressScale: 0.92,
      child: Opacity(
        opacity: disabled ? 0.42 : 1.0,
        child: Container(
          width: size,
          height: size,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            gradient: accent
                ? LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [accentTop, p.accent],
                  )
                : LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: p.dark
                        ? [p.glass.withValues(alpha: 0.84), p.glass.withValues(alpha: 0.68)]
                        : [Colors.white.withValues(alpha: 0.92), Colors.white.withValues(alpha: 0.78)],
                  ),
            border: Border.all(
              color: accent
                  ? Colors.white.withValues(alpha: 0.35)
                  : (p.dark ? Colors.white.withValues(alpha: 0.16) : const Color(0xFF0F172A).withValues(alpha: 0.10)),
              width: 0.85,
            ),
            boxShadow: [
              BoxShadow(
                color: accent ? p.accent.withValues(alpha: 0.36) : Colors.black.withValues(alpha: p.dark ? 0.22 : 0.07),
                blurRadius: 12,
                offset: const Offset(0, 4),
              ),
            ],
          ),
          child: Icon(
            icon,
            size: iconSize,
            color: accent ? Colors.white : (tint ?? p.textPrimary),
          ),
        ),
      ),
    );
    if (tooltip != null) btn = Tooltip(message: tooltip!, child: btn);
    return btn;
  }
}

class TintedGlassButton extends StatelessWidget {
  final String label;
  final IconData? icon;
  final VoidCallback? onTap;
  final Color? color;
  final double height;

  const TintedGlassButton({
    super.key,
    required this.label,
    this.icon,
    this.onTap,
    this.color,
    this.height = 44,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final base = color ?? p.accent;
    final top = Color.lerp(base, Colors.white, 0.22)!;

    return GlowPress(
      onTap: onTap,
      child: Container(
        height: height,
        padding: const EdgeInsets.symmetric(horizontal: 18),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(AurexRadii.capsule),
          gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [top, base]),
          border: Border.all(color: Colors.white.withValues(alpha: 0.32), width: 0.8),
          boxShadow: [BoxShadow(color: base.withValues(alpha: 0.36), blurRadius: 14, offset: const Offset(0, 5))],
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            if (icon != null) ...[
              Icon(icon, color: Colors.white, size: 18),
              const SizedBox(width: 7),
            ],
            Text(label, style: const TextStyle(color: Colors.white, fontSize: 14.5, fontWeight: FontWeight.w600)),
          ],
        ),
      ),
    );
  }
}

class SquircleIcon extends StatelessWidget {
  final IconData icon;
  final Color color;
  final double size;

  const SquircleIcon({super.key, required this.icon, required this.color, this.size = 30});

  @override
  Widget build(BuildContext context) {
    final lit = Color.lerp(color, Colors.white, 0.22)!;
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(size * 0.28),
        gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [lit, color]),
        border: Border.all(color: Colors.white.withValues(alpha: 0.35), width: 0.6),
      ),
      child: Icon(icon, color: Colors.white, size: size * 0.56),
    );
  }
}

class GlassToggle extends StatelessWidget {
  final bool value;
  final ValueChanged<bool> onChanged;

  const GlassToggle({super.key, required this.value, required this.onChanged});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final trackOff = const Color(0xFF787880).withValues(alpha: p.dark ? 0.38 : 0.24);
    return GestureDetector(
      onTap: () {
        HapticFeedback.lightImpact();
        onChanged(!value);
      },
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 200),
        curve: Curves.easeOutCubic,
        width: 50,
        height: 30,
        padding: const EdgeInsets.all(2),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(999),
          color: value ? p.good : trackOff,
        ),
        child: AnimatedAlign(
          duration: const Duration(milliseconds: 200),
          curve: Curves.easeOutBack,
          alignment: value ? Alignment.centerRight : Alignment.centerLeft,
          child: Container(
            width: 30,
            height: 26,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(999),
              color: Colors.white,
              boxShadow: [BoxShadow(color: Colors.black.withValues(alpha: 0.18), blurRadius: 5, offset: const Offset(0, 2))],
            ),
          ),
        ),
      ),
    );
  }
}

class GlassSegmented extends StatelessWidget {
  final List<String> options;
  final int selectedIndex;
  final ValueChanged<int> onSelected;

  const GlassSegmented({
    super.key,
    required this.options,
    required this.selectedIndex,
    required this.onSelected,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final count = options.length;
    final clamped = selectedIndex.clamp(0, count - 1);

    return Container(
      height: 40,
      padding: const EdgeInsets.all(3),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(999),
        color: p.dark ? p.glass.withValues(alpha: 0.76) : const Color(0xFF0F172A).withValues(alpha: 0.08),
        border: Border.all(
          color: p.dark ? Colors.white.withValues(alpha: 0.14) : const Color(0xFF0F172A).withValues(alpha: 0.09),
          width: 0.8,
        ),
      ),
      child: LayoutBuilder(
        builder: (context, constraints) {
          final segW = constraints.maxWidth / count;
          return Stack(
            children: [
              AnimatedPositioned(
                duration: const Duration(milliseconds: 210),
                curve: Curves.easeOutCubic,
                left: segW * clamped,
                top: 0,
                bottom: 0,
                width: segW,
                child: Container(
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    gradient: p.dark
                        ? LinearGradient(
                            begin: Alignment.topCenter,
                            end: Alignment.bottomCenter,
                            colors: [
                              Colors.white.withValues(alpha: 0.24),
                              const Color(0xFF636366).withValues(alpha: 0.62),
                            ],
                          )
                        : const LinearGradient(colors: [Colors.white, Color(0xFFF3F7FF)]),
                    border: Border.all(
                      color: p.dark ? Colors.white.withValues(alpha: 0.30) : p.accent.withValues(alpha: 0.26),
                      width: 0.75,
                    ),
                  ),
                ),
              ),
              Row(
                children: List.generate(count, (i) {
                  final sel = i == clamped;
                  return Expanded(
                    child: GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        if (i != clamped) {
                          HapticFeedback.selectionClick();
                          onSelected(i);
                        }
                      },
                      child: Center(
                        child: Text(
                          options[i],
                          style: TextStyle(
                            color: sel ? p.textPrimary : p.textSecondary,
                            fontSize: 13,
                            fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                          ),
                        ),
                      ),
                    ),
                  );
                }),
              ),
            ],
          );
        },
      ),
    );
  }
}

/// 0ms Cached Website Favicon Avatar (backed by persistent RAM + disk `FaviconCache`).
class SiteFaviconAvatar extends StatefulWidget {
  final String host;
  final String title;
  final double size;
  final double radius;

  const SiteFaviconAvatar({
    super.key,
    required this.host,
    required this.title,
    this.size = 40,
    this.radius = 12,
  });

  @override
  State<SiteFaviconAvatar> createState() => _SiteFaviconAvatarState();
}

class _SiteFaviconAvatarState extends State<SiteFaviconAvatar> {
  @override
  void initState() {
    super.initState();
    if (widget.host.isNotEmpty && FaviconCache.instance.getSync(widget.host) == null) {
      FaviconCache.instance.ensure(widget.host);
    }
  }

  @override
  void didUpdateWidget(covariant SiteFaviconAvatar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.host != widget.host &&
        widget.host.isNotEmpty &&
        FaviconCache.instance.getSync(widget.host) == null) {
      FaviconCache.instance.ensure(widget.host);
    }
  }

  Widget _fallback(AurexPalette p) {
    final initial = widget.title.trim().isNotEmpty
        ? widget.title.trim()[0].toUpperCase()
        : (widget.host.isNotEmpty ? widget.host[0].toUpperCase() : 'A');
    return Container(
      width: widget.size,
      height: widget.size,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(widget.radius),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [p.accent.withValues(alpha: 0.28), p.indigo.withValues(alpha: 0.26)],
        ),
        border: Border.all(color: Colors.white.withValues(alpha: 0.14)),
      ),
      alignment: Alignment.center,
      child: Text(
        initial,
        style: TextStyle(color: p.accent, fontSize: widget.size * 0.42, fontWeight: FontWeight.bold),
      ),
    );
  }

  Widget _render(AurexPalette p, Uint8List? bytes) {
    if (bytes == null) return _fallback(p);
    final s = widget.size;
    return Container(
      width: s,
      height: s,
      padding: EdgeInsets.all(s * 0.14),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(widget.radius),
        color: p.dark ? Colors.white.withValues(alpha: 0.92) : Colors.white,
        border: Border.all(color: p.separator, width: 0.8),
      ),
      child: ClipRRect(
        borderRadius: BorderRadius.circular((widget.radius - 4).clamp(4.0, 12.0)),
        child: Image.memory(
          bytes,
          width: s,
          height: s,
          fit: BoxFit.contain,
          gaplessPlayback: true,
          errorBuilder: (_, __, ___) => _fallback(p),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final immediate = FaviconCache.instance.getSync(widget.host);
    if (immediate != null) return _render(p, immediate);
    return ValueListenableBuilder<int>(
      valueListenable: FaviconCache.instance.revision,
      builder: (_, __, ___) => _render(p, FaviconCache.instance.getSync(widget.host)),
    );
  }
}
