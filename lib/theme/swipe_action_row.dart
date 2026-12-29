import 'dart:math' as math;
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'apple_icons.dart';
import 'aurex_theme.dart';

/// Apple UIScrollView rubber-band resistance formula.
double _appleRubberband(double over, double dim, [double c = 0.55]) {
  if (over <= 0.0 || dim <= 0.0) return 0.0;
  return (over * dim * c) / (dim + c * over);
}

/// Unified horizontal swipe row matching Aurex's original SwipeActionRow:
///   • Swipe RIGHT (dx > 0) = Delete / Close / Hide (red pill on left, slide-out + destructive haptic)
///   • Swipe LEFT  (dx < 0) = Share (accent pill on right, spring-back + success haptic;
///     muted gray rubber-band + warn haptic when unavailable)
class SwipeActionRow extends StatefulWidget {
  final Key itemKey;
  final Widget child;
  final VoidCallback? onDelete;
  final VoidCallback? onShare;
  final VoidCallback? onShareBlocked;
  final bool canShare;
  final bool enabled;
  final double cornerRadius;

  /// When true (e.g. delete opens a confirmation dialog), springs back before calling [onDelete]
  /// instead of sliding the row off-screen.
  final bool springBackOnDelete;
  final AppleIconData? deleteIcon;
  final AppleIconData? shareIcon;
  final Color? deleteColor;
  final Color? shareColor;

  const SwipeActionRow({
    super.key,
    required this.itemKey,
    required this.child,
    this.onDelete,
    this.onShare,
    this.onShareBlocked,
    this.canShare = true,
    this.enabled = true,
    this.cornerRadius = kCardRadius,
    this.springBackOnDelete = false,
    this.deleteIcon,
    this.shareIcon,
    this.deleteColor,
    this.shareColor,
  });

  static final ValueNotifier<int> _resetSignal = ValueNotifier<int>(0);
  static Object? _activeToken;

  static void resetAll({Object? exceptToken}) {
    _activeToken = exceptToken;
    _resetSignal.value = _resetSignal.value + 1;
  }

  @override
  State<SwipeActionRow> createState() => _SwipeActionRowState();
}

class _SwipeActionRowState extends State<SwipeActionRow> with TickerProviderStateMixin {
  AnimationController? _slideCtrl;
  AnimationController? _popCtrl;
  final ValueNotifier<double> _offsetX = ValueNotifier<double>(0.0);
  final ValueNotifier<double> _popScale = ValueNotifier<double>(1.0);

  double _widthPx = 320.0;
  bool _isDragging = false;
  bool _armed = false;
  bool _dismissing = false;

  // dampingRatio ≈ 0.72, stiffness = 460 -> damping = 2 * 0.72 * sqrt(460) ≈ 30.89
  static const _springBackDesc = SpringDescription(mass: 1.0, stiffness: 460.0, damping: 30.89);
  // dampingRatio ≈ 0.48, stiffness = 520 -> damping = 2 * 0.48 * sqrt(520) ≈ 21.89
  static const _iconPopDesc = SpringDescription(mass: 1.0, stiffness: 520.0, damping: 21.89);

  @override
  void initState() {
    super.initState();
    SwipeActionRow._resetSignal.addListener(_onGlobalReset);
  }

  @override
  void dispose() {
    SwipeActionRow._resetSignal.removeListener(_onGlobalReset);
    if (identical(SwipeActionRow._activeToken, this)) SwipeActionRow._activeToken = null;
    _slideCtrl?.dispose();
    _popCtrl?.dispose();
    _offsetX.dispose();
    _popScale.dispose();
    super.dispose();
  }

  void _onGlobalReset() {
    if (!mounted || identical(SwipeActionRow._activeToken, this) || _dismissing) return;
    if (_offsetX.value.abs() > 0.5 || _isDragging) _springBack();
  }

  void _ensureControllers() {
    _slideCtrl ??= AnimationController.unbounded(vsync: this, value: _offsetX.value)
      ..addListener(() {
        if (!_isDragging && mounted) _offsetX.value = _slideCtrl!.value;
      });
    _popCtrl ??= AnimationController.unbounded(vsync: this, value: _popScale.value)
      ..addListener(() {
        if (mounted) _popScale.value = _popCtrl!.value.clamp(0.7, 1.38);
      });
  }

