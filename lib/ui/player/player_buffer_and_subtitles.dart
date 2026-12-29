part of '../player_hud_widgets.dart';

class _ClampedHudAnimation extends Animation<double> with AnimationWithParentMixin<double> {
  _ClampedHudAnimation(this.parent);

  @override
  final Animation<double> parent;

  @override
  double get value => parent.value.clamp(0.0, 1.0);
}


/// Authentic Liquid Glass buffering orb matching [AurexLiquidPlayPauseDisc] 1:1
/// in size, optical refraction, specular rim, and elevation.
/// Pure sculpted Liquid Glass rotating buffering ring — a thick, round-capped
/// 280° refracting glass arc (real `lgw.AdaptiveGlass`) with 3D specular bevel
/// and luminous leading liquid highlight that spins smoothly over the video.
class _AurexLiquidBufferOrb extends StatefulWidget {
  final Color accent;
  final double diameter;
  const _AurexLiquidBufferOrb({
    required this.accent,
    this.diameter = 60.0,
  });

  @override
  State<_AurexLiquidBufferOrb> createState() => _AurexLiquidBufferOrbState();
}

class _AurexLiquidBufferOrbState extends State<_AurexLiquidBufferOrb>
    with SingleTickerProviderStateMixin {
  late final AnimationController _spin;

  @override
  void initState() {
    super.initState();
    _spin = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 980),
    )..repeat();
  }

  @override
  void dispose() {
    _spin.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final double d = widget.diameter;
    final double stroke = (d * 0.165).clamp(8.0, 11.0);
    const double sweep = math.pi * 1.56;
    final scope = AurexGlassScope.of(context);
    final reduce = MediaQuery.disableAnimationsOf(context) ||
        scope.blurSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;

    final Widget glassBody = reduce
        ? Container(
            width: d,
            height: d,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [
                  Colors.white.withValues(alpha: 0.34),
                  const Color(0xFF1A2236).withValues(alpha: 0.62),
                ],
              ),
            ),
          )
        : lgw.AdaptiveGlass(
            shape: const lgw.LiquidOval(),
            settings: AurexGlassEngine.playerSettings(
              context,
              elevated: true,
              accent: widget.accent,
            ),
            child: SizedBox.square(dimension: d),
          );

    return RepaintBoundary(
      child: TweenAnimationBuilder<double>(
        tween: Tween<double>(begin: 0.0, end: 1.0),
        duration: Duration(milliseconds: reduce ? 0 : 170),
        curve: AurexMotion.easeApple,
        builder: (context, t, child) => Opacity(
          opacity: t,
          child: Transform.scale(scale: 0.86 + 0.14 * t, child: child),
        ),
        child: SizedBox.square(
          dimension: d,
          child: AnimatedBuilder(
            animation: _spin,
            child: glassBody,
            builder: (context, cachedGlass) {
              final double angle = _spin.value * math.pi * 2.0;
              return Stack(
                fit: StackFit.expand,
                children: [
                  // Soft ambient shadow behind the rotating glass arc for bright-video contrast
                  CustomPaint(
                    painter: _AurexGlassBufferShadowPainter(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
                    ),
                  ),
                  // Real refracting Liquid Glass clipped to the rotating sculpted 280° arc
                  ClipPath(
                    clipper: _GlassArcRingClipper(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
                    ),
                    child: cachedGlass!,
                  ),
                  // 3D specular glass bevel, tapered liquid sheen & leading crystal highlight
                  CustomPaint(
                    painter: _AurexGlassBufferRimPainter(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
                    ),
                  ),
                ],
              );
            },
          ),
        ),
      ),
    );
  }
}

