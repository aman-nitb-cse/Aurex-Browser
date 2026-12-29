import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import 'aurex_theme.dart';

/// Axis layout mode matching Kotlin `DragSelectAxis`.
enum DragSelectAxis { vertical, horizontal, grid }

/// Exact Flutter port of Kotlin `DragSelect.kt` (upgraded with reversible range sweep):
/// Long-press any item to start multi-select, then slide smoothly across rows, horizontal chips,
/// or 2D grid cards with contiguous reversible range selection, edge auto-scroll, and crisp haptics.
class DragSelectController<T> {
  final Map<T, GlobalKey> _keys = <T, GlobalKey>{};
  final Map<T, Set<BuildContext>> _contexts = <T, Set<BuildContext>>{};
  final Set<T> _touchedInStroke = <T>{};
  Set<T>? _preStrokeSelected;
  final Set<T> _activeRange = <T>{};
  final ValueNotifier<bool> draggingNotifier = ValueNotifier<bool>(false);
  bool _dragging = false;
  bool _adding = true;
  T? _anchorId;
  int _lastRangeEndIdx = -1;

  bool get isDragging => _dragging;
  bool get isAdding => _adding;
  T? get anchorId => _anchorId;

  GlobalKey keyFor(T id) => _keys.putIfAbsent(id, () => GlobalKey());

  void registerContext(T id, BuildContext ctx) {
    _contexts.putIfAbsent(id, () => <BuildContext>{}).add(ctx);
  }

  void unregisterContext(T id, BuildContext ctx) {
    final set = _contexts[id];
    if (set == null) return;
    set.remove(ctx);
    if (set.isEmpty) _contexts.remove(id);
  }

  Rect? rectFor(T id) {
    final ctxSet = _contexts[id];
    if (ctxSet != null) {
      for (final ctx in ctxSet) {
        if (!ctx.mounted) continue;
        final ro = ctx.findRenderObject();
        if (ro is RenderBox && ro.hasSize && ro.attached) {
          return ro.localToGlobal(Offset.zero) & ro.size;
        }
      }
    }
    final keyCtx = _keys[id]?.currentContext;
    if (keyCtx != null && keyCtx.mounted) {
      final ro = keyCtx.findRenderObject();
      if (ro is RenderBox && ro.hasSize && ro.attached) {
        return ro.localToGlobal(Offset.zero) & ro.size;
      }
    }
    return null;
  }

  void pruneMissing(Iterable<T> activeIds) {
    final activeSet = activeIds.toSet();
    _keys.removeWhere((k, _) => !activeSet.contains(k));
    _contexts.removeWhere((k, _) => !activeSet.contains(k));
  }

  void startStroke(
    T anchorId, {
    required bool adding,
    Set<T>? preStrokeSelected,
  }) {
    _dragging = true;
    _adding = adding;
    _anchorId = anchorId;
    _lastRangeEndIdx = -1;
    _preStrokeSelected = preStrokeSelected != null ? Set<T>.from(preStrokeSelected) : null;
    _activeRange
      ..clear()
      ..add(anchorId);
    _touchedInStroke
      ..clear()
      ..add(anchorId);
    draggingNotifier.value = true;
    AurexHaptics.dragStart();
  }