  bool get _reduceMotion => mounted && MediaQuery.disableAnimationsOf(context);
  bool get _hasDelete => widget.onDelete != null;
  bool get _hasShareSlot => widget.onShare != null || widget.onShareBlocked != null;
  bool get _shareActive => widget.canShare && widget.onShare != null;

  double get _threshold => (_widthPx * 0.28).clamp(72.0, 120.0);

  void _animatePop(bool armed) {
    final target = armed ? 1.20 : 1.0;
    if (_reduceMotion) {
      _popScale.value = target;
      return;
    }
    _ensureControllers();
    _popCtrl!.value = _popScale.value;
    _popCtrl!.animateWith(SpringSimulation(_iconPopDesc, _popScale.value, target, armed ? 2.4 : 0.0));
  }

  void _springBack([double velocityPx = 0.0]) {
    _isDragging = false;
    _armed = false;
    _animatePop(false);
    if (_offsetX.value.abs() < 0.5 || _reduceMotion) {
      if (_offsetX.value != 0.0) _offsetX.value = 0.0;
      return;
    }
    _ensureControllers();
    _slideCtrl!.value = _offsetX.value;
    _slideCtrl!
        .animateWith(SpringSimulation(_springBackDesc, _offsetX.value, 0.0, velocityPx * 0.14))
        .whenComplete(() {
      if (mounted && !_isDragging && !_dismissing) _offsetX.value = 0.0;
    });
  }

  void _dismissRight() {
    _isDragging = false;
    _armed = false;
    AurexHaptics.destructive();
    if (widget.springBackOnDelete) {
      _springBack();
      widget.onDelete?.call();
      return;
    }
    if (_reduceMotion) {
      _offsetX.value = 0.0;
      widget.onDelete?.call();
      return;
    }
    _dismissing = true;
    _ensureControllers();
    _slideCtrl!.value = _offsetX.value;
    _slideCtrl!
        .animateTo(
          _widthPx * 1.08,
          duration: const Duration(milliseconds: 175),
          curve: AurexMotion.easeOutStrong,
        )
        .whenComplete(() {
      if (!mounted) return;
      _dismissing = false;
      widget.onDelete?.call();
      if (mounted) {
        _popScale.value = 1.0;
        _offsetX.value = 0.0;
      }
    });
  }

  void _onDragStart(DragStartDetails _) {
    if (_dismissing) return;
    SwipeActionRow.resetAll(exceptToken: this);
    _ensureControllers();
    _slideCtrl!.stop();
    _isDragging = true;
    _armed = false;
    AurexHaptics.dragStart();
  }

  void _onDragUpdate(DragUpdateDetails d) {
    if (!_isDragging || _dismissing) return;
    final dx = d.delta.dx;
    final cur = _offsetX.value;
    double next;

    if (cur + dx > 0) {
      if (!_hasDelete) {
        next = 0.0;
      } else {
        final raw = cur + dx;
        final limit = _threshold * 1.35;
        next = raw <= limit ? raw : limit + _appleRubberband(raw - limit, _widthPx);
      }
    } else if (cur + dx < 0) {
      if (!_hasShareSlot) {
        next = 0.0;
      } else if (!_shareActive) {
        next = (cur + dx * 0.30).clamp(-_threshold * 0.60, 0.0);
      } else {
        final raw = cur + dx;
        final limit = _threshold * 1.20;
        final mag = raw.abs();
        next = mag <= limit ? raw : -(limit + _appleRubberband(mag - limit, _widthPx * 0.65));
      }
    } else {
      next = 0.0;
    }

    _offsetX.value = next;

    final nowArmed = (next >= _threshold && _hasDelete) || (next <= -_threshold && _shareActive);
    if (nowArmed != _armed) {
      _armed = nowArmed;
      _animatePop(nowArmed);
      if (nowArmed) {
        AurexHaptics.threshold();
      } else {
        AurexHaptics.tick();
      }
    }
  }

