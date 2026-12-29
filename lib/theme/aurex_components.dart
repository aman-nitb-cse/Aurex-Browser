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

class _LiquidLensPainter extends CustomPainter {
  static final Paint _shaderPaint = Paint();
  final ui.FragmentShader? shader;
  final ui.Image? itemsTex;
  final Size lensHalf;
  final Offset lensCenterInItems;
  final Size itemsSize;
  final double lensAmt;
  final double velocity;
  final bool dark;
  final Color tint;

  const _LiquidLensPainter({
    required this.shader,
    required this.itemsTex,
    required this.lensHalf,
    required this.lensCenterInItems,
    required this.itemsSize,
    required this.lensAmt,
    required this.velocity,
    required this.dark,
    required this.tint,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 1 || size.height <= 1 || lensAmt <= 0.004) return;
    final sh = shader;
    final tex = itemsTex;
    if (sh != null && tex != null) {
      sh
        ..setFloat(0, size.width)
        ..setFloat(1, size.height)
        ..setFloat(2, lensHalf.width)
        ..setFloat(3, lensHalf.height)
        ..setFloat(4, lensCenterInItems.dx)
        ..setFloat(5, lensCenterInItems.dy)
        ..setFloat(6, itemsSize.width)
        ..setFloat(7, itemsSize.height)
        ..setFloat(8, lensAmt)
        ..setFloat(9, velocity)
        ..setFloat(10, dark ? 1.0 : 0.0)
        ..setFloat(11, tint.r)
        ..setFloat(12, tint.g)
        ..setFloat(13, tint.b)
        ..setImageSampler(0, tex);
      _shaderPaint.shader = sh;
      canvas.drawRect(Offset.zero & size, _shaderPaint);
      return;
    }

    // Ultra-clean pure-Canvas fallback if texture is still capturing on frame 0
    _drawAurexGlassLens(
      canvas,
      cx: size.width * 0.5,
      cy: size.height * 0.5,
      w: lensHalf.width * 2,
      h: lensHalf.height * 2,
      amount: lensAmt,
      dark: dark,
    );
  }

  @override
  bool shouldRepaint(covariant _LiquidLensPainter old) =>
      old.shader != shader ||
      old.itemsTex != itemsTex ||
      old.lensHalf != lensHalf ||
      old.lensCenterInItems != lensCenterInItems ||
      old.itemsSize != itemsSize ||
      (old.lensAmt - lensAmt).abs() > 0.002 ||
      (old.velocity - velocity).abs() > 0.005 ||
      old.dark != dark ||
      old.tint != tint;
}




/// Signature Aurex Browser iOS 26/27 Liquid Glass Lens Switch (`Components.kt` `GlassToggle`).
class GlassToggle extends StatefulWidget {
  final bool value;
  final ValueChanged<bool>? onChanged;
  final bool haptic;
  final bool deferred;

  const GlassToggle({
    super.key,
    required this.value,
    this.onChanged,
    this.haptic = true,
    this.deferred = false,
  });

  @override
  State<GlassToggle> createState() => _GlassToggleState();
}

class _GlassToggleState extends State<GlassToggle> with TickerProviderStateMixin {
  late final AnimationController _slideCtrl;
  late final AnimationController _pressCtrl;
  late final Listenable _mergedAnim;
  bool _dragging = false;
  double _dragStartVal = 0.0;

  static const _toggleSpring = SpringDescription(mass: 1.0, stiffness: 520.0, damping: 38.0);

  @override
  void initState() {
    super.initState();
    _slideCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.value ? 1.0 : 0.0,
    );
    _pressCtrl = AnimationController(
      vsync: this,
      duration: AurexMotion.toggle,
      reverseDuration: AurexMotion.toggle,
    );
    _mergedAnim = Listenable.merge(<Listenable>[_slideCtrl, _pressCtrl]);
  }

  void _springTo(double target, [double velocity = 0.0]) {
    final sim = SpringSimulation(_toggleSpring, _slideCtrl.value, target, velocity);
    _slideCtrl.animateWith(sim);
  }

  @override
  void didUpdateWidget(covariant GlassToggle oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.value != widget.value && !_dragging) {
      _springTo(widget.value ? 1.0 : 0.0);
    }
  }

  @override
  void dispose() {
    _slideCtrl.dispose();
    _pressCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTapDown: (_) => _pressCtrl.forward(),
      onTapUp: (_) => _pressCtrl.reverse(),
      onTapCancel: () => _pressCtrl.reverse(),
      onTap: () {
        if (widget.haptic) AurexHaptics.toggle(!widget.value);
        widget.onChanged?.call(!widget.value);
      },
      onHorizontalDragStart: (_) {
        _dragging = true;
        _dragStartVal = _slideCtrl.value;
        _slideCtrl.stop();
        _pressCtrl.forward();
      },
      onHorizontalDragUpdate: (d) {
        if (!_dragging) return;
        final next = (_slideCtrl.value + d.delta.dx / 22.0).clamp(0.0, 1.0);
        if ((next >= 0.5) != (_slideCtrl.value >= 0.5)) {
          AurexHaptics.tick();
        }
        _slideCtrl.value = next;
      },
      onHorizontalDragEnd: (d) {
        if (!_dragging) return;
        _dragging = false;
        _pressCtrl.reverse();
        final vx = d.velocity.pixelsPerSecond.dx;
        final nextOn = vx.abs() > 140 ? (vx > 0) : (_slideCtrl.value >= 0.5);
        if (widget.deferred && nextOn != widget.value) {
          // Wait for async verification (e.g. fingerprint prompt) before committing thumb position
          _springTo(widget.value ? 1.0 : 0.0);
          widget.onChanged?.call(nextOn);
        } else {
          _springTo(nextOn ? 1.0 : 0.0, (vx / 60.0).clamp(-4.0, 4.0));
          if (nextOn != widget.value) {
            if (widget.haptic) AurexHaptics.toggle(nextOn);
            widget.onChanged?.call(nextOn);
          } else if ((_dragStartVal >= 0.5) != nextOn) {
            AurexHaptics.tick();
          }
        }
      },
      onHorizontalDragCancel: () {
        if (!_dragging) return;
        _dragging = false;
        _pressCtrl.reverse();
        _springTo(widget.value ? 1.0 : 0.0);
      },
      child: SizedBox(
        width: 51,
        height: 31,
        child: AnimatedBuilder(
          animation: _mergedAnim,
          builder: (_, __) => CustomPaint(
            painter: _GlassTogglePainter(
              progress: _slideCtrl.value.clamp(0.0, 1.0),
              press: _pressCtrl.value.clamp(0.0, 1.0),
              dark: p.dark,
            ),
          ),
        ),
      ),
    );
  }
}

class _GlassTogglePainter extends CustomPainter {
  static final Paint _fillPaint = Paint();
  static final Paint _whitePaint = Paint()..color = Colors.white;
  final double progress;
  final double press;
  final bool dark;

  const _GlassTogglePainter({
    required this.progress,
    required this.press,
    required this.dark,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final pc = progress.clamp(0.0, 1.0);
    final lensAmt = math.max(press.clamp(0.0, 1.0), math.sin(math.pi * pc).clamp(0.0, 1.0) * 0.90);
    final onColor = dark ? const Color(0xFF30D158) : const Color(0xFF34C759);
    final offTrack = const Color(0xFF787880).withValues(alpha: dark ? 0.36 : 0.24);
    final trackColor = Color.lerp(offTrack, onColor, pc)!;

    final w = size.width;
    final h = size.height;
    canvas.drawRRect(
      RRect.fromRectAndRadius(Offset.zero & size, Radius.circular(h * 0.5)),
      _fillPaint..color = trackColor,
    );

    const pillW = 33.0;
    const pillH = 27.0;
    const inset = 2.0;
    final cx = inset + pillW * 0.5 + (w - inset * 2.0 - pillW) * pc;
    final cy = h * 0.5;
    final sh = (1.0 - lensAmt * 0.6).clamp(0.0, 1.0);

    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(cx - pillW * 0.5 - 0.5, cy - pillH * 0.5 + 1.4, pillW + 1.0, pillH + 0.5),
        const Radius.circular(pillH * 0.5),
      ),
      _fillPaint..color = Colors.black.withValues(alpha: 0.13 * sh),
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(cx - pillW * 0.5 - 0.5, cy - pillH * 0.5 - 0.5, pillW + 1.0, pillH + 1.0),
        const Radius.circular(pillH * 0.5),
      ),
      _fillPaint..color = Colors.black.withValues(alpha: 0.06 * sh),
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(cx - pillW * 0.5, cy - pillH * 0.5, pillW, pillH),
        const Radius.circular(pillH * 0.5),
      ),
      _whitePaint,
    );

    if (lensAmt > 0.01) {
      final lw = pillW + 11.0 * lensAmt;
      final lh = pillH + 7.0 * lensAmt;
      final loX = lw * 0.5 - 2.0;
      final hiX = math.max(loX, w - lw * 0.5 + 2.0);
      final lcx = cx.clamp(loX, hiX);
      _drawAurexGlassLens(canvas, cx: lcx, cy: cy, w: lw, h: lh, amount: lensAmt, dark: dark);
    }
  }

  @override
  bool shouldRepaint(covariant _GlassTogglePainter old) =>
      old.progress != progress || old.press != press || old.dark != dark;
}

/// Signature Aurex Browser Liquid-Glass Lens Slider (`Components.kt` `GlassSlider`).
class GlassSlider extends StatefulWidget {
  final double value;
  final double min;
  final double max;
  final int? divisions;
  final Color? accent;
  final double bufferedFraction;
  final double? sponsorStart;
  final double? sponsorEnd;
  final double thumbSize;
  final ValueChanged<double> onChanged;
  final ValueChanged<double>? onChangeEnd;

