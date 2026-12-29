part of '../browser_screen.dart';

/// Arena-immune bottom toolbar swipe surface.
/// Uses a raw `Listener` to drive `_TabSwipeBridge` reliably regardless of child button
/// gesture recognizers, paired with a lightweight `_ToolbarDragClaimRecognizer` that
/// claims the arena past 9dp solely to suppress accidental child taps after a swipe.
class _ToolbarSwipeSurface extends StatefulWidget {
  const _ToolbarSwipeSurface({
    required this.enabled,
    required this.bridge,
    required this.child,
  });

  final bool enabled;
  final _TabSwipeBridge bridge;
  final Widget child;

  @override
  State<_ToolbarSwipeSurface> createState() => _ToolbarSwipeSurfaceState();
}

class _ToolbarSwipeSurfaceState extends State<_ToolbarSwipeSurface> {
  static const double _slop = 9.0;

  int? _activePointer;
  Offset _downPos = Offset.zero;
  Offset _lastPos = Offset.zero;
  bool _dragging = false;
  VelocityTracker? _velocityTracker;

  @override
  void didUpdateWidget(covariant _ToolbarSwipeSurface oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.enabled && _activePointer != null) {
      final wasDragging = _dragging;
      _reset();
      if (wasDragging) widget.bridge.handlePanCancel();
    }
  }

  void _reset() {
    _activePointer = null;
    _dragging = false;
    _velocityTracker = null;
  }

  void _onPointerDown(PointerDownEvent event) {
    if (!widget.enabled) return;
    if (_activePointer != null) {
      // Reset any stale pointer state if a prior gesture ended without up/cancel.
      if (_dragging) widget.bridge.handlePanCancel();
      _reset();
    }
    _activePointer = event.pointer;
    _downPos = event.position;
    _lastPos = event.position;
    _dragging = false;
    _velocityTracker = VelocityTracker.withKind(event.kind)
      ..addPosition(event.timeStamp, event.position);
  }

  void _onPointerMove(PointerMoveEvent event) {
    if (!widget.enabled || event.pointer != _activePointer) return;
    _velocityTracker?.addPosition(event.timeStamp, event.position);
    final total = event.position - _downPos;
    final delta = event.position - _lastPos;
    _lastPos = event.position;
    if (!_dragging) {
      if (total.distance >= _slop) {
        _dragging = true;
        widget.bridge.suppressVerticalTray = widget.bridge.isTabCounterPointer(event.pointer);
        widget.bridge.handlePanStart(DragStartDetails(
          sourceTimeStamp: event.timeStamp,
          globalPosition: _downPos,
          localPosition: event.localPosition - total,
        ));
        widget.bridge.handlePanUpdate(DragUpdateDetails(
          sourceTimeStamp: event.timeStamp,
          delta: total,
          globalPosition: event.position,
          localPosition: event.localPosition,
        ));
      }
    } else {
      widget.bridge.handlePanUpdate(DragUpdateDetails(
        sourceTimeStamp: event.timeStamp,
        delta: delta,
        globalPosition: event.position,
        localPosition: event.localPosition,
      ));
    }
  }

  void _onPointerUp(PointerUpEvent event) {
    if (event.pointer != _activePointer) {
      widget.bridge.clearTabCounterPointer(event.pointer);
      return;
    }
    final wasDragging = _dragging;
    final vel = _velocityTracker?.getVelocity() ?? Velocity.zero;
    _reset();
    if (wasDragging) {
      widget.bridge.handlePanEnd(DragEndDetails(velocity: vel));
    }
    widget.bridge.clearTabCounterPointer(event.pointer);
  }

  void _onPointerCancel(PointerCancelEvent event) {
    if (event.pointer != _activePointer) {
      widget.bridge.clearTabCounterPointer(event.pointer);
      return;
    }
    final wasDragging = _dragging;
    _reset();
    if (wasDragging) {
      widget.bridge.handlePanCancel();
    }
    widget.bridge.clearTabCounterPointer(event.pointer);
  }

  @override
  Widget build(BuildContext context) {
    return Listener(
      behavior: HitTestBehavior.opaque,
      onPointerDown: _onPointerDown,
      onPointerMove: _onPointerMove,
      onPointerUp: _onPointerUp,
      onPointerCancel: _onPointerCancel,
      child: RawGestureDetector(
        behavior: HitTestBehavior.opaque,
        gestures: widget.enabled
            ? <Type, GestureRecognizerFactory>{
                _ToolbarDragClaimRecognizer:
                    GestureRecognizerFactoryWithHandlers<_ToolbarDragClaimRecognizer>(
                  () => _ToolbarDragClaimRecognizer(bridge: widget.bridge),
                  (_ToolbarDragClaimRecognizer instance) {
                    instance.bridge = widget.bridge;
                  },
                ),
              }
            : const <Type, GestureRecognizerFactory>{},
        child: widget.child,
      ),
    );
  }
}