  void _onDragEnd(DragEndDetails d) {
    if (!_isDragging || _dismissing) return;
    final vx = d.velocity.pixelsPerSecond.dx;
    final cur = _offsetX.value;
    final th = _threshold;

    // Swipe RIGHT = Delete / Hide
    final commitRight = _hasDelete && (cur >= th || (cur > th * 0.45 && vx > 650));
    if (commitRight) {
      _dismissRight();
      return;
    }

    // Swipe LEFT = Share (or blocked feedback)
    if (cur < 0 && _hasShareSlot) {
      if (!_shareActive) {
        final hitBlocked = cur <= -th * 0.50;
        _springBack(vx);
        if (hitBlocked) {
          AurexHaptics.warn();
          widget.onShareBlocked?.call();
        }
        return;
      }
      final commitLeft = cur <= -th || (cur < -th * 0.45 && vx < -650);
      _springBack(vx);
      if (commitLeft) {
        AurexHaptics.success();
        widget.onShare?.call();
      }
      return;
    }

    _springBack(vx);
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.enabled || (!_hasDelete && !_hasShareSlot)) return widget.child;
    final p = AurexPalette.of(context);
    final accent = AurexGlassScope.of(context).accent;
    final delCol = widget.deleteColor ?? p.bad;
    final shrCol = _shareActive ? (widget.shareColor ?? accent) : p.textTertiary.withValues(alpha: 0.72);
    final reduceMotion = MediaQuery.disableAnimationsOf(context);

    return LayoutBuilder(
      builder: (context, constraints) {
        if (constraints.maxWidth.isFinite && constraints.maxWidth > 60) {
          _widthPx = constraints.maxWidth;
        }
        return GestureDetector(
          key: widget.itemKey,
          behavior: HitTestBehavior.translucent,
          onHorizontalDragStart: _onDragStart,
          onHorizontalDragUpdate: _onDragUpdate,
          onHorizontalDragEnd: _onDragEnd,
          onHorizontalDragCancel: () => _springBack(),
          child: ValueListenableBuilder<double>(
            valueListenable: _offsetX,
            child: widget.child,
            builder: (_, dx, cachedChild) {
              if (dx.abs() < 0.5) return cachedChild!;
              final isRight = dx > 0;
              final reveal = ((dx.abs() - 14.0) / 48.0).clamp(0.0, 1.0);
              final pillW = (dx.abs() + 18.0).clamp(0.0, _widthPx);
              final bgCol = isRight ? delCol : shrCol;
              final icon = isRight
                  ? (widget.deleteIcon ?? AppleIcons.delete)
                  : (widget.shareIcon ?? AppleIcons.share);
              final contentAlpha = isRight && !reduceMotion
                  ? (1.0 - 0.58 * (dx / _widthPx).clamp(0.0, 1.0)).clamp(0.25, 1.0)
                  : 1.0;

              return ClipRRect(
                borderRadius: BorderRadius.circular(widget.cornerRadius),
                child: Stack(
                  alignment: Alignment.center,
                  children: [
                    Positioned(
                      top: 0,
                      bottom: 0,
                      left: isRight ? 0 : null,
                      right: isRight ? null : 0,
                      width: pillW,
                      child: DecoratedBox(
                        decoration: BoxDecoration(
                          color: bgCol,
                          borderRadius: BorderRadius.circular(widget.cornerRadius),
                        ),
                      ),
                    ),
                    Positioned.fill(
                      child: Align(
                        alignment: isRight ? Alignment.centerLeft : Alignment.centerRight,
                        child: Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 22),
                          child: ValueListenableBuilder<double>(
                            valueListenable: _popScale,
                            builder: (_, pop, __) {
                              final scale = (0.65 + 0.35 * reveal) * pop;
                              return Opacity(
                                opacity: reveal,
                                child: Transform.scale(
                                  scale: scale,
                                  child: AppleIcon(icon, color: Colors.white, size: 23),
                                ),
                              );
                            },
                          ),
                        ),
                      ),
                    ),
                    Transform.translate(
                      offset: Offset(dx, 0),
                      child: contentAlpha < 0.999
                          ? Opacity(opacity: contentAlpha, child: cachedChild!)
                          : cachedChild!,
                    ),
                  ],
                ),
              );
            },
          ),
        );
      },
    );
  }
}

// ── SwipeExcludeZone, SwipeTabCard & EdgeSwipeBack ───────────────────────────

