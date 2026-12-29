import 'dart:ui' as ui;
import 'package:flutter/material.dart';

/// Supported icon container geometries for [AurexLogo] and [AurexPlayerLogo].
enum AurexLogoShape {
  /// Apple / Samsung continuous superellipse squircle (default).
  squircle,

  /// Circular mask (Android round / avatars / badges).
  circle,

  /// Standard rounded square using `cornerFactor`.
  roundedSquare,

  /// Android Teardrop mask.
  teardrop,
}

/// Optically centered Aurex Browser liquid-glass logo with adaptive Light/Dark mode
/// and multi-geometry support (squircle, circle, rounded square, teardrop).
class AurexLogo extends StatelessWidget {
  final double size;
  final double cornerFactor;
  final AurexLogoShape shape;

  /// Optional override for dark/light adaptive palette.
  /// When null, automatically adapts to `Theme.of(context).brightness`.
  final bool? dark;

  const AurexLogo({
    super.key,
    required this.size,
    this.cornerFactor = 0.2237,
    this.shape = AurexLogoShape.squircle,
    this.dark,
  });

  @override
  Widget build(BuildContext context) {
    final isDark = dark ?? (Theme.of(context).brightness == Brightness.dark);
    return _clipLogo(
      size: size,
      cornerFactor: cornerFactor,
      shape: shape,
      child: CustomPaint(
        size: Size.square(size),
        painter: _AurexLogoPainter(isDark: isDark, shape: shape),
      ),
    );
  }
}

/// Optically centered Aurex Player liquid-glass logo (rounded Play triangle +
/// glowing aqua orb) with adaptive Light/Dark mode and multi-geometry support.
class AurexPlayerLogo extends StatelessWidget {
  final double size;
  final double cornerFactor;
  final AurexLogoShape shape;

  /// Optional override for dark/light adaptive palette.
  /// When null, automatically adapts to `Theme.of(context).brightness`.
  final bool? dark;

  const AurexPlayerLogo({
    super.key,
    required this.size,
    this.cornerFactor = 0.2237,
    this.shape = AurexLogoShape.squircle,
    this.dark,
  });

  @override
  Widget build(BuildContext context) {
    final isDark = dark ?? (Theme.of(context).brightness == Brightness.dark);
    return _clipLogo(
      size: size,
      cornerFactor: cornerFactor,
      shape: shape,
      child: CustomPaint(
        size: Size.square(size),
        painter: _AurexPlayerLogoPainter(isDark: isDark, shape: shape),
      ),
    );
  }
}

Widget _clipLogo({
  required double size,
  required double cornerFactor,
  required AurexLogoShape shape,
  required Widget child,
}) {
  Widget clipped;
  switch (shape) {
    case AurexLogoShape.circle:
      clipped = ClipOval(child: child);
      break;
    case AurexLogoShape.squircle:
      clipped = ClipPath(clipper: _SquircleClipper(), child: child);
      break;
    case AurexLogoShape.teardrop:
      clipped = ClipRRect(
        borderRadius: BorderRadius.only(
          topLeft: Radius.circular(size * 0.5),
          topRight: Radius.circular(size * 0.5),
          bottomLeft: Radius.circular(size * 0.5),
          bottomRight: Radius.circular(size * 0.14),
        ),
        child: child,
      );
      break;
    case AurexLogoShape.roundedSquare:
      clipped = ClipRRect(
        borderRadius: BorderRadius.circular(size * cornerFactor),
        child: child,
      );
      break;
  }
  return RepaintBoundary(child: clipped);
}

class _SquircleClipper extends CustomClipper<Path> {
  @override
  Path getClip(Size size) {
    return ContinuousRectangleBorder(
      borderRadius: BorderRadius.circular(size.shortestSide * 0.44),
    ).getOuterPath(Offset.zero & size);
  }

  @override
  bool shouldReclip(covariant CustomClipper<Path> oldClipper) => false;
}