  const GlassSlider({
    super.key,
    required this.value,
    required this.onChanged,
    this.min = 0.0,
    this.max = 1.0,
    this.divisions,
    this.accent,
    this.bufferedFraction = 0.0,
    this.sponsorStart,
    this.sponsorEnd,
    this.thumbSize = 21.0,
    this.onChangeEnd,
  });

  @override
  State<GlassSlider> createState() => _GlassSliderState();
}

class _GlassSliderState extends State<GlassSlider> with SingleTickerProviderStateMixin {
  late final AnimationController _growCtrl;
  int _lastBucket = -99999;

  @override
  void initState() {
    super.initState();
    _growCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 170),
      reverseDuration: const Duration(milliseconds: 220),
    );
  }

  @override
  void dispose() {
    _growCtrl.dispose();
    super.dispose();
  }

  double get _span => (widget.max - widget.min).abs() < 1e-6 ? 1.0 : (widget.max - widget.min);

  void _updateFromLocalX(double x, double width, {required bool emitTick}) {
    final pad = math.min(22.0, width * 0.16).clamp(10.0, 22.0);
    final usable = (width - pad * 2.0).clamp(1.0, 9999.0);
    var frac = ((x - pad) / usable).clamp(0.0, 1.0);
    if (widget.divisions != null && widget.divisions! > 0) {
      final d = widget.divisions!;
      final bucket = (frac * d).round().clamp(0, d);
      frac = bucket / d;
      if (emitTick && bucket != _lastBucket) {
        _lastBucket = bucket;
        if (bucket == 0 || bucket == d) {
          AurexHaptics.boundary();
        } else {
          AurexHaptics.scroll();
        }
      }
    } else if (emitTick) {
      final bucket = (frac * 20).round();
      if (bucket != _lastBucket) {
        _lastBucket = bucket;
        if (bucket == 0 || bucket == 20) {
          AurexHaptics.boundary();
        } else {
          AurexHaptics.scroll();
        }
      }
    }
    final nextVal = (widget.min + frac * _span).clamp(widget.min, widget.max);
    widget.onChanged(nextVal);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final frac = ((widget.value - widget.min) / _span).clamp(0.0, 1.0);

    return LayoutBuilder(
      builder: (context, constraints) {
        final w = constraints.maxWidth;
        return GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTapUp: (d) {
            _updateFromLocalX(d.localPosition.dx, w, emitTick: true);
            widget.onChangeEnd?.call(widget.value);
          },
          onTapCancel: () {
            _growCtrl.reverse();
          },
          onHorizontalDragStart: (d) {
            _lastBucket = -99999;
            _growCtrl.forward();
            AurexHaptics.dragStart();
            _updateFromLocalX(d.localPosition.dx, w, emitTick: false);
          },
          onHorizontalDragUpdate: (d) {
            _updateFromLocalX(d.localPosition.dx, w, emitTick: true);
          },
          onHorizontalDragEnd: (_) {
            AurexHaptics.dragEnd();
            _growCtrl.reverse();
            widget.onChangeEnd?.call(widget.value);
          },
          onHorizontalDragCancel: () {
            _growCtrl.reverse();
          },
          child: SizedBox(
            width: w,
            height: 44,
            child: AnimatedBuilder(
              animation: _growCtrl,
              builder: (_, __) => CustomPaint(
                painter: _GlassSliderPainter(
                  fraction: frac,
                  grow: AurexMotion.easeApple.transform(_growCtrl.value).clamp(0.0, 1.0),
                  dark: p.dark,
                  accent: widget.accent ?? Theme.of(context).colorScheme.primary,
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

class _GlassSliderPainter extends CustomPainter {
  static final Paint _fillPaint = Paint();
  final double fraction;
  final double grow;
  final bool dark;
  final Color accent;

  const _GlassSliderPainter({
    required this.fraction,
    required this.grow,
    required this.dark,
    required this.accent,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final ga = grow.clamp(0.0, 1.0);
    final pad = math.min(22.0, size.width * 0.16).clamp(10.0, 22.0);
    final usable = (size.width - pad * 2.0).clamp(1.0, 9999.0);
    final cy = size.height * 0.5;
    final thumbX = pad + usable * fraction;
    const barH = 6.0;
    final trackL = pad;
    final trackR = math.max(trackL + 1.0, size.width - pad);
    const barR = Radius.circular(barH * 0.5);

    final trackGrey = dark
        ? Colors.white.withValues(alpha: 0.24)
        : const Color(0xFF0F172A).withValues(alpha: 0.14);

    canvas.drawRRect(
      RRect.fromRectAndRadius(Rect.fromLTWH(trackL, cy - barH * 0.5, trackR - trackL, barH), barR),
      _fillPaint..color = trackGrey,
    );
    final fillW = (thumbX - trackL).clamp(0.0, trackR - trackL);
    if (fillW > 0.1) {
      canvas.drawRRect(
        RRect.fromRectAndRadius(Rect.fromLTWH(trackL, cy - barH * 0.5, fillW, barH), barR),
        _fillPaint..color = accent,
      );
    }

    const restW = 30.0;
    const restH = 20.0;
    const lensW = 42.0;
    const lensH = 32.0;
    final w = restW + (lensW - restW) * grow;
    final h = restH + (lensH - restH) * grow;
    final left = thumbX - w * 0.5;

    final flareLen = 10.0 * ga;
    if (ga > 0.02 && left - trackL > flareLen) {
      final fh = barH * (1.0 + 0.95 * ga);
      final x0 = left - flareLen;
      final bulge = Path()
        ..moveTo(x0, cy - barH * 0.5)
        ..cubicTo(
          x0 + flareLen * 0.55,
          cy - barH * 0.5,
          left - flareLen * 0.30,
          cy - fh * 0.5,
          left + 2.0,
          cy - fh * 0.5,
        )
        ..lineTo(left + 2.0, cy + fh * 0.5)
        ..cubicTo(
          left - flareLen * 0.30,
          cy + fh * 0.5,
          x0 + flareLen * 0.55,
          cy + barH * 0.5,
          x0,
          cy + barH * 0.5,
        )
        ..close();
      canvas.drawPath(bulge, _fillPaint..color = accent);
    }

    final restA = (1.0 - ga).clamp(0.0, 1.0);
    if (restA > 0.01) {
      final rl = thumbX - w * 0.5;
      final rt = cy - h * 0.5;
      final rr = Radius.circular(h * 0.5);
      canvas.drawRRect(
        RRect.fromRectAndRadius(Rect.fromLTWH(rl - 0.5, rt + 1.5, w + 1.0, h + 0.5), rr),
        _fillPaint..color = Colors.black.withValues(alpha: 0.14 * restA),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(Rect.fromLTWH(rl - 0.6, rt - 0.6, w + 1.2, h + 1.2), rr),
        _fillPaint..color = Colors.black.withValues(alpha: (dark ? 0.08 : 0.15) * restA),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(Rect.fromLTWH(rl, rt, w, h), rr),
        _fillPaint..color = Colors.white.withValues(alpha: restA),
      );
      canvas.drawCircle(Offset(thumbX, cy), 2.2, _fillPaint..color = accent.withValues(alpha: restA));
    }

    if (ga > 0.02) {
      final lensRRect = RRect.fromRectAndRadius(
        Rect.fromLTWH(left, cy - h * 0.5, w, h),
        Radius.circular(h * 0.5),
      );
      canvas.save();
      canvas.clipRRect(lensRRect);
      final mh = barH * (1.0 + 0.45 * ga);
      canvas.drawRRect(
        RRect.fromRectAndRadius(Rect.fromLTWH(left, cy - mh * 0.5, w, mh), Radius.circular(mh * 0.5)),
        _fillPaint..color = trackGrey.withValues(alpha: trackGrey.a * ga),
      );
      final fw = (thumbX - left).clamp(0.0, w);
      canvas.drawRect(
        Rect.fromLTWH(left, cy - mh * 0.5, fw, mh),
        _fillPaint..color = accent.withValues(alpha: ga),
      );
      canvas.restore();
    }

    _drawAurexGlassLens(canvas, cx: thumbX, cy: cy, w: w, h: h, amount: ga, dark: dark);
  }

  @override
  bool shouldRepaint(covariant _GlassSliderPainter old) =>
      old.fraction != fraction || old.grow != grow || old.dark != dark || old.accent != accent;
}

/// Signature Aurex Browser `GlassSegmented` Control (`Components.kt` `GlassSegmented`).
/// Apple iOS 27 Interactive 3D Liquid Glass Segmented Control:
/// Shares the exact same GPU optical magnifying droplet (`shaders/liquid_lens.frag`),
/// finger slide/drag support, and taut zero-bounce Apple spring physics as `AurexLiquidDockBar`.
class GlassSegmented extends StatefulWidget {
  final List<String> options;
  final int selected;
  final ValueChanged<int> onSelect;
  final Color accent;
  final double height;
  final double? fontSize;
  final bool compact;

  const GlassSegmented({
    super.key,
    required this.options,
    required this.selected,
    required this.onSelect,
    required this.accent,
    this.height = 40.0,
    this.fontSize,
    this.compact = false,
  });

  @override
  State<GlassSegmented> createState() => _GlassSegmentedState();
}

class _GlassSegmentedState extends State<GlassSegmented>
    with TickerProviderStateMixin {
  final GlobalKey _itemsBoundaryKey = GlobalKey();

  late final Ticker _ticker;
  late final AnimationController _lensCtrl;
  final ValueNotifier<int> _frameTick = ValueNotifier<int>(0);
  late final Listenable _animListenable;

  ui.FragmentShader? _shader;
  ui.Image? _itemsTex;
  bool _capturing = false;
  bool _needsRecapture = true;
  Brightness? _lastBrightness;

  late double _posX;
  double _velX = 0.0;
  double _targetX = 0.0;
  double _smoothVel = 0.0;
  Duration _lastTickElapsed = Duration.zero;

  bool _isPressed = false;
  bool _isDragging = false;
  double _downLocalX = 0.0;
  int _downIdx = 0;
  int _lastTickedIdx = 0;
  int? _activePointer;
  Timer? _tapSettleTimer;

  double _barWidth = 220.0;
  static const double _shadowMargin = 14.0;

  double get _pad => widget.compact ? 2.5 : 3.5;

  @override
  void initState() {
    super.initState();
    final int clamped = widget.selected.clamp(0, math.max<int>(0, widget.options.length - 1)).toInt();
    _posX = clamped.toDouble();
    _targetX = _posX;
    _lastTickedIdx = clamped;

    _lensCtrl = AnimationController(
      vsync: this,
      value: 0.0,
      duration: AurexMotion.toggle,
      reverseDuration: AurexMotion.toggle,
    );
    _animListenable = Listenable.merge(<Listenable>[_lensCtrl, _frameTick]);

    _ticker = createTicker(_onPhysicsTick);
    _initShader();
  }

  void _initShader() {
    final prog = AurexLiquidDockBar._program;
    if (prog != null) {
      _shader = prog.fragmentShader();
      return;
    }
    AurexLiquidDockBar.prewarm().then((_) {
      if (!mounted) return;
      final loaded = AurexLiquidDockBar._program;
      if (loaded != null && _shader == null) {
        _shader = loaded.fragmentShader();
        _frameTick.value = _frameTick.value + 1;
      }
    });
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final b = Theme.of(context).brightness;
    if (_lastBrightness != null && _lastBrightness != b) {
      _needsRecapture = true;
    }
    _lastBrightness = b;
  }

  @override
  void didUpdateWidget(covariant GlassSegmented oldWidget) {
    super.didUpdateWidget(oldWidget);
    final int next = widget.selected.clamp(0, math.max<int>(0, widget.options.length - 1)).toInt();
    if (oldWidget.selected != widget.selected) {
      if (!_isDragging) {
        _targetX = next.toDouble();
        _ensureTickerRunning();
      }
      _needsRecapture = true;
    } else if (oldWidget.options.length != widget.options.length) {
      _needsRecapture = true;
    }
  }

  @override
  void dispose() {
    _tapSettleTimer?.cancel();
    _ticker.dispose();
    _lensCtrl.dispose();
    _frameTick.dispose();
    _shader?.dispose();
    _itemsTex?.dispose();
    super.dispose();
  }

  void _ensureTickerRunning() {
    if (!_ticker.isActive) {
      _lastTickElapsed = Duration.zero;
      _ticker.start();
    }
  }

  void _onPhysicsTick(Duration elapsed) {
    if (!mounted) return;
    double dt;
    if (_lastTickElapsed == Duration.zero) {
      dt = 1.0 / 120.0;
    } else {
      dt = (elapsed - _lastTickElapsed).inMicroseconds / 1000000.0;
      if (dt <= 0.0) dt = 1.0 / 120.0;
      if (dt > 0.04) dt = 0.04;
    }
    _lastTickElapsed = elapsed;

    final double stiffness = _isDragging ? 900.0 : 540.0;
    final double damping = _isDragging ? 57.0 : 43.0;

    final force = (_targetX - _posX) * stiffness;
    _velX += (force - _velX * damping) * dt;
    _posX += _velX * dt;

    final targetSmoothVel = (_velX / 8.0).clamp(-1.0, 1.0);
    _smoothVel += (targetSmoothVel - _smoothVel) * (1.0 - math.exp(-dt * 26.0));

    if (_isDragging && widget.options.isNotEmpty) {
      final hoverIdx = _posX.round().clamp(0, widget.options.length - 1);
      if (hoverIdx != _lastTickedIdx) {
        _lastTickedIdx = hoverIdx;
        AurexHaptics.scroll();
      }
    }

    final settled = !_isDragging &&
        (_targetX - _posX).abs() < 0.0018 &&
        _velX.abs() < 0.015 &&
        _smoothVel.abs() < 0.01;

    if (settled) {
      _posX = _targetX;
      _velX = 0.0;
      _smoothVel = 0.0;
      _ticker.stop();
    }
    // Notify ONLY the lightweight overlay AnimatedBuilder (zero full-widget rebuild!)
    _frameTick.value = _frameTick.value + 1;
  }

  Future<void> _captureItemsTexture({bool force = false}) async {
    if (!mounted || _capturing) return;
    if (!force && !_needsRecapture && _itemsTex != null) return;
    final ctx = _itemsBoundaryKey.currentContext;
    if (ctx == null) return;
    final ro = ctx.findRenderObject();
    if (ro is! RenderRepaintBoundary || !ro.hasSize || ro.size.width <= 1 || ro.size.height <= 1) {
      return;
    }
    _capturing = true;
    _needsRecapture = false;
    try {
      final dpr = MediaQuery.devicePixelRatioOf(context).clamp(1.0, 2.5);
      final img = await ro.toImage(pixelRatio: dpr);
      if (!mounted) {
        img.dispose();
        return;
      }
      final prev = _itemsTex;
      _itemsTex = img;
      _frameTick.value = _frameTick.value + 1;
      if (prev != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) => prev.dispose());
      }
    } catch (_) {
      // Safe fallback
    } finally {
      _capturing = false;
    }
  }

  double _xToSegCoord(double localX) {
    final count = widget.options.length;
    final innerW = math.max(_barWidth - _pad * 2, 1.0);
    final segW = innerW / count;
    final raw = ((localX - _pad) / segW) - 0.5;
    final maxIdx = (count - 1).toDouble();
    if (raw < 0.0) {
      final ex = -raw;
      return -(ex / (1.0 + ex * 4.6)).clamp(0.0, 0.14);
    }
    if (raw > maxIdx) {
      final ex = raw - maxIdx;
      return maxIdx + (ex / (1.0 + ex * 4.6)).clamp(0.0, 0.14);
    }
    return raw;
  }

  int _xToClampedIndex(double localX) {
    final count = widget.options.length;
    final innerW = math.max(_barWidth - _pad * 2, 1.0);
    final segW = innerW / count;
    return ((localX - _pad) / segW).floor().clamp(0, count - 1);
  }

  void _handlePointerDown(PointerDownEvent ev) {
    if (_activePointer != null || widget.options.isEmpty) return;
    _activePointer = ev.pointer;
    _tapSettleTimer?.cancel();
    _downLocalX = ev.localPosition.dx;
    _downIdx = _xToClampedIndex(_downLocalX);
    _isPressed = true;
    _isDragging = false;
    _lastTickedIdx = _posX.round().clamp(0, widget.options.length - 1);
    if (_itemsTex == null || _needsRecapture) {
      unawaited(_captureItemsTexture());
    }
    _lensCtrl.animateTo(1.0, duration: const Duration(milliseconds: 185), curve: AurexMotion.easeApple);
  }

  void _handlePointerMove(PointerMoveEvent ev) {
    if (_activePointer != ev.pointer || !_isPressed) return;
    final dx = (ev.localPosition.dx - _downLocalX).abs();
    if (!_isDragging && dx >= 5.0) {
      _isDragging = true;
      AurexHaptics.tick();
    }
    if (_isDragging) {
      _targetX = _xToSegCoord(ev.localPosition.dx);
      _ensureTickerRunning();
    }
  }

  void _handlePointerEnd(int pointer, {bool cancelled = false}) {
    if (_activePointer != pointer) return;
    _activePointer = null;
    final wasDragging = _isDragging;
    _isPressed = false;
    _isDragging = false;

    final int clampedCur = widget.selected.clamp(0, math.max<int>(0, widget.options.length - 1)).toInt();
    if (cancelled) {
      _targetX = clampedCur.toDouble();
      _ensureTickerRunning();
      _lensCtrl.animateTo(0.0, duration: const Duration(milliseconds: 220), curve: AurexMotion.easeApple);
      return;
    }

    final int targetIdx = wasDragging
        ? _posX.round().clamp(0, widget.options.length - 1)
        : _downIdx;

    if (targetIdx != clampedCur) {
      AurexHaptics.tick();
      widget.onSelect(targetIdx);
    }

    final double travelDist = (targetIdx - _posX).abs();
    _targetX = targetIdx.toDouble();
    _ensureTickerRunning();

    final int holdMs = (!wasDragging && travelDist >= 0.75)
        ? (95 + (travelDist * 28).round()).clamp(100, 175)
        : 16;
    _tapSettleTimer?.cancel();
    _tapSettleTimer = Timer(Duration(milliseconds: holdMs), () {
      if (!mounted || _isPressed) return;
      _lensCtrl.animateTo(0.0, duration: const Duration(milliseconds: 225), curve: AurexMotion.easeApple);
    });
  }

  @override
  Widget build(BuildContext context) {
    if (widget.options.isEmpty) return const SizedBox.shrink();
    final p = AurexPalette.of(context);
    final count = widget.options.length;
    final clamped = widget.selected.clamp(0, count - 1);

    // Pre-build static track shell + labelsRow ONCE (never rebuilt during 120 FPS droplet glide!)
    final Widget trackShell = Container(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(999),
        gradient: p.dark
            ? LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [
                  const Color(0xFF252C43).withValues(alpha: widget.compact ? 0.64 : 0.78),
                  const Color(0xFF171C2E).withValues(alpha: widget.compact ? 0.68 : 0.80),
                ],
              )
            : null,
        color: p.dark ? null : const Color(0xFF0F172A).withValues(alpha: 0.075),
        border: Border.all(
          color: p.dark
              ? Colors.white.withValues(alpha: 0.15)
              : const Color(0xFF0F172A).withValues(alpha: 0.09),
          width: 0.8,
        ),
      ),
    );

    final Widget labelsRow = RepaintBoundary(
      key: _itemsBoundaryKey,
      child: Row(
        children: List.generate(count, (i) {
          final sel = i == clamped;
          return Expanded(
            child: Center(
              child: Text(
                widget.options[i],
                maxLines: 1,
                softWrap: false,
                overflow: TextOverflow.fade,
                style: TextStyle(
                  color: sel
                      ? (widget.compact ? widget.accent : p.textPrimary)
                      : p.textSecondary,
                  fontSize: widget.fontSize ?? (widget.compact ? 12.2 : 13.5),
                  fontWeight: sel ? FontWeight.w700 : FontWeight.w500,
                  letterSpacing: -0.2,
                ),
              ),
            ),
          );
        }),
      ),
    );

    final BoxDecoration thumbDecoration = BoxDecoration(
      borderRadius: BorderRadius.circular(999),
      gradient: widget.compact
          ? LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: p.dark
                  ? [
                      widget.accent.withValues(alpha: 0.32),
                      widget.accent.withValues(alpha: 0.22),
                    ]
                  : [
                      Colors.white,
                      Color.lerp(Colors.white, widget.accent, 0.08)!,
                    ],
            )
          : (p.dark
              ? LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [
                    Colors.white.withValues(alpha: 0.24),
                    const Color(0xFF5A6178).withValues(alpha: 0.56),
                    const Color(0xFF3E4458).withValues(alpha: 0.64),
                  ],
                )
              : LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [
                    Colors.white,
                    Color.lerp(Colors.white, widget.accent, 0.06)!,
                  ],
                )),
      border: Border.all(
        color: p.dark
            ? (widget.compact
                ? widget.accent.withValues(alpha: 0.42)
                : Colors.white.withValues(alpha: 0.34))
            : widget.accent.withValues(alpha: 0.26),
        width: 0.75,
      ),
      boxShadow: [
        BoxShadow(
          color: Colors.black.withValues(alpha: p.dark ? 0.22 : 0.08),
          blurRadius: 8,
          offset: const Offset(0, 2),
        ),
      ],
    );

    return SizedBox(
      height: widget.height,
      child: LayoutBuilder(
        builder: (context, constraints) {
          final barW = constraints.maxWidth.isFinite ? constraints.maxWidth : 220.0;
          if ((barW - _barWidth).abs() > 0.5) {
            _barWidth = barW;
            _needsRecapture = true;
          }

          final innerW = math.max(barW - _pad * 2, 1.0);
          final innerH = math.max(widget.height - _pad * 2, 1.0);
          final segW = innerW / count;

          return Listener(
            behavior: HitTestBehavior.opaque,
            onPointerDown: _handlePointerDown,
            onPointerMove: _handlePointerMove,
            onPointerUp: (ev) => _handlePointerEnd(ev.pointer),
            onPointerCancel: (ev) => _handlePointerEnd(ev.pointer, cancelled: true),
            child: AnimatedBuilder(
              animation: _animListenable,
              child: labelsRow,
              builder: (_, cachedLabels) {
                final double lensAmt = _lensCtrl.value.clamp(0.0, 1.0);
                final centerXInItems = (_posX + 0.5) * segW;
                final centerXInBar = _pad + centerXInItems;
                final centerYInBar = widget.height * 0.5;
                final centerYInItems = innerH * 0.5;

                final velStretch = 1.0 + (_smoothVel.abs() * 0.08 * lensAmt);
                final velSquash = 1.0 / math.sqrt(velStretch);

                final bulgeH = widget.compact ? 11.0 : 14.0;
                final baseLensW = segW * (1.0 + 0.22 * lensAmt) * velStretch;
                final baseLensH = (innerH + bulgeH * lensAmt) * velSquash;

                final lensRectInBar = Rect.fromCenter(
                  center: Offset(centerXInBar, centerYInBar),
                  width: baseLensW,
                  height: baseLensH,
                );
                final lensRectInItems = Rect.fromCenter(
                  center: Offset(centerXInItems, centerYInItems),
                  width: baseLensW,
                  height: baseLensH,
                );

                final bool useGpuLens = lensAmt > 0.01 && _shader != null && _itemsTex != null;
                final double restPillOpacity = (1.0 - lensAmt * 1.4).clamp(0.0, 1.0);

                return Stack(
                  clipBehavior: Clip.none,
                  children: [
                    Positioned.fill(child: trackShell),
                    if (restPillOpacity > 0.005)
                      Positioned(
                        left: (_pad + _posX * segW).clamp(_pad, barW - _pad - segW),
                        top: _pad,
                        width: segW,
                        height: innerH,
                        child: IgnorePointer(
                          child: restPillOpacity >= 0.999
                              ? DecoratedBox(decoration: thumbDecoration)
                              : Opacity(
                                  opacity: restPillOpacity,
                                  child: DecoratedBox(decoration: thumbDecoration),
                                ),
                        ),
                      ),
                    Positioned.fill(
                      child: Padding(
                        padding: EdgeInsets.all(_pad),
                        child: useGpuLens
                            ? ClipPath(
                                clipper: _InvertedCapsuleClipper(lensRectInItems),
                                child: cachedLabels!,
                              )
                            : cachedLabels!,
                      ),
                    ),
                    if (lensAmt > 0.005)
                      Positioned(
                        left: lensRectInBar.left - _shadowMargin,
                        top: lensRectInBar.top - _shadowMargin,
                        width: lensRectInBar.width + _shadowMargin * 2,
                        height: lensRectInBar.height + _shadowMargin * 2,
                        child: IgnorePointer(
                          child: CustomPaint(
                            painter: _LiquidLensPainter(
                              shader: _shader,
                              itemsTex: _itemsTex,
                              lensHalf: Size(lensRectInBar.width * 0.5, lensRectInBar.height * 0.5),
                              lensCenterInItems: lensRectInItems.center,
                              itemsSize: Size(innerW, innerH),
                              lensAmt: lensAmt,
                              velocity: _smoothVel,
                              dark: p.dark,
                              tint: widget.accent,
                            ),
                          ),
                        ),
                      ),
                  ],
                );
              },
            ),
          );
        },
      ),
    );
  }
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
            useBlur: !frosted,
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

/// Instant RAM + SharedPreferences cache for the user's Google profile avatar.
/// Eliminates network latency and blank avatar circles on Settings / Cloud Backup open.
class GoogleAvatarCache {
  static final ValueNotifier<int> revision = ValueNotifier<int>(0);
  static final Map<String, Uint8List> _mem = <String, Uint8List>{};
  static final Set<String> _inflight = <String>{};
  static const String _kUrl = 'aurex_google_avatar_url_v1';
  static const String _kB64 = 'aurex_google_avatar_b64_v1';

  static String _optimizeUrl(String url) {
    final trimmed = url.trim();
    if (!trimmed.contains('googleusercontent.com')) return trimmed;
    final eq = trimmed.lastIndexOf('=');
    if (eq > 0 && trimmed.substring(eq).contains('s')) {
      return '${trimmed.substring(0, eq)}=s192-c';
    }
    return trimmed;
  }

  static Uint8List? getCachedSync(String url) {
    final key = url.trim();
    if (key.isEmpty) return null;
    final hit = _mem[key];
    if (hit != null) return hit;
    final sp = AurexPrefs.sync;
    if (sp == null) return null;
    if (sp.getString(_kUrl) != key) return null;
    final b64 = sp.getString(_kB64);
    if (b64 == null || b64.isEmpty) return null;
    try {
      final bytes = base64Decode(b64);
      if (bytes.isNotEmpty) {
        _mem[key] = bytes;
        return bytes;
      }
    } catch (_) {}
    return null;
  }

  static Future<void> prefetch(String url) async {
    final key = url.trim();
    if (!key.startsWith('http') || _inflight.contains(key)) return;
    if (getCachedSync(key) != null) return;
    _inflight.add(key);
    HttpClient? client;
    try {
      client = HttpClient()..connectionTimeout = const Duration(seconds: 6);
      final req = await client.getUrl(Uri.parse(_optimizeUrl(key)));
      req.followRedirects = true;
      final res = await req.close().timeout(const Duration(seconds: 8));
      if (res.statusCode == 200) {
        final builder = BytesBuilder(copy: false);
        await for (final chunk in res) {
          builder.add(chunk);
          if (builder.length > 512 * 1024) break;
        }
        final bytes = builder.takeBytes();
        if (bytes.isNotEmpty && bytes.length <= 512 * 1024) {
          _mem[key] = bytes;
          revision.value++;
          final sp = AurexPrefs.sync ?? await AurexPrefs.get();
          await sp.setString(_kUrl, key);
          await sp.setString(_kB64, base64Encode(bytes));
        }
      }
    } catch (_) {
    } finally {
      client?.close(force: true);
      _inflight.remove(key);
    }
  }
}

class GoogleAccountAvatar extends StatelessWidget {
  static final RegExp _alnumRe = RegExp(r'[A-Za-z0-9]');

  final bool connected;
  final String name;
  final String email;
  final String photoUrl;
  final double size;
  final bool showSyncDot;

  const GoogleAccountAvatar({
    super.key,
    required this.connected,
    required this.name,
    required this.email,
    required this.photoUrl,
    this.size = 52,
    this.showSyncDot = false,
  });

  String _initial() {
    for (final s in [name.trim(), email.trim()]) {
      for (var i = 0; i < s.length; i++) {
        final ch = s[i];
        if (_alnumRe.hasMatch(ch)) return ch.toUpperCase();
      }
    }
    return 'G';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = AurexGlassScope.of(context).accent;
    final lit = Color.lerp(acc, Colors.white, 0.24)!;

    if (!connected) {
      return Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          color: p.dark ? Colors.white.withAlpha(242) : Colors.white,
          border: Border.all(color: Colors.black.withAlpha(p.dark ? 28 : 18), width: 0.9),
          boxShadow: [BoxShadow(color: Colors.black.withAlpha(p.dark ? 44 : 18), blurRadius: 10, offset: const Offset(0, 3))],
        ),
        alignment: Alignment.center,
        child: GoogleBrandLogo(size: size * 0.54),
      );
    }

    Widget fallback() => Container(
          width: size,
          height: size,
          decoration: BoxDecoration(shape: BoxShape.circle, gradient: LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [lit, acc])),
          alignment: Alignment.center,
          child: Text(_initial(), style: TextStyle(color: Colors.white, fontSize: size * 0.42, fontWeight: FontWeight.w700, height: 1.0)),
        );

    final hasPhoto = photoUrl.startsWith('http');
    final avatarCore = Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(color: Colors.white.withAlpha(p.dark ? 96 : 195), width: 1.2),
        boxShadow: [BoxShadow(color: acc.withAlpha(p.dark ? 68 : 48), blurRadius: 12, spreadRadius: -4, offset: const Offset(0, 4))],
      ),
      child: ClipOval(
        child: hasPhoto
            ? ValueListenableBuilder<int>(
                valueListenable: GoogleAvatarCache.revision,
                builder: (context, _, __) {
                  final cached = GoogleAvatarCache.getCachedSync(photoUrl);
                  if (cached != null) {
                    return Image.memory(
                      cached,
                      width: size,
                      height: size,
                      fit: BoxFit.cover,
                      cacheWidth: 192,
                      cacheHeight: 192,
                      gaplessPlayback: true,
                      errorBuilder: (_, __, ___) => fallback(),
                    );
                  }
                  unawaited(GoogleAvatarCache.prefetch(photoUrl));
                  return fallback();
                },
              )
            : fallback(),
      ),
    );

    if (!showSyncDot || !connected) return avatarCore;
    final dotSize = (size * 0.26).clamp(12.0, 16.0);
    return SizedBox(
      width: size,
      height: size,
      child: Stack(
        clipBehavior: Clip.none,
        children: [
          avatarCore,
          Positioned(
            right: 0,
            bottom: 0,
            child: Container(
              width: dotSize,
              height: dotSize,
              decoration: BoxDecoration(shape: BoxShape.circle, color: const Color(0xFF34C759), border: Border.all(color: p.dark ? const Color(0xFF1A1E30) : Colors.white, width: 2.0)),
            ),
          ),
        ],
      ),
    );
  }
}

