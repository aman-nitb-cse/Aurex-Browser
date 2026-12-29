part of '../aurex_components.dart';

/// Aurex Vault 34dp Coloured Row Squircle: vertical lit gradient + 0.65px specular rim, zero outer drop shadow.
class SettingsSquircle extends StatelessWidget {
  final AppleIconData icon;
  final Color color;
  final double size;

  const SettingsSquircle({
    super.key,
    required this.icon,
    required this.color,
    this.size = 34,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(
        painter: _SettingsSquirclePainter(color: color, radius: size * 0.28),
        child: Center(child: AppleIcon(icon, size: (size * 0.58).roundToDouble(), color: Colors.white)),
      ),
    );
  }
}

class _SettingsSquirclePainter extends CustomPainter {
  final Color color;
  final double radius;
  const _SettingsSquirclePainter({required this.color, required this.radius});

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final rrect = RRect.fromRectAndRadius(rect, Radius.circular(radius));
    final lit = Color.lerp(color, Colors.white, 0.22)!;
    canvas.drawRRect(
      rrect,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [lit, color],
        ).createShader(rect),
    );
    final strokeRect = rect.deflate(0.325);
    canvas.drawRRect(
      RRect.fromRectAndRadius(strokeRect, Radius.circular(math.max(0.0, radius - 0.325))),
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.65
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Colors.white.withValues(alpha: 0.46), Colors.white.withValues(alpha: 0.06)],
        ).createShader(rect),
    );
  }

  @override
  bool shouldRepaint(covariant _SettingsSquirclePainter old) => old.color != color || old.radius != radius;
}

/// Aurex Vault Grouped Glass Card: 26dp outer or 20dp nested, tracked uppercase section header, smart auto-indented hairline dividers.
class SettingsGroup extends StatelessWidget {
  final String? header;
  final String? footer;
  final List<Widget> children;
  final double? dividerIndent;
  final Widget? headerTrailing;
  final bool nested;

  const SettingsGroup({
    super.key,
    this.header,
    this.footer,
    required this.children,
    this.dividerIndent,
    this.headerTrailing,
    this.nested = false,
  });

  static bool _hasLeadingIcon(Widget w) {
    if (w is SettingsRow) return w.icon != null;
    if (w is GlassSwitchRow) return w.icon != null;
    if (w is SettingsSliderRow) return w.icon != null;
    if (w is SettingsChoiceRow) return w.icon != null;
    return false;
  }

  double _indentBetween(Widget top, Widget bottom) {
    if (dividerIndent != null) return dividerIndent!;
    return (_hasLeadingIcon(top) && _hasLeadingIcon(bottom)) ? 62.0 : 16.0;
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    if (children.isEmpty) return const SizedBox.shrink();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (header != null && header!.isNotEmpty)
          Padding(
            padding: const EdgeInsets.only(left: 12, right: 10, bottom: 8),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    header!.toUpperCase(),
                    style: TextStyle(
                      color: p.textSecondary.withValues(alpha: p.dark ? 0.72 : 0.78),
                      fontSize: 11.8,
                      fontWeight: FontWeight.w600,
                      letterSpacing: 0.75,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                if (headerTrailing != null) headerTrailing!,
              ],
            ),
          ),
        RepaintBoundary(
          child: GlassSurface(
            radius: nested ? kNestedRadius : kCardRadius,
            variant: nested ? GlassVariant.nested : GlassVariant.grouped,
            useBlur: false,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (var i = 0; i < children.length; i++) ...[
                  children[i],
                  if (i < children.length - 1)
                    GlassDivider(
                      indent: _indentBetween(children[i], children[i + 1]),
                      endIndent: 16,
                    ),
                ],
              ],
            ),
          ),
        ),
        if (footer != null && footer!.isNotEmpty)
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 7, 12, 0),
            child: Text(
              footer!,
              style: TextStyle(color: p.textTertiary, fontSize: 12.2, height: 1.38),
            ),
          ),
      ],
    );
  }
}

/// Aurex Vault List Row: 34dp squircle, 15.4sp w500 title, 12.2sp subtitle, 13.8sp w600 tabular trailing value, 18.5dp chevron.
class SettingsRow extends StatelessWidget {
  final String title;
  final String? subtitle;
  final AppleIconData? icon;
  final Color iconColor;
  final String? value;
  final Color? valueColor;
  final bool chevron;
  final bool destructive;
  final Widget? trailing;
  final VoidCallback? onTap;