/// Tracks horizontal swipe-excluded inner child regions (sliders, carousels)
/// matching Kotlin `SwipeExcludeZone` + `LocalSwipeExcludeZone`.
class SwipeExcludeZone {
  final Map<Object, Rect> _zones = <Object, Rect>{};

  void setZone(Object token, Rect globalRect) => _zones[token] = globalRect;
  void removeZone(Object token) => _zones.remove(token);

  bool contains(Offset globalPos) {
    for (final r in _zones.values) {
      if (r.contains(globalPos)) return true;
    }
    return false;
  }
}

class SwipeExcludeScope extends InheritedWidget {
  final SwipeExcludeZone zone;
  const SwipeExcludeScope({super.key, required this.zone, required super.child});

  static SwipeExcludeZone? maybeOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<SwipeExcludeScope>()?.zone;

  @override
  bool updateShouldNotify(covariant SwipeExcludeScope old) => !identical(old.zone, zone);
}

/// Unified horizontal swipe-to-close / swipe-to-share tab card matching Kotlin `SwipeTabCard`:
///   • Swipe RIGHT (dx > 0) = Close tab (red backdrop, tilt + fade + slide-out + destructive haptic)
/// Strict axis-locked horizontal recognizer that yields immediately to vertical
/// scroll motion so scrolling a tab grid/list never triggers accidental swipes.
class _IntentionalHorizontalDragRecognizer extends OneSequenceGestureRecognizer {
  GestureDragStartCallback? onStart;
  GestureDragUpdateCallback? onUpdate;
  GestureDragEndCallback? onEnd;
  VoidCallback? onCancel;

  int? _pointer;
  Offset _downPos = Offset.zero;
  Offset _lastPos = Offset.zero;
  bool _accepted = false;
  VelocityTracker? _velocity;

  @override
  void addAllowedPointer(PointerDownEvent event) {
    if (_pointer != null) return;
    _pointer = event.pointer;
    _downPos = event.position;
    _lastPos = event.position;
    _accepted = false;
    _velocity = VelocityTracker.withKind(event.kind)
      ..addPosition(event.timeStamp, event.position);
    super.addAllowedPointer(event);
  }

  @override
  void handleEvent(PointerEvent event) {
    if (event.pointer != _pointer) return;
    if (event is PointerMoveEvent) {
      _velocity?.addPosition(event.timeStamp, event.position);
      final total = event.position - _downPos;
      final step = event.position - _lastPos;
      _lastPos = event.position;
      if (!_accepted) {
        final absX = total.dx.abs();
        final absY = total.dy.abs();
        // Yield immediately to vertical/diagonal scrolling.
        if (absY >= 10.0 || (total.distance >= 8.0 && absY > absX * 0.55)) {
          _reset(event.pointer);
          resolve(GestureDisposition.rejected);
          return;
        }
        // Accept only on deliberate, predominantly horizontal swipe.
        if (absX >= 24.0 && absX >= absY * 2.1) {
          _accepted = true;
          resolve(GestureDisposition.accepted);
          onStart?.call(DragStartDetails(
            sourceTimeStamp: event.timeStamp,
            globalPosition: _downPos,
            localPosition: event.localPosition - total,
          ));
          onUpdate?.call(DragUpdateDetails(
            sourceTimeStamp: event.timeStamp,
            delta: Offset(total.dx, 0),
            primaryDelta: total.dx,
            globalPosition: event.position,
            localPosition: event.localPosition,
          ));
        }
      } else {
        onUpdate?.call(DragUpdateDetails(
          sourceTimeStamp: event.timeStamp,
          delta: Offset(step.dx, 0),
          primaryDelta: step.dx,
          globalPosition: event.position,
          localPosition: event.localPosition,
        ));
      }
    } else if (event is PointerUpEvent) {
      final wasAccepted = _accepted;
      final vel = _velocity?.getVelocity() ?? Velocity.zero;
      _reset(event.pointer);
      if (wasAccepted) {
        onEnd?.call(DragEndDetails(velocity: vel, primaryVelocity: vel.pixelsPerSecond.dx));
      } else {
        resolve(GestureDisposition.rejected);
      }
    } else if (event is PointerCancelEvent) {
      final wasAccepted = _accepted;
      _reset(event.pointer);
      if (wasAccepted) {
        onCancel?.call();
      } else {
        resolve(GestureDisposition.rejected);
      }
    }
  }