/// Official 4-color Google 'G' vector mark (24x24 viewBox). Crisp at any DPI.
class GoogleBrandLogo extends StatelessWidget {
  final double size;
  const GoogleBrandLogo({super.key, this.size = 20});

  @override
  Widget build(BuildContext context) => RepaintBoundary(
        child: CustomPaint(size: Size.square(size), painter: const _GoogleGPainter()),
      );
}

class _GoogleGPainter extends CustomPainter {
  const _GoogleGPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.width / 24.0;
    canvas.save();
    canvas.scale(s, s);

    final blue = Path()
      ..moveTo(23.49, 12.27)
      ..cubicTo(23.49, 11.48, 23.42, 10.73, 23.30, 10.00)
      ..lineTo(12.00, 10.00)
      ..lineTo(12.00, 14.51)
      ..lineTo(18.47, 14.51)
      ..cubicTo(18.18, 15.99, 17.33, 17.24, 16.07, 18.09)
      ..lineTo(16.07, 21.09)
      ..lineTo(19.93, 21.09)
      ..cubicTo(22.19, 19.00, 23.49, 15.92, 23.49, 12.27)
      ..close();
    canvas.drawPath(blue, Paint()..color = const Color(0xFF4285F4));

    final green = Path()
      ..moveTo(12.00, 24.00)
      ..cubicTo(15.24, 24.00, 17.95, 22.92, 19.93, 21.09)
      ..lineTo(16.07, 18.09)
      ..cubicTo(14.99, 18.81, 13.62, 19.25, 12.00, 19.25)
      ..cubicTo(8.87, 19.25, 6.22, 17.14, 5.27, 14.29)
      ..lineTo(1.29, 14.29)
      ..lineTo(1.29, 17.38)
      ..cubicTo(3.26, 21.30, 7.31, 24.00, 12.00, 24.00)
      ..close();
    canvas.drawPath(green, Paint()..color = const Color(0xFF34A853));