Path _buildGlassArcPath(Size size, double startAngle, double sweepAngle, double stroke) {
  final Offset c = Offset(size.width * 0.5, size.height * 0.5);
  final double outerR = (size.shortestSide * 0.5 - 2.0).clamp(12.0, 200.0);
  final double innerR = (outerR - stroke).clamp(4.0, outerR - 2.0);
  final double midR = (outerR + innerR) * 0.5;
  final double capR = (outerR - innerR) * 0.5;
  final double endAngle = startAngle + sweepAngle;

  final Offset endCapCenter = Offset(
    c.dx + midR * math.cos(endAngle),
    c.dy + midR * math.sin(endAngle),
  );
  final Offset startCapCenter = Offset(
    c.dx + midR * math.cos(startAngle),
    c.dy + midR * math.sin(startAngle),
  );

  final Path path = Path()
    ..arcTo(Rect.fromCircle(center: c, radius: outerR), startAngle, sweepAngle, true)
    ..arcTo(Rect.fromCircle(center: endCapCenter, radius: capR), endAngle, math.pi, false)
    ..arcTo(Rect.fromCircle(center: c, radius: innerR), endAngle, -sweepAngle, false)
    ..arcTo(Rect.fromCircle(center: startCapCenter, radius: capR), startAngle + math.pi, math.pi, false)
    ..close();
  return path;
}