void _paintAurexBackground(
  Canvas canvas,
  Size size,
  double u,
  Offset Function(double, double) pt,
  bool isDark,
) {
  final px = size.shortestSide;
  final rect = Offset.zero & size;

  canvas.drawRect(
    rect,
    Paint()
      ..shader = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        stops: isDark ? const [0.0, 0.48, 1.0] : const [0.0, 0.46, 1.0],
        colors: isDark
            ? const [Color(0xFF163268), Color(0xFF0C1A3D), Color(0xFF1C1044)]
            : const [Color(0xFF66C8FF), Color(0xFF1A7DFF), Color(0xFF5A36E6)],
      ).createShader(rect),
  );

  void drawRadial(
    Offset center,
    double radius,
    List<Color> colors,
    List<double> stops,
  ) {
    final r = radius.clamp(1.0, double.infinity);
    canvas.drawRect(
      rect,
      Paint()
        ..shader = RadialGradient(
          center: Alignment(
            (center.dx / size.width) * 2 - 1,
            (center.dy / size.height) * 2 - 1,
          ),
          radius: r / px,
          colors: colors,
          stops: stops,
        ).createShader(rect),
    );
  }

  if (isDark) {
    drawRadial(
      pt(24, 16),
      70 * u,
      const [Color(0x4A38BDF8), Color(0x1438BDF8), Color(0x0038BDF8)],
      const [0.0, 0.55, 1.0],
    );
    drawRadial(
      pt(12, 100),
      62 * u,
      const [Color(0x552CF0D6), Color(0x1A2CF0D6), Color(0x002CF0D6)],
      const [0.0, 0.5, 1.0],
    );
    drawRadial(
      pt(96, 24),
      48 * u,
      const [Color(0x488B5CF6), Color(0x008B5CF6)],
      const [0.0, 1.0],
    );
  } else {
    drawRadial(
      pt(22, 12),
      74 * u,
      const [Color(0x6BFFFFFF), Color(0x1AFFFFFF), Color(0x00FFFFFF)],
      const [0.0, 0.55, 1.0],
    );
    drawRadial(
      pt(6, 104),
      62 * u,
      const [Color(0x9E2CF0D6), Color(0x332CF0D6), Color(0x002CF0D6)],
      const [0.0, 0.5, 1.0],
    );
    drawRadial(
      pt(100, 22),
      46 * u,
      const [Color(0x61C58BFF), Color(0x00C58BFF)],
      const [0.0, 1.0],
    );
  }

  canvas.drawRect(
    rect,
    Paint()
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.6, 1.0],
        colors: isDark
            ? const [Color(0x00020617), Color(0x14020617), Color(0x66020617)]
            : const [Color(0x0006103A), Color(0x0806103A), Color(0x4D06103A)],
      ).createShader(rect),
  );
}

class _AurexLogoPainter extends CustomPainter {
  final bool isDark;
  final AurexLogoShape shape;

  const _AurexLogoPainter({required this.isDark, required this.shape});

