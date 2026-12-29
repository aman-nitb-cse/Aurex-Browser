import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/central_media_controller.dart';
import '../core/engines/pip_controller.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/favicon_avatar.dart';
import 'aurex_toolbar.dart';
import 'player_hud_widgets.dart';

/// Unified Floating Mini-PiP Overlay matching Aurex Player's Liquid Glass HUD:
///  - Uses exact parent Stack bounds (`LayoutBuilder`) + live `AurexToolbarSpec` clearance so
///    PiP never overlaps the bottom/top toolbar, system nav bar, keyboard, or screen edges.
///  - Permanent non-reparenting video surface subtree with GPU-only scaling during resize and
///    Compact <-> Large transitions (zero PlatformView flash/thrash).
///  - 1-finger drag reposition with interruptible zero-overshoot snap and intentional edge-stash.
///  - 2-finger pinch-to-resize (center-anchored, aspect-locked, zero pointer-count jump).
///  - All-4-corner instant-drag resize (5dp slop, opposite-corner pixel-locked).
///  - Continuously interpolated controls sizing (zero threshold pop) + foreground rim.
class InlineMiniPlayerOverlay extends StatefulWidget {
  final BrowserController ctrl;
  final InlinePipData data;
  final Widget? liveWebChild;
  final VoidCallback? onReturnToBrowserRoot;

  const InlineMiniPlayerOverlay({
    super.key,
    required this.ctrl,
    required this.data,
    this.liveWebChild,
    this.onReturnToBrowserRoot,
  });

  @override
  State<InlineMiniPlayerOverlay> createState() => _InlineMiniPlayerOverlayState();
}

enum _PipCorner { topLeft, topRight, bottomLeft, bottomRight }

/// Ultra-low-latency single-pointer corner drag recognizer (5dp slop).
/// Eliminates the ~18dp dead-zone and competing-arena jump caused by combining
/// `onLongPress*` + `onPan*` + `onTap` on the same `GestureDetector`.
class _InstantCornerDragRecognizer extends OneSequenceGestureRecognizer {
  static const double _kSlop = 5.0;

  VoidCallback? onTap;
  ValueChanged<Offset>? onDragStart;
  ValueChanged<Offset>? onDragUpdate;
  VoidCallback? onDragEnd;

  int? _pointer;
  Offset _downPos = Offset.zero;
  bool _dragging = false;

  @override
  String get debugDescription => 'instant corner drag';

  @override
  void addAllowedPointer(PointerDownEvent event) {
    if (_pointer != null) return;
    _pointer = event.pointer;
    _downPos = event.position;
    _dragging = false;
    startTrackingPointer(event.pointer, event.transform);
  }

  @override
  void handleEvent(PointerEvent event) {
    if (event.pointer != _pointer) return;
    if (event is PointerMoveEvent) {
      if (!_dragging) {
        if ((event.position - _downPos).distance >= _kSlop) {
          _dragging = true;
          resolve(GestureDisposition.accepted);
          onDragStart?.call(event.position);
        }
      } else {
        onDragUpdate?.call(event.position);
      }
    } else if (event is PointerUpEvent) {
      final wasDragging = _dragging;
      _reset(event.pointer);
      if (wasDragging) {
        onDragEnd?.call();
      } else {
        resolve(GestureDisposition.accepted);
        onTap?.call();
      }
    } else if (event is PointerCancelEvent) {
      final wasDragging = _dragging;
      _reset(event.pointer);
      if (wasDragging) {
        onDragEnd?.call();
      }
    }
  }

  void _reset(int pointer) {
    stopTrackingPointer(pointer);
    _pointer = null;
    _dragging = false;
  }

  @override
  void didStopTrackingLastPointer(int pointer) {
    if (_pointer == pointer) {
      _pointer = null;
      _dragging = false;
    }
  }

  @override
  void rejectGesture(int pointer) {
    if (_pointer == pointer) {
      final wasDragging = _dragging;
      _reset(pointer);
      if (wasDragging) {
        onDragEnd?.call();
      }
    }
    super.rejectGesture(pointer);
  }
}

