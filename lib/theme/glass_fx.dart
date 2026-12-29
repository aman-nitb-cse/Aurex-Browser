import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import '../core/engines/perf_tools.dart';
import 'aurex_theme.dart';

/// Matches Kotlin `LocalWindowInteractive`: when false during a floating window/sheet
/// collapse animation, touches pass straight through to underlying content on Frame 0.
class AurexWindowInteractiveScope extends InheritedWidget {
  final bool interactive;

  const AurexWindowInteractiveScope({
    super.key,
    required this.interactive,
    required super.child,
  });

  static bool of(BuildContext context) {
    final s = context.dependOnInheritedWidgetOfExactType<AurexWindowInteractiveScope>();
    return s?.interactive ?? true;
  }

  @override
  bool updateShouldNotify(covariant AurexWindowInteractiveScope old) => old.interactive != interactive;
}

/// Top/bottom optical scroll-edge fade matching Kotlin `ScrollEdgeBlur`.
/// Auto-disabled when `AurexPerfTier.instance.lightGpu` is active.
class ScrollEdgeBlur extends StatelessWidget {
  final bool isTop;
  final bool active;
  final double height;
  final double strength;

  const ScrollEdgeBlur({
    super.key,
    required this.isTop,
    required this.active,
    required this.height,
    this.strength = 1.0,
  });