  const SettingsRow({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.iconColor = const Color(0xFF8E8E93),
    this.value,
    this.valueColor,
    this.chevron = false,
    this.destructive = false,
    this.trailing,
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final row = ConstrainedBox(
      constraints: BoxConstraints(minHeight: scope.rowHeight),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
        child: Row(
          children: [
            if (icon != null) ...[
              SettingsSquircle(icon: icon!, color: iconColor, size: 34),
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
                      color: destructive ? p.badText : p.textPrimary,
                      fontSize: 15.4,
                      fontWeight: destructive ? FontWeight.w600 : FontWeight.w500,
                      letterSpacing: -0.2,
                      height: 1.18,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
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
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ],
                ],
              ),
            ),
            if (value != null && value!.isNotEmpty) ...[
              const SizedBox(width: 8),
              ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 150),
                child: Text(
                  value!,
                  style: TextStyle(
                    color: valueColor ?? p.textSecondary.withValues(alpha: p.dark ? 0.78 : 0.82),
                    fontSize: 13.8,
                    fontWeight: FontWeight.w600,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
            ],
            if (trailing != null) ...[
              const SizedBox(width: 8),
              trailing!,
            ],
            if (chevron) ...[
              const SizedBox(width: 4),
              AppleIcon(AppleIcons.chevronRight, size: 18.5, color: p.textTertiary.withValues(alpha: 0.55)),
            ],
          ],
        ),
      ),
    );

    if (onTap == null) return row;
    return GlowPress(
      radius: 0,
      scaleOnPress: false,
      haptic: false,
      onTap: () {
        AurexHaptics.tick();
        onTap!();
      },
      child: row,
    );
  }
}

/// Aurex Vault Inline Slider Row: 34dp squircle + label on left, expanded GlassSlider in middle, tabular accent value on right.
class SettingsSliderRow extends StatelessWidget {
  final String title;
  final AppleIconData? icon;
  final Color? iconColor;
  final double value;
  final double min;
  final double max;
  final String valueText;
  final Color? accent;
  final ValueChanged<double> onChanged;
  final ValueChanged<double>? onChangeEnd;