/// Lightweight arena claimer: once pointer travel crosses 9dp, accepts the gesture
/// so child toolbar buttons cancel their tap/long-press instead of firing on release.
class _ToolbarDragClaimRecognizer extends OneSequenceGestureRecognizer {
  _ToolbarDragClaimRecognizer({this.bridge});

  static const double _slop = 16.0;

  _TabSwipeBridge? bridge;
  int? _activePointer;
  Offset _downPos = Offset.zero;
  bool _accepted = false;

  @override
  void addAllowedPointer(PointerDownEvent event) {
    if (_activePointer != null) return;
    _activePointer = event.pointer;
    _downPos = event.position;
    _accepted = false;
    super.addAllowedPointer(event);
  }

  @override
  void handleEvent(PointerEvent event) {
    if (event.pointer != _activePointer) return;
    if (event is PointerMoveEvent) {
      final delta = event.position - _downPos;
      if (!_accepted && bridge != null && bridge!.isTabCounterPointer(event.pointer) && delta.distance >= 8.0 && delta.dy.abs() >= delta.dx.abs()) {
        _clear(event.pointer);
        resolve(GestureDisposition.rejected);
        return;
      }
      if (!_accepted && delta.distance >= _slop) {
        _accepted = true;
        resolve(GestureDisposition.accepted);
      }
    } else if (event is PointerUpEvent || event is PointerCancelEvent) {
      final wasAccepted = _accepted;
      _clear(event.pointer);
      if (!wasAccepted) {
        resolve(GestureDisposition.rejected);
      }
    }
  }

  void _clear(int pointer) {
    stopTrackingPointer(pointer);
    _activePointer = null;
    _accepted = false;
  }

  @override
  void acceptGesture(int pointer) {}

  @override
  void rejectGesture(int pointer) {
    if (pointer != _activePointer) return;
    _clear(pointer);
  }

  @override
  void didStopTrackingLastPointer(int pointer) {
    _activePointer = null;
    _accepted = false;
  }

  @override
  String get debugDescription => 'toolbarDragClaim';
}

/// Bridges whole-toolbar pan gestures with the address pill and the live webpage viewport.
class _TabSwipeBridge {
  final ValueNotifier<double> dragPx = ValueNotifier<double>(0.0);
  final ValueNotifier<double> verticalDragPx = ValueNotifier<double>(0.0);
  final ValueNotifier<bool> armed = ValueNotifier<bool>(false);
  final ValueNotifier<({int seq, int dir})> commitEvent =
      ValueNotifier<({int seq, int dir})>((seq: 0, dir: 0));
  double travelWidth = 230.0;
  int _seq = 0;
  bool suppressVerticalTray = false;
  int? _tabCounterPointer;

  void markTabCounterPointerDown(int pointer) {
    _tabCounterPointer = pointer;
  }

  bool isTabCounterPointer(int pointer) => _tabCounterPointer == pointer;

  void clearTabCounterPointer(int pointer) {
    if (_tabCounterPointer == pointer) {
      _tabCounterPointer = null;
      suppressVerticalTray = false;
    }
  }

  Object? _owner;
  void Function(DragStartDetails)? _onPanStart;
  void Function(DragUpdateDetails)? _onPanUpdate;
  void Function(DragEndDetails)? _onPanEnd;
  VoidCallback? _onPanCancel;

  void attach({
    required Object owner,
    required void Function(DragStartDetails) onPanStart,
    required void Function(DragUpdateDetails) onPanUpdate,
    required void Function(DragEndDetails) onPanEnd,
    required VoidCallback onPanCancel,
  }) {
    _owner = owner;
    _onPanStart = onPanStart;
    _onPanUpdate = onPanUpdate;
    _onPanEnd = onPanEnd;
    _onPanCancel = onPanCancel;
  }

  void detach(Object owner) {
    if (_owner != owner) return;
    _owner = null;
    _onPanStart = null;
    _onPanUpdate = null;
    _onPanEnd = null;
    _onPanCancel = null;
  }

  void handlePanStart(DragStartDetails d) => _onPanStart?.call(d);
  void handlePanUpdate(DragUpdateDetails d) => _onPanUpdate?.call(d);
  void handlePanEnd(DragEndDetails d) => _onPanEnd?.call(d);
  void handlePanCancel() => _onPanCancel?.call();

  void notifyCommit(int dir) {
    commitEvent.value = (seq: ++_seq, dir: dir);
  }

  void dispose() {
    _owner = null;
    _onPanStart = null;
    _onPanUpdate = null;
    _onPanEnd = null;
    _onPanCancel = null;
    dragPx.dispose();
    verticalDragPx.dispose();
    armed.dispose();
    commitEvent.dispose();
  }
}

