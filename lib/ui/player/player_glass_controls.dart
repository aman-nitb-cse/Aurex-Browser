part of '../player_hud_widgets.dart';

/// Shared Liquid Glass layer wrapper for unified Audio & Video players.
/// Wraps [child] in a single [lgw.AdaptiveLiquidGlassLayer] + shared scope
/// so every [AurexLiquidPlayerOrb], [AurexLiquidPlayPauseDisc], and
/// [AurexPlayerPillButton] shares one GPU backdrop pass.
class AurexPlayerGlassLayer extends StatelessWidget {
  final Color accent;
  final Widget child;

  const AurexPlayerGlassLayer({
    super.key,
    required this.accent,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    final glassScope = AurexGlassScope.of(context);
    final reduceGlass = MediaQuery.disableAnimationsOf(context) ||
        glassScope.blurSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;
    if (reduceGlass) return child;
    return lgw.AdaptiveLiquidGlassLayer(
      settings: AurexGlassEngine.playerSettings(context, accent: accent),
      quality: AurexGlassEngine.qualityFor(context, premium: false),
      child: _PlayerSharedGlassLayerScope(child: child),
    );
  }
}

/// Unified sleek left-anchored mini progress bar shared by [MiniAudioPlayerBar]
/// and [WebAudioMiniPill]. Matches [AurexPlayerScrubber]'s visual language:
/// recessed track, accent-to-brightTip gradient, and soft accent bloom while
/// playing — always anchored strictly to the left.
class AurexMiniProgressBar extends StatelessWidget {
  final double progress;
  final Color accent;
  final Color trackColor;
  final bool playing;
  final double height;

  const AurexMiniProgressBar({
    super.key,
    required this.progress,
    required this.accent,
    required this.trackColor,
    required this.playing,
    this.height = 3.0,
  });