  void _reset(int pointer) {
    stopTrackingPointer(pointer);
    _pointer = null;
    _accepted = false;
    _velocity = null;
  }

  @override
  void acceptGesture(int pointer) {}

  @override
  void rejectGesture(int pointer) {
    if (pointer != _pointer) return;
    final wasAccepted = _accepted;
    _reset(pointer);
    if (wasAccepted) onCancel?.call();
  }

  @override
  void didStopTrackingLastPointer(int pointer) {
    _pointer = null;
    _accepted = false;
    _velocity = null;
  }

  @override
  String get debugDescription => 'intentionalHorizontalDrag';
}

///   • Swipe LEFT  (dx < 0) = Share tab (accent backdrop, spring-back + success haptic;
///     muted gray rubber-band + warn haptic when unavailable)
class SwipeTabCard extends StatefulWidget {
  final bool enabled;
  final bool canShare;
  final VoidCallback onClose;
  final VoidCallback onShare;
  final VoidCallback? onShareBlocked;
  final double cornerRadius;
  final Widget child;

  const SwipeTabCard({
    super.key,
    required this.enabled,
    required this.canShare,
    required this.onClose,
    required this.onShare,
    this.onShareBlocked,
    this.cornerRadius = 26.0,
    required this.child,
  });

  @override
  State<SwipeTabCard> createState() => _SwipeTabCardState();
}

class _SwipeTabCardState extends State<SwipeTabCard> with TickerProviderStateMixin {
  AnimationController? _slideCtrl;
  AnimationController? _popCtrl;
  final ValueNotifier<double> _offsetX = ValueNotifier<double>(0.0);
  final ValueNotifier<double> _popScale = ValueNotifier<double>(1.0);

  double _widthPx = 300.0;
  bool _dragging = false;
  bool _armed = false;
  bool _dismissing = false;

  static const _springBackDesc = SpringDescription(mass: 1.0, stiffness: 460.0, damping: 30.89);
  static const _iconPopDesc = SpringDescription(mass: 1.0, stiffness: 520.0, damping: 21.89);

  @override
  void initState() {
    super.initState();
    SwipeActionRow._resetSignal.addListener(_onGlobalReset);
  }

  @override
  void dispose() {
    SwipeActionRow._resetSignal.removeListener(_onGlobalReset);
    if (identical(SwipeActionRow._activeToken, this)) SwipeActionRow._activeToken = null;
    _slideCtrl?.dispose();
    _popCtrl?.dispose();
    _offsetX.dispose();
    _popScale.dispose();
    super.dispose();
  }

  void _onGlobalReset() {
    if (!mounted || identical(SwipeActionRow._activeToken, this) || _dismissing) return;
    if (_offsetX.value.abs() > 0.5 || _dragging) _springBack();
  }

  void _ensureCtrl() {
    _slideCtrl ??= AnimationController.unbounded(vsync: this, value: _offsetX.value)
      ..addListener(() {
        if (!_dragging && mounted) _offsetX.value = _slideCtrl!.value;
      });
    _popCtrl ??= AnimationController.unbounded(vsync: this, value: _popScale.value)
      ..addListener(() {
        if (mounted) _popScale.value = _popCtrl!.value.clamp(0.7, 1.38);
      });
  }

  bool get _reduceMotion => mounted && MediaQuery.disableAnimationsOf(context);
  double get _rightThreshold => (_widthPx * 0.44).clamp(74.0, 148.0);
  double get _leftThreshold => (_widthPx * 0.40).clamp(68.0, 110.0);
  double get _maxLeft => math.min(_widthPx * 0.54, 146.0);

  void _animatePop(bool armed) {
    final target = armed ? 1.20 : 1.0;
    if (_reduceMotion) {
      _popScale.value = target;
      return;
    }
    _ensureCtrl();
    _popCtrl!.value = _popScale.value;
    _popCtrl!.animateWith(SpringSimulation(_iconPopDesc, _popScale.value, target, armed ? 2.4 : 0.0));
  }

