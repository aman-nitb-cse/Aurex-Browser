part of '../aurex_components.dart';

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
  _ClampedAnimation(this.parent, {this.gain = 1.0});

  @override
  final Animation<double> parent;
  final double gain;

  @override
  double get value => (parent.value * gain).clamp(0.0, 1.0);
}

class _LiquidFloatingWindowState extends State<LiquidFloatingWindow> with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.visible ? 1.0 : 0.0,
  );
  late final Animation<double> _clampedCtrl = _ClampedAnimation(_ctrl);
  // Reaches 1.0 within the first ~30% of the spring bloom so FadeTransition drops
  // its OpacityLayer early and BackdropFilter never pops in at the end of opening.
  late final Animation<double> _fastGlassOpacity = _ClampedAnimation(_ctrl, gain: 3.2);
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
                opacity: _fastGlassOpacity,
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