  const SettingsSliderRow({
    super.key,
    required this.title,
    this.icon,
    this.iconColor,
    required this.value,
    this.min = 0.0,
    this.max = 1.0,
    required this.valueText,
    this.accent,
    required this.onChanged,
    this.onChangeEnd,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final acc = accent ?? scope.accent;
    final valueCol = p.dark ? Color.lerp(acc, Colors.white, 0.22)! : acc;
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
      child: Row(
        children: [
          if (icon != null) ...[
            SettingsSquircle(icon: icon!, color: iconColor ?? acc, size: 34),
            const SizedBox(width: 12),
          ],
          ConstrainedBox(
            constraints: const BoxConstraints(minWidth: 54),
            child: Text(
              title,
              style: TextStyle(
                color: p.textPrimary,
                fontSize: 15.4,
                fontWeight: FontWeight.w500,
                letterSpacing: -0.2,
                height: 1.18,
              ),
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: GlassSlider(
              value: value,
              min: min,
              max: max,
              accent: acc,
              onChanged: onChanged,
              onChangeEnd: onChangeEnd,
            ),
          ),
          const SizedBox(width: 10),
          SizedBox(
            width: 48,
            child: Text(
              valueText,
              textAlign: TextAlign.right,
              maxLines: 1,
              style: TextStyle(
                color: valueCol,
                fontSize: 14.2,
                fontWeight: FontWeight.w700,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Aurex Vault Inline Segmented Choice Row: 34dp squircle + title on left, compact 34dp GlassSegmented pill on right.
class SettingsChoiceRow extends StatelessWidget {
  final String title;
  final String? subtitle;
  final AppleIconData? icon;
  final Color? iconColor;
  final List<String> options;
  final int selected;
  final ValueChanged<int> onSelect;
  final Color? accent;
  final double? segmentWidth;

  const SettingsChoiceRow({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.iconColor,
    required this.options,
    required this.selected,
    required this.onSelect,
    this.accent,
    this.segmentWidth,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final acc = accent ?? scope.accent;
    final double pillW = segmentWidth ?? (options.length <= 2 ? 142.0 : (options.length == 3 ? 168.0 : 186.0));
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10.5),
      child: Row(
        children: [
          if (icon != null) ...[
            SettingsSquircle(icon: icon!, color: iconColor ?? acc, size: 34),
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
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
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
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ],
            ),
          ),
          const SizedBox(width: 8),
          SizedBox(
            width: pillW,
            child: GlassSegmented(
              options: options,
              selected: selected,
              onSelect: onSelect,
              accent: acc,
              height: 34.0,
              fontSize: 12.6,
              compact: true,
            ),
          ),
        ],
      ),
    );
  }
}

/// iOS 27 Liquid Glass Option Picker Sheet.
Future<T?> showGlassPickerSheet<T>(
  BuildContext context, {
  required String title,
  required List<({T value, String label, String? subtitle})> options,
  required T selected,
  required Color accent,
}) async {
  final p = AurexPalette.of(context);
  return showAurexModalSheet<T>(
    context: context,
    builder: (ctx) => SafeArea(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(10, 0, 10, 12),
        child: GlassSurface(
          radius: kSheetRadius,
          variant: GlassVariant.liquid,
          padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxHeight: 420),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const SheetHandle(),
                Padding(
                  padding: const EdgeInsets.only(left: 4, bottom: 10),
                  child: Text(title, style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700, letterSpacing: -0.2)),
                ),
                Flexible(
                  child: GlassSurface(
                    radius: kNestedRadius,
                    variant: GlassVariant.nested,
                    useBlur: false,
                    child: ListView.separated(
                      shrinkWrap: true,
                      itemCount: options.length,
                      separatorBuilder: (_, __) => const GlassDivider(indent: 14),
                      itemBuilder: (_, idx) {
                        final opt = options[idx];
                        final isSel = opt.value == selected;
                        return GlowPress(
                          radius: 0,
                          scaleOnPress: false,
                          haptic: false,
                          onTap: () {
                            AurexHaptics.tick();
                            Navigator.pop(ctx, opt.value);
                          },
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9.5),
                            child: Row(
                              children: [
                                Expanded(
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Text(
                                        opt.label,
                                        style: TextStyle(
                                          color: isSel ? accent : p.textPrimary,
                                          fontSize: 14.8,
                                          fontWeight: isSel ? FontWeight.w700 : FontWeight.w500,
                                        ),
                                      ),
                                      if (opt.subtitle != null && opt.subtitle!.isNotEmpty)
                                        Text(
                                          opt.subtitle!,
                                          style: TextStyle(color: p.textSecondary, fontSize: 12),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                        ),
                                    ],
                                  ),
                                ),
                                if (isSel) AppleIcon(AppleIcons.check, size: 16, color: accent),
                              ],
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}


/// Smooth reduce-motion-aware cross-fade + subtle scale switcher for tabs, views & chips.
class AurexAnimatedSwitch extends StatelessWidget {
  final Widget child;
  final Duration duration;
  final double scaleBegin;

  const AurexAnimatedSwitch({
    super.key,
    required this.child,
    this.duration = AurexMotion.contentIn,
    this.scaleBegin = 0.985,
  });

  @override
  Widget build(BuildContext context) {
    final reduce = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    return AnimatedSwitcher(
      duration: reduce ? const Duration(milliseconds: 80) : duration,
      reverseDuration: reduce ? const Duration(milliseconds: 70) : AurexMotion.contentOut,
      switchInCurve: AurexMotion.routeCurve,
      switchOutCurve: AurexMotion.routeReverseCurve,
      transitionBuilder: (c, anim) {
        return FadeTransition(
          opacity: anim,
          child: reduce
              ? c
              : ScaleTransition(
                  scale: Tween<double>(begin: scaleBegin, end: 1.0).animate(anim),
                  child: c,
                ),
        );
      },
      child: child,
    );
  }
}

/// Smooth reduce-motion-aware pop/slide enter+exit wrapper for floating overlays, popovers & sheets.
class AurexPopOverlay extends StatefulWidget {
  final bool visible;
  final Widget child;
  final Offset slideBegin;
  final double scaleBegin;
  final Alignment scaleAlignment;
  final Duration duration;
  final bool haptics;

  const AurexPopOverlay({
    super.key,
    required this.visible,
    required this.child,
    this.slideBegin = const Offset(0, 0.04),
    this.scaleBegin = 0.95,
    this.scaleAlignment = Alignment.center,
    this.duration = AurexMotion.standard,
    this.haptics = false,
  });

  @override
  State<AurexPopOverlay> createState() => _AurexPopOverlayState();
}

class _AurexPopOverlayState extends State<AurexPopOverlay> {
  @override
  void didUpdateWidget(covariant AurexPopOverlay oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.haptics && widget.visible != oldWidget.visible) {
      if (widget.visible) {
        AurexHaptics.windowOpen();
      } else {
        AurexHaptics.windowClose();
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final reduce = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    return AnimatedSwitcher(
      duration: reduce ? const Duration(milliseconds: 100) : widget.duration,
      reverseDuration: reduce ? const Duration(milliseconds: 80) : const Duration(milliseconds: 150),
      switchInCurve: AurexMotion.easeSpring,
      switchOutCurve: AurexMotion.easeExit,
      transitionBuilder: (c, anim) {
        final isolated = RepaintBoundary(child: c);
        if (reduce) {
          return FadeTransition(
            opacity: anim,
            child: isolated,
          );
        }
        return SlideTransition(
          position: Tween<Offset>(begin: widget.slideBegin, end: Offset.zero).animate(anim),
          child: FadeTransition(
            opacity: anim,
            child: ScaleTransition(
              scale: Tween<double>(begin: widget.scaleBegin, end: 1.0).animate(anim),
              alignment: widget.scaleAlignment,
              child: isolated,
            ),
          ),
        );
      },
      child: widget.visible ? widget.child : const SizedBox.shrink(key: ValueKey('overlay_empty')),
    );
  }
}

/// Single-controller interruptible slide+scale+fade reveal for floating toolbars & FABs.
/// Replaces 3 nested AnimatedSlide/AnimatedScale/AnimatedOpacity tickers with 1 ticker,
/// zero wrapper overhead when fully visible, and instant snap under reduced motion.
class AurexBarReveal extends StatefulWidget {
  final bool visible;
  final Offset slideOffset;
  final double scaleBegin;
  final Alignment scaleAlignment;
  final Widget child;

  const AurexBarReveal({
    super.key,
    required this.visible,
    required this.slideOffset,
    this.scaleBegin = 0.95,
    this.scaleAlignment = Alignment.bottomCenter,
    required this.child,
  });

  @override
  State<AurexBarReveal> createState() => _AurexBarRevealState();
}

class _AurexBarRevealState extends State<AurexBarReveal> with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController(
    vsync: this,
    value: widget.visible ? 1.0 : 0.0,
    duration: const Duration(milliseconds: 185),
    reverseDuration: const Duration(milliseconds: 145),
  );
  late final CurvedAnimation _curved = CurvedAnimation(
    parent: _ctrl,
    curve: AurexMotion.easeSpring,
    reverseCurve: AurexMotion.easeExit,
  );
  late Animation<Offset> _slide;
  bool _offstage = false;

  @override
  void initState() {
    super.initState();
    _offstage = !widget.visible;
    _rebuildTweens();
    _ctrl.addStatusListener(_onStatus);
  }

  void _rebuildTweens() {
    _slide = Tween<Offset>(begin: widget.slideOffset, end: Offset.zero).animate(_curved);
  }

  void _onStatus(AnimationStatus status) {
    final nextOffstage = status == AnimationStatus.dismissed && !widget.visible;
    if (nextOffstage != _offstage && mounted) {
      setState(() => _offstage = nextOffstage);
    }
  }

  @override
  void didUpdateWidget(covariant AurexBarReveal oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.slideOffset != widget.slideOffset || oldWidget.scaleBegin != widget.scaleBegin) {
      _rebuildTweens();
    }
    if (widget.visible != oldWidget.visible) {
      if (widget.visible && _offstage) {
        _offstage = false;
      }
      final reduced = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
      if (reduced) {
        _ctrl.value = widget.visible ? 1.0 : 0.0;
        _offstage = !widget.visible;
      } else if (widget.visible) {
        _ctrl.forward();
      } else {
        _ctrl.reverse();
      }
    } else if (widget.visible && (_offstage || _ctrl.status == AnimationStatus.dismissed)) {
      _offstage = false;
      _ctrl.forward();
    }
  }

  @override
  void dispose() {
    _ctrl.removeStatusListener(_onStatus);
    _curved.dispose();
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // Pure compositor SlideTransition (no Opacity/SaveLayer or Scale over live
    // BackdropFilter + AndroidViewSurface) so first-scroll toolbar hide stays locked at 120Hz.
    return IgnorePointer(
      ignoring: !widget.visible,
      child: Offstage(
        offstage: _offstage,
        child: SlideTransition(
          position: _slide,
          child: RepaintBoundary(child: widget.child),
        ),
      ),
    );
  }
}

