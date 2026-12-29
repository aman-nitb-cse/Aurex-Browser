part of '../aurex_components.dart';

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
                          child: Opacity(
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