/// 1:1 finger-tracking Safari-style live horizontal tab carousel viewport.
/// Keeps every TabWebViewHost mounted with its GlobalObjectKey(t) so ZERO WebViews
/// are ever recreated or reparented, while sliding the current tab and incoming
/// neighbor side-by-side across a crisp 14px gap in perfect lockstep with the URL pill.
class _TabSwipeCarouselViewport extends StatelessWidget {
  final BrowserController ctrl;
  final _TabSwipeBridge bridge;
  final AurexPalette palette;
  final Color accent;
  final BrowserTab activeTab;
  final void Function(BrowserTab tab) onFocusAddress;
  final VoidCallback onOpenBookmarks;
  final void Function(BrowserTab tab, LinkContextData data) onLongPressLink;

  const _TabSwipeCarouselViewport({
    required this.ctrl,
    required this.bridge,
    required this.palette,
    required this.accent,
    required this.activeTab,
    required this.onFocusAddress,
    required this.onOpenBookmarks,
    required this.onLongPressLink,
  });

  static const double _pageGap = 14.0;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) {
        final viewportW = constraints.maxWidth > 0
            ? constraints.maxWidth
            : MediaQuery.sizeOf(context).width;
        final stride = viewportW + _pageGap;
        final gapBg = palette.dark ? const Color(0xFF0A0C12) : const Color(0xFFE9ECF2);
        return ValueListenableBuilder<double>(
            valueListenable: bridge.dragPx,
            builder: (context, dx, _) {
              final isSwiping = dx.abs() > 0.35;
              final travel = math.max(80.0, bridge.travelWidth);
              final dragFrac = isSwiping ? (dx / travel).clamp(-1.08, 1.08) : 0.0;
              final neighborDir = dragFrac >= 0 ? -1 : 1;
              final neighbor = isSwiping ? ctrl.adjacentModeTab(neighborDir) : null;
              final curTx = dragFrac * stride;
              final neighborTx = curTx + (neighborDir == -1 ? -stride : stride);

              final double? gapLeft = (isSwiping && neighbor != null)
                  ? (neighborDir == -1 ? (curTx - _pageGap) : (curTx + viewportW))
                  : null;

              return Stack(
              fit: StackFit.expand,
              clipBehavior: Clip.hardEdge,
              children: [
                ...ctrl.tabs.map((t) {
                  final isCurrent = t.id == activeTab.id;
                  final isNeighbor = neighbor != null && t.id == neighbor.id;
                  final visible = isCurrent || isNeighbor;

                  Widget pageChild;
                  if (t.isHome) {
                    if (!visible) {
                      pageChild = SizedBox.shrink(key: ValueKey('home_idle_${t.id}'));
                    } else {
                      pageChild = StartPage(
                        key: ValueKey('home_${t.id}'),
                        ctrl: ctrl,
                        tab: t,
                        onFocusAddress: () => onFocusAddress(t),
                        onOpenBookmarks: onOpenBookmarks,
                      );
                    }
                  } else if (t.isSleeping) {
                    pageChild = SizedBox.shrink(key: ValueKey('sleep_${t.id}'));
                  } else if (ctrl.overlayHostedTabId == t.id) {
                    pageChild = isNeighbor
                        ? ColoredBox(
                            key: ValueKey('pip_peek_${t.id}'),
                            color: gapBg,
                            child: Center(
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  FaviconAvatar(
                                    url: t.url,
                                    fallbackLetter: t.displayTitle.isNotEmpty
                                        ? t.displayTitle[0].toUpperCase()
                                        : 'A',
                                    fallbackColor: accent,
                                    size: 46,
                                  ),
                                  const SizedBox(height: 12),
                                  Padding(
                                    padding: const EdgeInsets.symmetric(horizontal: 28),
                                    child: Text(
                                      t.displayTitle,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        color: palette.textPrimary,
                                        fontSize: 15,
                                        fontWeight: FontWeight.w600,
                                        decoration: TextDecoration.none,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          )
                        : SizedBox.shrink(key: ValueKey('pip_hosted_${t.id}'));
                  } else {
                    pageChild = TabWebViewHost(
                      key: GlobalObjectKey(t.rendererKey),
                      ctrl: ctrl,
                      tab: t,
                      onLongPressLink: (data) => onLongPressLink(t, data),
                    );
                  }

                  final double tx = (visible && isSwiping)
                      ? (isCurrent ? curTx : neighborTx)
                      : 0.0;

                  // Keep wrapper topology constant so TabWebViewHost (PlatformView) is never reparented
                  // when drag starts or settles back to 0.
                  return Offstage(
                    key: ValueKey('tab_slot_${t.id}'),
                    offstage: !visible,
                    child: RepaintBoundary(
                      child: IgnorePointer(
                        ignoring: isNeighbor,
                        child: Transform.translate(
                          offset: Offset(tx, 0.0),
                          child: pageChild,
                        ),
                      ),
                    ),
                  );
                }),
                if (gapLeft != null)
                  Positioned(
                    left: gapLeft,
                    top: 0,
                    bottom: 0,
                    width: _pageGap,
                    child: IgnorePointer(child: ColoredBox(color: gapBg)),
                  ),
              ],
              );
            },
          );
      },
    );
  }
}