  @override
  Widget build(BuildContext context) {
    return TweenAnimationBuilder<double>(
      tween: Tween<double>(end: progress.clamp(0.0, 1.0)),
      duration: const Duration(milliseconds: 320),
      curve: Curves.easeOutCubic,
      builder: (_, v, __) {
        final frac = v.clamp(0.0, 1.0);
        final brightTip = Color.lerp(accent, Colors.white, 0.28)!;
        return SizedBox(
          height: height,
          width: double.infinity,
          child: DecoratedBox(
            decoration: BoxDecoration(
              color: trackColor,
              borderRadius: BorderRadius.circular(99),
            ),
            child: Align(
              alignment: Alignment.centerLeft,
              child: FractionallySizedBox(
                alignment: Alignment.centerLeft,
                widthFactor: frac,
                heightFactor: 1.0,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      colors: [accent, brightTip],
                    ),
                    borderRadius: BorderRadius.circular(99),
                    boxShadow: playing && frac > 0.01
                        ? [
                            BoxShadow(
                              color: accent.withAlpha(118),
                              blurRadius: 5,
                              spreadRadius: -0.5,
                            ),
                          ]
                        : null,
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

class _PlayerLiquidGlass extends StatelessWidget {
  final Widget child;
  final double radius;
  final double? width;
  final double? height;
  final BoxConstraints? constraints;
  final EdgeInsetsGeometry? padding;
  final AlignmentGeometry? alignment;
  final bool highlighted;
  final Color? accent;
  final bool elevated;

  const _PlayerLiquidGlass({
    required this.child,
    required this.radius,
    this.width,
    this.height,
    this.constraints,
    this.padding,
    this.alignment,
    this.highlighted = false,
    this.accent,
    this.elevated = false,
  });

  @override
  Widget build(BuildContext context) {
    final scope = AurexGlassScope.of(context);
    final effectiveSigma = scope.blurSigma;
    final reduce = MediaQuery.disableAnimationsOf(context) ||
        effectiveSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;
    final tint = accent ?? const Color(0xFF0A84FF);
    final rimColor = highlighted ? Color.lerp(tint, Colors.white, 0.62)! : Colors.white;
    final br = BorderRadius.circular(radius);

    if (reduce) {
      final Color topColor = highlighted
          ? Color.lerp(tint, Colors.white, 0.16)!.withValues(alpha: 0.78)
          : const Color(0xFF1F273B).withValues(alpha: elevated ? 0.80 : 0.72);
      final Color bottomColor = highlighted
          ? Color.lerp(tint, const Color(0xFF101626), 0.48)!.withValues(alpha: 0.86)
          : const Color(0xFF101522).withValues(alpha: elevated ? 0.88 : 0.80);
      return DecoratedBox(
        decoration: BoxDecoration(
          borderRadius: br,
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: elevated ? 0.44 : 0.30),
              blurRadius: elevated ? 24 : 14,
              offset: Offset(0, elevated ? 8 : 4),
            ),
          ],
        ),
        child: CustomPaint(
          foregroundPainter: _PlayerGlassRimPainter(
            radius: radius,
            rimColor: rimColor,
            highlighted: highlighted,
          ),
          child: Container(
            width: width,
            height: height,
            constraints: constraints,
            padding: padding,
            alignment: alignment,
            decoration: BoxDecoration(
              borderRadius: br,
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [topColor, bottomColor],
              ),
            ),
            child: child,
          ),
        ),
      );
    }

    final settings = AurexGlassEngine.playerSettings(
      context,
      highlighted: highlighted,
      accent: tint,
      elevated: elevated,
    );

    final Widget innerContent = Container(
      width: width,
      height: height,
      constraints: constraints,
      padding: padding,
      alignment: alignment,
      child: lgw.InheritedGlassSurfaceStyle(
        surfaceStyle: lgw.GlassSurfaceStyle.solid,
        child: child,
      ),
    );

    final inSharedLayer = _PlayerSharedGlassLayerScope.of(context);
    if (inSharedLayer && !highlighted && !elevated) {
      return lgw.AdaptiveGlass.grouped(
        quality: AurexGlassEngine.qualityFor(context, premium: false),
        shape: AurexGlassEngine.shapeFor(radius),
        child: innerContent,
      );
    }

    return lgw.AdaptiveGlass(
      useOwnLayer: true,
      quality: AurexGlassEngine.qualityFor(context, premium: false),
      shape: AurexGlassEngine.shapeFor(radius),
      settings: settings,
      child: innerContent,
    );
  }
}

class _PlayerGlassRimPainter extends CustomPainter {
  final double radius;
  final Color rimColor;
  final bool highlighted;

  const _PlayerGlassRimPainter({
    required this.radius,
    required this.rimColor,
    required this.highlighted,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.isEmpty) return;
    final rect = Offset.zero & size;
    final rrect = RRect.fromRectAndRadius(rect.deflate(0.45), Radius.circular(radius));

    final sheenPaint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.36],
        colors: [
          Colors.white.withValues(alpha: highlighted ? 0.16 : 0.08),
          Colors.transparent,
        ],
      ).createShader(rect);
    canvas.drawRRect(rrect, sheenPaint);

    final borderPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.0
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.48, 1.0],
        colors: [
          rimColor.withValues(alpha: highlighted ? 0.68 : 0.46),
          rimColor.withValues(alpha: highlighted ? 0.20 : 0.10),
          rimColor.withValues(alpha: highlighted ? 0.32 : 0.20),
        ],
      ).createShader(rect);
    canvas.drawRRect(rrect, borderPaint);
  }

  @override
  bool shouldRepaint(covariant _PlayerGlassRimPainter old) =>
      old.radius != radius || old.rimColor != rimColor || old.highlighted != highlighted;
}

/// Circular Liquid Glass orb used in player HUD and Mini-PiP.
class AurexLiquidPlayerOrb extends StatelessWidget {
  final Widget child;
  final double size;
  final bool active;
  final Color? accent;
  final String? tooltip;
  final VoidCallback onTap;

  const AurexLiquidPlayerOrb({
    super.key,
    required this.child,
    this.size = 38,
    this.active = false,
    this.accent,
    this.tooltip,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final radius = size * 0.5;
    final btn = GlowPress(
      onTap: onTap,
      radius: radius,
      haptic: false,
      child: _PlayerLiquidGlass(
        width: size,
        height: size,
        radius: radius,
        highlighted: active,
        accent: accent,
        alignment: Alignment.center,
        child: child,
      ),
    );
    if (tooltip != null) {
      return Semantics(label: tooltip, button: true, child: btn);
    }
    return btn;
  }
}

/// Exact port of `PlayPauseDisc` from `Aurex-browser-old/PlayerActivity.kt`:
/// 60° rotation + scale 0.4..1.0 morph (180ms EaseEmphasizedStd) + spring pop (0.90 -> 1.0),
/// firing exact `Hx.toggleOn` / `Hx.toggleOff` on tap.
class AurexLiquidPlayPauseDisc extends StatefulWidget {
  final bool playing;
  final bool ended;
  final double diameter;
  final VoidCallback onTap;