class _InlineMiniPlayerOverlayState extends State<InlineMiniPlayerOverlay>
    with TickerProviderStateMixin {
  MethodChannel? _ch;
  Timer? _hideTimer;
  late final AnimationController _enterCtrl;
  late final AnimationController _expandCtrl;
  late final AnimationController _rectCtrl;
  bool _enterStarted = false;
  bool _surfaceReady = false;
  Timer? _surfaceReadyTimer;

  bool _playing = true;
  bool _showControls = false;
  bool _controlsMounted = false;
  bool _dragging = false;
  bool _pinchActive = false;
  bool _cornerResizing = false;
  bool _expanding = false;
  bool _closing = false;
  int _stashedSide = 0; // 0 = visible, -1 = tucked left, 1 = tucked right
  int _positionMs = 0;
  late int _videoWidth = widget.data.videoWidth;
  late int _videoHeight = widget.data.videoHeight;

  double _dx = 12.0;
  double _dy = 72.0;
  double _widthFrac = 0.25;
  bool _positionedInit = false;
  Rect? _lastSettledRect;

  // Explicit interruptible spring rect animation (snap / stash / Compact <-> Large / bounds glide)
  Rect? _rectFrom;
  Rect? _rectTo;

  // 1-finger drag state (exact global-focal delta = zero drift)
  Offset _dragStartFocal = Offset.zero;
  double _dragStartDx = 0.0;
  double _dragStartDy = 0.0;

  // 2-finger pinch state
  double _pinchStartW = 200.0;
  double _pinchStartScale = 1.0;
  Offset _pinchAnchorCenter = Offset.zero;
  bool _hitResizeBound = false;

  // 4-corner instant-drag resize state (exact opposite-corner anchor)
  _PipCorner? _activeCorner;
  double _cornerAnchorLeft = 0.0;
  double _cornerAnchorRight = 0.0;
  double _cornerAnchorTop = 0.0;
  double _cornerAnchorBottom = 0.0;
  double _cornerStartW = 200.0;
  Offset _cornerStartGlobal = Offset.zero;

  bool get _isInteracting => _dragging || _pinchActive || _cornerResizing;
  bool get _isResizing => _pinchActive || _cornerResizing;

  @override
  void initState() {
    super.initState();
    AurexHaptics.windowOpen();
    _surfaceReady = !widget.data.isLiveWeb;
    if (widget.data.isLiveWeb) {
      _surfaceReadyTimer = Timer(const Duration(milliseconds: 120), () {
        if (mounted && !_surfaceReady) setState(() => _surfaceReady = true);
      });
    }
    _positionMs = widget.data.startPosMs;
    _widthFrac = widget.ctrl.miniPipWidthFrac.clamp(0.0, 1.0);
    _enterCtrl = AnimationController.unbounded(
      vsync: this,
      value: 0.0,
    );
    _expandCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 150),
    );
    _rectCtrl = AnimationController.unbounded(
      vsync: this,
      value: 1.0,
    );
    _rectCtrl.addStatusListener((status) {
      if ((status == AnimationStatus.completed || status == AnimationStatus.dismissed) && mounted) {
        if (_rectFrom != null || _rectTo != null) {
          setState(() {
            _rectFrom = null;
            _rectTo = null;
          });
        }
      }
    });
    PipController.instance.addListener(_onPipSnapChanged);
    if (widget.data.isLiveWeb) {
      _probeLiveVideoSize();
      Future<void>.delayed(const Duration(milliseconds: 380), () {
        if (mounted) _probeLiveVideoSize();
      });
    }
  }

  @override
  void didUpdateWidget(covariant InlineMiniPlayerOverlay oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.data.videoWidth > 16 &&
        widget.data.videoHeight > 16 &&
        (widget.data.videoWidth != _videoWidth ||
            widget.data.videoHeight != _videoHeight)) {
      _videoWidth = widget.data.videoWidth;
      _videoHeight = widget.data.videoHeight;
    }
  }

  Future<void> _probeLiveVideoSize() async {
    final tid = widget.data.liveWebTabId;
    if (tid == null) return;
    final wv = widget.ctrl.webControllers[tid];
    if (wv == null) return;
    try {
      final raw = await wv.pipCommand(
        '(function(){try{document.documentElement.style.setProperty("background","#000","important");'
        'if(document.body)document.body.style.setProperty("background","#000","important");'
        'var vs=document.getElementsByTagName("video"),best=null,ba=0;'
        'for(var i=0;i<vs.length;i++){var v=vs[i];var vw=v.videoWidth||0,vh=v.videoHeight||0;'
        'if(vw>32&&vh>32){var a=vw*vh;if(!v.paused)a*=4;if(a>ba){ba=a;best=v;}}}'
        'if(best){best.style.setProperty("object-fit","cover","important");'
        'return best.videoWidth+","+best.videoHeight;}}catch(e){}return "";})()',
      );
      if (!mounted || raw == null) return;
      final clean = raw.replaceAll('"', '').trim();
      final parts = clean.split(',');
      if (parts.length == 2) {
        final vw = int.tryParse(parts[0].trim()) ?? 0;
        final vh = int.tryParse(parts[1].trim()) ?? 0;
        if (vw > 32 && vh > 32 && (vw != _videoWidth || vh != _videoHeight)) {
          final idx = widget.ctrl.tabs.indexWhere((t) => t.id == tid);
          if (idx >= 0) {
            widget.ctrl.tabs[idx].videoWidth = vw;
            widget.ctrl.tabs[idx].videoHeight = vh;
          }
          setState(() {
            _videoWidth = vw;
            _videoHeight = vh;
          });
        }
      }
    } catch (_) {}
  }

  void _onPipSnapChanged() {
    if (!mounted) return;
    final snap = PipController.instance.snapshot;
    if (snap.active && snap.playing != _playing) {
      setState(() => _playing = snap.playing);
      if (_showControls) _armAutoHide();
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!_enterStarted) {
      _enterStarted = true;
      if (MediaQuery.disableAnimationsOf(context)) {
        _enterCtrl.value = 1.0;
      } else {
        _enterCtrl.animateWith(
          SpringSimulation(AurexMotion.springFluid, 0.0, 1.0, 0.0),
        );
      }
    }
  }

  @override
  void dispose() {
    PipController.instance.removeListener(_onPipSnapChanged);
    _hideTimer?.cancel();
    _surfaceReadyTimer?.cancel();
    _ch?.setMethodCallHandler(null);
    _enterCtrl.dispose();
    _expandCtrl.dispose();
    _rectCtrl.dispose();
    super.dispose();
  }

  double _aspectRatio() {
    if (_videoWidth > 16 && _videoHeight > 16) {
      return (_videoWidth / _videoHeight).clamp(0.42, 2.55);
    }
    return 16.0 / 9.0;
  }

  /// Effective width bounds already capped by `maxH * aspect` so `w` and `h = w / aspect`
  /// are 100% consistent across `build()`, corner resize, pinch, and double-tap toggle.
  ({double minW, double maxW}) _effectiveWidthRange(
    double parentW,
    double sidePad,
    double aspect,
    double maxH,
  ) {
    final usableW = math.max(160.0, parentW - sidePad * 2);
    final isPortrait = aspect < 0.92;
    final minW = isPortrait ? 116.0 : 168.0;
    final double rawMaxW = isPortrait
        ? (parentW * 0.56).clamp(156.0, math.min(250.0, usableW)).toDouble()
        : usableW.clamp(220.0, 360.0).toDouble();
    final double heightCapW = math.max(minW, maxH * aspect);
    final double effMaxW = math.min(math.max(minW + 24.0, rawMaxW), heightCapW);
    return (minW: minW, maxW: math.max(minW + 1.0, effMaxW));
  }

  double _computeWidth(
    double parentW,
    double sidePad,
    double aspect,
    double maxH, [
    double? fracOverride,
  ]) {
    final r = _effectiveWidthRange(parentW, sidePad, aspect, maxH);
    final f = (fracOverride ?? _widthFrac).clamp(0.0, 1.0);
    return (r.minW + (r.maxW - r.minW) * f).clamp(r.minW, r.maxW);
  }

  double _computeHeight(double w, double aspect, double maxH) {
    return (w / aspect).clamp(60.0, math.max(60.0, maxH));
  }

  /// Returns the currently displayed rect (including any in-flight spring interpolation).
  Rect _currentRenderedRect(double baseLeft, double baseTop, double baseW, double baseH) {
    if (_rectFrom != null && _rectTo != null && _rectCtrl.isAnimating) {
      final t = _rectCtrl.value;
      return Rect.lerp(_rectFrom!, _rectTo!, t) ??
          Rect.fromLTWH(baseLeft, baseTop, baseW, baseH);
    }
    return Rect.fromLTWH(baseLeft, baseTop, baseW, baseH);
  }

  /// Interrupts any in-flight rect spring cleanly at its exact current visual frame.
  Rect _captureAndStopRectAnim({
    required double baseLeft,
    required double baseTop,
    required double baseW,
    required double baseH,
    required ({double minW, double maxW}) range,
  }) {
    final cur = _currentRenderedRect(baseLeft, baseTop, baseW, baseH);
    if (_rectCtrl.isAnimating || _rectFrom != null || _rectTo != null) {
      _rectCtrl.stop();
      _rectFrom = null;
      _rectTo = null;
      _dx = cur.left;
      _dy = cur.top;
      _widthFrac =
          ((cur.width - range.minW) / (range.maxW - range.minW)).clamp(0.0, 1.0);
    }
    return cur;
  }

  void _startRectAnim(
    Rect from,
    Rect to, {
    required bool disableAnim,
    bool isResize = false,
    double initialVelocity = 0.0,
  }) {
    final delta = (from.left - to.left).abs() +
        (from.top - to.top).abs() +
        (from.width - to.width).abs() +
        (from.height - to.height).abs();
    if (disableAnim || delta < 0.5) {
      _rectCtrl.stop();
      _rectFrom = null;
      _rectTo = null;
      return;
    }
    _rectFrom = from;
    _rectTo = to;
    final v = initialVelocity.clamp(0.0, 5.5);
    final spring = isResize
        ? AurexMotion.springFluid
        : AurexMotion.springAppleSheet;
    _rectCtrl.animateWith(SpringSimulation(spring, 0.0, 1.0, v));
  }

  void _setShowControls(bool show) {
    if (show) {
      _controlsMounted = true;
      _showControls = true;
    } else {
      _showControls = false;
    }
  }

  void _savePositionFrac(
    double x,
    double y,
    double minX,
    double maxX,
    double minY,
    double maxY,
  ) {
    final spanX = maxX - minX;
    final spanY = maxY - minY;
    final fx = spanX > 1.0 ? ((x - minX) / spanX).clamp(0.0, 1.0) : 1.0;
    final fy = spanY > 1.0 ? ((y - minY) / spanY).clamp(0.0, 1.0) : 1.0;
    widget.ctrl.setMiniPipPositionFrac(fx, fy);
  }

  void _armAutoHide() {
    _hideTimer?.cancel();
    if (!_showControls) return;
    final ms = _playing ? 2800 : 4800;
    _hideTimer = Timer(Duration(milliseconds: ms), () {
      if (mounted && !_isInteracting) {
        setState(() => _showControls = false);
      }
    });
  }

  Future<void> _togglePlay() async {
    if (!PipController.instance.acceptTap('play_pause')) return;
    AurexHaptics.tick();
    final next = !_playing;
    setState(() => _playing = next);
    PipController.instance.updatePlayback(playing: next);
    if (widget.data.isLiveWeb) {
      final wv = widget.ctrl.webControllers[widget.data.liveWebTabId!];
      await wv?.pipCommand(
        'try{window.__aurexExplicitUserPause=${!next};if(window.__lqPip)window.__lqPip.setPlay(${next ? 'true' : 'false'});}catch(e){}',
      );
      _armAutoHide();
      return;
    }
    final res = await _ch?.invokeMethod<bool>('toggle');
    if (mounted && res != null && res != _playing) {
      setState(() => _playing = res);
      PipController.instance.updatePlayback(playing: res);
    }
    _armAutoHide();
  }

  Future<void> _playNext() async {
    if (!PipController.instance.acceptTap('next')) return;
    AurexHaptics.tick();
    if (widget.data.isLiveWeb) {
      await widget.ctrl.miniPipPlayNext();
    } else {
      await _ch?.invokeMethod<void>('seekBy', {'deltaMs': 10000});
    }
    _armAutoHide();
  }

  Future<void> _audioOnly() async {
    if (!PipController.instance.acceptTap('audio')) return;
    AurexHaptics.tick();
    setState(() => _showControls = false);
    await widget.ctrl.handoffInlinePipToAudio();
  }

  Future<void> _expand() async {
    if (_expanding || _closing) return;
    _expanding = true;
    AurexHaptics.windowOpen();
    if (widget.data.isLiveWeb && widget.data.liveWebTabId != null) {
      unawaited(widget.ctrl.webControllers[widget.data.liveWebTabId!]?.armSeamlessReparent(4500));
    }
    final animFuture = (mounted && !MediaQuery.disableAnimationsOf(context))
        ? _expandCtrl.forward().orCancel.catchError((_) {})
        : Future<void>.value();
    if (widget.data.isLiveWeb) {
      await animFuture;
      widget.ctrl.expandInlinePipToFull(0);
      widget.onReturnToBrowserRoot?.call();
      return;
    }
    int pos = _positionMs;
    int vw = _videoWidth;
    int vh = _videoHeight;
    final handoffFuture = () async {
      try {
        final res = await _ch
            ?.invokeMethod<Map>('prepareHandoff')
            .timeout(const Duration(milliseconds: 220));
        if (res != null) {
          final livePos = (res['positionMs'] as num?)?.toInt();
          final liveW = (res['width'] as num?)?.toInt() ?? 0;
          final liveH = (res['height'] as num?)?.toInt() ?? 0;
          if (livePos != null && livePos >= 0) pos = livePos;
          if (liveW > 0 && liveH > 0) {
            vw = liveW;
            vh = liveH;
          }
        }
      } catch (_) {}
    }();
    await Future.wait<void>([animFuture, handoffFuture]);
    widget.ctrl.expandInlinePipToFull(
      pos,
      videoWidth: vw,
      videoHeight: vh,
    );
  }

  Future<void> _close() async {
    if (_closing || _expanding) return;
    _closing = true;
    AurexHaptics.windowClose();
    int pos = _positionMs;
    final animFuture = (mounted && !MediaQuery.disableAnimationsOf(context))
        ? _enterCtrl
            .animateTo(
              0.0,
              duration: const Duration(milliseconds: 165),
              curve: AurexMotion.easeExit,
            )
            .orCancel
            .catchError((_) {})
        : Future<void>.value();
    final posFuture = () async {
      try {
        final live = await _ch
            ?.invokeMethod<int>('getPositionMs')
            .timeout(const Duration(milliseconds: 140));
        if (live != null && live >= 0) pos = live;
      } catch (_) {}
    }();
    await Future.wait<void>([animFuture, posFuture]);
    widget.ctrl.closeInlineMiniPip(posMs: pos, resumePage: false);
  }

  void _toggleCompactLarge({
    required double parentW,
    required double parentH,
    required double sidePad,
    required double aspect,
    required double minY,
    required double bottomClear,
    required double maxH,
    required Rect curRect,
    required bool disableAnim,
  }) {
    AurexHaptics.tick();
    final centerX = curRect.left + curRect.width * 0.5;
    final centerY = curRect.top + curRect.height * 0.5;
    final onRight = centerX >= parentW * 0.5;

    final nextFrac = _widthFrac >= 0.55 ? 0.15 : 0.85;
    final nextW = _computeWidth(parentW, sidePad, aspect, maxH, nextFrac);
    final nextH = _computeHeight(nextW, aspect, maxH);
    final nextMaxX = (parentW - nextW - sidePad).clamp(sidePad, parentW);
    final nextMaxY = (parentH - nextH - bottomClear).clamp(minY, parentH);
    final nextDx = onRight ? nextMaxX : sidePad;
    final nextDy = (centerY - nextH * 0.5).clamp(minY, nextMaxY);

    setState(() {
      _widthFrac = nextFrac;
      _dx = nextDx;
      _dy = nextDy;
      _startRectAnim(
        curRect,
        Rect.fromLTWH(nextDx, nextDy, nextW, nextH),
        disableAnim: disableAnim,
        isResize: true,
      );
    });
    widget.ctrl.setMiniPipWidthFrac(nextFrac);
    _savePositionFrac(nextDx, nextDy, sidePad, nextMaxX, minY, nextMaxY);
  }

  Widget _buildVideoSurface() {
    if (widget.data.isLiveWeb && widget.liveWebChild != null) {
      return widget.liveWebChild!;
    }
    return PlatformViewLink(
      key: ValueKey('inline_pip_${widget.data.id}'),
      viewType: 'com.aurex.browser/inline_player',
      surfaceFactory: (context, controller) => AndroidViewSurface(
        controller: controller as AndroidViewController,
        gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{},
        hitTestBehavior: PlatformViewHitTestBehavior.transparent,
      ),
      onCreatePlatformView: (params) {
        return PlatformViewsService.initSurfaceAndroidView(
          id: params.id,
          viewType: 'com.aurex.browser/inline_player',
          layoutDirection: TextDirection.ltr,
          creationParams: {
            'url': widget.data.url,
            'audioUrl': widget.data.audioUrl,
            'ua': widget.data.ua,
            'referer': widget.data.referer,
            'origin': widget.data.origin,
            'cookie': widget.data.cookie,
            'isHls': widget.data.isHls,
            'isDash': widget.data.isDash,
            'startPosMs': widget.data.startPosMs,
          },
          creationParamsCodec: const StandardMessageCodec(),
          onFocus: () => params.onFocusChanged(true),
        )
          ..addOnPlatformViewCreatedListener((viewId) {
            params.onPlatformViewCreated(viewId);
            final ch = MethodChannel('com.aurex.browser/inline_player_$viewId');
            ch.setMethodCallHandler((call) async {
              if (!mounted) return;
              if (call.method == 'onState' || call.method == 'onProgress') {
                final m = (call.arguments as Map?) ?? const {};
                final pNow = (m['playing'] as bool?) ?? _playing;
                final pos = (m['positionMs'] as num?)?.toInt() ?? _positionMs;
                if (pNow != _playing || (pos - _positionMs).abs() >= 500) {
                  setState(() {
                    _playing = pNow;
                    _positionMs = pos;
                  });
                }
              } else if (call.method == 'onVideoSize') {
                final m = (call.arguments as Map?) ?? const {};
                final vw = (m['width'] as num?)?.toInt() ?? 0;
                final vh = (m['height'] as num?)?.toInt() ?? 0;
                if (vw > 0 && vh > 0 && (vw != _videoWidth || vh != _videoHeight)) {
                  setState(() {
                    _videoWidth = vw;
                    _videoHeight = vh;
                  });
                }
              }
            });
            _ch = ch;
          })
          ..create();
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final disableAnim = MediaQuery.disableAnimationsOf(context);
    final rawTopPad = MediaQuery.viewPaddingOf(context).top;
    final rawNavBottom = MediaQuery.viewPaddingOf(context).bottom;
    final kbBottom = MediaQuery.viewInsetsOf(context).bottom;
    final sidePad = AurexToolbarSpec.horizontalMarginFor(context);
    final toolbarBottom = AurexToolbarSpec.bottomMarginFor(context);
    final inSub = widget.ctrl.inSubRoute;

    return Positioned.fill(
      child: LayoutBuilder(
        builder: (context, constraints) {
          final parentW = constraints.maxWidth;
          final parentH = constraints.maxHeight;
          final capsuleH = AurexToolbarSpec.capsuleHeight(
            widget.ctrl.toolbarRows,
            screenWidth: parentW,
          );
          final double minY = inSub
              ? (rawTopPad + 12.0)
              : (widget.ctrl.barTop
                  ? (rawTopPad + 8.0 + capsuleH + 12.0)
                  : (rawTopPad + 12.0));
          final double baseBottomClear = (inSub || widget.ctrl.barTop)
              ? (rawNavBottom + 16.0)
              : (toolbarBottom + capsuleH + 12.0);
          final double bottomClear = kbBottom > 24.0
              ? math.max(baseBottomClear, kbBottom + 12.0)
              : baseBottomClear;

          final aspect = _aspectRatio();
          final maxH = math.max(120.0, (parentH - minY - bottomClear) * 0.58);
          final range = _effectiveWidthRange(parentW, sidePad, aspect, maxH);
          final w = _computeWidth(parentW, sidePad, aspect, maxH);
          final h = _computeHeight(w, aspect, maxH);

          final minX = sidePad;
          final maxX = (parentW - w - sidePad).clamp(minX, parentW);
          final maxY = (parentH - h - bottomClear).clamp(minY, parentH);

          if (!_positionedInit) {
            _positionedInit = true;
            final fx = widget.ctrl.miniPipPosXFrac.clamp(0.0, 1.0);
            final fy = widget.ctrl.miniPipPosYFrac.clamp(0.0, 1.0);
            _dx = minX + (maxX - minX) * fx;
            _dy = minY + (maxY - minY) * fy;
          }

          final accent = widget.ctrl.accentColor;
          final hasNext = widget.data.isLiveWeb
              ? (PipController.instance.snapshot.hasNext ||
                  PipController.hasNextHintForUrl(widget.data.url))
              : false;

          final double targetLeft;
          if (_stashedSide < 0) {
            targetLeft = -(w - 28.0);
          } else if (_stashedSide > 0) {
            targetLeft = parentW - 28.0;
          } else if (_dragging) {
            targetLeft = _dx.clamp(-(w * 0.45), parentW - w * 0.55);
          } else {
            targetLeft = _dx.clamp(minX, maxX);
          }
          final double targetTop = _dy.clamp(minY, maxY);
          final targetRect = Rect.fromLTWH(targetLeft, targetTop, w, h);
          // Smoothly spring-glide whenever external bounds shift (keyboard, Settings
          // route push/pop, toolbar clearance, or video aspect probe) instead of teleporting.
          if (_lastSettledRect != null && !_isInteracting && !_rectCtrl.isAnimating) {
            final prev = _lastSettledRect!;
            final shift = (prev.left - targetRect.left).abs() +
                (prev.top - targetRect.top).abs() +
                (prev.width - targetRect.width).abs() +
                (prev.height - targetRect.height).abs();
            if (shift > 1.5 && !disableAnim) {
              _startRectAnim(
                prev,
                targetRect,
                disableAnim: false,
                isResize: (prev.width - targetRect.width).abs() > 1.0,
              );
            }
          }
          _lastSettledRect = targetRect;

          final videoSurface = _buildVideoSurface();

          return Stack(
            clipBehavior: Clip.none,
            children: [
              AnimatedBuilder(
                animation: _rectCtrl,
                builder: (context, _) {
                  final Rect r = _currentRenderedRect(targetLeft, targetTop, w, h);
                  final double curLeft = r.left;
                  final double curTop = r.top;
                  final double curW = r.width;
                  final double curH = r.height;

                  // Continuous controls scale (zero 210dp threshold jump)
                  final double ct = ((curW - 172.0) / 88.0).clamp(0.0, 1.0);
                  final double ctrlPad = 6.0 + 2.0 * ct;
                  final double topOrb = 28.0 + 6.0 * ct;
                  final double topIcon = 13.0 + 3.0 * ct;
                  final double sideOrb = 30.0 + 6.0 * ct;
                  final double sideIcon = 14.0 + 3.0 * ct;
                  final double nextIcon = 15.0 + 3.0 * ct;
                  final double playOrb = 36.0 + 6.0 * ct;
                  final double playIcon = 18.0 + 4.0 * ct;
                  final double btnGap = 8.0 + 8.0 * ct;
                  final double bottomPad = 2.0 + 2.0 * ct;

                  // Permanent constant-size PlatformView surface: always hosted at
                  // canonical high-res max bounds (range.maxW) and scaled purely on
                  // the GPU from top-left (0, 0). Eliminates ALL Android PlatformView
                  // resize IPCs, SurfaceTexture reallocations, WebView DOM reflows,
                  // white gaps, and post-release snap jitters.
                  final double canonicalW = range.maxW;
                  final double canonicalH = _computeHeight(canonicalW, aspect, maxH);
                  final double scaleX = (curW / canonicalW).clamp(0.2, 2.0);
                  final double scaleY = (curH / canonicalH).clamp(0.2, 2.0);

                  return Positioned(
                    left: curLeft,
                    top: curTop,
                    width: curW,
                    height: curH,
                    child: AnimatedBuilder(
                      animation: _expandCtrl,
                      builder: (context, child) {
                        final expT = AurexMotion.easeOutStrong.transform(_expandCtrl.value);
                        if (expT <= 0.001) return child!;
                        return Transform.scale(
                          scale: 1.0 + 0.06 * expT,
                          child: widget.data.isLiveWeb
                              ? child
                              : Opacity(
                                  opacity: (1.0 - expT).clamp(0.0, 1.0),
                                  child: child,
                                ),
                        );
                      },
                      child: AnimatedBuilder(
                        animation: _enterCtrl,
                        builder: (context, child) {
                          final t = _enterCtrl.value;
                          if (t >= 0.999) return child!;
                          final scale = (0.86 + 0.14 * t).clamp(0.75, 1.08);
                          final dy = (1.0 - t) * 14.0;
                          final Widget moved = Transform.translate(
                            offset: Offset(0, dy),
                            child: Transform.scale(scale: scale, child: child),
                          );
                          if (widget.data.isLiveWeb) return moved;
                          return Opacity(opacity: t.clamp(0.0, 1.0), child: moved);
                        },
                        child: Container(
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(16),
                                color: Colors.black,
                                boxShadow: [
                                  BoxShadow(
                                    color: Colors.black.withAlpha(_dragging ? 185 : 150),
                                    blurRadius: _dragging ? 18 : 12,
                                    offset: const Offset(0, 5),
                                  ),
                                ],
                              ),
                              // Rim painted in foregroundDecoration so changing border width
                              // NEVER alters inner video layout bounds by even 0.5px.
                              foregroundDecoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(16),
                                border: Border.all(
                                  color: (_isResizing || _stashedSide != 0)
                                      ? accent.withAlpha(215)
                                      : Colors.white.withAlpha(36),
                                  width: _isResizing ? 1.5 : 0.8,
                                ),
                              ),
                              clipBehavior: Clip.antiAlias,
                              child: Stack(
                                fit: StackFit.expand,
                                children: [
                                  // 1. Edge-to-Edge Video Surface (constant canonical size, pure GPU scale)
                                  IgnorePointer(
                                    child: OverflowBox(
                                      alignment: Alignment.topLeft,
                                      minWidth: canonicalW,
                                      maxWidth: canonicalW,
                                      minHeight: canonicalH,
                                      maxHeight: canonicalH,
                                      child: Transform.scale(
                                        alignment: Alignment.topLeft,
                                        scaleX: scaleX,
                                        scaleY: scaleY,
                                        child: SizedBox(
                                          width: canonicalW,
                                          height: canonicalH,
                                          child: videoSurface,
                                        ),
                                      ),
                                    ),
                                  ),
                                  // 1b. Brief black veil while live-web __lqPip.enter() frames the video
                                  if (widget.data.isLiveWeb)
                                    Positioned.fill(
                                      child: IgnorePointer(
                                        child: AnimatedOpacity(
                                          opacity: _surfaceReady ? 0.0 : 1.0,
                                          duration: const Duration(milliseconds: 110),
                                          curve: Curves.easeOut,
                                          child: const ColoredBox(color: Colors.black),
                                        ),
                                      ),
                                    ),

                                    // 2. Unified Gesture Surface ABOVE PlatformView (tap, double-tap, 1-finger drag, 2-finger pinch)
                                    Positioned.fill(
                                      child: GestureDetector(
                                        behavior: HitTestBehavior.opaque,
                                        onTap: () {
                                          if (_stashedSide != 0) {
                                            AurexHaptics.pageSnap();
                                            final fromRect = _captureAndStopRectAnim(
                                              baseLeft: targetLeft,
                                              baseTop: targetTop,
                                              baseW: w,
                                              baseH: h,
                                              range: range,
                                            );
                                            final destX = _stashedSide < 0 ? minX : maxX;
                                            final destY = _dy.clamp(minY, maxY);
                                            setState(() {
                                              _dx = destX;
                                              _dy = destY;
                                              _stashedSide = 0;
                                              _setShowControls(true);
                                              _startRectAnim(
                                                fromRect,
                                                Rect.fromLTWH(destX, destY, w, h),
                                                disableAnim: disableAnim,
                                              );
                                            });
                                            _savePositionFrac(destX, destY, minX, maxX, minY, maxY);
                                            _armAutoHide();
                                            return;
                                          }
                                          setState(() => _setShowControls(!_showControls));
                                          _armAutoHide();
                                        },
                                        onDoubleTap: () {
                                          if (_stashedSide != 0) return;
                                          final fromRect = _captureAndStopRectAnim(
                                            baseLeft: targetLeft,
                                            baseTop: targetTop,
                                            baseW: w,
                                            baseH: h,
                                            range: range,
                                          );
                                          _toggleCompactLarge(
                                            parentW: parentW,
                                            parentH: parentH,
                                            sidePad: sidePad,
                                            aspect: aspect,
                                            minY: minY,
                                            bottomClear: bottomClear,
                                            maxH: maxH,
                                            curRect: fromRect,
                                            disableAnim: disableAnim,
                                          );
                                        },
                                        onScaleStart: (d) {
                                          if (_cornerResizing) return;
                                          _hideTimer?.cancel();
                                          _hitResizeBound = false;
                                          final cur = _captureAndStopRectAnim(
                                            baseLeft: targetLeft,
                                            baseTop: targetTop,
                                            baseW: w,
                                            baseH: h,
                                            range: range,
                                          );
                                          if (d.pointerCount >= 2 && _stashedSide == 0) {
                                            setState(() {
                                              _pinchActive = true;
                                              _dragging = false;
                                              _setShowControls(false);
                                              _pinchStartW = cur.width;
                                              _pinchStartScale = 1.0;
                                              _pinchAnchorCenter = Offset(
                                                cur.left + cur.width * 0.5,
                                                cur.top + cur.height * 0.5,
                                              );
                                            });
                                          } else {
                                            _dragStartFocal = d.focalPoint;
                                            _dragStartDx = cur.left;
                                            _dragStartDy = cur.top;
                                            setState(() {
                                              _stashedSide = 0;
                                              _dragging = true;
                                              _pinchActive = false;
                                              _dx = cur.left;
                                              _dy = cur.top;
                                            });
                                          }
                                        },
                                        onScaleUpdate: (d) {
                                          if (_cornerResizing) return;
                                          // Seamless transition from 1-finger drag to 2-finger pinch
                                          if (d.pointerCount >= 2) {
                                            if (!_pinchActive) {
                                              _pinchStartW = w;
                                              _pinchStartScale =
                                                  d.scale > 0.05 ? d.scale : 1.0;
                                              _pinchAnchorCenter = Offset(
                                                _dx.clamp(minX, maxX) + w * 0.5,
                                                _dy.clamp(minY, maxY) + h * 0.5,
                                              );
                                              _hitResizeBound = false;
                                            }
                                            final relScale =
                                                (d.scale / _pinchStartScale).clamp(0.4, 2.8);
                                            final rawW = _pinchStartW * relScale;
                                            final newW = rawW.clamp(range.minW, range.maxW);
                                            final atBound = rawW <= range.minW + 0.5 ||
                                                rawW >= range.maxW - 0.5;
                                            if (atBound && !_hitResizeBound) {
                                              _hitResizeBound = true;
                                              AurexHaptics.boundary();
                                            } else if (!atBound) {
                                              _hitResizeBound = false;
                                            }
                                            final newH = _computeHeight(newW, aspect, maxH);
                                            final nextFrac =
                                                ((newW - range.minW) /
                                                        (range.maxW - range.minW))
                                                    .clamp(0.0, 1.0);
                                            _pinchAnchorCenter += d.focalPointDelta;
                                            final newMaxX = (parentW - newW - sidePad)
                                                .clamp(minX, parentW);
                                            final newMaxY = (parentH - newH - bottomClear)
                                                .clamp(minY, parentH);
                                            setState(() {
                                              _pinchActive = true;
                                              _dragging = false;
                                              _widthFrac = nextFrac;
                                              _dx = (_pinchAnchorCenter.dx - newW * 0.5)
                                                  .clamp(minX, newMaxX);
                                              _dy = (_pinchAnchorCenter.dy - newH * 0.5)
                                                  .clamp(minY, newMaxY);
                                            });
                                            return;
                                          }

                                          // If user lifted 1 finger during a 2-finger pinch, hold size cleanly
                                          // and allow gentle pan without jumping.
                                          if (_pinchActive) {
                                            setState(() {
                                              _dx = (_dx + d.focalPointDelta.dx)
                                                  .clamp(minX, maxX);
                                              _dy = (_dy + d.focalPointDelta.dy)
                                                  .clamp(minY, maxY);
                                            });
                                            return;
                                          }

                                          // Exact 1:1 single-finger drag reposition (zero cumulative drift)
                                          final delta = d.focalPoint - _dragStartFocal;
                                          setState(() {
                                            _dx = (_dragStartDx + delta.dx).clamp(
                                              -(w * 0.45),
                                              parentW - w * 0.55,
                                            );
                                            _dy = (_dragStartDy + delta.dy)
                                                .clamp(minY, maxY);
                                          });
                                        },
                                        onScaleEnd: (d) {
                                          if (_cornerResizing) return;
                                          final vx = d.velocity.pixelsPerSecond.dx;
                                          final vy = d.velocity.pixelsPerSecond.dy;

                                          if (_pinchActive) {
                                            widget.ctrl.setMiniPipWidthFrac(_widthFrac);
                                            final fromRect =
                                                Rect.fromLTWH(targetLeft, targetTop, w, h);
                                            final snapX = (_dx + w * 0.5) < (parentW * 0.5)
                                                ? minX
                                                : maxX;
                                            final snapY = _dy.clamp(minY, maxY);
                                            setState(() {
                                              _pinchActive = false;
                                              _dragging = false;
                                              _dx = snapX;
                                              _dy = snapY;
                                              _startRectAnim(
                                                fromRect,
                                                Rect.fromLTWH(snapX, snapY, w, h),
                                                disableAnim: disableAnim,
                                              );
                                            });
                                            _savePositionFrac(snapX, snapY, minX, maxX, minY, maxY);
                                            AurexHaptics.tick();
                                            _armAutoHide();
                                            return;
                                          }

                                          final fromRect =
                                              Rect.fromLTWH(targetLeft, targetTop, w, h);
                                          final projectedY =
                                              (_dy + (vy * 0.075).clamp(-140.0, 140.0))
                                                  .clamp(minY, maxY);
                                          int nextStash = 0;
                                          double nextX = _dx;

                                          final bool dragStashLeft = _dx < -(w * 0.35) ||
                                              (_dx <= minX + 12.0 && vx < -1100.0);
                                          final bool dragStashRight =
                                              _dx > (parentW - w * 0.65) ||
                                                  (_dx >= maxX - 12.0 && vx > 1100.0);

                                          if (dragStashLeft) {
                                            nextStash = -1;
                                            AurexHaptics.pageSnap();
                                          } else if (dragStashRight) {
                                            nextStash = 1;
                                            AurexHaptics.pageSnap();
                                          } else {
                                            final projectedCenterX = _dx +
                                                w * 0.5 +
                                                (vx * 0.08).clamp(-120.0, 120.0);
                                            nextX = projectedCenterX < (parentW * 0.5)
                                                ? minX
                                                : maxX;
                                            AurexHaptics.tick();
                                          }

                                          final double destLeft = nextStash < 0
                                              ? -(w - 28.0)
                                              : (nextStash > 0
                                                  ? parentW - 28.0
                                                  : nextX.clamp(minX, maxX));
                                          final double savedX = nextStash < 0
                                              ? minX
                                              : (nextStash > 0 ? maxX : nextX.clamp(minX, maxX));

                                          final toRect = Rect.fromLTWH(destLeft, projectedY, w, h);
                                          final dispX = toRect.left - fromRect.left;
                                          final dispY = toRect.top - fromRect.top;
                                          final distSq = dispX * dispX + dispY * dispY;
                                          final double initVel = distSq > 4.0
                                              ? ((vx * dispX + vy * dispY) / distSq)
                                                  .clamp(0.0, 5.5)
                                              : 0.0;
                                          setState(() {
                                            _dragging = false;
                                            _stashedSide = nextStash;
                                            _dx = nextX;
                                            _dy = projectedY;
                                            _startRectAnim(
                                              fromRect,
                                              toRect,
                                              disableAnim: disableAnim,
                                              initialVelocity: initVel,
                                            );
                                          });
                                          _savePositionFrac(savedX, projectedY, minX, maxX, minY, maxY);
                                          _armAutoHide();
                                        },
                                        child: const ColoredBox(color: Color(0x01000000)),
                                      ),
                                    ),

                                    // 3. Edge-Stash Peek Tab
                                    if (_stashedSide != 0)
                                      Align(
                                        alignment: _stashedSide < 0
                                            ? Alignment.centerRight
                                            : Alignment.centerLeft,
                                        child: IgnorePointer(
                                          child: Container(
                                            width: 28,
                                            height: double.infinity,
                                            color: Colors.black.withAlpha(185),
                                            alignment: Alignment.center,
                                            child: AppleIcon(
                                              _stashedSide < 0
                                                  ? AppleIcons.chevronRight
                                                  : AppleIcons.arrowBack,
                                              color: Colors.white,
                                              size: 16,
                                            ),
                                          ),
                                        ),
                                      ),

                                    // 4. All-4-Corner Instant-Drag Resize Handles (5dp slop, opposite-corner locked)
                                    if (_stashedSide == 0)
                                      ..._PipCorner.values.map((corner) {
                                        final isLeft = corner == _PipCorner.topLeft ||
                                            corner == _PipCorner.bottomLeft;
                                        final isTop = corner == _PipCorner.topLeft ||
                                            corner == _PipCorner.topRight;

                                        void startCornerResize(Offset globalPos) {
                                          _hideTimer?.cancel();
                                          _hitResizeBound = false;
                                          AurexHaptics.tick();
                                          final cur = _captureAndStopRectAnim(
                                            baseLeft: targetLeft,
                                            baseTop: targetTop,
                                            baseW: w,
                                            baseH: h,
                                            range: range,
                                          );
                                          setState(() {
                                            _cornerResizing = true;
                                            _activeCorner = corner;
                                            _dragging = false;
                                            _pinchActive = false;
                                            _setShowControls(false);
                                            _cornerAnchorLeft = cur.left;
                                            _cornerAnchorRight = cur.right;
                                            _cornerAnchorTop = cur.top;
                                            _cornerAnchorBottom = cur.bottom;
                                            _cornerStartW = cur.width;
                                            _cornerStartGlobal = globalPos;
                                          });
                                        }

                                        void updateCornerResize(Offset globalPos) {
                                          if (!_cornerResizing || _activeCorner != corner) {
                                            return;
                                          }
                                          final totalDelta = globalPos - _cornerStartGlobal;
                                          final dxOut =
                                              isLeft ? -totalDelta.dx : totalDelta.dx;
                                          final dyOut =
                                              isTop ? -totalDelta.dy : totalDelta.dy;
                                          // Exact orthogonal projection onto the aspect-locked
                                          // corner diagonal (1:1 along diagonal, C-infinity smooth).
                                          final double invA = 1.0 / aspect;
                                          final double diagDelta =
                                              (dxOut + dyOut * invA) / (1.0 + invA * invA);
                                          final double rawW = _cornerStartW + diagDelta;
                                          final double newW =
                                              rawW.clamp(range.minW, range.maxW);
                                          final bool atBound = rawW <= range.minW + 0.5 ||
                                              rawW >= range.maxW - 0.5;
                                          if (atBound && !_hitResizeBound) {
                                            _hitResizeBound = true;
                                            AurexHaptics.boundary();
                                          } else if (!atBound) {
                                            _hitResizeBound = false;
                                          }
                                          final double newH =
                                              _computeHeight(newW, aspect, maxH);
                                          final double nextFrac =
                                              ((newW - range.minW) /
                                                      (range.maxW - range.minW))
                                                  .clamp(0.0, 1.0);
                                          final double newMaxX = (parentW - newW - sidePad)
                                              .clamp(minX, parentW);
                                          final double newMaxY =
                                              (parentH - newH - bottomClear)
                                                  .clamp(minY, parentH);
                                          final double nextDx = isLeft
                                              ? (_cornerAnchorRight - newW)
                                                  .clamp(minX, newMaxX)
                                              : _cornerAnchorLeft.clamp(minX, newMaxX);
                                          final double nextDy = isTop
                                              ? (_cornerAnchorBottom - newH)
                                                  .clamp(minY, newMaxY)
                                              : _cornerAnchorTop.clamp(minY, newMaxY);
                                          setState(() {
                                            _widthFrac = nextFrac;
                                            _dx = nextDx;
                                            _dy = nextDy;
                                          });
                                        }

                                        void endCornerResize() {
                                          if (!_cornerResizing || _activeCorner != corner) {
                                            return;
                                          }
                                          widget.ctrl.setMiniPipWidthFrac(_widthFrac);
                                          final curW =
                                              _computeWidth(parentW, sidePad, aspect, maxH);
                                          final curH =
                                              _computeHeight(curW, aspect, maxH);
                                          final curMaxX = (parentW - curW - sidePad)
                                              .clamp(minX, parentW);
                                          final curMaxY = (parentH - curH - bottomClear)
                                              .clamp(minY, parentH);
                                          final savedDx = _dx.clamp(minX, curMaxX);
                                          final savedDy = _dy.clamp(minY, curMaxY);
                                          setState(() {
                                            _cornerResizing = false;
                                            _activeCorner = null;
                                            _dx = savedDx;
                                            _dy = savedDy;
                                          });
                                          _savePositionFrac(savedDx, savedDy, minX, curMaxX, minY, curMaxY);
                                          AurexHaptics.tick();
                                          _armAutoHide();
                                        }

                                        return Positioned(
                                          left: isLeft ? 0 : null,
                                          right: isLeft ? null : 0,
                                          top: isTop ? 0 : null,
                                          bottom: isTop ? null : 0,
                                          width: 40,
                                          height: 40,
                                          child: RawGestureDetector(
                                            behavior: HitTestBehavior.opaque,
                                            gestures: <Type, GestureRecognizerFactory>{
                                              _InstantCornerDragRecognizer:
                                                  GestureRecognizerFactoryWithHandlers<
                                                      _InstantCornerDragRecognizer>(
                                                () => _InstantCornerDragRecognizer(),
                                                (_InstantCornerDragRecognizer instance) {
                                                  instance
                                                    ..onTap = () {
                                                      setState(() =>
                                                          _setShowControls(!_showControls));
                                                      _armAutoHide();
                                                    }
                                                    ..onDragStart = startCornerResize
                                                    ..onDragUpdate = updateCornerResize
                                                    ..onDragEnd = endCornerResize;
                                                },
                                              ),
                                            },
                                            child: const SizedBox.expand(),
                                          ),
                                        );
                                      }),

                                    // 5. Frosted Liquid Glass Tap-to-Reveal Controls Scrim
                                    // Mounted only while visible/fading so zero AdaptiveGlass shaders
                                    // execute during idle playback, dragging, or corner/pinch resize.
                                    if (_controlsMounted && _stashedSide == 0)
                                      IgnorePointer(
                                        ignoring: !_showControls,
                                        child: AnimatedOpacity(
                                          duration: disableAnim
                                              ? Duration.zero
                                              : const Duration(milliseconds: 150),
                                          curve: AurexMotion.easeApple,
                                          opacity: _showControls ? 1.0 : 0.0,
                                          onEnd: () {
                                            if (mounted && !_showControls && _controlsMounted) {
                                              setState(() => _controlsMounted = false);
                                            }
                                          },
                                          child: AnimatedScale(
                                            duration: disableAnim
                                                ? Duration.zero
                                                : const Duration(milliseconds: 165),
                                            curve: AurexMotion.easeApple,
                                            scale: _showControls ? 1.0 : 0.94,
                                            child: lgw.GlassBackdropGroup(
                                            child: Stack(
                                          fit: StackFit.expand,
                                          children: [
                                            IgnorePointer(
                                              child: DecoratedBox(
                                                decoration: BoxDecoration(
                                                  gradient: LinearGradient(
                                                    begin: Alignment.topCenter,
                                                    end: Alignment.bottomCenter,
                                                    colors: [
                                                      Colors.black.withAlpha(115),
                                                      Colors.black.withAlpha(28),
                                                      Colors.black.withAlpha(142),
                                                    ],
                                                    stops: const [0.0, 0.45, 1.0],
                                                  ),
                                                ),
                                              ),
                                            ),
                                            Padding(
                                              padding: EdgeInsets.all(ctrlPad),
                                              child: Stack(
                                                children: [
                                                  Align(
                                                    alignment: Alignment.topLeft,
                                                    child: AurexLiquidPlayerOrb(
                                                      size: topOrb,
                                                      tooltip: 'Expand player',
                                                      onTap: _expand,
                                                      child: AppleIcon(
                                                        AppleIcons.fullscreen,
                                                        size: topIcon,
                                                        color: Colors.white,
                                                      ),
                                                    ),
                                                  ),
                                                  Align(
                                                    alignment: Alignment.topRight,
                                                    child: AurexLiquidPlayerOrb(
                                                      size: topOrb,
                                                      tooltip: 'Close mini player',
                                                      onTap: _close,
                                                      child: AppleIcon(
                                                        AppleIcons.close,
                                                        size: topIcon,
                                                        color: Colors.white,
                                                      ),
                                                    ),
                                                  ),
                                                  Align(
                                                    alignment: Alignment.bottomCenter,
                                                    child: Padding(
                                                      padding:
                                                          EdgeInsets.only(bottom: bottomPad),
                                                      child: Row(
                                                        mainAxisSize: MainAxisSize.min,
                                                        children: [
                                                          AurexLiquidPlayerOrb(
                                                            size: sideOrb,
                                                            tooltip: 'Audio only',
                                                            onTap: _audioOnly,
                                                            child: AppleIcon(
                                                              AppleIcons.headphones,
                                                              size: sideIcon,
                                                              color: Colors.white,
                                                            ),
                                                          ),
                                                          SizedBox(width: btnGap),
                                                          AurexLiquidPlayerOrb(
                                                            size: playOrb,
                                                            tooltip:
                                                                _playing ? 'Pause' : 'Play',
                                                            onTap: _togglePlay,
                                                            child: Padding(
                                                              padding: EdgeInsets.only(
                                                                  left: _playing ? 0 : 1.5),
                                                              child: AppleIcon(
                                                                _playing
                                                                    ? AppleIcons.pause
                                                                    : AppleIcons.playArrow,
                                                                size: playIcon,
                                                                color: Colors.white,
                                                              ),
                                                            ),
                                                          ),
                                                          SizedBox(width: btnGap),
                                                          if (hasNext)
                                                            AurexLiquidPlayerOrb(
                                                              size: sideOrb,
                                                              tooltip: 'Next video',
                                                              onTap: _playNext,
                                                              child: AppleIcon(
                                                                AppleIcons.skipNext,
                                                                size: nextIcon,
                                                                color: Colors.white,
                                                              ),
                                                            )
                                                          else
                                                            Opacity(
                                                              opacity: 0.36,
                                                              child: AurexLiquidPlayerOrb(
                                                                size: sideOrb,
                                                                tooltip: 'Next video',
                                                                onTap: () {},
                                                                child: AppleIcon(
                                                                  AppleIcons.skipNext,
                                                                  size: nextIcon,
                                                                  color: Colors.white,
                                                                ),
                                                              ),
                                                            ),
                                                        ],
                                                      ),
                                                    ),
                                                  ),
                                                ],
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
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
      ),
    );
  }
}

/// Compact Liquid Glass floating pill for background web audio playback.
/// Appears smoothly when switching away from an audio-playing tab/website or
/// navigating into Settings, with live organic equalizer animation and clean controls.
class WebAudioMiniPill extends StatelessWidget {
  final BrowserController ctrl;
  final VoidCallback? onReturnToBrowserRoot;

  const WebAudioMiniPill({
    super.key,
    required this.ctrl,
    this.onReturnToBrowserRoot,
  });

  static String _fmtTime(double sec) {
    final total = sec.isFinite && sec > 0 ? sec.floor() : 0;
    final h = total ~/ 3600;
    final m = (total % 3600) ~/ 60;
    final s = total % 60;
    final ss = s.toString().padLeft(2, '0');
    if (h > 0) return '$h:${m.toString().padLeft(2, '0')}:$ss';
    return '$m:$ss';
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<int>(
      valueListenable: ctrl.mediaRevision,
      builder: (context, _, __) {
        return ValueListenableBuilder<CentralMediaSnapshot>(
          valueListenable: ctrl.centralMedia.snapshot,
          builder: (context, hubSnap, _) {
        final tab = ctrl.webAudioPillTab;
        if (tab == null) return const SizedBox.shrink();
        final p = AurexPalette.of(context);
        final accent = ctrl.accentColor;
        final st = tab.mediaState;
        final useHub = hubSnap.isWeb;
        final playing = useHub ? hubSnap.isPlaying : st.playing;
        final title = (useHub && hubSnap.title.isNotEmpty)
            ? hubSnap.title
            : (st.title.isNotEmpty ? st.title : tab.displayTitle);
        final host = hostOfUrl(tab.url).replaceFirst('www.', '');
        final sourceLabel = (useHub && hubSnap.artist.isNotEmpty)
            ? hubSnap.artist
            : (st.artist.isNotEmpty ? st.artist : host);
        final thumbUrl = (useHub && hubSnap.artworkUrl.isNotEmpty)
            ? hubSnap.artworkUrl
            : (st.artworkUrl.isNotEmpty
                ? st.artworkUrl
                : ctrl.resolveMediaThumbUrl(tab));
        final hasDuration = st.durationSec > 0;
        final progress = hasDuration
            ? (st.currentTimeSec / st.durationSec).clamp(0.0, 1.0)
            : 0.0;
        return Dismissible(
          key: ValueKey('web_audio_pill_${tab.id}'),
          direction: DismissDirection.horizontal,
          onDismissed: (_) {
            AurexHaptics.windowClose();
            ctrl.closeWebAudioPill(pauseMedia: true);
          },
          child: RepaintBoundary(
            child: GlassSurface(
              radius: 24,
              variant: GlassVariant.bar,
              padding: EdgeInsets.zero,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(24),
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.centerLeft,
                      end: Alignment.centerRight,
                      colors: [
                        accent.withAlpha(playing ? (p.dark ? 42 : 28) : (p.dark ? 18 : 12)),
                        Colors.transparent,
                      ],
                      stops: const [0.0, 0.65],
                    ),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(8, 7, 8, 7),
                        child: Row(
                          children: [
                            Expanded(
                              child: GestureDetector(
                                behavior: HitTestBehavior.opaque,
                                onTap: () {
                                  AurexHaptics.windowOpen();
                                  ctrl.returnToWebAudioPillTab();
                                  onReturnToBrowserRoot?.call();
                                },
                                child: Row(
                                  children: [
                                    _AudioPillArtwork(
                                      thumbUrl: thumbUrl,
                                      host: host.isNotEmpty ? host : tab.url,
                                      title: title,
                                      accent: accent,
                                      playing: playing,
                                      dark: p.dark,
                                    ),
                                    const SizedBox(width: 11),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Text(
                                            title,
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: 13.5,
                                              fontWeight: FontWeight.w700,
                                              letterSpacing: -0.25,
                                              height: 1.18,
                                              decoration: TextDecoration.none,
                                            ),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                          ),
                                          const SizedBox(height: 3),
                                          Row(
                                            children: [
                                              _LiveStatusDot(
                                                accent: accent,
                                                playing: playing,
                                                mutedColor: p.textSecondary.withAlpha(140),
                                              ),
                                              const SizedBox(width: 5),
                                              Flexible(
                                                child: Text(
                                                  sourceLabel.isNotEmpty
                                                      ? sourceLabel
                                                      : (playing ? 'Now Playing' : 'Paused'),
                                                  style: TextStyle(
                                                    color: playing
                                                        ? accent.withAlpha(240)
                                                        : p.textSecondary,
                                                    fontSize: 11.0,
                                                    fontWeight: FontWeight.w600,
                                                    height: 1.1,
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                ),
                                              ),
                                              if (hasDuration) ...[
                                                Text(
                                                  ' · ${_fmtTime(st.currentTimeSec)} / ${_fmtTime(st.durationSec)}',
                                                  style: TextStyle(
                                                    color: p.textSecondary.withAlpha(210),
                                                    fontSize: 10.5,
                                                    fontWeight: FontWeight.w500,
                                                    height: 1.1,
                                                    fontFeatures: const [
                                                      FontFeature.tabularFigures(),
                                                    ],
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                ),
                                              ] else if (!playing) ...[
                                                Text(
                                                  ' · Paused',
                                                  style: TextStyle(
                                                    color: p.textSecondary.withAlpha(190),
                                                    fontSize: 10.5,
                                                    fontWeight: FontWeight.w500,
                                                    height: 1.1,
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                ),
                                              ],
                                            ],
                                          ),
                                        ],
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                            const SizedBox(width: 10),
                            if (ctrl.webAudioPillCanConvertToPip) ...[
                              GlassIconButton(
                                icon: AppleIcons.pictureInPictureAlt,
                                semanticLabel: 'Switch to Picture-in-Picture',
                                size: 36,
                                iconSize: 18,
                                onTap: () {
                                  AurexHaptics.windowOpen();
                                  ctrl.handoffWebAudioPillToPip();
                                },
                              ),
                              const SizedBox(width: 8),
                            ],
                            GlassCircleButton(
                              icon: playing
                                  ? AppleIcons.pause
                                  : AppleIcons.playArrow,
                              semanticLabel: playing ? 'Pause' : 'Play',
                              size: 40,
                              iconSize: 20,
                              accentFill: playing ? accent : null,
                              onTap: () {
                                AurexHaptics.tap();
                                ctrl.toggleWebAudioPillPlayPause();
                              },
                            ),
                            const SizedBox(width: 8),
                            GlassIconButton(
                              icon: AppleIcons.skipNext,
                              semanticLabel: 'Next track',
                              size: 36,
                              iconSize: 19,
                              onTap: () {
                                AurexHaptics.tap();
                                ctrl.webAudioPillNext();
                              },
                            ),
                          ],
                        ),
                      ),
                      if (hasDuration)
                        Padding(
                          padding: const EdgeInsets.fromLTRB(14, 0, 14, 5),
                          child: AurexMiniProgressBar(
                            progress: progress,
                            accent: accent,
                            trackColor: p.track.withAlpha(p.dark ? 115 : 88),
                            playing: playing,
                          ),
                        ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        );
          },
        );
      },
    );
  }
}

/// Compact 38x38 artwork tile with smooth breathing accent ring when playing
/// and a centered live 4-bar organic waveform equalizer overlay.
class _AudioPillArtwork extends StatefulWidget {
  final String thumbUrl;
  final String host;
  final String title;
  final Color accent;
  final bool playing;
  final bool dark;

  const _AudioPillArtwork({
    required this.thumbUrl,
    required this.host,
    required this.title,
    required this.accent,
    required this.playing,
    required this.dark,
  });

  @override
  State<_AudioPillArtwork> createState() => _AudioPillArtworkState();
}

class _AudioPillArtworkState extends State<_AudioPillArtwork>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ac;

  @override
  void initState() {
    super.initState();
    _ac = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1800),
    );
    if (widget.playing) _ac.repeat();
  }

  @override
  void didUpdateWidget(covariant _AudioPillArtwork oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.playing && !_ac.isAnimating) {
      _ac.repeat();
    } else if (!widget.playing && _ac.isAnimating) {
      _ac.stop();
    }
  }

  @override
  void dispose() {
    _ac.dispose();
    super.dispose();
  }

  Widget _musicCoverFallback() {
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [
            widget.accent.withAlpha(225),
            Color.lerp(widget.accent, const Color(0xFF1A1626), 0.58)!,
          ],
        ),
      ),
      child: Center(
        child: AppleIcon(
          AppleIcons.musicNote,
          size: 21,
          color: Colors.white.withAlpha(240),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final disableAnim = MediaQuery.disableAnimationsOf(context);
    return AnimatedScale(
      scale: widget.playing ? 1.0 : 0.94,
      duration: AurexMotion.fast,
      curve: AurexMotion.easeOutStrong,
      child: AnimatedBuilder(
        animation: _ac,
        builder: (context, child) {
          final pulse = widget.playing && !disableAnim
              ? (0.5 + 0.5 * math.sin(_ac.value * math.pi * 2.0))
              : 0.0;
          return Container(
            width: 44,
            height: 44,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(13),
              border: Border.all(
                color: widget.playing
                    ? widget.accent.withAlpha((145 + 75 * pulse).round())
                    : (widget.dark ? Colors.white : Colors.black).withAlpha(34),
                width: widget.playing ? 1.35 : 1.0,
              ),
              boxShadow: widget.playing
                  ? [
                      BoxShadow(
                        color: widget.accent.withAlpha((55 + 45 * pulse).round()),
                        blurRadius: 11 + 4 * pulse,
                        spreadRadius: -2,
                      ),
                    ]
                  : null,
            ),
            child: child,
          );
        },
        child: ClipRRect(
          borderRadius: BorderRadius.circular(11.6),
          child: Stack(
            fit: StackFit.expand,
            children: [
              widget.thumbUrl.isNotEmpty
                  ? Image.network(
                      widget.thumbUrl,
                      width: 44,
                      height: 44,
                      cacheWidth: 132,
                      cacheHeight: 132,
                      fit: BoxFit.cover,
                      gaplessPlayback: true,
                      errorBuilder: (_, __, ___) => _musicCoverFallback(),
                    )
                  : _musicCoverFallback(),
              AnimatedOpacity(
                opacity: widget.playing ? 1.0 : 0.0,
                duration: AurexMotion.fast,
                curve: Curves.easeOut,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: Colors.black.withAlpha(112),
                  ),
                  child: Center(
                    child: _LiveAudioWaveform(
                      playing: widget.playing,
                      color: Colors.white,
                    ),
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

/// Small pulsing live indicator dot beside the source label.
class _LiveStatusDot extends StatefulWidget {
  final Color accent;
  final Color mutedColor;
  final bool playing;

  const _LiveStatusDot({
    required this.accent,
    required this.mutedColor,
    required this.playing,
  });

  @override
  State<_LiveStatusDot> createState() => _LiveStatusDotState();
}

class _LiveStatusDotState extends State<_LiveStatusDot>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ac;

  @override
  void initState() {
    super.initState();
    _ac = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1400),
    );
    if (widget.playing) _ac.repeat(reverse: true);
  }

  @override
  void didUpdateWidget(covariant _LiveStatusDot oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.playing && !_ac.isAnimating) {
      _ac.repeat(reverse: true);
    } else if (!widget.playing && _ac.isAnimating) {
      _ac.stop();
    }
  }

  @override
  void dispose() {
    _ac.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.playing) {
      return Container(
        width: 5.5,
        height: 5.5,
        decoration: BoxDecoration(
          color: widget.mutedColor,
          shape: BoxShape.circle,
        ),
      );
    }
    return AnimatedBuilder(
      animation: _ac,
      builder: (_, __) {
        final t = Curves.easeInOut.transform(_ac.value);
        return Container(
          width: 5.5,
          height: 5.5,
          decoration: BoxDecoration(
            color: widget.accent,
            shape: BoxShape.circle,
            boxShadow: [
              BoxShadow(
                color: widget.accent.withAlpha((80 + 110 * t).round()),
                blurRadius: 3.5 + 3.0 * t,
                spreadRadius: 0.2 + 0.6 * t,
              ),
            ],
          ),
        );
      },
    );
  }
}


/// Organic 4-bar Apple Music-style live equalizer rendered in a single CustomPaint
/// pass with multi-harmonic sine motion and smooth idle decay when paused.
class _LiveAudioWaveform extends StatefulWidget {
  final bool playing;
  final Color color;

  const _LiveAudioWaveform({
    required this.playing,
    required this.color,
  });

  @override
  State<_LiveAudioWaveform> createState() => _LiveAudioWaveformState();
}

class _LiveAudioWaveformState extends State<_LiveAudioWaveform>
    with TickerProviderStateMixin {
  late final AnimationController _waveCtrl;
  late final AnimationController _ampCtrl;

  @override
  void initState() {
    super.initState();
    _waveCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 2400),
    );
    _ampCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 240),
      value: widget.playing ? 1.0 : 0.0,
    );
    if (widget.playing) _waveCtrl.repeat();
  }

  @override
  void didUpdateWidget(covariant _LiveAudioWaveform oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.playing != oldWidget.playing) {
      if (widget.playing) {
        if (!_waveCtrl.isAnimating) _waveCtrl.repeat();
        _ampCtrl.forward();
      } else {
        _ampCtrl.reverse().whenComplete(() {
          if (mounted && !widget.playing) _waveCtrl.stop();
        });
      }
    }
  }

  @override
  void dispose() {
    _waveCtrl.dispose();
    _ampCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final disableAnim = MediaQuery.disableAnimationsOf(context);
    return SizedBox(
      width: 17,
      height: 15,
      child: AnimatedBuilder(
        animation: Listenable.merge([_waveCtrl, _ampCtrl]),
        builder: (_, __) => CustomPaint(
          painter: _LiveAudioWaveformPainter(
            phase: disableAnim ? 0.35 : _waveCtrl.value * math.pi * 2.0,
            amplitude: Curves.easeOutCubic.transform(_ampCtrl.value),
            color: widget.color,
          ),
        ),
      ),
    );
  }
}

class _LiveAudioWaveformPainter extends CustomPainter {
  final double phase;
  final double amplitude;
  final Color color;

  const _LiveAudioWaveformPainter({
    required this.phase,
    required this.amplitude,
    required this.color,
  });

  static const List<double> _freqA = [2.0, 3.0, 2.0, 3.0];
  static const List<double> _freqB = [3.0, 5.0, 4.0, 2.0];
  static const List<double> _offset = [0.2, 1.5, 2.8, 4.1];
  static const List<double> _maxH = [0.76, 1.0, 0.88, 0.68];

  @override
  void paint(Canvas canvas, Size size) {
    const int bars = 4;
    const double barW = 2.4;
    final double gap = (size.width - bars * barW) / (bars - 1);
    final double minH = barW;
    final paint = Paint()
      ..color = color
      ..style = PaintingStyle.fill;

    for (int i = 0; i < bars; i++) {
      final double wave = 0.5 +
          0.32 * math.sin(phase * _freqA[i] + _offset[i]) +
          0.18 * math.cos(phase * _freqB[i] - _offset[i] * 0.7);
      final double normalized = (0.18 + 0.82 * wave.clamp(0.0, 1.0)) * _maxH[i];
      final double h = minH + (size.height - minH) * normalized * amplitude;
      final double x = i * (barW + gap);
      final double y = (size.height - h) * 0.5;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromLTWH(x, y, barW, h),
          const Radius.circular(barW * 0.5),
        ),
        paint,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _LiveAudioWaveformPainter oldDelegate) =>
      oldDelegate.phase != phase ||
      oldDelegate.amplitude != amplitude ||
      oldDelegate.color != color;
}