  @override
  void paint(Canvas canvas, Size size) {
    final u = size.shortestSide / 72.0;
    double raw(double v) => (v - 18.0) * u;
    Offset bgPt(double xv, double yv) => Offset(raw(xv), raw(yv));

    _paintAurexBackground(canvas, size, u, bgPt, isDark);

    // Per-shape optical centering offset in 108x108 adaptive units
    final (double dx, double dy) = switch (shape) {
      AurexLogoShape.circle => (0.0, 0.0),
      AurexLogoShape.squircle => (0.0, 2.3),
      AurexLogoShape.roundedSquare => (0.0, 2.5),
      AurexLogoShape.teardrop => (1.2, 2.0),
    };
    double x(double v) => raw(v + dx);
    double y(double v) => raw(v + dy);
    Offset pt(double xv, double yv) => Offset(x(xv), y(yv));

    // Optically centered geometry in 108x108 adaptive viewport
    // (radial reach from center: apex 26.0dp, bottom feet 25.74dp)
    const ax = 54.0, ay = 32.8;
    const lx = 38.8, ly = 68.4;
    const rx = 69.2, ry = 68.4;
    const sw = 9.6;
    const ox = 54.0, oy = 59.4;
    const orbR = 5.3;

    // Soft layered drop shadow (two round-capped lines to avoid Impeller acute-join seam)
    final shadowColor = isDark ? const Color(0x14020617) : const Color(0x0D050E6E);
    final shL = pt(lx, ly + 2.2);
    final shA = pt(ax, ay + 2.2);
    final shR = pt(rx, ry + 2.2);
    final shadowCenter = pt(ox, oy + 2.2);
    for (var i = 0; i <= 6; i++) {
      final sp = Paint()
        ..color = shadowColor
        ..style = PaintingStyle.stroke
        ..strokeWidth = (sw + 0.92 * i) * u
        ..strokeCap = StrokeCap.round;
      canvas.drawLine(shL, shA, sp);
      canvas.drawLine(shA, shR, sp);
      canvas.drawCircle(
        shadowCenter,
        (orbR + 0.92 * i * 0.5) * u,
        Paint()..color = shadowColor,
      );
    }

    // Main frosted-glass lambda body: two separate StrokeCap.round lines with
    // opaque vertical gradient so the apex cap is 100% circular with zero Impeller cut.
    final bodyPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = sw * u
      ..strokeCap = StrokeCap.round
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.55, 1.0],
        colors: isDark
            ? const [Color(0xFFF6FBFF), Color(0xFFD4ECFF), Color(0xFFA4D2FF)]
            : const [Color(0xFFFFFFFF), Color(0xFFEEF8FF), Color(0xFFC5E3FF)],
      ).createShader(Rect.fromLTRB(x(30), y(ay - sw / 2), x(78), y(ly + sw / 2)));
    canvas.drawLine(pt(lx, ly), pt(ax, ay), bodyPaint);
    canvas.drawLine(pt(ax, ay), pt(rx, ry), bodyPaint);

    // Floating aqua orb outer halo
    final orbCenter = pt(ox, oy);
    final orbHaloR = ((orbR + (isDark ? 3.1 : 2.6)) * u).clamp(1.0, double.infinity);
    canvas.drawCircle(
      orbCenter,
      orbHaloR,
      Paint()
        ..shader = RadialGradient(
          stops: const [0.0, 0.52, 0.70, 1.0],
          colors: [
            const Color(0x003CF2DC),
            const Color(0x003CF2DC),
            isDark ? const Color(0x523CF2DC) : const Color(0x383CF2DC),
            const Color(0x003CF2DC),
          ],
        ).createShader(Rect.fromCircle(center: orbCenter, radius: orbHaloR)),
    );

    // Floating aqua orb + specular highlight
    final orbFillRect = Rect.fromCircle(
      center: pt(ox - 1.75, oy - 2.1),
      radius: (orbR * 1.55 * u).clamp(1.0, double.infinity),
    );
    canvas.drawCircle(
      orbCenter,
      orbR * u,
      Paint()
        ..shader = const RadialGradient(
          stops: [0.0, 0.28, 0.72, 1.0],
          colors: [
            Color(0xFFFFFFFF),
            Color(0xFFA6FFF0),
            Color(0xFF25D8D0),
            Color(0xFF0FA7C4),
          ],
        ).createShader(orbFillRect),
    );
    canvas.drawCircle(
      pt(ox - 1.65, oy - 2.0),
      1.08 * u,
      Paint()..color = const Color(0xF5FFFFFF),
    );

    // Left white gradient specular rim (kept cleanly below the apex curve)
    final rimLStart = pt(36.6, 64.5);
    final rimLEnd = pt(49.4, 34.8);
    canvas.drawLine(
      rimLStart,
      rimLEnd,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.05 * u
        ..strokeCap = StrokeCap.round
        ..shader = ui.Gradient.linear(
          rimLStart,
          rimLEnd,
          isDark
              ? const [Color(0x00FFFFFF), Color(0xE6FFFFFF), Color(0xFFFFFFFF)]
              : const [Color(0x00FFFFFF), Color(0xD9FFFFFF), Color(0xF2FFFFFF)],
          const [0.0, 0.4, 1.0],
        ),
    );

    // Right aqua gradient specular rim
    final rimRStart = pt(58.6, 35.2);
    final rimREnd = pt(71.5, 65.2);
    canvas.drawLine(
      rimRStart,
      rimREnd,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.0 * u
        ..strokeCap = StrokeCap.round
        ..shader = ui.Gradient.linear(
          rimRStart,
          rimREnd,
          isDark
              ? const [Color(0x009FEFFF), Color(0x739FEFFF), Color(0xCC9FEFFF)]
              : const [Color(0x009FEFFF), Color(0x599FEFFF), Color(0xB39FEFFF)],
          const [0.0, 0.5, 1.0],
        ),
    );
  }

  @override
  bool shouldRepaint(covariant _AurexLogoPainter oldDelegate) =>
      oldDelegate.isDark != isDark || oldDelegate.shape != shape;
}

class _AurexPlayerLogoPainter extends CustomPainter {
  final bool isDark;
  final AurexLogoShape shape;

  const _AurexPlayerLogoPainter({required this.isDark, required this.shape});