  @override
  Widget build(BuildContext context) {
    if (AurexPerfTier.instance.lightGpu) return const SizedBox.shrink();
    final dark = AurexPalette.of(context).dark;
    final c = dark ? Colors.black : const Color(0xFFECEFF6);
    final baseA = dark ? 0.78 : 0.84;
    final target = active ? strength.clamp(0.0, 1.0) : 0.0;

    return IgnorePointer(
      child: AnimatedOpacity(
        opacity: target,
        duration: const Duration(milliseconds: 220),
        curve: AurexMotion.easeApple,
        child: SizedBox(
          width: double.infinity,
          height: height,
          child: DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                stops: isTop ? const [0.0, 0.58, 1.0] : const [0.0, 0.42, 1.0],
                colors: isTop
                    ? [
                        c.withValues(alpha: baseA),
                        c.withValues(alpha: baseA * 0.42),
                        Colors.transparent,
                      ]
                    : [
                        Colors.transparent,
                        c.withValues(alpha: baseA * 0.42),
                        c.withValues(alpha: baseA),
                      ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Subtle Apple iOS grabber pill shown on draggable floating sheets & menus matching `GlassGrabber`.
class GlassGrabber extends StatelessWidget {
  final EdgeInsetsGeometry padding;

  const GlassGrabber({super.key, this.padding = const EdgeInsets.symmetric(vertical: 4.0)});

  @override
  Widget build(BuildContext context) {
    final dark = AurexPalette.of(context).dark;
    return Padding(
      padding: padding,
      child: Center(
        child: Container(
          width: 34.0,
          height: 4.0,
          decoration: BoxDecoration(
            color: dark ? Colors.white.withValues(alpha: 0.28) : Colors.black.withValues(alpha: 0.18),
            borderRadius: BorderRadius.circular(2.0),
          ),
        ),
      ),
    );
  }
}

/// Exact iOS rubber-band elastic damping formula matching Kotlin `rubberBand`.
double rubberBand(double raw, double limit) {
  final a = raw.abs();
  if (a == 0.0 || limit <= 0.0) return 0.0;
  return (raw < 0 ? -1.0 : 1.0) * ((a * limit) / (a + limit));
}

/// Dismiss gesture direction for floating Apple Liquid Glass windows/sheets/menus.
enum LiquidDismissDir { none, down, up, horizontal, any }

/// 3D elastic liquid-glass floating window pull & directional dismiss wrapper
/// matching Kotlin `GlassWindowDragState` + `liquidWindowTransform` + `liquidWindowHandle`.
/// Imperative drag handle bridge so a grabber strip inside a scrollable floating window
/// can drive [LiquidWindowDrag] without competing with inner vertical scrollables.
class LiquidWindowDragController {
  _LiquidWindowDragState? _state;
  void start() => _state?._startDrag();
  void update(Offset delta) => _state?._updateDrag(delta);
  void end() => _state?._endDrag();
  void cancel() => _state?._cancelDrag();
}

class LiquidWindowDrag extends StatefulWidget {
  final Widget child;
  final bool enabled;
  final double maxPullDp;
  final LiquidDismissDir dismissDir;
  final double dismissThresholdDp;
  final VoidCallback? onDismiss;
  /// When true, the body only listens to horizontal drag so inner vertical scrollables
  /// (e.g. menu lists) never fight a PanGestureRecognizer in the gesture arena.
  final bool verticalScrollChild;
  final LiquidWindowDragController? controller;

  const LiquidWindowDrag({
    super.key,
    required this.child,
    this.enabled = true,
    this.maxPullDp = 52.0,
    this.dismissDir = LiquidDismissDir.none,
    this.dismissThresholdDp = 74.0,
    this.onDismiss,
    this.verticalScrollChild = false,
    this.controller,
  });

  @override
  State<LiquidWindowDrag> createState() => _LiquidWindowDragState();
}

class _LiquidWindowDragState extends State<LiquidWindowDrag> with SingleTickerProviderStateMixin {
  static final SpringDescription _snapSpring = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 420.0, ratio: 0.68);
  late final AnimationController _snapCtrl = AnimationController.unbounded(vsync: this, value: 1.0);
  final ValueNotifier<int> _dragTick = ValueNotifier<int>(0);
  late final Listenable _merged = Listenable.merge([_snapCtrl, _dragTick]);
  Offset _raw = Offset.zero;
  Offset _live = Offset.zero;
  Offset _snapStart = Offset.zero;
  bool _dragging = false;
  bool _armedDismiss = false;

  @override
  void initState() {
    super.initState();
    widget.controller?._state = this;
  }

  @override
  void didUpdateWidget(covariant LiquidWindowDrag oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.controller != widget.controller) {
      if (oldWidget.controller?._state == this) oldWidget.controller?._state = null;
      widget.controller?._state = this;
    }
  }

  @override
  void dispose() {
    if (widget.controller?._state == this) widget.controller?._state = null;
    _dragTick.dispose();
    _snapCtrl.dispose();
    super.dispose();
  }

  bool _checkDismiss(Offset raw) {
    switch (widget.dismissDir) {
      case LiquidDismissDir.none:
        return false;
      case LiquidDismissDir.down:
        return raw.dy >= widget.dismissThresholdDp;
      case LiquidDismissDir.up:
        return -raw.dy >= widget.dismissThresholdDp;
      case LiquidDismissDir.horizontal:
        return raw.dx.abs() >= widget.dismissThresholdDp;
      case LiquidDismissDir.any:
        return raw.distance >= widget.dismissThresholdDp;
    }
  }

  void _startDrag() {
    if (!widget.enabled || AurexPerfTier.instance.reducedMotion) return;
    _snapCtrl.stop();
    _raw = Offset.zero;
    _live = Offset.zero;
    _dragging = true;
    _armedDismiss = false;
    AurexHaptics.dragStart();
    _dragTick.value++;
  }

  void _updateDrag(Offset delta) {
    if (!_dragging) return;
    _raw += delta;
    final lim = widget.maxPullDp.clamp(12.0, 140.0);
    _live = Offset(rubberBand(_raw.dx, lim), rubberBand(_raw.dy, lim));
    final armed = _checkDismiss(_raw);
    if (armed != _armedDismiss) {
      _armedDismiss = armed;
      if (armed) {
        AurexHaptics.threshold();
      } else {
        AurexHaptics.tick();
      }
    }
    _dragTick.value++;
  }

  void _endDrag() {
    if (!_dragging) return;
    _dragging = false;
    if (_armedDismiss && widget.onDismiss != null) {
      _live = Offset.zero;
      _snapStart = Offset.zero;
      _dragTick.value++;
      widget.onDismiss!();
      return;
    }
    AurexHaptics.dragEnd();
    _snapStart = _live;
    _snapCtrl.animateWith(SpringSimulation(_snapSpring, 0.0, 1.0, 0.0));
    _dragTick.value++;
  }

  void _cancelDrag() {
    if (!_dragging) return;
    _dragging = false;
    _snapStart = _live;
    _snapCtrl.animateWith(SpringSimulation(_snapSpring, 0.0, 1.0, 0.0));
    _dragTick.value++;
  }

  @override
  Widget build(BuildContext context) {
    final interactive = AurexWindowInteractiveScope.of(context);
    if (!widget.enabled || AurexPerfTier.instance.reducedMotion || MediaQuery.disableAnimationsOf(context)) {
      return IgnorePointer(ignoring: !interactive, child: widget.child);
    }
    return IgnorePointer(
      ignoring: !interactive,
      child: GestureDetector(
        behavior: HitTestBehavior.translucent,
        onPanStart: widget.verticalScrollChild ? null : (_) => _startDrag(),
        onPanUpdate: widget.verticalScrollChild ? null : (d) => _updateDrag(d.delta),
        onPanEnd: widget.verticalScrollChild ? null : (_) => _endDrag(),
        onPanCancel: widget.verticalScrollChild ? null : _cancelDrag,
        onHorizontalDragStart: widget.verticalScrollChild ? (_) => _startDrag() : null,
        onHorizontalDragUpdate: widget.verticalScrollChild ? (d) => _updateDrag(Offset(d.delta.dx, 0.0)) : null,
        onHorizontalDragEnd: widget.verticalScrollChild ? (_) => _endDrag() : null,
        onHorizontalDragCancel: widget.verticalScrollChild ? _cancelDrag : null,
        child: AnimatedBuilder(
          animation: _merged,
          child: widget.child,
          builder: (_, child) {
            final t = _dragging ? 0.0 : _snapCtrl.value;
            final cur = _dragging ? _live : Offset(_snapStart.dx * (1.0 - t), _snapStart.dy * (1.0 - t));
            final dx = cur.dx;
            final dy = cur.dy;
            final isIdle = dx.abs() < 0.05 && dy.abs() < 0.05 && !_dragging;
            final Matrix4 m;
            if (isIdle) {
              m = Matrix4.identity();
            } else {
              final maxP = widget.maxPullDp.clamp(1.0, 200.0);
              final nx = (dx / maxP).clamp(-1.6, 1.6);
              final ny = (dy / maxP).clamp(-1.6, 1.6);
              final act = _dragging ? 1.0 : (1.0 - t).clamp(0.0, 1.0);
              final lift = 1.0 + 0.016 * act;
              final sx = (lift * (1.0 + nx.abs() * 0.036 - ny.abs() * 0.024)).clamp(0.92, 1.09);
              final sy = (lift * (1.0 + ny.abs() * 0.036 - nx.abs() * 0.024)).clamp(0.92, 1.09);
              final rotY = (nx * 4.2).clamp(-6.5, 6.5) * (math.pi / 180.0);
              final rotX = (-ny * 4.2).clamp(-6.5, 6.5) * (math.pi / 180.0);
              m = Matrix4.identity()
                ..setEntry(3, 2, 0.0012)
                ..multiply(Matrix4.translationValues(dx, dy, 0.0))
                ..rotateX(rotX)
                ..rotateY(rotY)
                ..multiply(Matrix4.diagonal3Values(sx, sy, 1.0));
            }
            // Always keep Transform in the tree (identity when idle) so child state & BackdropFilter never remount.
            return Transform(alignment: Alignment.center, transform: m, child: child);
          },
        ),
      ),
    );
  }
}

/// Elastic overscroll jelly stretch wrapper matching Kotlin `liquidOverscrollJelly`.
/// Auto-disabled on `AurexPerfTier.instance.lightGpu` for zero overhead.
class LiquidOverscrollJelly extends StatefulWidget {
  final Widget child;
  final double maxStretch;

  const LiquidOverscrollJelly({
    super.key,
    required this.child,
    this.maxStretch = 0.045,
  });

  @override
  State<LiquidOverscrollJelly> createState() => _LiquidOverscrollJellyState();
}

class _LiquidOverscrollJellyState extends State<LiquidOverscrollJelly> with SingleTickerProviderStateMixin {
  static final SpringDescription _jellySpring = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 460.0, ratio: 0.72);
  late final AnimationController _reboundCtrl = AnimationController.unbounded(vsync: this, value: 1.0);
  final ValueNotifier<int> _tick = ValueNotifier<int>(0);
  late final Listenable _merged = Listenable.merge([_reboundCtrl, _tick]);
  double _accum = 0.0;
  double _snapFrom = 0.0;

  @override
  void dispose() {
    _tick.dispose();
    _reboundCtrl.dispose();
    super.dispose();
  }

  bool _onNotification(ScrollNotification n) {
    if (AurexPerfTier.instance.lightGpu || AurexPerfTier.instance.reducedMotion) return false;
    if (n.metrics.axis != Axis.vertical) return false;
    if (n is OverscrollNotification && n.overscroll != 0.0) {
      _reboundCtrl.stop();
      _accum = (_accum + n.overscroll * 0.35).clamp(-120.0, 120.0);
      _tick.value++;
    } else if (n is ScrollEndNotification && _accum.abs() > 0.5) {
      _snapFrom = _accum;
      _accum = 0.0;
      _reboundCtrl.animateWith(SpringSimulation(_jellySpring, 0.0, 1.0, 0.0));
      _tick.value++;
    }
    return false;
  }

  @override
  Widget build(BuildContext context) {
    if (AurexPerfTier.instance.lightGpu || AurexPerfTier.instance.reducedMotion || MediaQuery.disableAnimationsOf(context)) return widget.child;
    return NotificationListener<ScrollNotification>(
      onNotification: _onNotification,
      child: AnimatedBuilder(
        animation: _merged,
        child: widget.child,
        builder: (_, child) {
          final v = _accum.abs() > 0.01
              ? _accum
              : _snapFrom * (1.0 - _reboundCtrl.value);
          final isIdle = v.abs() < 0.25;
          final norm = isIdle ? 0.0 : (rubberBand(v, 48.0) / 48.0).clamp(-1.0, 1.0);
          final sy = 1.0 + norm.abs() * widget.maxStretch;
          final sx = 1.0 - norm.abs() * (widget.maxStretch * 0.35);
          // Keep Transform in the tree (identity when idle) so scrollable lists never remount on overscroll.
          return Transform(
            alignment: norm < 0 ? Alignment.topCenter : Alignment.bottomCenter,
            transform: isIdle ? Matrix4.identity() : Matrix4.diagonal3Values(sx, sy, 1.0),
            child: child,
          );
        },
      ),
    );
  }
}

/// Unified Apple iOS 27 scroll container: combines `LiquidOverscrollJelly` elastic bounce
/// with progressive `ScrollEdgeBlur` at the bottom (and optional top) edge.
class AurexScrollEdgeWrapper extends StatelessWidget {
  final Widget child;
  final bool topBlur;
  final bool bottomBlur;
  final double bottomHeight;
  final double bottomStrength;
  final double topHeight;
  final double topStrength;
  final bool jelly;

  const AurexScrollEdgeWrapper({
    super.key,
    required this.child,
    this.topBlur = false,
    this.bottomBlur = true,
    this.bottomHeight = 64.0,
    this.bottomStrength = 0.62,
    this.topHeight = 28.0,
    this.topStrength = 0.45,
    this.jelly = true,
  });

  @override
  Widget build(BuildContext context) {
    final content = jelly ? LiquidOverscrollJelly(child: child) : child;
    if (!topBlur && !bottomBlur) return content;
    return Stack(
      children: [
        content,
        if (topBlur)
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            child: ScrollEdgeBlur(isTop: true, active: true, height: topHeight, strength: topStrength),
          ),
        if (bottomBlur)
          Positioned(
            bottom: 0,
            left: 0,
            right: 0,
            child: ScrollEdgeBlur(isTop: false, active: true, height: bottomHeight, strength: bottomStrength),
          ),
      ],
    );
  }
}