  void _springBack([double vx = 0.0]) {
    _dragging = false;
    _armed = false;
    _animatePop(false);
    if (_offsetX.value.abs() < 0.5 || _reduceMotion) {
      if (_offsetX.value != 0.0) _offsetX.value = 0.0;
      return;
    }
    _ensureCtrl();
    _slideCtrl!.value = _offsetX.value;
    _slideCtrl!
        .animateWith(SpringSimulation(_springBackDesc, _offsetX.value, 0.0, vx * 0.14))
        .whenComplete(() {
      if (mounted && !_dragging && !_dismissing) _offsetX.value = 0.0;
    });
  }

  void _dismissRight([double vx = 0.0]) {
    _dragging = false;
    _armed = false;
    AurexHaptics.destructive();
    if (_reduceMotion) {
      _offsetX.value = 0.0;
      widget.onClose();
      return;
    }
    _dismissing = true;
    _ensureCtrl();
    _slideCtrl!.value = _offsetX.value;
    final speedT = (vx.clamp(0.0, 2200.0) / 2200.0);
    final durMs = (165 - (75 * speedT)).round().clamp(90, 165);
    _slideCtrl!
        .animateTo(
          _widthPx * 1.25,
          duration: Duration(milliseconds: durMs),
          curve: AurexMotion.easeOutStrong,
        )
        .whenComplete(() {
      if (!mounted) return;
      _dismissing = false;
      widget.onClose();
      if (mounted) {
        _popScale.value = 1.0;
        _offsetX.value = 0.0;
      }
    });
  }

  void _onDragStart(DragStartDetails _) {
    if (_dismissing) return;
    SwipeActionRow.resetAll(exceptToken: this);
    _ensureCtrl();
    _slideCtrl!.stop();
    _dragging = true;
    _armed = false;
    AurexHaptics.dragStart();
  }

  void _onDragUpdate(DragUpdateDetails d) {
    if (!_dragging || _dismissing) return;
    final dx = d.delta.dx;
    final cur = _offsetX.value;
    double next;

    if (cur + dx < 0) {
      if (!widget.canShare) {
        final rawMag = (cur + dx).abs();
        next = -_appleRubberband(rawMag * 0.65, _leftThreshold * 0.72);
      } else {
        final raw = cur + dx;
        final mag = raw.abs();
        next = mag <= _maxLeft ? raw : -(_maxLeft + _appleRubberband(mag - _maxLeft, _widthPx * 0.45));
      }
    } else {
      final raw = cur + dx;
      final limit = _rightThreshold * 1.45;
      next = raw <= limit ? raw : limit + _appleRubberband(raw - limit, _widthPx);
    }

    _offsetX.value = next;

    final nowArmed = next >= _rightThreshold || (next <= -_leftThreshold && widget.canShare);
    if (nowArmed != _armed) {
      _armed = nowArmed;
      _animatePop(nowArmed);
      if (nowArmed) {
        AurexHaptics.threshold();
      } else {
        AurexHaptics.tick();
      }
    }
  }

  void _onDragEnd(DragEndDetails d) {
    if (!_dragging || _dismissing) return;
    final cur = _offsetX.value;
    final vx = d.velocity.pixelsPerSecond.dx;

    // Swipe RIGHT = Close tab (deliberate distance or strong intentional flick)
    final commitClose = cur >= _rightThreshold || (cur > _rightThreshold * 0.58 && vx > 850);
    if (commitClose) {
      _dismissRight(vx);
      return;
    }

    // Swipe LEFT = Share tab
    if (cur < 0) {
      if (!widget.canShare) {
        final hitBlocked = cur <= -_leftThreshold * 0.55;
        _springBack(vx);
        if (hitBlocked) {
          AurexHaptics.warn();
          widget.onShareBlocked?.call();
        }
        return;
      }
      final commitShare = cur <= -_leftThreshold || (cur < -_leftThreshold * 0.58 && vx < -850);
      _springBack(vx);
      if (commitShare) {
        AurexHaptics.success();
        widget.onShare();
      }
      return;
    }

    _springBack(vx);
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.enabled) return widget.child;
    final p = AurexPalette.of(context);
    final accent = AurexGlassScope.of(context).accent;
    final reduceMotion = MediaQuery.disableAnimationsOf(context);