  @override
  void paint(Canvas canvas, Size size) {
    final u = size.shortestSide / 72.0;
    double raw(double v) => (v - 18.0) * u;
    Offset bgPt(double xv, double yv) => Offset(raw(xv), raw(yv));

    _paintAurexBackground(canvas, size, u, bgPt, isDark);

    // Per-shape optical centering offset in 108x108 adaptive units
    final (double dx, double dy) = switch (shape) {
      AurexLogoShape.circle => (0.0, 0.0),
      AurexLogoShape.squircle => (-3.8, 0.0),
      AurexLogoShape.roundedSquare => (-4.0, 0.0),
      AurexLogoShape.teardrop => (-2.8, 1.0),
    };
    double x(double v) => raw(v + dx);
    double y(double v) => raw(v + dy);
    Offset pt(double xv, double yv) => Offset(x(xv), y(yv));

    // Optically centered equilateral Play triangle (all 3 corners 25.8dp from center)
    const tlx = 43.3, tly = 35.47;
    const blx = 43.3, bly = 72.53;
    const rvx = 75.4, rvy = 54.0;
    const sw = 8.8;
    const ox = 53.4, oy = 54.0;
    const orbR = 5.1;

    final shadowColor = isDark ? const Color(0x14020617) : const Color(0x0D050E6E);
    final shTL = pt(tlx, tly + 2.2);
    final shBL = pt(blx, bly + 2.2);
    final shRV = pt(rvx, rvy + 2.2);
    final shadowCenter = pt(ox, oy + 2.2);
    for (var i = 0; i <= 5; i++) {
      final sp = Paint()
        ..color = shadowColor
        ..style = PaintingStyle.stroke
        ..strokeWidth = (sw + 0.95 * i) * u
        ..strokeCap = StrokeCap.round;
      canvas.drawLine(shTL, shBL, sp);
      canvas.drawLine(shBL, shRV, sp);
      canvas.drawLine(shRV, shTL, sp);
      canvas.drawCircle(
        shadowCenter,
        (orbR + 0.95 * i * 0.5) * u,
        Paint()..color = shadowColor,
      );
    }

    // Frosted-glass Play triangle (3 separate round-capped sides = zero corner notch)
    final bodyPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = sw * u
      ..strokeCap = StrokeCap.round
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.55, 1.0],
        colors: isDark
            ? const [Color(0xFFF6FBFF), Color(0xFFD4ECFF), Color(0xFFA4D2FF)]
            : const [Color(0xFFFFFFFF), Color(0xFFEEF8FF), Color(0xFFC5E3FF)],
      ).createShader(Rect.fromLTRB(x(35), y(31), x(80), y(77)));
    final pTL = pt(tlx, tly);
    final pBL = pt(blx, bly);
    final pRV = pt(rvx, rvy);
    canvas.drawLine(pTL, pBL, bodyPaint);
    canvas.drawLine(pBL, pRV, bodyPaint);
    canvas.drawLine(pRV, pTL, bodyPaint);

    // Floating aqua orb outer halo
    final orbCenter = pt(ox, oy);
    final orbHaloR = ((orbR + (isDark ? 3.1 : 2.7)) * u).clamp(1.0, double.infinity);
    canvas.drawCircle(
      orbCenter,
      orbHaloR,
      Paint()
        ..shader = RadialGradient(
          stops: const [0.0, 0.52, 0.70, 1.0],
          colors: [
            const Color(0x003CF2DC),
            const Color(0x003CF2DC),
            isDark ? const Color(0x523CF2DC) : const Color(0x383CF2DC),
            const Color(0x003CF2DC),
          ],
        ).createShader(Rect.fromCircle(center: orbCenter, radius: orbHaloR)),
    );

    // Floating aqua orb + specular dot
    final orbFillRect = Rect.fromCircle(
      center: pt(ox - 1.7, oy - 2.0),
      radius: (orbR * 1.55 * u).clamp(1.0, double.infinity),
    );
    canvas.drawCircle(
      orbCenter,
      orbR * u,
      Paint()
        ..shader = const RadialGradient(
          stops: [0.0, 0.28, 0.72, 1.0],
          colors: [
            Color(0xFFFFFFFF),
            Color(0xFFA6FFF0),
            Color(0xFF25D8D0),
            Color(0xFF0FA7C4),
          ],
        ).createShader(orbFillRect),
    );
    canvas.drawCircle(
      pt(ox - 1.6, oy - 1.9),
      1.05 * u,
      Paint()..color = const Color(0xF5FFFFFF),
    );

    // Left vertical white specular rim
    final rimLStart = pt(40.1, 39.2);
    final rimLEnd = pt(40.1, 68.8);
    canvas.drawLine(
      rimLStart,
      rimLEnd,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.05 * u
        ..strokeCap = StrokeCap.round
        ..shader = ui.Gradient.linear(
          rimLStart,
          rimLEnd,
          isDark
              ? const [Color(0xFFFFFFFF), Color(0xE6FFFFFF), Color(0x00FFFFFF)]
              : const [Color(0xF2FFFFFF), Color(0xD9FFFFFF), Color(0x00FFFFFF)],
          const [0.0, 0.55, 1.0],
        ),
    );

    // Bottom-right aqua specular rim
    final rimBStart = pt(48.8, 72.9);
    final rimBEnd = pt(72.6, 59.1);
    canvas.drawLine(
      rimBStart,
      rimBEnd,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.0 * u
        ..strokeCap = StrokeCap.round
        ..shader = ui.Gradient.linear(
          rimBStart,
          rimBEnd,
          isDark
              ? const [Color(0xCC9FEFFF), Color(0x739FEFFF), Color(0x009FEFFF)]
              : const [Color(0xB39FEFFF), Color(0x599FEFFF), Color(0x009FEFFF)],
          const [0.0, 0.55, 1.0],
        ),
    );
  }

  @override
  bool shouldRepaint(covariant _AurexPlayerLogoPainter oldDelegate) =>
      oldDelegate.isDark != isDark || oldDelegate.shape != shape;
}