    final yellow = Path()
      ..moveTo(5.27, 14.29)
      ..cubicTo(5.02, 13.57, 4.89, 12.80, 4.89, 12.00)
      ..cubicTo(4.89, 11.20, 5.03, 10.43, 5.27, 9.71)
      ..lineTo(5.27, 6.62)
      ..lineTo(1.29, 6.62)
      ..cubicTo(0.47, 8.24, 0.00, 10.06, 0.00, 12.00)
      ..cubicTo(0.00, 13.94, 0.47, 15.76, 1.29, 17.38)
      ..lineTo(5.27, 14.29)
      ..close();
    canvas.drawPath(yellow, Paint()..color = const Color(0xFFFBBC05));

    final red = Path()
      ..moveTo(12.00, 4.75)
      ..cubicTo(13.77, 4.75, 15.35, 5.36, 16.60, 6.55)
      ..lineTo(20.02, 3.13)
      ..cubicTo(17.95, 1.19, 15.24, 0.00, 12.00, 0.00)
      ..cubicTo(7.31, 0.00, 3.26, 2.70, 1.29, 6.62)
      ..lineTo(5.27, 9.71)
      ..cubicTo(6.22, 6.86, 8.87, 4.75, 12.00, 4.75)
      ..close();
    canvas.drawPath(red, Paint()..color = const Color(0xFFEA4335));

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Official 2020+ 4-color Google Drive folded-ribbon logo (87.3x78 viewBox).
class GoogleDriveLogo extends StatelessWidget {
  final double size;
  const GoogleDriveLogo({super.key, this.size = 24});