class _GlassArcRingClipper extends CustomClipper<Path> {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _GlassArcRingClipper({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  Path getClip(Size size) => _buildGlassArcPath(size, startAngle, sweepAngle, stroke);

  @override
  bool shouldReclip(covariant _GlassArcRingClipper old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

class _AurexGlassBufferShadowPainter extends CustomPainter {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _AurexGlassBufferShadowPainter({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final c = Offset(size.width * 0.5, size.height * 0.5);
    final midR = (size.shortestSide * 0.5 - 2.0) - stroke * 0.5;
    final shadowPaint = Paint()
      ..color = Colors.black.withValues(alpha: 0.32)
      ..style = PaintingStyle.stroke
      ..strokeWidth = stroke + 2.0
      ..strokeCap = StrokeCap.round
      ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 5.5)
      ..isAntiAlias = true;
    canvas.drawArc(
      Rect.fromCircle(center: c.translate(0, 2.0), radius: midR),
      startAngle,
      sweepAngle,
      false,
      shadowPaint,
    );
  }

  @override
  bool shouldRepaint(covariant _AurexGlassBufferShadowPainter old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

class _AurexGlassBufferRimPainter extends CustomPainter {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _AurexGlassBufferRimPainter({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final c = rect.center;
    final outerR = (size.shortestSide * 0.5 - 2.0).clamp(12.0, 200.0);
    final innerR = (outerR - stroke).clamp(4.0, outerR - 2.0);
    final midR = (outerR + innerR) * 0.5;
    final arcPath = _buildGlassArcPath(size, startAngle, sweepAngle, stroke);

    // 1. Tapered liquid glass internal luminosity (faint tail -> bright crystal leading edge)
    canvas.save();
    canvas.clipPath(arcPath);
    final sheenPaint = Paint()
      ..shader = SweepGradient(
        startAngle: 0.0,
        endAngle: math.pi * 2.0,
        transform: GradientRotation(startAngle),
        colors: [
          Colors.white.withValues(alpha: 0.04),
          Colors.white.withValues(alpha: 0.16),
          Colors.white.withValues(alpha: 0.42),
          Colors.white.withValues(alpha: 0.62),
          Colors.white.withValues(alpha: 0.04),
        ],
        stops: const [0.0, 0.35, 0.68, 0.78, 1.0],
      ).createShader(rect)
      ..isAntiAlias = true;
    canvas.drawPath(arcPath, sheenPaint);
    canvas.restore();

    // 2. Crisp 3D specular glass bevel rim around the sculpted arc
    final rimPaint = Paint()
      ..shader = SweepGradient(
        startAngle: 0.0,
        endAngle: math.pi * 2.0,
        transform: GradientRotation(startAngle),
        colors: [
          Colors.white.withValues(alpha: 0.14),
          Colors.white.withValues(alpha: 0.40),
          Colors.white.withValues(alpha: 0.88),
          Colors.white.withValues(alpha: 0.96),
          Colors.white.withValues(alpha: 0.14),
        ],
        stops: const [0.0, 0.35, 0.68, 0.78, 1.0],
      ).createShader(rect)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.15
      ..isAntiAlias = true;
    canvas.drawPath(arcPath, rimPaint);

    // 3. Soft leading crystal specular glint right on the rounded leading cap
    final endAngle = startAngle + sweepAngle;
    final tipCenter = Offset(
      c.dx + midR * math.cos(endAngle),
      c.dy + midR * math.sin(endAngle),
    );
    final glintR = stroke * 0.46;
    final glintPaint = Paint()
      ..shader = RadialGradient(
        colors: [
          Colors.white.withValues(alpha: 0.95),
          Colors.white.withValues(alpha: 0.35),
          Colors.white.withValues(alpha: 0.0),
        ],
        stops: const [0.0, 0.48, 1.0],
      ).createShader(Rect.fromCircle(center: tipCenter, radius: glintR))
      ..isAntiAlias = true;
    canvas.drawCircle(tipCenter, glintR, glintPaint);
  }

  @override
  bool shouldRepaint(covariant _AurexGlassBufferRimPainter old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

/// Shared subtitle cue renderer used by both [VideoPlayerScreen] and
/// [InlineWebPlayerOverlay] for local picked files, sidecars, and remote cues.
class AurexSubtitleOverlay extends StatelessWidget {
  final List<SubtitleCue> cues;
  final int positionMs;
  final int offsetMs;
  final int sizeIdx;
  final int colorIdx;
  final int bgIdx;
  final int posIdx;
  final bool bold;
  final bool landscape;
  final bool controlsVisible;
  final double bottomInset;

  const AurexSubtitleOverlay({
    super.key,
    required this.cues,
    required this.positionMs,
    this.offsetMs = 0,
    required this.sizeIdx,
    required this.colorIdx,
    required this.bgIdx,
    required this.posIdx,
    required this.bold,
    required this.landscape,
    required this.controlsVisible,
    required this.bottomInset,
  });

  @override
  Widget build(BuildContext context) {
    if (cues.isEmpty) return const SizedBox.shrink();
    final lines = SubtitleEngine.activeLinesAt(cues, positionMs, offsetMs: offsetMs);
    if (lines.isEmpty) return const SizedBox.shrink();
    final bgA = (SubtitleEngine.bgAlpha(bgIdx) * 255).round().clamp(0, 255);
    final clearBg = bgIdx == 2;
    final bottomPad = bottomInset +
        SubtitleEngine.bottomOffset(
          posIdx,
          controlsVisible: controlsVisible,
          landscape: landscape,
        );
    final text = lines.join('\n');
    final fontSize = SubtitleEngine.fontSizeSp(sizeIdx) * (landscape ? 1.0 : 0.88);
    final weight = bold ? FontWeight.w700 : FontWeight.w500;
    final textColor = SubtitleEngine.textColor(colorIdx);

    return IgnorePointer(
      child: Align(
        alignment: Alignment.bottomCenter,
        child: AnimatedPadding(
          duration: const Duration(milliseconds: 165),
          curve: AurexMotion.easeApple,
          padding: EdgeInsets.fromLTRB(20, 0, 20, bottomPad),
          child: Container(
            padding: EdgeInsets.symmetric(
              horizontal: clearBg ? 4 : 11,
              vertical: clearBg ? 2 : 5,
            ),
            decoration: clearBg
                ? null
                : BoxDecoration(
                    color: Colors.black.withAlpha(bgA),
                    borderRadius: BorderRadius.circular(10),
                  ),
            child: clearBg
                ? Stack(
                    children: [
                      Text(
                        text,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          fontSize: fontSize,
                          fontWeight: weight,
                          height: 1.28,
                          foreground: Paint()
                            ..style = PaintingStyle.stroke
                            ..strokeWidth = 3.2
                            ..strokeJoin = StrokeJoin.round
                            ..color = Colors.black.withValues(alpha: 0.92),
                        ),
                      ),
                      Text(
                        text,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          color: textColor,
                          fontSize: fontSize,
                          fontWeight: weight,
                          height: 1.28,
                          shadows: const [
                            Shadow(color: Colors.black87, blurRadius: 4, offset: Offset(0, 1)),
                          ],
                        ),
                      ),
                    ],
                  )
                : Text(
                    text,
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      color: textColor,
                      fontSize: fontSize,
                      fontWeight: weight,
                      height: 1.28,
                      shadows: const [
                        Shadow(color: Colors.black87, blurRadius: 3, offset: Offset(0, 1)),
                      ],
                    ),
                  ),
          ),
        ),
      ),
    );
  }
}