    return LayoutBuilder(
      builder: (context, constraints) {
        if (constraints.maxWidth.isFinite && constraints.maxWidth > 60) {
          _widthPx = constraints.maxWidth;
        }
        return RawGestureDetector(
          behavior: HitTestBehavior.translucent,
          gestures: <Type, GestureRecognizerFactory>{
            _IntentionalHorizontalDragRecognizer:
                GestureRecognizerFactoryWithHandlers<_IntentionalHorizontalDragRecognizer>(
              () => _IntentionalHorizontalDragRecognizer(),
              (_IntentionalHorizontalDragRecognizer instance) {
                instance
                  ..onStart = _onDragStart
                  ..onUpdate = _onDragUpdate
                  ..onEnd = _onDragEnd
                  ..onCancel = _springBack;
              },
            ),
          },
          child: ValueListenableBuilder<double>(
            valueListenable: _offsetX,
            child: widget.child,
            builder: (_, dx, cachedChild) {
              if (dx.abs() < 0.5) return cachedChild!;
              final isClose = dx > 0;
              final th = isClose ? _rightThreshold : _leftThreshold;
              final frac = (dx.abs() / th).clamp(0.0, 1.0);
              final reveal = ((dx.abs() - 12.0) / 42.0).clamp(0.0, 1.0);
              final bgCol = isClose
                  ? p.bad.withValues(alpha: (0.28 + 0.64 * frac).clamp(0.0, 0.92))
                  : (widget.canShare
                      ? accent.withValues(alpha: (0.28 + 0.64 * frac).clamp(0.0, 0.92))
                      : p.textTertiary.withValues(alpha: (0.22 + 0.36 * frac).clamp(0.0, 0.58)));
              final icon = isClose ? AppleIcons.delete : AppleIcons.share;

              final rotRad = reduceMotion
                  ? 0.0
                  : (dx / _widthPx).clamp(-1.2, 1.2) * ((isClose ? 6.0 : 2.5) * math.pi / 180.0);
              final cardScale = reduceMotion ? 1.0 : (1.0 - (isClose ? 0.045 : 0.02) * frac);
              final cardAlpha = isClose && !reduceMotion
                  ? (1.0 - 0.58 * (dx / _widthPx).clamp(0.0, 1.0)).clamp(0.25, 1.0)
                  : 1.0;

              Widget transformed = Transform.translate(
                offset: Offset(dx, 0),
                child: rotRad != 0.0 || cardScale != 1.0
                    ? Transform.rotate(
                        angle: rotRad,
                        child: Transform.scale(
                          scale: cardScale,
                          child: cachedChild!,
                        ),
                      )
                    : cachedChild!,
              );
              if (cardAlpha < 0.999) {
                transformed = Opacity(opacity: cardAlpha, child: transformed);
              }

              return Stack(
                alignment: Alignment.center,
                clipBehavior: Clip.none,
                children: [
                  Positioned.fill(
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        color: bgCol,
                        borderRadius: BorderRadius.circular(widget.cornerRadius),
                      ),
                      child: Align(
                        alignment: isClose ? Alignment.centerLeft : Alignment.centerRight,
                        child: Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 20),
                          child: ValueListenableBuilder<double>(
                            valueListenable: _popScale,
                            builder: (_, pop, __) {
                              final scale = (0.65 + 0.35 * reveal) * pop;
                              return Opacity(
                                opacity: reveal,
                                child: Transform.scale(
                                  scale: scale,
                                  child: AppleIcon(icon, color: Colors.white, size: 23),
                                ),
                              );
                            },
                          ),
                        ),
                      ),
                    ),
                  ),
                  transformed,
                ],
              );
            },
          ),
        );
      },
    );
  }
}

/// Interactive left-edge swipe-back gesture with curved glass back pill
/// matching Kotlin `Modifier.edgeSwipeBack`.
class EdgeSwipeBack extends StatefulWidget {
  final bool enabled;
  final double edgeWidth;
  final VoidCallback onBack;
  final Widget child;

  const EdgeSwipeBack({
    super.key,
    required this.enabled,
    this.edgeWidth = 28.0,
    required this.onBack,
    required this.child,
  });

  @override
  State<EdgeSwipeBack> createState() => _EdgeSwipeBackState();
}

class _EdgeSwipeBackState extends State<EdgeSwipeBack> with SingleTickerProviderStateMixin {
  final ValueNotifier<double> _dragX = ValueNotifier<double>(0.0);
  AnimationController? _springCtrl;
  bool _tracking = false;
  bool _armed = false;