  @override
  Widget build(BuildContext context) => RepaintBoundary(
        child: CustomPaint(size: Size.square(size), painter: const _GoogleDrivePainter()),
      );
}

class _GoogleDrivePainter extends CustomPainter {
  const _GoogleDrivePainter();

  @override
  void paint(Canvas canvas, Size size) {
    const vw = 87.3;
    const vh = 78.0;
    final scale = size.width / vw;
    final dy = (size.height - vh * scale) * 0.5;
    canvas.save();
    canvas.translate(0, dy);
    canvas.scale(scale, scale);

    final darkBlue = Path()
      ..moveTo(6.6, 66.85)
      ..lineTo(10.45, 73.50)
      ..cubicTo(11.25, 74.90, 12.40, 76.00, 13.75, 76.80)
      ..lineTo(27.50, 53.00)
      ..lineTo(0.00, 53.00)
      ..cubicTo(0.00, 54.55, 0.40, 56.10, 1.20, 57.50)
      ..close();
    canvas.drawPath(darkBlue, Paint()..color = const Color(0xFF0066DA));

    final green = Path()
      ..moveTo(43.65, 25.00)
      ..lineTo(29.90, 1.20)
      ..cubicTo(28.55, 2.00, 27.40, 3.10, 26.60, 4.50)
      ..lineTo(1.20, 48.50)
      ..cubicTo(0.40, 49.90, 0.00, 51.45, 0.00, 53.00)
      ..lineTo(27.50, 53.00)
      ..close();
    canvas.drawPath(green, Paint()..color = const Color(0xFF00AC47));

    final red = Path()
      ..moveTo(73.55, 76.80)
      ..cubicTo(74.90, 76.00, 76.05, 74.90, 76.85, 73.50)
      ..lineTo(78.45, 70.75)
      ..lineTo(86.10, 57.50)
      ..cubicTo(86.90, 56.10, 87.30, 54.55, 87.30, 53.00)
      ..lineTo(59.80, 53.00)
      ..lineTo(65.65, 64.50)
      ..close();
    canvas.drawPath(red, Paint()..color = const Color(0xFFEA4335));

    final darkGreen = Path()
      ..moveTo(43.65, 25.00)
      ..lineTo(57.40, 1.20)
      ..cubicTo(56.05, 0.40, 54.50, 0.00, 52.90, 0.00)
      ..lineTo(34.40, 0.00)
      ..cubicTo(32.80, 0.00, 31.25, 0.45, 29.90, 1.20)
      ..close();
    canvas.drawPath(darkGreen, Paint()..color = const Color(0xFF00832D));

    final blue = Path()
      ..moveTo(59.80, 53.00)
      ..lineTo(27.50, 53.00)
      ..lineTo(13.75, 76.80)
      ..cubicTo(15.10, 77.60, 16.65, 78.00, 18.25, 78.00)
      ..lineTo(69.05, 78.00)
      ..cubicTo(70.65, 78.00, 72.20, 77.55, 73.55, 76.80)
      ..close();
    canvas.drawPath(blue, Paint()..color = const Color(0xFF2684FC));

    final yellow = Path()
      ..moveTo(73.40, 26.50)
      ..lineTo(60.70, 4.50)
      ..cubicTo(59.90, 3.10, 58.75, 2.00, 57.40, 1.20)
      ..lineTo(43.65, 25.00)
      ..lineTo(59.80, 53.00)
      ..lineTo(87.25, 53.00)
      ..cubicTo(87.25, 51.45, 86.85, 49.90, 86.05, 48.50)
      ..close();
    canvas.drawPath(yellow, Paint()..color = const Color(0xFFFFBA00));

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Crisp white pill/squircle badge so multicolor Google/Drive logos pop cleanly on any glass surface.
class GoogleBrandBadge extends StatelessWidget {
  final Widget child;
  final double size;
  final bool circular;
  const GoogleBrandBadge({super.key, required this.child, this.size = 34, this.circular = false});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        color: p.dark ? Colors.white.withAlpha(244) : Colors.white,
        shape: circular ? BoxShape.circle : BoxShape.rectangle,
        borderRadius: circular ? null : BorderRadius.circular(size * 0.28),
        border: Border.all(color: Colors.black.withAlpha(p.dark ? 26 : 16), width: 0.7),
        boxShadow: [BoxShadow(color: Colors.black.withAlpha(p.dark ? 40 : 16), blurRadius: 8, offset: const Offset(0, 2))],
      ),
      alignment: Alignment.center,
      child: child,
    );
  }
}