  void updateAtGlobalOffset(
    Offset globalPos,
    void Function(T id, bool select) onApply, {
    List<T>? orderedIds,
    DragSelectAxis axis = DragSelectAxis.grid,
  }) {
    if (!_dragging) return;
    T? hitId;
    T? axisFallbackId;

    bool checkContext(T id, BuildContext? ctx) {
      if (ctx == null || !ctx.mounted) return false;
      final ro = ctx.findRenderObject();
      if (ro is! RenderBox || !ro.hasSize || !ro.attached) return false;
      final rect = ro.localToGlobal(Offset.zero) & ro.size;
      if (rect.contains(globalPos)) {
        hitId = id;
        return true;
      }
      if (axisFallbackId == null) {
        if (axis == DragSelectAxis.horizontal &&
            globalPos.dx >= rect.left - 5.0 &&
            globalPos.dx <= rect.right + 5.0) {
          axisFallbackId = id;
        } else if (axis == DragSelectAxis.vertical &&
            globalPos.dy >= rect.top - 5.0 &&
            globalPos.dy <= rect.bottom + 5.0) {
          axisFallbackId = id;
        }
      }
      return false;
    }

    for (final entry in _contexts.entries) {
      var matched = false;
      for (final ctx in entry.value) {
        if (checkContext(entry.key, ctx)) {
          matched = true;
          break;
        }
      }
      if (matched) break;
    }
    if (hitId == null) {
      for (final entry in _keys.entries) {
        if (checkContext(entry.key, entry.value.currentContext)) break;
      }
    }
    final resolvedHit = hitId ?? axisFallbackId;
    if (resolvedHit == null) return;

    // Fast contiguous range sweep when orderedIds is supplied (never skips items on fast flicks!)
    if (orderedIds != null && _anchorId != null) {
      final anchorIdx = orderedIds.indexOf(_anchorId as T);
      final hitIdx = orderedIds.indexOf(resolvedHit);
      if (anchorIdx >= 0 && hitIdx >= 0 && hitIdx != _lastRangeEndIdx) {
        _lastRangeEndIdx = hitIdx;
        final lo = anchorIdx < hitIdx ? anchorIdx : hitIdx;
        final hi = anchorIdx > hitIdx ? anchorIdx : hitIdx;
        final nextRange = <T>{};
        for (var i = lo; i <= hi; i++) {
          nextRange.add(orderedIds[i]);
        }

        var anyChanged = false;
        final pre = _preStrokeSelected;
        if (pre != null) {
          // Reversible sweep: items leaving the drag range restore their pre-stroke state.
          for (final oldItem in _activeRange) {
            if (!nextRange.contains(oldItem)) {
              onApply(oldItem, pre.contains(oldItem));
              anyChanged = true;
            }
          }
          for (final newItem in nextRange) {
            if (!_activeRange.contains(newItem)) {
              onApply(newItem, _adding);
              anyChanged = true;
            }
          }
          _activeRange
            ..clear()
            ..addAll(nextRange);
        } else {
          for (final item in nextRange) {
            if (_touchedInStroke.add(item)) {
              onApply(item, _adding);
              anyChanged = true;
            }
          }
        }
        if (anyChanged) AurexHaptics.scroll();
        return;
      }
    }

    if (_touchedInStroke.add(resolvedHit)) {
      AurexHaptics.scroll();
      onApply(resolvedHit, _adding);
    }
  }

  void endStroke() {
    if (_dragging) AurexHaptics.dragEnd();
    _dragging = false;
    _anchorId = null;
    _lastRangeEndIdx = -1;
    _preStrokeSelected = null;
    _activeRange.clear();
    _touchedInStroke.clear();
    if (draggingNotifier.value) draggingNotifier.value = false;
  }

  void dispose() {
    draggingNotifier.dispose();
  }
}

/// Wraps a scrollable list, row, or grid so active long-press drag strokes sweep smoothly
/// with automatic viewport-edge scrolling matching Kotlin `DragSelect.kt`.
class DragSelectRegion<T> extends StatefulWidget {
  final DragSelectController<T> controller;
  final void Function(T id, bool select) onApply;
  final VoidCallback? onStrokeEnd;
  final ScrollController? scrollController;
  final DragSelectAxis axis;
  final bool reverseLayout;
  final List<T>? orderedIds;
  final double autoScrollEdgeExtent;
  final Widget child;

  const DragSelectRegion({
    super.key,
    required this.controller,
    required this.onApply,
    this.onStrokeEnd,
    this.scrollController,
    this.axis = DragSelectAxis.vertical,
    this.reverseLayout = false,
    this.orderedIds,
    this.autoScrollEdgeExtent = 74.0,
    required this.child,
  });

  @override
  State<DragSelectRegion<T>> createState() => _DragSelectRegionState<T>();
}

class _DragSelectRegionState<T> extends State<DragSelectRegion<T>> {
  Ticker? _autoScrollTicker;
  Duration _lastAutoScrollElapsed = Duration.zero;
  double _autoScrollVelocity = 0.0;
  Offset? _lastGlobalPos;

  @override
  void dispose() {
    _stopAutoScroll();
    super.dispose();
  }

  void _stopAutoScroll() {
    _autoScrollTicker?.dispose();
    _autoScrollTicker = null;
    _lastAutoScrollElapsed = Duration.zero;
    _autoScrollVelocity = 0.0;
  }