  static const _springDesc = SpringDescription(mass: 1.0, stiffness: 580.0, damping: 46.0);

  @override
  void dispose() {
    _springCtrl?.dispose();
    _dragX.dispose();
    super.dispose();
  }

  void _ensureCtrl() {
    _springCtrl ??= AnimationController.unbounded(vsync: this, value: _dragX.value)
      ..addListener(() {
        if (!_tracking && mounted) _dragX.value = _springCtrl!.value.clamp(0.0, double.infinity);
      });
  }

  void _springBack([double vx = 0.0]) {
    _tracking = false;
    _armed = false;
    if (_dragX.value <= 0.5) {
      if (_dragX.value != 0.0) _dragX.value = 0.0;
      return;
    }
    _ensureCtrl();
    _springCtrl!.value = _dragX.value;
    _springCtrl!.animateWith(SpringSimulation(_springDesc, _dragX.value, 0.0, vx * 0.14)).whenComplete(() {
      if (mounted && !_tracking) _dragX.value = 0.0;
    });
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = AurexGlassScope.of(context).accent;

    return LayoutBuilder(
      builder: (context, constraints) {
        final w = constraints.maxWidth.isFinite ? constraints.maxWidth : 360.0;
        final threshold = (w * 0.18).clamp(48.0, 84.0);

        return Stack(
          fit: StackFit.passthrough,
          children: [
            widget.child,
            if (widget.enabled)
              Positioned(
                left: 0,
                top: 0,
                bottom: 0,
                width: widget.edgeWidth,
                child: GestureDetector(
                  behavior: HitTestBehavior.translucent,
                  onHorizontalDragStart: (_) {
                    _ensureCtrl();
                    _springCtrl!.stop();
                    _tracking = true;
                    _armed = false;
                    _dragX.value = 0.0;
                  },
                  onHorizontalDragUpdate: (d) {
                    if (!_tracking) return;
                    final raw = (_dragX.value + d.delta.dx).clamp(0.0, double.infinity);
                    final limit = threshold * 1.15;
                    final next = raw <= limit ? raw : limit + _appleRubberband(raw - limit, w * 0.45);
                    final nowArmed = next >= threshold;
                    if (nowArmed != _armed) {
                      _armed = nowArmed;
                      if (nowArmed) {
                        AurexHaptics.threshold();
                      } else {
                        AurexHaptics.tick();
                      }
                    }
                    _dragX.value = next;
                  },
                  onHorizontalDragEnd: (d) {
                    if (!_tracking) return;
                    final cur = _dragX.value;
                    final vx = d.velocity.pixelsPerSecond.dx;
                    final trigger = _armed || (cur > threshold * 0.45 && vx > 340);
                    _springBack(vx);
                    if (trigger) {
                      AurexHaptics.tap();
                      widget.onBack();
                    }
                  },
                  onHorizontalDragCancel: () => _springBack(),
                ),
              ),
            ValueListenableBuilder<double>(
              valueListenable: _dragX,
              builder: (_, dragX, __) {
                if (dragX <= 2.0) return const SizedBox.shrink();
                final armed = dragX >= threshold;
                final frac = (dragX / threshold).clamp(0.0, 1.0);
                return Positioned(
                  left: 8.0 + (dragX * 0.28).clamp(0.0, 28.0),
                  top: 0,
                  bottom: 0,
                  child: IgnorePointer(
                    child: Center(
                      child: Opacity(
                        opacity: (frac * 1.4).clamp(0.0, 1.0),
                        child: Transform.scale(
                          scale: armed ? 1.12 : (0.75 + 0.25 * frac),
                          child: GlassSurface(
                            radius: 22,
                            variant: armed ? GlassVariant.tinted : GlassVariant.liquid,
                            tint: armed ? accent : null,
                            useBlur: false,
                            child: SizedBox(
                              width: 44,
                              height: 44,
                              child: Center(
                                child: AppleIcon(
                                  AppleIcons.arrowBack,
                                  size: 20,
                                  color: armed ? Colors.white : p.textPrimary,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                );
              },
            ),
          ],
        );
      },
    );
  }
}