/// Animated iOS 27 Liquid Glass celebration dialog shown right after Google Sign-In succeeds.
Future<void> showGoogleLoginSuccessDialog(BuildContext context, {required String name, required String email, required String photoUrl, required Color accent}) {
  return showAurexDialog<void>(
    context: context,
    barrierDismissible: true,
    builder: (ctx) => _GoogleLoginSuccessCard(
      name: name,
      email: email,
      photoUrl: photoUrl,
      accent: accent,
    ),
  );
}

class _GoogleLoginSuccessCard extends StatefulWidget {
  final String name;
  final String email;
  final String photoUrl;
  final Color accent;
  const _GoogleLoginSuccessCard({required this.name, required this.email, required this.photoUrl, required this.accent});

  @override
  State<_GoogleLoginSuccessCard> createState() => _GoogleLoginSuccessCardState();
}

class _GoogleLoginSuccessCardState extends State<_GoogleLoginSuccessCard> with SingleTickerProviderStateMixin {
  late final AnimationController _ac;
  Timer? _autoClose;

  @override
  void initState() {
    super.initState();
    AurexHaptics.success();
    _ac = AnimationController(vsync: this, duration: const Duration(milliseconds: 950))..forward();
    _autoClose = Timer(const Duration(milliseconds: 2300), () {
      if (mounted) Navigator.of(context, rootNavigator: true).maybePop();
    });
  }