  const AurexLiquidPlayPauseDisc({
    super.key,
    required this.playing,
    this.ended = false,
    this.diameter = 68,
    required this.onTap,
  });

  @override
  State<AurexLiquidPlayPauseDisc> createState() => _AurexLiquidPlayPauseDiscState();
}

class _AurexLiquidPlayPauseDiscState extends State<AurexLiquidPlayPauseDisc>
    with TickerProviderStateMixin {
  late final AnimationController _morphCtrl;
  late final AnimationController _popCtrl;

  @override
  void initState() {
    super.initState();
    _morphCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 180),
      value: widget.playing ? 1.0 : 0.0,
    );
    _popCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 220),
      value: 1.0,
    );
  }

  @override
  void didUpdateWidget(covariant AurexLiquidPlayPauseDisc oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.playing != widget.playing) {
      if (widget.playing) {
        _morphCtrl.forward();
      } else {
        _morphCtrl.reverse();
      }
      _popCtrl.forward(from: 0.0);
    }
  }

  @override
  void dispose() {
    _morphCtrl.dispose();
    _popCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final radius = widget.diameter * 0.5;
    final iconSize = widget.diameter * 0.45;
    final reduce = MediaQuery.disableAnimationsOf(context);
    return GlowPress(
      onTap: () {
        HapticsEngine.fire(widget.playing ? Hx.toggleOff : Hx.toggleOn);
        widget.onTap();
      },
      radius: radius,
      swell: true,
      haptic: false,
      child: RepaintBoundary(
        child: AnimatedBuilder(
          animation: Listenable.merge([_morphCtrl, _popCtrl]),
          builder: (context, _) {
            final popT = _popCtrl.value;
            final popScale = (!reduce && popT < 1.0)
                ? 0.90 + 0.10 * AurexMotion.easeSpring.transform(popT)
                : 1.0;
            final t = AurexMotion.easeApple.transform(_morphCtrl.value).clamp(0.0, 1.0);
            return Transform.scale(
              scale: popScale,
              child: _PlayerLiquidGlass(
                width: widget.diameter,
                height: widget.diameter,
                radius: radius,
                elevated: true,
                alignment: Alignment.center,
                child: reduce
                    ? Padding(
                        padding: EdgeInsets.only(left: (widget.playing || widget.ended) ? 0 : 2.0),
                        child: AppleIcon(
                          widget.playing
                              ? AppleIcons.pause
                              : (widget.ended ? AppleIcons.replay : AppleIcons.playArrow),
                          size: iconSize,
                          color: Colors.white,
                        ),
                      )
                    : Stack(
                        alignment: Alignment.center,
                        children: [
                          if (t < 0.995)
                            Opacity(
                              opacity: (1.0 - t).clamp(0.0, 1.0),
                              child: Transform.rotate(
                                angle: (math.pi / 3) * t,
                                child: Transform.scale(
                                  scale: 1.0 - 0.6 * t,
                                  child: Padding(
                                    padding: EdgeInsets.only(left: widget.ended ? 0.0 : 2.0),
                                    child: AppleIcon(
                                      widget.ended ? AppleIcons.replay : AppleIcons.playArrow,
                                      size: iconSize,
                                      color: Colors.white,
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          if (t > 0.005)
                            Opacity(
                              opacity: t,
                              child: Transform.rotate(
                                angle: -(math.pi / 3) * (1.0 - t),
                                child: Transform.scale(
                                  scale: 0.4 + 0.6 * t,
                                  child: AppleIcon(
                                    AppleIcons.pause,
                                    size: iconSize,
                                    color: Colors.white,
                                  ),
                                ),
                              ),
                            ),
                        ],
                      ),
              ),
            );
          },
        ),
      ),
    );
  }
}

/// Exact port of `RotateToggleIcon` from `Aurex-browser-old/PlayerActivity.kt` (24dp icon, 90° spin swap).
class AurexRotateToggleButton extends StatefulWidget {
  final bool isLandscape;
  final double size;
  final double iconSize;
  final VoidCallback onTap;

  const AurexRotateToggleButton({
    super.key,
    required this.isLandscape,
    this.size = 44,
    this.iconSize = 24,
    required this.onTap,
  });

  @override
  State<AurexRotateToggleButton> createState() => _AurexRotateToggleButtonState();
}

class _AurexRotateToggleButtonState extends State<AurexRotateToggleButton>
    with SingleTickerProviderStateMixin {
  late bool _prevLandscape;
  late final AnimationController _swapCtrl;

  @override
  void initState() {
    super.initState();
    _prevLandscape = widget.isLandscape;
    _swapCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 260),
      value: 1.0,
    );
  }

  @override
  void didUpdateWidget(covariant AurexRotateToggleButton oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.isLandscape != widget.isLandscape) {
      _prevLandscape = oldWidget.isLandscape;
      _swapCtrl.forward(from: 0.0).whenComplete(() {
        if (mounted) _prevLandscape = widget.isLandscape;
      });
    }
  }

  @override
  void dispose() {
    _swapCtrl.dispose();
    super.dispose();
  }

  AppleIconData _symbol(bool landscape) =>
      landscape ? AppleIcons.rotateToPortrait : AppleIcons.rotateToLandscape;

  @override
  Widget build(BuildContext context) {
    final reduce = MediaQuery.disableAnimationsOf(context);
    if (reduce) {
      return AurexLiquidPlayerOrb(
        size: widget.size,
        tooltip: widget.isLandscape ? 'Switch to portrait' : 'Switch to landscape',
        onTap: widget.onTap,
        child: AppleIcon(_symbol(widget.isLandscape), size: widget.iconSize, color: Colors.white),
      );
    }
    final s = widget.isLandscape ? -1.0 : 1.0;
    return AurexLiquidPlayerOrb(
      size: widget.size,
      tooltip: widget.isLandscape ? 'Switch to portrait' : 'Switch to landscape',
      onTap: widget.onTap,
      child: AnimatedBuilder(
        animation: _swapCtrl,
        builder: (context, _) {
          final e = AurexMotion.easeApple.transform(_swapCtrl.value).clamp(0.0, 1.0);
          final showPrev = e < 0.995 && _prevLandscape != widget.isLandscape;
          return SizedBox(
            width: widget.iconSize,
            height: widget.iconSize,
            child: Stack(
              alignment: Alignment.center,
              children: [
                if (showPrev)
                  Opacity(
                    opacity: (1.0 - e * 1.4).clamp(0.0, 1.0),
                    child: Transform.rotate(
                      angle: s * (math.pi / 2) * e,
                      child: Transform.scale(
                        scale: 1.0 - 0.25 * e,
                        child: AppleIcon(_symbol(_prevLandscape), size: widget.iconSize, color: Colors.white),
                      ),
                    ),
                  ),
                Opacity(
                  opacity: showPrev ? ((e - 0.15) / 0.85).clamp(0.0, 1.0) : 1.0,
                  child: Transform.rotate(
                    angle: showPrev ? -s * (math.pi / 2) * (1.0 - e) : 0.0,
                    child: Transform.scale(
                      scale: showPrev ? (0.75 + 0.25 * e) : 1.0,
                      child: AppleIcon(_symbol(widget.isLandscape), size: widget.iconSize, color: Colors.white),
                    ),
                  ),
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

/// Top-right unified Liquid Glass action capsule (`[Fit/Crop/Fill | Lock | CC | More]`).
class _PlayerTopCapsule extends StatelessWidget {
  final double height;
  final List<Widget> children;

  const _PlayerTopCapsule({required this.height, required this.children});

  @override
  Widget build(BuildContext context) {
    final radius = height * 0.5;
    return _PlayerLiquidGlass(
      height: height,
      radius: radius,
      padding: const EdgeInsets.symmetric(horizontal: 3),
      child: Row(mainAxisSize: MainAxisSize.min, children: children),
    );
  }
}

class _PlayerCapsuleIconBtn extends StatelessWidget {
  final AppleIconData icon;
  final double size;
  final double iconSize;
  final bool active;
  final Color accent;
  final String tooltip;
  final VoidCallback onTap;

  const _PlayerCapsuleIconBtn({
    super.key,
    required this.icon,
    required this.size,
    required this.iconSize,
    required this.active,
    required this.accent,
    required this.tooltip,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: tooltip,
      button: true,
      child: GlowPress(
        onTap: onTap,
        radius: size * 0.5,
        haptic: false,
        child: Container(
          width: size,
          height: size,
          decoration: active
              ? BoxDecoration(
                  color: accent.withValues(alpha: 0.36),
                  shape: BoxShape.circle,
                  border: Border.all(color: Colors.white.withValues(alpha: 0.38), width: 0.7),
                )
              : null,
          alignment: Alignment.center,
          child: AppleIcon(
            icon,
            size: iconSize,
            color: active ? Colors.white : Colors.white.withValues(alpha: 0.94),
          ),
        ),
      ),
    );
  }
}

/// Compact Liquid Glass pill button for bottom bar Speed & Quality controls.
class AurexPlayerPillButton extends StatelessWidget {
  final String text;
  final bool highlighted;
  final Color? accent;
  final double height;
  final double minWidth;
  final double? fixedWidth;
  final double hPad;
  final VoidCallback onTap;

  const AurexPlayerPillButton({
    super.key,
    required this.text,
    this.highlighted = false,
    this.accent,
    this.height = 30,
    this.minWidth = 44,
    this.fixedWidth,
    this.hPad = 10,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final radius = height * 0.5;
    final label = Text(
      text,
      maxLines: 1,
      softWrap: false,
      textAlign: TextAlign.center,
      style: const TextStyle(
        color: Colors.white,
        fontSize: 12,
        fontWeight: FontWeight.w600,
        letterSpacing: -0.1,
        fontFeatures: const [FontFeature.tabularFigures()],
      ),
    );
    return GlowPress(
      onTap: onTap,
      radius: radius,
      haptic: false,
      child: _PlayerLiquidGlass(
        width: fixedWidth,
        constraints: fixedWidth == null ? BoxConstraints(minWidth: minWidth) : null,
        height: height,
        radius: radius,
        padding: EdgeInsets.symmetric(horizontal: fixedWidth != null ? 6 : hPad),
        highlighted: highlighted,
        accent: accent,
        alignment: Alignment.center,
        child: fixedWidth != null
            ? FittedBox(fit: BoxFit.scaleDown, child: label)
            : label,
      ),
    );
  }
}

/// Liquid Glass HUD pill (top-center HUD message & double-tap side seek badge).
class AurexPlayerHudPill extends StatelessWidget {
  final Widget child;
  final double radius;
  final EdgeInsetsGeometry padding;
  final VoidCallback? onTap;

  const AurexPlayerHudPill({
    super.key,
    required this.child,
    this.radius = 20,
    this.padding = const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final body = _PlayerLiquidGlass(
      radius: radius,
      padding: padding,
      elevated: true,
      child: child,
    );
    if (onTap != null) {
      return GlowPress(onTap: onTap, radius: radius, haptic: false, child: body);
    }
    return body;
  }
}

/// Resolves a SponsorBlock segment color so it never visually collides with
/// the player's completed/played [accent] progress bar (e.g. electric-blue
/// `outro`/`preview` on a blue accent theme, or green `sponsor` on green).
Color resolveSponsorBlockColor(
  int rawColorValue,
  Color accent, {
  String category = '',
}) {
  final raw = Color(rawColorValue);
  final accHsl = HSLColor.fromColor(accent);
  // Neutral / monochrome accents never collide with vivid SponsorBlock hues.
  if (accHsl.saturation < 0.14) return raw;

  final rawHsl = HSLColor.fromColor(raw);
  double hueDelta(double a, double b) {
    final d = (a - b).abs();
    return d > 180.0 ? 360.0 - d : d;
  }

  if (hueDelta(rawHsl.hue, accHsl.hue) >= 38.0) return raw;

  // Deterministic category offset so two clashing categories (e.g. outro & preview)
  // remap to distinct high-contrast hues rather than collapsing to the same color.
  const fallbacks = <Color>[
    Color(0xFFFFB800), // Amber Gold
    Color(0xFFFF4D6D), // Coral Rose
    Color(0xFF00E676), // Mint Emerald
    Color(0xFFFF7A1A), // Warm Tangerine
    Color(0xFF00E5FF), // Vivid Cyan
    Color(0xFFB366FF), // Electric Violet
  ];
  final startIdx = switch (category) {
    'sponsor' => 0,
    'selfpromo' => 1,
    'interaction' => 2,
    'intro' => 3,
    'outro' => 0,
    'preview' => 1,
    'filler' => 4,
    'music_offtopic' => 5,
    _ => (rawColorValue.abs()) % fallbacks.length,
  };
  for (int i = 0; i < fallbacks.length; i++) {
    final cand = fallbacks[(startIdx + i) % fallbacks.length];
    if (hueDelta(HSLColor.fromColor(cand).hue, accHsl.hue) >= 52.0) {
      return cand;
    }
  }
  return fallbacks[startIdx % fallbacks.length];
}