  void _finishStrokeIfActive() {
    _stopAutoScroll();
    if (widget.controller.isDragging) {
      widget.controller.endStroke();
      widget.onStrokeEnd?.call();
    }
  }

  void _updateAutoScroll(Offset globalPos) {
    final sc = widget.scrollController;
    if (sc == null || !sc.hasClients || !widget.controller.isDragging) {
      _stopAutoScroll();
      return;
    }
    final ro = context.findRenderObject();
    if (ro is! RenderBox || !ro.hasSize || !ro.attached) {
      _stopAutoScroll();
      return;
    }
    final local = ro.globalToLocal(globalPos);
    final edge = widget.autoScrollEdgeExtent;
    final extent = widget.axis == DragSelectAxis.horizontal ? ro.size.width : ro.size.height;
    final coord = widget.axis == DragSelectAxis.horizontal ? local.dx : local.dy;

    double vel = 0.0;
    if (coord < edge) {
      vel = -((edge - coord) / edge).clamp(0.0, 1.0) * 15.0;
    } else if (coord > extent - edge) {
      vel = ((coord - (extent - edge)) / edge).clamp(0.0, 1.0) * 15.0;
    }
    if (widget.reverseLayout) vel = -vel;
    _autoScrollVelocity = vel;
    if (vel.abs() < 0.4) {
      _stopAutoScroll();
      return;
    }
    if (_autoScrollTicker == null) {
      _lastAutoScrollElapsed = Duration.zero;
      _autoScrollTicker = Ticker((elapsed) {
        if (!mounted || !widget.controller.isDragging || !sc.hasClients) {
          _stopAutoScroll();
          return;
        }
        final dtMs = _lastAutoScrollElapsed == Duration.zero
            ? 16.6667
            : (elapsed - _lastAutoScrollElapsed).inMicroseconds / 1000.0;
        _lastAutoScrollElapsed = elapsed;
        final step = _autoScrollVelocity * (dtMs / 16.6667).clamp(0.25, 3.0);
        final next = (sc.offset + step).clamp(0.0, sc.position.maxScrollExtent);
        if ((next - sc.offset).abs() > 0.2) {
          sc.jumpTo(next);
          final gp = _lastGlobalPos;
          if (gp != null) {
            widget.controller.updateAtGlobalOffset(
              gp,
              widget.onApply,
              orderedIds: widget.orderedIds,
              axis: widget.axis,
            );
          }
        }
      })..start();
    }
  }

  @override
  Widget build(BuildContext context) {
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerMove: (ev) {
        if (!widget.controller.isDragging) return;
        _lastGlobalPos = ev.position;
        widget.controller.updateAtGlobalOffset(
          ev.position,
          widget.onApply,
          orderedIds: widget.orderedIds,
          axis: widget.axis,
        );
        _updateAutoScroll(ev.position);
      },
      onPointerUp: (_) => _finishStrokeIfActive(),
      onPointerCancel: (_) => _finishStrokeIfActive(),
      child: widget.child,
    );
  }
}

/// Collision-free drag-select item registration wrapper.
/// Registers its own `BuildContext` with `DragSelectController` on mount/unmount
/// instead of attaching a `GlobalKey`, preventing Duplicate GlobalKey crashes or
/// stolen `ListView` elements during layout transitions.
class DragSelectTarget<T> extends StatefulWidget {
  final DragSelectController<T> controller;
  final T id;
  final Widget child;

  const DragSelectTarget({
    super.key,
    required this.controller,
    required this.id,
    required this.child,
  });

  @override
  State<DragSelectTarget<T>> createState() => _DragSelectTargetState<T>();
}

class _DragSelectTargetState<T> extends State<DragSelectTarget<T>> {
  @override
  void initState() {
    super.initState();
    widget.controller.registerContext(widget.id, context);
  }

  @override
  void didUpdateWidget(covariant DragSelectTarget<T> oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.controller != widget.controller || oldWidget.id != widget.id) {
      oldWidget.controller.unregisterContext(oldWidget.id, context);
      widget.controller.registerContext(widget.id, context);
    }
  }

  @override
  void dispose() {
    widget.controller.unregisterContext(widget.id, context);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => widget.child;
}