  @override
  void dispose() {
    _autoClose?.cancel();
    _ac.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final displayName = widget.name.isNotEmpty ? widget.name : (widget.email.isNotEmpty ? widget.email.split('@').first : 'Google Account');

    return Center(
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 28),
        child: GestureDetector(
          onTap: () => Navigator.of(context, rootNavigator: true).maybePop(),
          child: Material(
            type: MaterialType.transparency,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 320),
              child: GlassSurface(
                radius: kHeroRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(22, 26, 22, 22),
                child: Builder(builder: (_) {
                  final avatar = GoogleAccountAvatar(
                    connected: true,
                    name: widget.name,
                    email: widget.email,
                    photoUrl: widget.photoUrl,
                    size: 68,
                    showSyncDot: false,
                  );
                  final textBlock = Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        'Signed in successfully',
                        style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.w700, letterSpacing: -0.3),
                        textAlign: TextAlign.center,
                      ),
                      const SizedBox(height: 4),
                      Text(
                        displayName,
                        style: TextStyle(color: p.textPrimary.withAlpha(220), fontSize: 14.5, fontWeight: FontWeight.w600),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      if (widget.email.isNotEmpty) ...[
                        const SizedBox(height: 1),
                        Text(
                          widget.email,
                          style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ],
                      const SizedBox(height: 12),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                        decoration: BoxDecoration(
                          color: const Color(0xFF30D158).withAlpha(p.dark ? 42 : 28),
                          borderRadius: BorderRadius.circular(99),
                          border: Border.all(color: const Color(0xFF30D158).withAlpha(80), width: 0.7),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            const GoogleDriveLogo(size: 14),
                            const SizedBox(width: 6),
                            Text(
                              'Google Drive connected',
                              style: TextStyle(color: p.goodText, fontSize: 12, fontWeight: FontWeight.w600),
                            ),
                          ],
                        ),
                      ),
                    ],
                  );
                  return AnimatedBuilder(
                    animation: _ac,
                    child: textBlock,
                    builder: (context, cachedText) {
                      final t = _ac.value;
                      final ringT = Curves.easeOutCubic.transform((t / 0.55).clamp(0.0, 1.0));
                      final checkT = Curves.easeOutCubic.transform(((t - 0.25) / 0.45).clamp(0.0, 1.0));
                      final burstT = Curves.easeOutQuart.transform(((t - 0.20) / 0.65).clamp(0.0, 1.0));
                      final textT = Curves.easeOutCubic.transform(((t - 0.28) / 0.42).clamp(0.0, 1.0));
                      final movedText = Transform.translate(
                        offset: Offset(0, (1.0 - textT) * 10),
                        child: cachedText,
                      );
                      return Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          SizedBox(
                            width: 96,
                            height: 96,
                            child: Stack(
                              alignment: Alignment.center,
                              clipBehavior: Clip.none,
                              children: [
                                CustomPaint(
                                  size: const Size.square(96),
                                  painter: _LoginSuccessBurstPainter(ringProgress: ringT, burstProgress: burstT),
                                ),
                                Transform.scale(
                                  scale: 0.72 + 0.28 * Curves.easeOutBack.transform(ringT),
                                  child: avatar,
                                ),
                                Positioned(
                                  right: 8,
                                  bottom: 8,
                                  child: Transform.scale(
                                    scale: Curves.easeOutBack.transform(checkT),
                                    child: Container(
                                      width: 28,
                                      height: 28,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: const Color(0xFF30D158),
                                        border: Border.all(color: p.dark ? const Color(0xFF141824) : Colors.white, width: 2.5),
                                        boxShadow: [BoxShadow(color: const Color(0xFF30D158).withAlpha(120), blurRadius: 10)],
                                      ),
                                      child: CustomPaint(
                                        painter: _CheckStrokePainter(progress: checkT),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 14),
                          textT >= 0.999
                              ? movedText
                              : Opacity(opacity: textT, child: movedText),
                        ],
                      );
                    },
                  );
                }),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _LoginSuccessBurstPainter extends CustomPainter {
  final double ringProgress;
  final double burstProgress;
  const _LoginSuccessBurstPainter({required this.ringProgress, required this.burstProgress});

  static const _colors = [Color(0xFF4285F4), Color(0xFF34A853), Color(0xFFFBBC05), Color(0xFFEA4335)];

  @override
  void paint(Canvas canvas, Size size) {
    final c = Offset(size.width / 2, size.height / 2);
    if (ringProgress > 0) {
      final r = 34.0 + ringProgress * 10.0;
      final alpha = ((1.0 - ringProgress * 0.55) * 140).round().clamp(0, 255);
      canvas.drawCircle(
        c,
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2.0
          ..color = const Color(0xFF30D158).withAlpha(alpha),
      );
    }
    if (burstProgress > 0 && burstProgress < 1.0) {
      final fade = (1.0 - burstProgress).clamp(0.0, 1.0);
      for (var i = 0; i < 8; i++) {
        final ang = (i * math.pi / 4.0) - math.pi / 2.0;
        final dist = 34.0 + burstProgress * 18.0;
        final pt = Offset(c.dx + math.cos(ang) * dist, c.dy + math.sin(ang) * dist);
        final dotR = (3.2 * (1.0 - burstProgress * 0.65)).clamp(1.0, 3.2);
        canvas.drawCircle(pt, dotR, Paint()..color = _colors[i % _colors.length].withAlpha((fade * 220).round()));
      }
    }
  }

  @override
  bool shouldRepaint(covariant _LoginSuccessBurstPainter old) => old.ringProgress != ringProgress || old.burstProgress != burstProgress;
}

class _CheckStrokePainter extends CustomPainter {
  final double progress;
  const _CheckStrokePainter({required this.progress});

  @override
  void paint(Canvas canvas, Size size) {
    if (progress <= 0) return;
    final p1 = Offset(size.width * 0.27, size.height * 0.52);
    final p2 = Offset(size.width * 0.44, size.height * 0.68);
    final p3 = Offset(size.width * 0.74, size.height * 0.35);
    final path = Path()..moveTo(p1.dx, p1.dy);
    if (progress < 0.45) {
      final f = progress / 0.45;
      path.lineTo(ui.lerpDouble(p1.dx, p2.dx, f)!, ui.lerpDouble(p1.dy, p2.dy, f)!);
    } else {
      final f = ((progress - 0.45) / 0.55).clamp(0.0, 1.0);
      path.lineTo(p2.dx, p2.dy);
      path.lineTo(ui.lerpDouble(p2.dx, p3.dx, f)!, ui.lerpDouble(p2.dy, p3.dy, f)!);
    }
    canvas.drawPath(
      path,
      Paint()
        ..color = Colors.white
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.4
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round,
    );
  }

  @override
  bool shouldRepaint(covariant _CheckStrokePainter old) => old.progress != progress;
}


class AurexToastPill extends StatelessWidget {
  final String message;
  final Color? accent;
  final String? actionLabel;
  final VoidCallback? onAction;

  const AurexToastPill({
    super.key,
    required this.message,
    this.accent,
    this.actionLabel,
    this.onAction,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final acc = accent ?? scope.accent;
    final hasAction = actionLabel != null && onAction != null;
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 300),
      child: GlassSurface(
        radius: 99,
        variant: GlassVariant.liquid,
        groupedBlur: true,
        padding: hasAction
            ? const EdgeInsets.fromLTRB(11, 5.5, 5.5, 5.5)
            : const EdgeInsets.symmetric(horizontal: 11.5, vertical: 6.5),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Container(
              width: 6,
              height: 6,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: acc,
                boxShadow: [BoxShadow(color: acc.withAlpha(130), blurRadius: 5)],
              ),
            ),
            const SizedBox(width: 7),
            Flexible(
              child: Text(
                message,
                style: TextStyle(
                  color: p.textPrimary,
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                  letterSpacing: -0.1,
                ),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
              ),
            ),
            if (hasAction) ...[
              const SizedBox(width: 8),
              GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: onAction,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3.5),
                  decoration: BoxDecoration(
                    color: acc.withValues(alpha: 0.18),
                    borderRadius: BorderRadius.circular(99),
                  ),
                  child: Text(
                    actionLabel!,
                    style: TextStyle(
                      color: acc,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w700,
                      letterSpacing: -0.1,
                    ),
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// Interactive wrapper that lets the user swipe any toast away silently in any direction
/// (left, right, up, or down) with 1:1 finger tracking, opacity fade, and spring snap-back.
class AurexSwipeDismissToast extends StatefulWidget {
  final Widget child;
  final VoidCallback onDismiss;

  const AurexSwipeDismissToast({
    super.key,
    required this.child,
    required this.onDismiss,
  });

  @override
  State<AurexSwipeDismissToast> createState() => _AurexSwipeDismissToastState();
}

class _AurexSwipeDismissToastState extends State<AurexSwipeDismissToast> {
  Offset _offset = Offset.zero;
  bool _dragging = false;
  bool _dismissed = false;

  void _onPanStart(DragStartDetails _) {
    if (_dismissed) return;
    setState(() => _dragging = true);
  }

  void _onPanUpdate(DragUpdateDetails d) {
    if (_dismissed) return;
    setState(() {
      _offset += Offset(d.delta.dx, d.delta.dy * 0.85);
    });
  }

  void _onPanEnd(DragEndDetails d) {
    if (_dismissed) return;
    final dist = _offset.distance;
    final vel = d.velocity.pixelsPerSecond.distance;
    if (dist > 40.0 || vel > 360.0) {
      _dismissed = true;
      AurexHaptics.tick();
      widget.onDismiss();
    } else {
      setState(() {
        _dragging = false;
        _offset = Offset.zero;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final dist = _offset.distance;
    final fade = (1.0 - (dist / 120.0)).clamp(0.15, 1.0);
    return GestureDetector(
      behavior: HitTestBehavior.translucent,
      onPanStart: _onPanStart,
      onPanUpdate: _onPanUpdate,
      onPanEnd: _onPanEnd,
      onPanCancel: () {
        if (!_dismissed && mounted) {
          setState(() {
            _dragging = false;
            _offset = Offset.zero;
          });
        }
      },
      child: AnimatedContainer(
        duration: _dragging ? Duration.zero : const Duration(milliseconds: 200),
        curve: AurexMotion.easeSpring,
        transform: Matrix4.translationValues(_offset.dx, _offset.dy, 0),
        child: Opacity(
          opacity: fade,
          child: widget.child,
        ),
      ),
    );
  }
}

class AurexLiquidDockBar extends StatefulWidget {
  final int activeIndex;
  final int itemCount;
  final ValueChanged<int> onSelect;
  final List<Widget> children;
  final double height;
  final EdgeInsetsGeometry padding;
  final Object? captureSignature;
  final Color? accent;

  const AurexLiquidDockBar({
    super.key,
    required this.activeIndex,
    required this.itemCount,
    required this.onSelect,
    required this.children,
    this.height = 54.0,
    this.padding = const EdgeInsets.symmetric(horizontal: 5, vertical: 4),
    this.captureSignature,
    this.accent,
  });

  static ui.FragmentProgram? _program;
  static Future<void>? _loadFuture;

  static Future<void> prewarm() {
    if (_program != null) return Future<void>.value();
    return _loadFuture ??= ui.FragmentProgram.fromAsset('shaders/liquid_lens.frag')
        .then((prog) {
      _program = prog;
    }).catchError((_) {
      _loadFuture = null;
    });
  }

  @override
  State<AurexLiquidDockBar> createState() => _AurexLiquidDockBarState();
}

class _AurexLiquidDockBarState extends State<AurexLiquidDockBar> with SingleTickerProviderStateMixin {
  late final AnimationController _posCtrl;
  double _dragPos = 0.0;
  bool _dragging = false;
  int _lastSnapIndex = -1;

  @override
  void initState() {
    super.initState();
    _dragPos = widget.activeIndex.toDouble();
    _lastSnapIndex = widget.activeIndex;
    _posCtrl = AnimationController.unbounded(vsync: this, value: _dragPos);
  }

  @override
  void didUpdateWidget(covariant AurexLiquidDockBar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!_dragging && oldWidget.activeIndex != widget.activeIndex) {
      _lastSnapIndex = widget.activeIndex;
      _animateTo(widget.activeIndex.toDouble());
    }
  }

  void _animateTo(double target) {
    if (AurexPerfTier.instance.reducedMotion) {
      _posCtrl.value = target;
      return;
    }
    _posCtrl.animateWith(SpringSimulation(AurexMotion.springSnappy, _posCtrl.value, target, 0.0));
  }

  @override
  void dispose() {
    _posCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final count = widget.itemCount.clamp(1, 12);
    final p = AurexPalette.of(context);
    final accent = widget.accent ?? AurexGlassScope.of(context).accent;
    final vPad = widget.padding.vertical;

    return LiquidGlassBar(
      height: widget.height,
      padding: widget.padding,
      child: LayoutBuilder(
        builder: (ctx, box) {
          final innerW = box.maxWidth;
          final innerH = box.maxHeight > 0 ? box.maxHeight : (widget.height - vPad).clamp(24.0, widget.height);
          final slotW = (innerW / count).clamp(24.0, innerW);

          void handleDragUpdate(double localX) {
            final idxF = ((localX / slotW) - 0.5).clamp(0.0, (count - 1).toDouble());
            _dragPos = idxF;
            _posCtrl.value = idxF;
            final nearest = idxF.round().clamp(0, count - 1);
            if (nearest != _lastSnapIndex) {
              _lastSnapIndex = nearest;
              AurexHaptics.tick();
              widget.onSelect(nearest);
            }
          }

          return GestureDetector(
            behavior: HitTestBehavior.translucent,
            onHorizontalDragStart: (d) {
              setState(() => _dragging = true);
              handleDragUpdate(d.localPosition.dx);
            },
            onHorizontalDragUpdate: (d) => handleDragUpdate(d.localPosition.dx),
            onHorizontalDragEnd: (_) {
              final target = _dragPos.round().clamp(0, count - 1);
              setState(() => _dragging = false);
              _animateTo(target.toDouble());
            },
            onHorizontalDragCancel: () {
              final target = widget.activeIndex.clamp(0, count - 1);
              setState(() => _dragging = false);
              _animateTo(target.toDouble());
            },
            child: Stack(
              clipBehavior: Clip.none,
              children: [
                AnimatedBuilder(
                  animation: _posCtrl,
                  builder: (_, __) {
                    final pos = _posCtrl.value.clamp(0.0, (count - 1).toDouble());
                    final pillLeft = pos * slotW;
                    final scale = _dragging ? 1.06 : 1.0;
                    return Positioned(
                      left: pillLeft,
                      top: 0,
                      width: slotW,
                      height: innerH,
                      child: Transform.scale(
                        scale: scale,
                        child: IgnorePointer(
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(innerH * 0.5),
                              gradient: LinearGradient(
                                begin: Alignment.topCenter,
                                end: Alignment.bottomCenter,
                                colors: p.dark
                                    ? [
                                        Colors.white.withValues(alpha: _dragging ? 0.24 : 0.18),
                                        Colors.white.withValues(alpha: _dragging ? 0.14 : 0.09),
                                      ]
                                    : [
                                        Colors.white.withValues(alpha: _dragging ? 0.94 : 0.88),
                                        Colors.white.withValues(alpha: _dragging ? 0.78 : 0.72),
                                      ],
                              ),
                              border: Border.all(
                                color: p.dark
                                    ? accent.withValues(alpha: _dragging ? 0.42 : 0.24)
                                    : Colors.white.withValues(alpha: 0.92),
                                width: 0.85,
                              ),
                              boxShadow: [
                                BoxShadow(
                                  color: Colors.black.withValues(alpha: p.dark ? 0.22 : 0.08),
                                  blurRadius: 8,
                                  offset: const Offset(0, 2),
                                ),
                              ],
                            ),
                            child: const SizedBox.expand(),
                          ),
                        ),
                      ),
                    );
                  },
                ),
                Row(
                  children: [
                    for (int i = 0; i < widget.children.length; i++)
                      Expanded(
                        child: GestureDetector(
                          behavior: HitTestBehavior.opaque,
                          onTap: () {
                            AurexHaptics.tap();
                            widget.onSelect(i);
                          },
                          child: Center(
                            child: widget.children[i] is Expanded
                                ? (widget.children[i] as Expanded).child
                                : (widget.children[i] is Flexible
                                    ? (widget.children[i] as Flexible).child
                                    : widget.children[i]),
                          ),
                        ),
                      ),
                  ],
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

class GlassProgressBar extends StatelessWidget {
  final double progress;
  final double height;
  final Color? accent;

  const GlassProgressBar({
    super.key,
    required this.progress,
    this.height = 4.0,
    this.accent,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final col = accent ?? AurexGlassScope.of(context).accent;
    final clamped = progress.clamp(0.0, 1.0);
    final track = p.dark
        ? Colors.white.withValues(alpha: 0.10)
        : const Color(0xFF787880).withValues(alpha: 0.22);

    final reduce = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    return TweenAnimationBuilder<double>(
      tween: Tween<double>(end: clamped),
      duration: reduce
          ? Duration.zero
          : const Duration(milliseconds: 360),
      curve: AurexMotion.easeInOutStrong,
      builder: (_, val, __) => SizedBox(
        width: double.infinity,
        height: height,
        child: CustomPaint(
          painter: _GlassProgressPainter(progress: val, track: track, accent: col),
        ),
      ),
    );
  }
}

class _GlassProgressPainter extends CustomPainter {
  final double progress;
  final Color track;
  final Color accent;

  const _GlassProgressPainter({
    required this.progress,
    required this.track,
    required this.accent,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final h = size.height;
    final r = Radius.circular(h / 2.0);
    canvas.drawRRect(
      RRect.fromRectAndRadius(Offset.zero & size, r),
      Paint()..color = track,
    );
    if (progress <= 0.002) return;
    final w = (size.width * progress).clamp(h, size.width);
    final fillRect = Rect.fromLTWH(0, 0, w, h);
    canvas.drawRRect(
      RRect.fromRectAndRadius(fillRect, r),
      Paint()
        ..shader = LinearGradient(
          colors: [
            accent.withValues(alpha: 0.82),
            accent,
            Color.lerp(accent, Colors.white, 0.30)!,
          ],
        ).createShader(fillRect),
    );
    if (h >= 6.0 && w > h * 0.8) {
      final hiRect = Rect.fromLTWH(h * 0.4, h * 0.14, w - h * 0.8, h * 0.26);
      canvas.drawRRect(
        RRect.fromRectAndRadius(hiRect, Radius.circular(h * 0.13)),
        Paint()..color = Colors.white.withValues(alpha: 0.22),
      );
    }
  }

  @override
  bool shouldRepaint(covariant _GlassProgressPainter old) =>
      old.progress != progress || old.track != track || old.accent != accent;
}

/// Floating Apple Liquid Glass popover window matching Kotlin `LiquidFloatingWindow`.
/// Combines spring bloom animation, 3D elastic drag-to-dismiss, entrance sheen, grabber pill,
/// live Daybreak modal pause, and zero-lag Frame-0 touch pass-through on dismiss.
class LiquidFloatingWindow extends StatefulWidget {
  final bool visible;
  final VoidCallback onDismiss;
  final bool fromTop;
  final double edgeMargin;
  final double anchorOffset;
  final double? anchorYInWindow;
  final double maxWidth;
  final double maxHeight;
  final bool showGrabber;
  final Object sheenKey;
  final Widget child;

  const LiquidFloatingWindow({
    super.key,
    required this.visible,
    required this.onDismiss,
    this.fromTop = false,
    this.edgeMargin = 12.0,
    this.anchorOffset = 64.0,
    this.anchorYInWindow,
    this.maxWidth = kPopoverWidth,
    this.maxHeight = kPopoverMaxHeight,
    this.showGrabber = false,
    this.sheenKey = const Object(),
    required this.child,
  });

  @override
  State<LiquidFloatingWindow> createState() => _LiquidFloatingWindowState();
}

class _ClampedAnimation extends Animation<double> with AnimationWithParentMixin<double> {
  _ClampedAnimation(this.parent);

  @override
  final Animation<double> parent;

  @override
  double get value => parent.value.clamp(0.0, 1.0);
}

class _LiquidFloatingWindowState extends State<LiquidFloatingWindow> with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.visible ? 1.0 : 0.0,
  );
  late final Animation<double> _clampedCtrl = _ClampedAnimation(_ctrl);
  final LiquidWindowDragController _dragCtrl = LiquidWindowDragController();
  bool _leasedPause = false;
  bool _shown = false;

  @override
  void initState() {
    super.initState();
    _shown = widget.visible;
    _ctrl.addListener(_syncShown);
    if (widget.visible) {
      _leasePause(true);
      AurexHaptics.windowOpen();
    }
  }

  void _syncShown() {
    final want = widget.visible || _ctrl.value > 0.01;
    if (want != _shown && mounted) {
      setState(() => _shown = want);
    }
  }

  void _leasePause(bool want) {
    if (want && !_leasedPause) {
      _leasedPause = true;
      DaybreakBackdrop.pushModalPause();
    } else if (!want && _leasedPause) {
      _leasedPause = false;
      DaybreakBackdrop.popModalPause();
    }
  }

  @override
  void didUpdateWidget(covariant LiquidFloatingWindow oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.visible != oldWidget.visible) {
      if (widget.visible && !_shown) _shown = true;
      _leasePause(widget.visible);
      final reduced = AurexPerfTier.instance.reducedMotion || MediaQuery.disableAnimationsOf(context);
      if (widget.visible) {
        AurexHaptics.windowOpen();
        if (reduced) {
          _ctrl.animateTo(1.0, duration: const Duration(milliseconds: 95), curve: AurexMotion.easeOutStrong);
        } else {
          _ctrl.animateWith(SpringSimulation(AurexMotion.springBloom, _ctrl.value, 1.0, 0.0));
        }
      } else {
        AurexHaptics.windowClose();
        _ctrl.animateTo(
          0.0,
          duration: reduced ? const Duration(milliseconds: 95) : const Duration(milliseconds: 160),
          curve: AurexMotion.easeExit,
        );
      }
    }
  }

  @override
  void dispose() {
    _ctrl.removeListener(_syncShown);
    _leasePause(false);
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!_shown) return const SizedBox.shrink();
    final p = AurexPalette.of(context);
    return IgnorePointer(
      ignoring: !widget.visible,
      child: AurexWindowInteractiveScope(
        interactive: widget.visible,
        child: PopScope(
          canPop: !widget.visible,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop && widget.visible) widget.onDismiss();
          },
          child: LayoutBuilder(
            builder: (context, constraints) {
              final maxH = constraints.maxHeight.isFinite ? constraints.maxHeight : 720.0;
              final effFromTop = widget.anchorYInWindow != null
                  ? widget.anchorYInWindow! <= maxH * 0.62
                  : widget.fromTop;
              final dismissDir = effFromTop ? LiquidDismissDir.up : LiquidDismissDir.down;
              final align = effFromTop ? Alignment.topRight : Alignment.bottomRight;

              final Widget menuCard = FadeTransition(
                opacity: _clampedCtrl,
                child: SlideTransition(
                  position: Tween<Offset>(
                    begin: Offset(0, effFromTop ? -0.04 : 0.04),
                    end: Offset.zero,
                  ).animate(_ctrl),
                  child: ScaleTransition(
                    scale: Tween<double>(begin: 0.94, end: 1.0).animate(_ctrl),
                    alignment: align,
                    child: ConstrainedBox(
                      constraints: BoxConstraints(
                        maxWidth: widget.maxWidth,
                        maxHeight: widget.maxHeight,
                      ),
                      child: LiquidWindowDrag(
                        enabled: widget.showGrabber,
                        dismissDir: dismissDir,
                        onDismiss: widget.onDismiss,
                        verticalScrollChild: true,
                        controller: _dragCtrl,
                        child: RepaintBoundary(
                          child: lgw.GlassBackdropGroup(
                            enabled: false,
                            child: GlassSurface(
                              radius: kHeroRadius,
                              variant: GlassVariant.liquid,
                              padding: const EdgeInsets.symmetric(vertical: 8),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  if (widget.showGrabber && !effFromTop)
                                    GestureDetector(
                                      behavior: HitTestBehavior.opaque,
                                      onVerticalDragStart: (_) => _dragCtrl.start(),
                                      onVerticalDragUpdate: (d) => _dragCtrl.update(d.delta),
                                      onVerticalDragEnd: (_) => _dragCtrl.end(),
                                      onVerticalDragCancel: _dragCtrl.cancel,
                                      child: const SizedBox(width: double.infinity, child: GlassGrabber()),
                                    ),
                                  Flexible(child: RepaintBoundary(child: widget.child)),
                                  if (widget.showGrabber && effFromTop)
                                    GestureDetector(
                                      behavior: HitTestBehavior.opaque,
                                      onVerticalDragStart: (_) => _dragCtrl.start(),
                                      onVerticalDragUpdate: (d) => _dragCtrl.update(d.delta),
                                      onVerticalDragEnd: (_) => _dragCtrl.end(),
                                      onVerticalDragCancel: _dragCtrl.cancel,
                                      child: const SizedBox(width: double.infinity, child: GlassGrabber()),
                                    ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              );

              return Stack(
                fit: StackFit.expand,
                children: [
                  GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: widget.onDismiss,
                    child: FadeTransition(
                      opacity: _clampedCtrl,
                      child: ColoredBox(color: p.scrim(0.28)),
                    ),
                  ),
                  Positioned(
                    left: widget.edgeMargin,
                    right: widget.edgeMargin,
                    top: effFromTop ? widget.anchorOffset : null,
                    bottom: effFromTop ? null : widget.anchorOffset,
                    child: Align(
                      alignment: align,
                      child: menuCard,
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


class _InvertedCapsuleClipper extends CustomClipper<Path> {
  final Rect hole;
  const _InvertedCapsuleClipper(this.hole);

  @override
  Path getClip(Size size) {
    final outer = Offset.zero & size;
    final path = Path()
      ..fillType = PathFillType.evenOdd
      ..addRect(outer);
    if (!hole.isEmpty) {
      path.addRRect(
        RRect.fromRectAndRadius(hole, Radius.circular(hole.height * 0.5)),
      );
    }
    return path;
  }

  @override
  bool shouldReclip(covariant _InvertedCapsuleClipper oldClipper) =>
      oldClipper.hole != hole;
}
