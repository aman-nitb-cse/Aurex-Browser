import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:ui';
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart' show CupertinoPageRoute;
import 'package:flutter/foundation.dart' show ValueListenable, Uint8List;
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/scheduler.dart';
import '../core/engines/haptics_engine.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/start_wallpaper_engine.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import 'glass_fx.dart';

// ── iOS 27 / Aurex Liquid Glass 4.0 Motion & Spring Physics Tokens ───────────

class AurexMotion {
  static const Cubic easeApple = Cubic(0.25, 0.88, 0.32, 1.0);
  static const Cubic easeSpring = Cubic(0.28, 0.84, 0.36, 1.0);
  static const Cubic easeOutStrong = Cubic(0.22, 1.0, 0.36, 1.0);
  static const Cubic easeInOutStrong = Cubic(0.65, 0.0, 0.35, 1.0);
  static const Cubic easeSheet = Cubic(0.24, 0.88, 0.34, 1.0);
  static const Cubic easeExit = Cubic(0.36, 0.0, 0.66, 1.0);
  static const Cubic easeEmphasized = Cubic(0.22, 0.88, 0.32, 1.0);
  static const Cubic easeEmphasizedStd = Cubic(0.22, 0.86, 0.32, 1.0);
  static const Cubic easeImeOpen = Cubic(0.24, 0.88, 0.32, 1.0);
  static const Cubic easeImeClose = Cubic(0.28, 0.86, 0.36, 1.0);
  static const Cubic easeSwitchThumb = Cubic(0.3, 1.4, 0.5, 1.0);

  // Apple WWDC Fluid Interface Spring Physics (1:1 identical across Browser & Vault)
  /// Critically damped iOS UINavigationController route push spring (zeta = 1.0, zero overshoot).
  static final SpringDescription springAppleRoute = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 380.0, ratio: 1.0);
  /// Snappy critically damped pop spring (instant frame-1 exit velocity, zero sticky ease-in).
  static final SpringDescription springApplePop = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 480.0, ratio: 1.0);
  /// Locked Aurex motion tokens (AUREX_MOTION_PROMPT).
  static const Curve routeCurve = Curves.easeOutCubic;
  static const Curve routeReverseCurve = FlippedCurve(Curves.easeOutCubic);
  static const double routeParallax = 0.28;
  static const double routeScrimOpacity = 0.20;
  static const double routeEdgeShadowWidth = 24.0;

  static const Curve curveApplePush = routeCurve;
  static const Curve curveApplePop = routeReverseCurve;
  /// Fluid iOS sheet & full-screen modal settle spring.
  static final SpringDescription springAppleSheet = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 420.0, ratio: 0.96);
  /// Momentum-driven flick/throw spring (slight physical settle only after a gesture flick).
  static final SpringDescription springAppleFlick = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 440.0, ratio: 0.84);
  static final SpringDescription springPress = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 980.0, ratio: 0.88);
  static final SpringDescription springRelease = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 580.0, ratio: 0.86);
  static final SpringDescription springSnappy = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 640.0, ratio: 0.92);
  static final SpringDescription springFluid = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 460.0, ratio: 0.94);
  static final SpringDescription springBloom = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 480.0, ratio: 0.91);
  static final SpringDescription springBouncy = SpringDescription.withDampingRatio(mass: 1.0, stiffness: 460.0, ratio: 0.78);

  static const Duration pressDown = Duration(milliseconds: 80);
  static const Duration pressUp = Duration(milliseconds: 140);
  static const double pressScale = 0.97;
  static const Duration toggle = Duration(milliseconds: 180);
  static const Duration contentIn = Duration(milliseconds: 180);
  static const Duration contentOut = Duration(milliseconds: 120);
  static const Duration dialogIn = Duration(milliseconds: 200);
  static const Duration dialogOut = Duration(milliseconds: 150);

  static const Duration fast = Duration(milliseconds: 140);
  static const Duration standard = Duration(milliseconds: 180);
  static const Duration fluid = Duration(milliseconds: 240);
  static const Duration sheet = Duration(milliseconds: 260);
  static const Duration sheetOut = Duration(milliseconds: 200);
  static const Duration routeIn = Duration(milliseconds: 260);
  static const Duration routeOut = Duration(milliseconds: 220);
  static const Duration playerIn = Duration(milliseconds: 220);
  static const Duration playerOut = Duration(milliseconds: 180);
  static const Duration tabsIn = Duration(milliseconds: 300);
  static const Duration tabsOut = Duration(milliseconds: 260);
  static const Duration reducedIn = Duration(milliseconds: 110);
  static const Duration reducedOut = Duration(milliseconds: 90);

  static const AnimationStyle sheetStyle = AnimationStyle(
    duration: Duration(milliseconds: 260),
    reverseDuration: Duration(milliseconds: 200),
    curve: Curves.easeOutCubic,
    reverseCurve: FlippedCurve(Curves.easeOutCubic),
  );

  /// Apple WWDC exponential momentum projection for flick/swipe gestures (px).
  static double projectMomentum(double velocityPxPerSec, {double decelerationRate = 0.998}) {
    return (velocityPxPerSec / 1000.0) * decelerationRate / (1.0 - decelerationRate);
  }

  /// Apple iOS progressive boundary rubber-banding.
  static double rubberBand(double overshoot, double dimension, {double constant = 0.55}) {
    if (dimension <= 0) return 0.0;
    return (overshoot * dimension * constant) / (dimension + constant * overshoot.abs());
  }

  static const AnimationStyle sheetStyleLight = AnimationStyle(
    duration: Duration(milliseconds: 160),
    reverseDuration: Duration(milliseconds: 120),
    curve: easeOutStrong,
    reverseCurve: easeExit,
  );

}

/// Pure-Dart Haptics facade backed by `HapticsEngine` (anti-collision + echo suppression).
class AurexHaptics {
  static void scroll() => HapticsEngine.fire(Hx.scroll);
  static void boundary() => HapticsEngine.fire(Hx.boundary);
  static void press() => HapticsEngine.fire(Hx.press);
  static void tap() => HapticsEngine.fire(Hx.tap);
  static void tick() => HapticsEngine.fire(Hx.tick);
  static void pageSnap() => HapticsEngine.fire(Hx.pageSnap);
  static void toggle(bool on) => HapticsEngine.fire(on ? Hx.toggleOn : Hx.toggleOff);
  static void windowOpen() => HapticsEngine.fire(Hx.windowOpen);
  static void windowClose() => HapticsEngine.fire(Hx.windowClose);
  static void back() => HapticsEngine.fire(Hx.back);
  static void hold() => HapticsEngine.fire(Hx.hold);
  static void dragStart() => HapticsEngine.fire(Hx.dragStart);
  static void dragEnd() => HapticsEngine.fire(Hx.dragEnd);
  static void threshold() => HapticsEngine.fire(Hx.threshold);
  static void success() => HapticsEngine.fire(Hx.success);
  static void warn() => HapticsEngine.fire(Hx.warn);
  static void destructive() => HapticsEngine.fire(Hx.destructive);
  static void error() => HapticsEngine.fire(Hx.error);
}

/// Unified Apple iOS 27 Liquid Glass dialog launcher matching `LiquidFloatingWindow` physics
/// (spring bloom + lift + entrance sheen + rubber-band tilt + haptics + aurora pause).
Future<T?> showAurexDialog<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  Color? barrierColor,
  bool barrierDismissible = true,
  bool dragToDismiss = true,
  bool useRootNavigator = true,
}) async {
  DaybreakBackdrop.pushModalPause();
  AurexHaptics.windowOpen();
  try {
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final reduced = AurexPerfTier.instance.reducedMotion || MediaQuery.disableAnimationsOf(context);
    return await showGeneralDialog<T>(
      context: context,
      barrierDismissible: barrierDismissible,
      barrierLabel: MaterialLocalizations.of(context).modalBarrierDismissLabel,
      barrierColor: barrierColor ?? Colors.black.withValues(alpha: isDark ? 0.36 : 0.22),
      useRootNavigator: useRootNavigator,
      transitionDuration: reduced
          ? const Duration(milliseconds: 120)
          : AurexMotion.dialogIn,
      pageBuilder: (ctx, _, __) {
        final Widget content = lgw.GlassBackdropGroup(
          child: AurexKeyboardAvoid(
            child: builder(ctx),
          ),
        );
        if (!dragToDismiss) return content;
        return LiquidWindowDrag(
          dismissDir: barrierDismissible ? LiquidDismissDir.down : LiquidDismissDir.none,
          dismissThresholdDp: 78.0,
          verticalScrollChild: true,
          onDismiss: barrierDismissible ? () { AurexHaptics.back(); Navigator.of(ctx, rootNavigator: useRootNavigator).maybePop(); } : null,
          child: content,
        );
      },
      transitionBuilder: (ctx, anim, _, child) {
        final bool reduce = MediaQuery.disableAnimationsOf(ctx) || AurexPerfTier.instance.reducedMotion;
        return _RouteTransitionGpuGuard(
          animation: anim,
          child: FadeTransition(
            opacity: reduce ? anim : _FastGlassFadeAnimation(anim),
            child: reduce
                ? child
                : ScaleTransition(
                    scale: Tween<double>(begin: 0.96, end: 1.0).animate(anim),
                    child: child,
                  ),
          ),
        );
      },
    );
  } finally {
    DaybreakBackdrop.popModalPause();
  }
}

/// Zero-allocation [Animation] wrapper that reaches `1.0` within the first 35%
/// of a dialog/popup transition so `FadeTransition` drops its offscreen
/// `OpacityLayer` early and `BackdropFilter` never pops in at animation end.
class _FastGlassFadeAnimation extends Animation<double>
    with AnimationWithParentMixin<double> {
  _FastGlassFadeAnimation(this.parent);

  @override
  final Animation<double> parent;

  @override
  double get value {
    final v = parent.value;
    if (parent.status == AnimationStatus.reverse) {
      return ((v - 0.45) / 0.55).clamp(0.0, 1.0);
    }
    return (v / 0.35).clamp(0.0, 1.0);
  }
}

/// Unified 120 FPS Apple iOS 27 Liquid Glass modal bottom sheet launcher matching `LiquidFloatingWindow`
/// (spring bloom + lift + entrance sheen + open/close haptics + aurora pause).
Future<T?> showAurexModalSheet<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  bool isScrollControlled = true,
  bool isDismissible = true,
  bool enableDrag = true,
  bool useSafeArea = true,
  Color? barrierColor,
}) async {
  DaybreakBackdrop.pushModalPause();
  AurexHaptics.windowOpen();
  try {
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final reduced = AurexPerfTier.instance.reducedMotion || MediaQuery.disableAnimationsOf(context);
    return await showModalBottomSheet<T>(
      context: context,
      isScrollControlled: isScrollControlled,
      isDismissible: isDismissible,
      enableDrag: enableDrag,
      useSafeArea: useSafeArea,
      backgroundColor: Colors.transparent,
      barrierColor: barrierColor ?? Colors.black.withValues(alpha: isDark ? 0.36 : 0.22),
      sheetAnimationStyle: reduced ? AurexMotion.sheetStyleLight : AurexMotion.sheetStyle,
      builder: (sheetCtx) => lgw.GlassBackdropGroup(
        child: _AurexSheetEntrance(
          child: RepaintBoundary(child: builder(sheetCtx)),
        ),
      ),
    );
  } finally {
    DaybreakBackdrop.popModalPause();
  }
}

/// Coordinates iOS Stacked-Card Depth (`0.0 -> 1.0`) across all open modals (`showAurexModalSheet`
/// and `AurexPageRoute.modal`) so the underlying page recedes smoothly 1:1 with open, close, and drag.
class AurexModalDepth {
  static final ValueNotifier<double> progress = ValueNotifier<double>(0.0);
  static final List<ValueListenable<double>> _drivers = <ValueListenable<double>>[];

  static void attach(ValueListenable<double> driver) {
    if (_drivers.contains(driver)) return;
    _drivers.add(driver);
    driver.addListener(_recompute);
    _recompute();
  }

  static void detach(ValueListenable<double> driver) {
    if (!_drivers.remove(driver)) return;
    driver.removeListener(_recompute);
    _recompute();
  }

  static void _recompute() {
    double maxVal = 0.0;
    for (final d in _drivers) {
      final v = d.value;
      if (v > maxVal) maxVal = v;
    }
    final clamped = maxVal.clamp(0.0, 1.0);
    if ((progress.value - clamped).abs() > 0.0005 || clamped == 0.0 || clamped == 1.0) {
      progress.value = clamped;
    }
  }
}

/// Wraps page routes so they smoothly recede into an iOS stacked card (`0.925` scale +
/// `24dp` rounded top corners over a black recess) whenever a modal opens above them.
/// Zero `Transform`/`ClipRRect` overhead when idle (`depth <= 0.001`).
class _AurexStackedCardHost extends StatelessWidget {
  final Widget child;
  const _AurexStackedCardHost({required this.child});

  @override
  Widget build(BuildContext context) {
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return child;
    }
    return ValueListenableBuilder<double>(
      valueListenable: AurexModalDepth.progress,
      child: child,
      builder: (context, depth, c) {
        final t = depth <= 0.001 ? 0.0 : depth.clamp(0.0, 1.0);
        final scale = 1.0 - 0.068 * t;
        final topOffset = 10.0 * t;
        final radius = 24.0 * t;
        // Keep widget tree structure constant at start, progress, and end so the
        // underlying route subtree is never reparented when a modal opens or closes.
        return ColoredBox(
          color: t > 0.001 ? Colors.black : Colors.transparent,
          child: Transform.translate(
            offset: Offset(0.0, topOffset),
            child: Transform.scale(
              scale: scale,
              alignment: Alignment.topCenter,
              child: ClipRRect(
                borderRadius: BorderRadius.vertical(top: Radius.circular(radius)),
                clipBehavior: t > 0.001 ? Clip.antiAlias : Clip.none,
                child: c,
              ),
            ),
          ),
        );
      },
    );
  }
}

class _AurexSheetEntrance extends StatefulWidget {
  final Widget child;
  const _AurexSheetEntrance({required this.child});

  @override
  State<_AurexSheetEntrance> createState() => _AurexSheetEntranceState();
}

class _AurexSheetEntranceState extends State<_AurexSheetEntrance> {
  Animation<double>? _anim;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final next = ModalRoute.of(context)?.animation;
    if (next != _anim) {
      if (_anim != null) AurexModalDepth.detach(_anim!);
      _anim = next;
      if (_anim != null) AurexModalDepth.attach(_anim!);
    }
  }

  @override
  void dispose() {
    if (_anim != null) AurexModalDepth.detach(_anim!);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final anim = _anim;
    if (anim == null) return widget.child;
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return _RouteTransitionGpuGuard(animation: anim, child: widget.child);
    }
    return _RouteTransitionGpuGuard(
      animation: anim,
      child: AnimatedBuilder(
        animation: anim,
        child: widget.child,
        builder: (_, cachedChild) {
          final raw = anim.value.clamp(0.0, 1.0);
          final sc = raw >= 0.999
              ? 1.0
              : 0.972 + 0.028 * AurexMotion.easeSpring.transform(raw);
          return Transform.scale(
            scale: sc,
            alignment: Alignment.bottomCenter,
            child: cachedChild,
          );
        },
      ),
    );
  }
}

/// Shared route transition state.
/// Live `AdaptiveGlass` stays permanently mounted through route transitions
/// (never swapped to a non-blur fallback) so headers and toolbars NEVER blink,
/// snap borders, or change brightness when opening or closing screens.
class AurexRouteTransitionGuard {
  AurexRouteTransitionGuard._();

  static final ValueNotifier<bool> active = ValueNotifier<bool>(false);
  static int _depth = 0;

  /// True when Home (root BrowserScreen) currently displays a live WebView
  /// (`AndroidViewSurface`) rather than the Start page.
  static bool homeHasActiveWebView = false;

  static bool get isTransitioning => _depth > 0;

  static void push() {
    _depth++;
    if (!active.value) active.value = true;
  }

  static void pop() {
    if (_depth > 0) _depth--;
    if (_depth == 0 && active.value) active.value = false;
  }
}

/// Pauses DaybreakBackdrop aurora shader ticks and live BackdropFilter passes
/// while a full-screen route is actively sliding/blooming so 100% of GPU frame
/// budget goes to the transition on every device tier.
class _RouteTransitionGpuGuard extends StatefulWidget {
  final Animation<double> animation;
  final Animation<double>? secondaryAnimation;
  final Widget child;
  const _RouteTransitionGpuGuard({
    required this.animation,
    this.secondaryAnimation,
    required this.child,
  });

  @override
  State<_RouteTransitionGpuGuard> createState() => _RouteTransitionGpuGuardState();
}

class _RouteTransitionGpuGuardState extends State<_RouteTransitionGpuGuard> {
  bool _paused = false;
  bool _auroraPaused = false;
  Timer? _auroraResumeTimer;

  bool get _isEitherActive {
    final s1 = widget.animation.status;
    final s2 = widget.secondaryAnimation?.status;
    return s1 == AnimationStatus.forward ||
        s1 == AnimationStatus.reverse ||
        s2 == AnimationStatus.forward ||
        s2 == AnimationStatus.reverse;
  }

  @override
  void initState() {
    super.initState();
    widget.animation.addStatusListener(_onStatus);
    widget.secondaryAnimation?.addStatusListener(_onStatus);
    _sync(fromInit: true);
  }

  @override
  void didUpdateWidget(covariant _RouteTransitionGpuGuard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.animation != widget.animation) {
      oldWidget.animation.removeStatusListener(_onStatus);
      widget.animation.addStatusListener(_onStatus);
    }
    if (oldWidget.secondaryAnimation != widget.secondaryAnimation) {
      oldWidget.secondaryAnimation?.removeStatusListener(_onStatus);
      widget.secondaryAnimation?.addStatusListener(_onStatus);
    }
    _sync(fromInit: true);
  }

  void _onStatus(AnimationStatus _) => _sync(fromInit: false);

  void _sync({required bool fromInit}) {
    final want = _isEitherActive;
    if (want && !_paused) {
      _paused = true;
      _auroraResumeTimer?.cancel();
      _auroraResumeTimer = null;
      if (!_auroraPaused) {
        _auroraPaused = true;
        DaybreakBackdrop.pushModalPause();
      }
      AurexRouteTransitionGuard.push();
    } else if (!want && _paused) {
      _paused = false;
      AurexRouteTransitionGuard.pop();
      // Resume aurora shader 160 ms after settle (after glass blur restores at 80 ms)
      // so route disposal, blur rebuild, and aurora wake-up never collide in one frame.
      _auroraResumeTimer?.cancel();
      _auroraResumeTimer = Timer(const Duration(milliseconds: 160), () {
        _auroraResumeTimer = null;
        if (_auroraPaused) {
          _auroraPaused = false;
          DaybreakBackdrop.popModalPause();
        }
      });
    }
  }

  @override
  void dispose() {
    widget.animation.removeStatusListener(_onStatus);
    widget.secondaryAnimation?.removeStatusListener(_onStatus);
    _auroraResumeTimer?.cancel();
    _auroraResumeTimer = null;
    if (_paused) {
      _paused = false;
      AurexRouteTransitionGuard.pop();
    }
    if (_auroraPaused) {
      _auroraPaused = false;
      DaybreakBackdrop.popModalPause();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return widget.child;
  }
}

class _AurexCupertinoPushRoute<T> extends CupertinoPageRoute<T> {
  _AurexCupertinoPushRoute({required super.builder, super.settings});

  @override
  TickerFuture didPush() {
    AurexHaptics.windowOpen();
    return super.didPush();
  }

  @override
  bool didPop(T? result) {
    AurexHaptics.back();
    return super.didPop(result);
  }

  @override
  Duration get transitionDuration => AurexPerfTier.instance.reducedMotion
      ? const Duration(milliseconds: 150)
      : AurexMotion.routeIn;

  @override
  Duration get reverseTransitionDuration => AurexPerfTier.instance.reducedMotion
      ? const Duration(milliseconds: 120)
      : AurexMotion.routeOut;

  /// Delegates the exact same -28% easeOutCubic parallax to underlying routes of a
  /// different type (such as the root MaterialPageRoute Home screen) so every screen
  /// in the app moves consistently, while skipping double-parallax between two
  /// `_AurexCupertinoPushRoute` instances (identical static tear-off).
  @override
  DelegatedTransitionBuilder? get delegatedTransition => _delegatedTransition;

  static Widget? _delegatedTransition(
    BuildContext context,
    Animation<double> animation,
    Animation<double> secondaryAnimation,
    bool allowSnapshotting,
    Widget? child,
  ) {
    if (child == null) return null;
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return child;
    }
    final modalRoute = ModalRoute.of(context);
    // Keep Home stationary (0% parallax) when a live Chromium AndroidViewSurface
    // WebView is visible, avoiding Android SurfaceFlinger texture stalls on pop.
    // On the Start page (no live WebView), Home uses the exact same -28% parallax.
    if (AurexRouteTransitionGuard.homeHasActiveWebView && (modalRoute?.isFirst ?? false)) {
      return child;
    }
    final bool linear = modalRoute?.popGestureInProgress ?? false;
    return _AurexDelegatedParallax(
      secondaryAnimation: secondaryAnimation,
      linear: linear,
      child: child,
    );
  }

  @override
  Widget buildTransitions(BuildContext context, Animation<double> animation, Animation<double> secondaryAnimation, Widget child) {
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return _RouteTransitionGpuGuard(
        animation: animation,
        child: FadeTransition(
          opacity: animation,
          child: child,
        ),
      );
    }
    return _RouteTransitionGpuGuard(
      animation: animation,
      secondaryAnimation: secondaryAnimation,
      child: _AurexPushTransition(
        animation: animation,
        secondaryAnimation: secondaryAnimation,
        linear: popGestureInProgress,
        child: _AurexStackedCardHost(child: child),
      ),
    );
  }
}

/// Delegated -28% parallax slide for an underlying route (e.g. Home) when an
/// `_AurexCupertinoPushRoute` slides in over it.
class _AurexDelegatedParallax extends StatefulWidget {
  final Animation<double> secondaryAnimation;
  final bool linear;
  final Widget child;
  const _AurexDelegatedParallax({
    required this.secondaryAnimation,
    required this.linear,
    required this.child,
  });

  @override
  State<_AurexDelegatedParallax> createState() => _AurexDelegatedParallaxState();
}

class _AurexDelegatedParallaxState extends State<_AurexDelegatedParallax> {
  static final Animatable<Offset> _parallaxTween = Tween<Offset>(
    begin: Offset.zero,
    end: const Offset(-AurexMotion.routeParallax, 0.0),
  );

  CurvedAnimation? _curved;
  late Animation<Offset> _slide;

  @override
  void initState() {
    super.initState();
    _bind();
  }

  @override
  void didUpdateWidget(covariant _AurexDelegatedParallax oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.secondaryAnimation != widget.secondaryAnimation ||
        oldWidget.linear != widget.linear) {
      _curved?.dispose();
      _curved = null;
      _bind();
    }
  }

  void _bind() {
    if (widget.linear) {
      _slide = _parallaxTween.animate(widget.secondaryAnimation);
    } else {
      _curved = CurvedAnimation(
        parent: widget.secondaryAnimation,
        curve: AurexMotion.routeCurve,
        reverseCurve: AurexMotion.routeReverseCurve,
      );
      _slide = _parallaxTween.animate(_curved!);
    }
  }

  @override
  void dispose() {
    _curved?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return SlideTransition(
      position: _slide,
      child: widget.child,
    );
  }
}

/// Pure GPU compositor-only push/pop transition:
/// - `Curves.easeOutCubic` (`300ms` push) & `FlippedCurve(Curves.easeOutCubic)` (`240ms` pop).
/// - `-28%` background parallax (`Offset(-0.28, 0.0)`) + `20%` dim scrim (`0x33000000`)
///   + `24dp` soft leading-edge shadow (`0x00000000 -> 0x40000000`).
/// - Pure `SlideTransition` (`OffsetLayer`) over `RepaintBoundary` with zero idle overdraw.
class _AurexPushTransition extends StatefulWidget {
  final Animation<double> animation;
  final Animation<double>? secondaryAnimation;
  final bool linear;
  final Widget child;
  const _AurexPushTransition({
    required this.animation,
    this.secondaryAnimation,
    required this.linear,
    required this.child,
  });

  @override
  State<_AurexPushTransition> createState() => _AurexPushTransitionState();
}

class _AurexPushTransitionState extends State<_AurexPushTransition> {
  static final Animatable<Offset> _slideTween = Tween<Offset>(
    begin: const Offset(1.0, 0.0),
    end: Offset.zero,
  );
  static final Animatable<Offset> _secondarySlideTween = Tween<Offset>(
    begin: Offset.zero,
    end: const Offset(-AurexMotion.routeParallax, 0.0),
  );
  static final Animatable<double> _scrimTween =
      Tween<double>(begin: 0.0, end: AurexMotion.routeScrimOpacity);

  static const BoxDecoration _edgeShadowDecoration = BoxDecoration(
    gradient: LinearGradient(
      begin: Alignment.centerLeft,
      end: Alignment.centerRight,
      colors: <Color>[Color(0x00000000), Color(0x40000000)],
    ),
  );

  CurvedAnimation? _curved;
  CurvedAnimation? _secondaryCurved;
  late Animation<double> _driver;
  late Animation<double> _scrimOpacity;
  late Animation<Offset> _slide;
  Animation<Offset>? _secondarySlide;

  @override
  void initState() {
    super.initState();
    _bind();
  }

  @override
  void didUpdateWidget(covariant _AurexPushTransition oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.animation != widget.animation ||
        oldWidget.secondaryAnimation != widget.secondaryAnimation ||
        oldWidget.linear != widget.linear) {
      _curved?.dispose();
      _curved = null;
      _secondaryCurved?.dispose();
      _secondaryCurved = null;
      _bind();
    }
  }

  void _bind() {
    if (widget.linear) {
      _driver = widget.animation;
    } else {
      _curved = CurvedAnimation(
        parent: widget.animation,
        curve: AurexMotion.routeCurve,
        reverseCurve: AurexMotion.routeReverseCurve,
      );
      _driver = _curved!;
    }
    _scrimOpacity = _scrimTween.animate(_driver);
    _slide = _slideTween.animate(_driver);
    final sec = widget.secondaryAnimation;
    if (sec != null) {
      final Animation<double> secDriver;
      if (widget.linear) {
        secDriver = sec;
      } else {
        _secondaryCurved = CurvedAnimation(
          parent: sec,
          curve: AurexMotion.routeCurve,
          reverseCurve: AurexMotion.routeReverseCurve,
        );
        secDriver = _secondaryCurved!;
      }
      _secondarySlide = _secondarySlideTween.animate(secDriver);
    } else {
      _secondarySlide = null;
    }
  }

  @override
  void dispose() {
    _curved?.dispose();
    _secondaryCurved?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    Widget content = Stack(
      fit: StackFit.passthrough,
      children: [
        Positioned.fill(
          child: IgnorePointer(
            child: FadeTransition(
              opacity: _scrimOpacity,
              child: const ColoredBox(color: Colors.black),
            ),
          ),
        ),
        SlideTransition(
          position: _slide,
          child: Stack(
            fit: StackFit.passthrough,
            clipBehavior: Clip.none,
            children: [
              Positioned(
                top: 0,
                bottom: 0,
                left: -AurexMotion.routeEdgeShadowWidth,
                width: AurexMotion.routeEdgeShadowWidth,
                child: IgnorePointer(
                  child: FadeTransition(
                    opacity: _driver,
                    child: const DecoratedBox(decoration: _edgeShadowDecoration),
                  ),
                ),
              ),
              RepaintBoundary(child: widget.child),
            ],
          ),
        ),
      ],
    );
    if (_secondarySlide != null) {
      content = SlideTransition(position: _secondarySlide!, child: content);
    }
    return content;
  }
}

/// Pure GPU compositor-only bloom transition for modals and dialogs.
class _AurexBloomTransition extends StatefulWidget {
  final Animation<double> animation;
  final double beginScale;
  final Offset beginOffset;
  final Alignment alignment;
  final Widget child;
  const _AurexBloomTransition({
    required this.animation,
    required this.beginScale,
    required this.beginOffset,
    required this.alignment,
    required this.child,
  });

  @override
  State<_AurexBloomTransition> createState() => _AurexBloomTransitionState();
}

class _AurexBloomTransitionState extends State<_AurexBloomTransition> {
  CurvedAnimation? _curved;
  CurvedAnimation? _opacityCurved;
  late Animation<Offset> _slide;

  @override
  void initState() {
    super.initState();
    _bind();
  }

  @override
  void didUpdateWidget(covariant _AurexBloomTransition oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.animation != widget.animation ||
        oldWidget.beginScale != widget.beginScale ||
        oldWidget.beginOffset != widget.beginOffset) {
      _curved?.dispose();
      _opacityCurved?.dispose();
      _bind();
    }
  }

  void _bind() {
    _curved = CurvedAnimation(
      parent: widget.animation,
      curve: AurexMotion.routeCurve,
      reverseCurve: AurexMotion.routeReverseCurve,
    );
    _opacityCurved = CurvedAnimation(
      parent: widget.animation,
      curve: const Interval(0.0, 0.55, curve: AurexMotion.routeCurve),
      reverseCurve: const Interval(0.0, 0.70, curve: AurexMotion.routeReverseCurve),
    );
    _slide = Tween<Offset>(begin: widget.beginOffset, end: Offset.zero).animate(_curved!);
  }

  @override
  void dispose() {
    _curved?.dispose();
    _opacityCurved?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return SlideTransition(
      position: _slide,
      child: FadeTransition(
        opacity: _opacityCurved!,
        child: ScaleTransition(
          scale: Tween<double>(begin: widget.beginScale, end: 1.0).animate(_opacityCurved!),
          alignment: widget.alignment,
          child: RepaintBoundary(child: widget.child),
        ),
      ),
    );
  }
}

/// Interactive Pull-Down-to-Dismiss wrapper for full-screen modals (`AurexPageRoute.modal`).
/// Dragging downward from the frosted header zone smoothly translates, scales (`1.0 -> 0.88`),
/// rounds corners (`0 -> 30dp`), syncs `AurexModalDepth` 1:1 with the underlying stacked card,
/// and fires `AurexHaptics.threshold()` at `34%` before fling-dismissing.
class _AurexPullDownModal extends StatefulWidget {
  final Animation<double> animation;
  final Widget child;
  const _AurexPullDownModal({required this.animation, required this.child});

  @override
  State<_AurexPullDownModal> createState() => _AurexPullDownModalState();
}

class _AurexPullDownModalState extends State<_AurexPullDownModal> with SingleTickerProviderStateMixin {
  late final AnimationController _snapCtrl;
  final ValueNotifier<double> _depthNotifier = ValueNotifier<double>(0.0);
  final ValueNotifier<double> _dragDy = ValueNotifier<double>(0.0);
  int? _activePointer;
  Offset _startPos = Offset.zero;
  int _lastTimeUs = 0;
  double _velocityY = 0.0;
  bool _dragging = false;
  bool _thresholdFired = false;
  bool _dismissing = false;

  @override
  void initState() {
    super.initState();
    _snapCtrl = AnimationController.unbounded(vsync: this)..addListener(_onSnapTick);
    widget.animation.addListener(_syncDepth);
    AurexModalDepth.attach(_depthNotifier);
    _syncDepth();
  }

  @override
  void didUpdateWidget(covariant _AurexPullDownModal oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.animation != widget.animation) {
      oldWidget.animation.removeListener(_syncDepth);
      widget.animation.addListener(_syncDepth);
      _syncDepth();
    }
  }

  @override
  void dispose() {
    widget.animation.removeListener(_syncDepth);
    AurexModalDepth.detach(_depthNotifier);
    _depthNotifier.dispose();
    _dragDy.dispose();
    _snapCtrl.dispose();
    super.dispose();
  }

  double get _dragFraction {
    final dy = _dragDy.value;
    if (dy <= 0.0) return 0.0;
    final h = MediaQuery.maybeSizeOf(context)?.height ?? 800.0;
    return (dy / (h * 0.40)).clamp(0.0, 1.0);
  }

  void _syncDepth() {
    final d = (widget.animation.value * (1.0 - _dragFraction)).clamp(0.0, 1.0);
    if ((_depthNotifier.value - d).abs() > 0.0005 || d == 0.0 || d == 1.0) {
      _depthNotifier.value = d;
    }
  }

  void _onSnapTick() {
    _dragDy.value = _snapCtrl.value;
    _syncDepth();
  }

  void _onPointerDown(PointerDownEvent e) {
    if (_dismissing || _activePointer != null) return;
    if (widget.animation.status != AnimationStatus.completed) return;
    _activePointer = e.pointer;
    _startPos = e.position;
    _lastTimeUs = e.timeStamp.inMicroseconds;
    _velocityY = 0.0;
    // Interruptible mid-flight catch: if the sheet is springing back, grab it immediately 1:1.
    if (_snapCtrl.isAnimating && _dragDy.value > 2.0) {
      _snapCtrl.stop();
      _dragging = true;
      _thresholdFired = _dragFraction >= 0.32;
    } else {
      _dragging = false;
      _thresholdFired = false;
    }
  }

  void _onPointerMove(PointerMoveEvent e) {
    if (e.pointer != _activePointer || _dismissing) return;
    if (!_dragging) {
      final dx = (e.position.dx - _startPos.dx).abs();
      final dy = e.position.dy - _startPos.dy;
      if (dy > 10.0 && dy > dx * 1.25) {
        _snapCtrl.stop();
        _dragging = true;
      } else if (dx > 14.0 || dy < -14.0) {
        _activePointer = null;
        return;
      } else {
        return;
      }
    }
    final nowUs = e.timeStamp.inMicroseconds;
    final dtSec = (nowUs - _lastTimeUs) / 1000000.0;
    if (dtSec > 0.0005) {
      final instVy = e.delta.dy / dtSec;
      _velocityY = _velocityY * 0.4 + instVy * 0.6;
      _lastTimeUs = nowUs;
    }
    final curDy = _dragDy.value;
    final raw = curDy + e.delta.dy;
    final next = raw >= 0.0
        ? raw.clamp(0.0, 520.0)
        : AurexMotion.rubberBand(raw, 180.0).clamp(-28.0, 0.0);
    if (next == curDy) return;
    _dragDy.value = next;
    _syncDepth();
    final frac = _dragFraction;
    if (!_thresholdFired && frac >= 0.32) {
      _thresholdFired = true;
      AurexHaptics.threshold();
    } else if (_thresholdFired && frac < 0.24) {
      _thresholdFired = false;
    }
  }

  void _finishPointer(int pointer, {bool cancelled = false}) {
    if (pointer != _activePointer) return;
    _activePointer = null;
    if (!_dragging || _dismissing) return;
    _dragging = false;
    final h = MediaQuery.maybeSizeOf(context)?.height ?? 800.0;
    final curDy = _dragDy.value;
    final frac = _dragFraction;
    final projectedDy = curDy + AurexMotion.projectMomentum(_velocityY, decelerationRate: 0.992);
    if (!cancelled && (_velocityY >= 500.0 || (_velocityY >= -120.0 && (frac >= 0.30 || projectedDy >= h * 0.24)))) {
      _dismissing = true;
      Navigator.of(context).maybePop();
    } else if (curDy.abs() > 0.5) {
      final sim = SpringSimulation(
        AurexMotion.springAppleSheet,
        curDy,
        0.0,
        _velocityY.clamp(-1800.0, 1800.0),
        tolerance: const Tolerance(distance: 0.5, velocity: 5.0),
      );
      _snapCtrl.animateWith(sim);
    }
  }

  @override
  Widget build(BuildContext context) {
    final topZoneH = MediaQuery.paddingOf(context).top + 92.0;
    final screenH = MediaQuery.maybeSizeOf(context)?.height ?? 800.0;

    final Widget staticBody = Stack(
      fit: StackFit.passthrough,
      children: [
        widget.child,
        Positioned(
          top: 0,
          left: 0,
          right: 0,
          height: topZoneH,
          child: Listener(
            behavior: HitTestBehavior.translucent,
            onPointerDown: _onPointerDown,
            onPointerMove: _onPointerMove,
            onPointerUp: (e) => _finishPointer(e.pointer),
            onPointerCancel: (e) => _finishPointer(e.pointer, cancelled: true),
          ),
        ),
      ],
    );

    final Widget body = ValueListenableBuilder<double>(
      valueListenable: _dragDy,
      child: staticBody,
      builder: (_, dy, cachedBody) {
        final frac = dy <= 0.0 ? 0.0 : (dy / (screenH * 0.40)).clamp(0.0, 1.0);
        final scale = 1.0 - 0.12 * frac;
        final radius = 30.0 * frac;
        final offsetY = dy >= 0.0 ? dy * 0.88 : dy;
        final activeDrag = dy.abs() > 0.5;
        return Transform.translate(
          offset: activeDrag ? Offset(0.0, offsetY) : Offset.zero,
          child: Transform.scale(
            scale: activeDrag ? scale : 1.0,
            alignment: Alignment.topCenter,
            child: ClipRRect(
              borderRadius: activeDrag ? BorderRadius.circular(radius) : BorderRadius.zero,
              clipBehavior: activeDrag ? Clip.antiAlias : Clip.none,
              child: cachedBody,
            ),
          ),
        );
      },
    );

    return Stack(
      fit: StackFit.expand,
      children: [
        IgnorePointer(
          child: ValueListenableBuilder<double>(
            valueListenable: _depthNotifier,
            builder: (_, d, __) => d <= 0.001
                ? const SizedBox.shrink()
                : ColoredBox(color: Colors.black.withValues(alpha: 0.28 * d)),
          ),
        ),
        body,
      ],
    );
  }
}

class _AurexModalPageRoute<T> extends PageRouteBuilder<T> {
  _AurexModalPageRoute({required Widget page, super.settings})
      : super(
          opaque: false,
          barrierColor: Colors.transparent,
          transitionDuration: AurexPerfTier.instance.reducedMotion
              ? const Duration(milliseconds: 140)
              : AurexMotion.routeIn,
          reverseTransitionDuration: AurexPerfTier.instance.reducedMotion
              ? const Duration(milliseconds: 110)
              : AurexMotion.routeOut,
          pageBuilder: (_, __, ___) => page,
          transitionsBuilder: (ctx, anim, _, child) {
            if (MediaQuery.disableAnimationsOf(ctx) || AurexPerfTier.instance.reducedMotion) {
              return _RouteTransitionGpuGuard(
                animation: anim,
                child: FadeTransition(
                  opacity: anim,
                  child: child,
                ),
              );
            }
            return _RouteTransitionGpuGuard(
              animation: anim,
              child: _AurexPullDownModal(
                animation: anim,
                child: _AurexBloomTransition(
                  animation: anim,
                  beginScale: 0.96,
                  beginOffset: const Offset(0.0, 0.055),
                  alignment: Alignment.bottomCenter,
                  child: child,
                ),
              ),
            );
          },
        );

  @override
  TickerFuture didPush() {
    AurexHaptics.windowOpen();
    return super.didPush();
  }

  @override
  bool didPop(T? result) {
    AurexHaptics.back();
    return super.didPop(result);
  }
}

class _AurexPlayerPageRoute<T> extends PageRouteBuilder<T> {
  _AurexPlayerPageRoute({required Widget page, super.settings})
      : super(
          opaque: true,
          barrierColor: Colors.black,
          transitionDuration: AurexPerfTier.instance.reducedMotion
              ? AurexMotion.reducedIn
              : AurexMotion.playerIn,
          reverseTransitionDuration: AurexPerfTier.instance.reducedMotion
              ? AurexMotion.reducedOut
              : AurexMotion.playerOut,
          pageBuilder: (_, __, ___) => page,
          transitionsBuilder: (ctx, anim, _, child) {
            if (MediaQuery.disableAnimationsOf(ctx) || AurexPerfTier.instance.reducedMotion) {
              return _RouteTransitionGpuGuard(
                animation: anim,
                child: FadeTransition(
                  opacity: anim,
                  child: child,
                ),
              );
            }
            return _RouteTransitionGpuGuard(
              animation: anim,
              child: AnimatedBuilder(
                animation: anim,
                child: RepaintBoundary(child: child),
                builder: (_, cached) {
                  final raw = anim.value.clamp(0.0, 1.0);
                  final settled = raw >= 0.999 && anim.status == AnimationStatus.completed;
                  final isReverse = anim.status == AnimationStatus.reverse;
                  final v = settled
                      ? 1.0
                      : (isReverse
                          ? AurexMotion.easeExit.transform(raw)
                          : AurexMotion.easeOutStrong.transform(raw));
                  final scale = settled
                      ? 1.0
                      : (isReverse ? (0.96 + 0.04 * v) : (0.955 + 0.045 * v));
                  final opacity = settled
                      ? 1.0
                      : (isReverse ? v.clamp(0.0, 1.0) : (raw * 1.65).clamp(0.0, 1.0));
                  // Keep constant Stack -> Opacity -> Transform.scale tree shape so
                  // VideoPlayerScreen and its native ExoPlayer PlatformView never reparent.
                  return Stack(
                    fit: StackFit.expand,
                    children: [
                      ColoredBox(color: Colors.black.withValues(alpha: opacity)),
                      Opacity(
                        opacity: opacity,
                        child: Transform.scale(
                          scale: scale,
                          alignment: Alignment.center,
                          child: cached!,
                        ),
                      ),
                    ],
                  );
                },
              ),
            );
          },
        );

  @override
  TickerFuture didPush() {
    AurexHaptics.windowOpen();
    return super.didPush();
  }

  @override
  bool didPop(T? result) {
    AurexHaptics.windowClose();
    return super.didPop(result);
  }
}

class TabsZoomCardPayload {
  static const int snapshotCacheWidth = 540;

  final Uint8List? snapshot;
  final ImageInfo? decodedImage;
  final Rect? cardRect;
  final Rect? viewportRect;
  final double startScale;
  final double startTranslateY;
  final double cardRadius;
  final Color fallbackBg;
  final Stopwatch? timingWatch;
  bool _disposed = false;

  TabsZoomCardPayload({
    this.snapshot,
    this.decodedImage,
    this.cardRect,
    this.viewportRect,
    this.startScale = 1.0,
    this.startTranslateY = 0.0,
    this.cardRadius = kCardRadius,
    this.fallbackBg = const Color(0xFF0E121E),
    this.timingWatch,
  });

  /// Canonical resized ImageProvider shared across Web->Tabs, TabManagerSheet grid cards,
  /// and Tabs->Web so all three hit the exact same Flutter ImageCache key.
  static ImageProvider<Object> imageProviderFor(Uint8List bytes) =>
      ResizeImage.resizeIfNeeded(snapshotCacheWidth, null, MemoryImage(bytes));

  /// Awaits the real ImageStream decode callback for [bytes] using the canonical
  /// [imageProviderFor] key and returns a cloned [ImageInfo] ready for synchronous
  /// first-frame painting via [RawImage].
  static Future<ImageInfo?> decodeSnapshot(Uint8List bytes, BuildContext context) {
    if (bytes.isEmpty) return Future<ImageInfo?>.value(null);
    final provider = imageProviderFor(bytes);
    final config = createLocalImageConfiguration(context);
    final stream = provider.resolve(config);
    final completer = Completer<ImageInfo?>();
    late final ImageStreamListener listener;
    listener = ImageStreamListener(
      (ImageInfo info, bool synchronousCall) {
        stream.removeListener(listener);
        if (!completer.isCompleted) {
          completer.complete(info.clone());
        }
      },
      onError: (Object error, StackTrace? stackTrace) {
        stream.removeListener(listener);
        if (!completer.isCompleted) {
          completer.complete(null);
        }
      },
    );
    stream.addListener(listener);
    return completer.future;
  }

  void disposeDecodedImage() {
    if (_disposed) return;
    _disposed = true;
    decodedImage?.dispose();
  }
}

class AurexTabsTransition {
  static TabsZoomCardPayload? exitCard;
  static Rect? Function()? activeCardRectResolver;
  static Rect? Function()? exactActiveCardRectResolver;
  static TabsZoomCardPayload? Function()? fallbackExitCardResolver;
  static Rect? Function()? webViewportRectResolver;

  /// Opacity for floating browser chrome (capsule toolbar & MediaFab) so it
  /// fades independently of the flying WebView card during Web <-> Tabs zoom.
  static final ValueNotifier<double> chromeOpacity = ValueNotifier<double>(1.0);

  static void setChromeOpacity(double value) {
    final clamped = value.clamp(0.0, 1.0);
    if ((chromeOpacity.value - clamped).abs() > 0.002) {
      chromeOpacity.value = clamped;
    }
  }
}

class _MorphCardRRectClipper extends CustomClipper<RRect> {
  final double width;
  final double height;
  final double radius;

  const _MorphCardRRectClipper({
    required this.width,
    required this.height,
    required this.radius,
  });

  @override
  RRect getClip(Size size) => RRect.fromRectAndRadius(
        Rect.fromLTWH(0.0, 0.0, width, height),
        Radius.circular(radius),
      );

  @override
  bool shouldReclip(covariant _MorphCardRRectClipper oldClipper) =>
      oldClipper.width != width ||
      oldClipper.height != height ||
      oldClipper.radius != radius;
}

class _AurexTabsZoomRoute<T> extends PageRouteBuilder<T> {
  final TabsZoomCardPayload? enterPayload;
  Rect? _resolvedEnterTargetRect;
  bool _enterTargetRectExact = false;
  TabsZoomCardPayload? _resolvedExitCard;
  Widget? _cachedEnterLayer;
  Widget? _cachedExitLayer;
  TabsZoomCardPayload? _cachedExitPayloadRef;
  bool _loggedEnterFirstFrame = false;
  bool _loggedExitFirstFrame = false;
  VoidCallback? _chromeAnimListener;

  // Fluid iOS-style ease-out: smooth launch without a jarring Frame-1 teleport,
  // gliding cleanly to rest at the exact card or viewport rect.
  static const Curve _enterCurve = Cubic(0.22, 1.0, 0.36, 1.0);
  static const Curve _exitCurve = Cubic(0.22, 1.0, 0.36, 1.0);

  _AurexTabsZoomRoute({
    required Widget page,
    this.enterPayload,
    super.settings,
  }) : super(
          opaque: false,
          barrierColor: Colors.transparent,
          transitionDuration: AurexPerfTier.instance.reducedMotion
              ? AurexMotion.reducedIn
              : AurexMotion.tabsIn,
          reverseTransitionDuration: AurexPerfTier.instance.reducedMotion
              ? AurexMotion.reducedOut
              : AurexMotion.tabsOut,
          pageBuilder: (_, __, ___) => page,
        );

  Widget _getOrBuildSnapshotLayer(TabsZoomCardPayload payload, {required bool isExit}) {
    if (!isExit && _cachedEnterLayer != null) return _cachedEnterLayer!;
    if (isExit && _cachedExitLayer != null && identical(_cachedExitPayloadRef, payload)) {
      return _cachedExitLayer!;
    }
    final bytes = payload.snapshot;
    final decoded = payload.decodedImage;
    final Widget imageWidget;
    if (decoded != null) {
      // Pre-decoded ui.Image paints synchronously on frame 0 — zero blank/dark frame.
      imageWidget = RawImage(
        image: decoded.image,
        fit: BoxFit.cover,
        alignment: Alignment.topCenter,
        filterQuality: FilterQuality.medium,
      );
    } else if (bytes != null && bytes.isNotEmpty) {
      imageWidget = Image(
        image: TabsZoomCardPayload.imageProviderFor(bytes),
        fit: BoxFit.cover,
        alignment: Alignment.topCenter,
        gaplessPlayback: true,
        filterQuality: FilterQuality.medium,
      );
    } else {
      imageWidget = const SizedBox.shrink();
    }
    final layer = RepaintBoundary(
      child: Stack(
        fit: StackFit.expand,
        children: [
          ColoredBox(color: payload.fallbackBg),
          imageWidget,
        ],
      ),
    );
    if (isExit) {
      _cachedExitPayloadRef = payload;
      _cachedExitLayer = layer;
    } else {
      _cachedEnterLayer = layer;
    }
    return layer;
  }

  Widget _buildGpuMorphOverlay({
    required Size sourceSize,
    required Rect rect,
    required double radius,
    required double opacity,
    required Widget cachedLayer,
  }) {
    if (opacity <= 0.005 || sourceSize.isEmpty || rect.width <= 1.0 || rect.height <= 1.0) {
      return const SizedBox.shrink();
    }
    final clampedR = radius.clamp(0.0, 64.0);
    // Pure GPU Transform + ClipRRect over a fixed sourceSize box: zero per-frame
    // Positioned/FittedBox layout passes while preserving exact top-center cover crop.
    final scale = (rect.width / sourceSize.width).clamp(0.05, 4.0);
    final clipH = (rect.height / scale).clamp(1.0, sourceSize.height);
    final unscaledR = (clampedR / scale).clamp(0.0, 200.0);
    final matrix = Matrix4.identity()
      ..translateByDouble(rect.left, rect.top, 0.0, 1.0)
      ..scaleByDouble(scale, scale, 1.0, 1.0);
    return Positioned(
      left: 0,
      top: 0,
      width: sourceSize.width,
      height: sourceSize.height,
      child: IgnorePointer(
        child: Transform(
          alignment: Alignment.topLeft,
          transform: matrix,
          child: Opacity(
            opacity: opacity,
            child: ClipRRect(
              clipper: _MorphCardRRectClipper(
                width: sourceSize.width,
                height: clipH,
                radius: unscaledR,
              ),
              child: cachedLayer,
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget buildTransitions(
    BuildContext context,
    Animation<double> anim,
    Animation<double> secondaryAnimation,
    Widget child,
  ) {
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return _RouteTransitionGpuGuard(
        animation: anim,
        child: FadeTransition(
          opacity: anim,
          child: child,
        ),
      );
    }
    final cachedPage = RepaintBoundary(child: child);
    return _RouteTransitionGpuGuard(
      animation: anim,
      child: AnimatedBuilder(
        animation: anim,
        child: cachedPage,
        builder: (context, pageChild) {
          final raw = anim.value.clamp(0.0, 1.0);
          final isSettled = (raw >= 0.999 && anim.status == AnimationStatus.completed) ||
              (raw <= 0.001 && anim.status == AnimationStatus.dismissed);
          final isReverse = anim.status == AnimationStatus.reverse;
          final size = MediaQuery.sizeOf(context);
          final topPad = MediaQuery.paddingOf(context).top;
          final defaultViewport = Rect.fromLTRB(0.0, topPad, size.width, size.height);

          final isDark = Theme.of(context).brightness == Brightness.dark;
          final bgBase = isDark ? DaybreakWall.darkBase : DaybreakWall.lightBase;
          // Opaque background from frame 1 + cheap scrim reveal instead of a full-screen
          // Opacity saveLayer over TabManagerSheet (eliminates per-frame offscreen copy).
          final double scrimAlpha;
          final double baseAlpha;
          final double gridScale;
          if (isSettled) {
            scrimAlpha = 0.0;
            baseAlpha = raw >= 0.5 ? 1.0 : 0.0;
            gridScale = 1.0;
          } else if (isReverse) {
            final p = (1.0 - raw).clamp(0.0, 1.0);
            final fadeT = ((p - 0.62) / 0.38).clamp(0.0, 1.0);
            scrimAlpha = (0.45 * Curves.easeOut.transform(p)).clamp(0.0, 0.45);
            baseAlpha = (1.0 - Curves.easeInOut.transform(fadeT)).clamp(0.0, 1.0);
            gridScale = 1.0 - 0.045 * Curves.easeOut.transform(p);
          } else {
            final fadeT = (raw / 0.42).clamp(0.0, 1.0);
            scrimAlpha = (1.0 - Curves.easeOutCubic.transform(fadeT)).clamp(0.0, 1.0);
            baseAlpha = 1.0;
            gridScale = 0.955 + 0.045 * _enterCurve.transform(raw);
          }

          final backdropLayer = Transform.scale(
            scale: gridScale,
            alignment: Alignment.center,
            child: pageChild,
          );

          Widget morphOverlay = const SizedBox.shrink();
          if (isSettled) {
            // Settled: keep backdropLayer mounted at constant depth with no morph overlay.
          } else if (isReverse) {
            final p = (1.0 - raw).clamp(0.0, 1.0);
            final v = _exitCurve.transform(p);
            _resolvedExitCard ??= AurexTabsTransition.exitCard ??
                AurexTabsTransition.fallbackExitCardResolver?.call();
            final exit = _resolvedExitCard;
            final startRect = exit?.cardRect;
            final hasSnap = exit != null &&
                (exit.decodedImage != null ||
                    (exit.snapshot != null && exit.snapshot!.isNotEmpty)) &&
                startRect != null;
            if (hasSnap) {
              if (!_loggedExitFirstFrame) {
                _loggedExitFirstFrame = true;
                final sw = exit.timingWatch;
                final firstP = p;
                final hasDecoded = exit.decodedImage != null;
                WidgetsBinding.instance.addPostFrameCallback((_) {
                  debugPrint(
                    '[AurexTiming][TabsToWeb] first_frame_painted=${sw?.elapsedMilliseconds ?? -1}ms exit_p=${firstP.toStringAsFixed(3)} decoded=$hasDecoded',
                  );
                });
              }
              final endRect = exit.viewportRect ??
                  AurexTabsTransition.webViewportRectResolver?.call() ??
                  defaultViewport;
              final cardOpacity = p <= 0.86
                  ? 1.0
                  : (1.0 -
                          Curves.easeIn.transform(
                              ((p - 0.86) / 0.14).clamp(0.0, 1.0)))
                      .clamp(0.0, 1.0);
              morphOverlay = _buildGpuMorphOverlay(
                sourceSize: endRect.size,
                rect: Rect.lerp(startRect, endRect, v)!,
                radius: exit.cardRadius * (1.0 - v),
                opacity: cardOpacity,
                cachedLayer: _getOrBuildSnapshotLayer(exit, isExit: true),
              );
            }
          } else {
            final enter = enterPayload;
            final hasEnterImage = enter != null &&
                (enter.decodedImage != null ||
                    (enter.snapshot != null && enter.snapshot!.isNotEmpty));
            if (hasEnterImage) {
              if (!_loggedEnterFirstFrame) {
                _loggedEnterFirstFrame = true;
                final sw = enter.timingWatch;
                final firstRaw = raw;
                final hasDecoded = enter.decodedImage != null;
                WidgetsBinding.instance.addPostFrameCallback((_) {
                  debugPrint(
                    '[AurexTiming][WebToTabs] first_frame_painted=${sw?.elapsedMilliseconds ?? -1}ms anim_raw=${firstRaw.toStringAsFixed(3)} decoded=$hasDecoded',
                  );
                });
              }
              final v = _enterCurve.transform(raw);
              if (!_enterTargetRectExact) {
                if (enter.cardRect != null) {
                  _resolvedEnterTargetRect = enter.cardRect;
                  _enterTargetRectExact = true;
                } else {
                  final exact = AurexTabsTransition.exactActiveCardRectResolver?.call();
                  if (exact != null && exact.width > 20 && exact.height > 20) {
                    _resolvedEnterTargetRect = exact;
                    _enterTargetRectExact = true;
                  } else if (_resolvedEnterTargetRect == null) {
                    final est = AurexTabsTransition.activeCardRectResolver?.call();
                    if (est != null && est.width > 20 && est.height > 20) {
                      _resolvedEnterTargetRect = est;
                    }
                  }
                }
              }
              final baseViewport = enter.viewportRect ??
                  AurexTabsTransition.webViewportRectResolver?.call() ??
                  defaultViewport;
              final s = enter.startScale.clamp(0.5, 1.0);
              final w0 = baseViewport.width * s;
              final h0 = baseViewport.height * s;
              final startRect = Rect.fromLTWH(
                baseViewport.left + (baseViewport.width - w0) * 0.5,
                baseViewport.top + (baseViewport.height - h0) * 0.5 + enter.startTranslateY,
                w0,
                h0,
              );
              final cardW = (size.width - 40.0) * 0.5;
              final cardH = (cardW / 0.74) - 36.0;
              final targetRect = _resolvedEnterTargetRect ??
                  Rect.fromCenter(
                    center: Offset(size.width * 0.27, size.height * 0.34),
                    width: cardW,
                    height: cardH,
                  );
              final startRadius = s < 0.995 ? 24.0 : 0.0;
              final radius = startRadius + (enter.cardRadius - startRadius) * v;
              final cardOpacity = raw <= 0.86
                  ? 1.0
                  : (1.0 -
                          Curves.easeOut.transform(
                              ((raw - 0.86) / 0.14).clamp(0.0, 1.0)))
                      .clamp(0.0, 1.0);
              morphOverlay = _buildGpuMorphOverlay(
                sourceSize: baseViewport.size,
                rect: Rect.lerp(startRect, targetRect, v)!,
                radius: radius,
                opacity: cardOpacity,
                cachedLayer: _getOrBuildSnapshotLayer(enter, isExit: false),
              );
            }
          }

          return Stack(
            fit: StackFit.expand,
            clipBehavior: Clip.none,
            children: [
              if (baseAlpha > 0.005)
                ColoredBox(color: bgBase.withValues(alpha: baseAlpha)),
              backdropLayer,
              if (scrimAlpha > 0.005)
                IgnorePointer(
                  child: ColoredBox(color: bgBase.withValues(alpha: scrimAlpha)),
                ),
              morphOverlay,
            ],
          );
        },
      ),
    );
  }

  void _syncChromeOpacity() {
    final anim = animation;
    if (anim == null) return;
    final raw = anim.value.clamp(0.0, 1.0);
    final status = anim.status;
    if (status == AnimationStatus.dismissed || raw <= 0.001) {
      AurexTabsTransition.setChromeOpacity(1.0);
      return;
    }
    if (status == AnimationStatus.completed || raw >= 0.999) {
      AurexTabsTransition.setChromeOpacity(0.0);
      return;
    }
    if (status == AnimationStatus.reverse) {
      final p = (1.0 - raw).clamp(0.0, 1.0);
      final fadeT = ((p - 0.62) / 0.38).clamp(0.0, 1.0);
      AurexTabsTransition.setChromeOpacity(Curves.easeOut.transform(fadeT));
    } else {
      final fadeT = (raw / 0.32).clamp(0.0, 1.0);
      AurexTabsTransition.setChromeOpacity(1.0 - Curves.easeIn.transform(fadeT));
    }
  }

  @override
  TickerFuture didPush() {
    AurexTabsTransition.exitCard = null;
    _resolvedEnterTargetRect = null;
    _enterTargetRectExact = false;
    _resolvedExitCard = null;
    _cachedEnterLayer = null;
    _cachedExitLayer = null;
    _cachedExitPayloadRef = null;
    _loggedEnterFirstFrame = false;
    _loggedExitFirstFrame = false;
    _chromeAnimListener = _syncChromeOpacity;
    animation?.addListener(_chromeAnimListener!);
    AurexHaptics.windowOpen();
    return super.didPush();
  }

  @override
  bool didPop(T? result) {
    _loggedExitFirstFrame = false;
    AurexHaptics.windowClose();
    return super.didPop(result);
  }

  @override
  void dispose() {
    if (_chromeAnimListener != null) {
      animation?.removeListener(_chromeAnimListener!);
      _chromeAnimListener = null;
    }
    AurexTabsTransition.setChromeOpacity(1.0);
    enterPayload?.disposeDecodedImage();
    _resolvedExitCard?.disposeDecodedImage();
    AurexTabsTransition.exitCard?.disposeDecodedImage();
    AurexTabsTransition.exitCard = null;
    _resolvedEnterTargetRect = null;
    _enterTargetRectExact = false;
    _resolvedExitCard = null;
    _cachedEnterLayer = null;
    _cachedExitLayer = null;
    _cachedExitPayloadRef = null;
    super.dispose();
  }
}

class AurexPageRoute {
  static Route<T> push<T>(Widget page) => _AurexCupertinoPushRoute<T>(
        builder: (_) => page,
        settings: RouteSettings(name: page.runtimeType.toString()),
      );
  static Route<T> modal<T>(Widget page) => _AurexModalPageRoute<T>(
        page: page,
        settings: RouteSettings(name: page.runtimeType.toString()),
      );
  static Route<T> player<T>(Widget page) => _AurexPlayerPageRoute<T>(
        page: page,
        settings: RouteSettings(name: page.runtimeType.toString()),
      );
  static Route<T> tabsZoom<T>(
    Widget page, {
    TabsZoomCardPayload? enterPayload,
  }) =>
      _AurexTabsZoomRoute<T>(
        page: page,
        enterPayload: enterPayload,
        settings: RouteSettings(name: page.runtimeType.toString()),
      );
}

/// Apple-grade bouncing scroll physics delegating directly to Flutter's native
/// `BouncingScrollPhysics` damped boundary spring so releasing from top/bottom
/// overscroll never triggers an accidental reverse ballistic fling.
class AurexBouncingScrollPhysics extends BouncingScrollPhysics {
  const AurexBouncingScrollPhysics({
    super.decelerationRate = ScrollDecelerationRate.normal,
    super.parent,
  });

  @override
  AurexBouncingScrollPhysics applyTo(ScrollPhysics? ancestor) {
    return AurexBouncingScrollPhysics(
      decelerationRate: decelerationRate,
      parent: buildParent(ancestor),
    );
  }
}

class AurexPageTransitionsBuilder extends PageTransitionsBuilder {
  const AurexPageTransitionsBuilder();

  @override
  Widget buildTransitions<T>(
    PageRoute<T> route,
    BuildContext context,
    Animation<double> animation,
    Animation<double> secondaryAnimation,
    Widget child,
  ) {
    if (MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion) {
      return FadeTransition(
        opacity: animation,
        child: child,
      );
    }
    // Never parallax-slide the root BrowserScreen (which hosts live Chromium
    // AndroidViewSurface WebViews) — translating an active PlatformView during
    // route push/pop causes SurfaceFlinger texture stalls on Android.
    // All secondary routes (Settings -> Subpages, etc.) keep full -26% iOS parallax.
    return _RouteTransitionGpuGuard(
      animation: animation,
      secondaryAnimation: secondaryAnimation,
      child: _AurexPushTransition(
        animation: animation,
        secondaryAnimation: route.isFirst ? null : secondaryAnimation,
        linear: route.popGestureInProgress,
        child: route.isFirst ? child : _AurexStackedCardHost(child: child),
      ),
    );
  }
}


const double kSheetRadius = 30.0;
const double kHeroRadius = 26.0;
const double kCardRadius = 26.0;
const double kVerticalCardRadius = 20.0;
const double kNestedRadius = 20.0;
const double kControlRadius = 18.0;
const double kChipRadius = 16.0;
const double kTileRadius = 16.0;
const double kFavRadius = 14.0;
const double kSmallRadius = 12.0;
const double kTileIconRadius = 9.0;
const double kVerticalCardGap = 10.0;
const double kComfortNavBottomMin = 18.0;
const double kPopoverWidth = 222.0;
const double kPopoverMaxHeight = 356.0;
/// Exact Apple Music red matching Kotlin `Theme.kt` (`MusicRed`).
const Color kMusicRed = Color(0xFFFA2D48);


/// Luminous Aurex Vault Daybreak dynamic wallpaper tokens.
class DaybreakWall {
  static const Color pureDarkBase = Colors.black;
  static const Color pureLightBase = Color(0xFFECF0F8);
  static const Color lightBase = Color(0xFFECF0F8);
  static const Color light1 = Color(0xFFA2C8FF);
  static const Color light2 = Color(0xFFCFB8FF);
  static const Color light3 = Color(0xFFFFC4AE);
  static const Color darkBase = Color(0xFF080A14);
  static const Color dark1 = Color(0xFF213494);
  static const Color dark2 = Color(0xFF58298A);
  static const Color dark3 = Color(0xFF145480);
}

/// Comfortable bottom nav-bar clearance matching Kotlin `comfortableNavBarsPadding`.
double comfortableNavBottomPadding(BuildContext context, {double extra = 0.0}) {
  final bottom = MediaQuery.paddingOf(context).bottom;
  return math.max(bottom, kComfortNavBottomMin) + extra;
}


/// Trims cached blur filters under OS memory pressure matching Kotlin `GlassBackdrop.trimAll()`.
void trimGlassCaches() {
  GlassSurface.trimBlurCache();
}

/// Unified Apple iOS 26/27 Liquid Glass engine adapter backed by `liquid_glass_widgets`.
/// Provides calibrated optical settings (Snell's-law refraction, chromatic dispersion,
/// Fresnel specular rims, and adaptive contrast) tailored for Aurex Browser & Vault.
class AurexGlassEngine {
  /// Returns `GlassQuality.premium` on capable devices and `GlassQuality.standard`
  /// on `lightGpu` / `reducedMotion` tiers.
  static lgw.GlassQuality qualityFor(BuildContext context, {bool premium = true}) {
    // Drop the per-frame refraction shader on thermal/power-saver/low-RAM tiers
    // while preserving the frosted glass look (GlassQuality.minimal).
    if (AurexPerfTier.instance.lightGpu || AurexPerfTier.instance.reducedMotion) {
      return lgw.GlassQuality.minimal;
    }
    // Use single-pass LightweightLiquidGlass (`standard`) on Android:
    // Premium's toImageSync pass cannot capture Android WebView PlatformViews
    // (rendering a solid slab), whereas Standard uses live BackdropFilter blur
    // + Fresnel rim shader over live webpages at 120Hz.
    return lgw.GlassQuality.standard;
  }

  /// Maps an Aurex corner radius to a `LiquidShape` (continuous squircle or oval).
  static lgw.LiquidShape shapeFor(double radius) {
    // Never map large pill radii (e.g. 999) to LiquidOval(), which stretches
    // wide pills into a football/ellipse and clips left/right buttons.
    // LiquidRoundedSuperellipse clamps borderRadius to min(w, h) / 2, yielding
    // a true capsule/stadium pill for wide bars and a circle for squares.
    return lgw.LiquidRoundedSuperellipse(borderRadius: radius);
  }

  /// Builds calibrated `LiquidGlassSettings` from the active `GlassThemeData.ios27()`
  /// theme, scaled by `AurexGlassScope.glassStrength` with optional tint/clear mode.
  static lgw.LiquidGlassSettings settingsFor(
    BuildContext context, {
    Color? tint,
    bool clear = true,
    bool isWindow = false,
    double? blur,
    double? thickness,
    Color? backerColor,
  }) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    final scope = AurexGlassScope.of(context);
    final s = scope.glassStrength.clamp(0.0, 1.0);
    final base = lgw.LiquidGlassSettings.clear(context);

    // Smooth, continuous 0% -> 100% Liquid Glass optical curve:
    // - 0%: rich smoked frosted glass (live blur + specular rim, never dead solid black)
    // - 55% (default): balanced Apple iOS 26/27 frosted translucency
    // - 100%: deep liquid bokeh blur + floor-protected translucent tint (never raw transparent)
    final Color effectiveGlassColor;
    if (tint != null) {
      final alpha = dark
          ? (0.42 - s * 0.18).clamp(0.22, 0.44)
          : (0.38 - s * 0.18).clamp(0.18, 0.40);
      effectiveGlassColor = tint.withValues(alpha: alpha);
    } else if (dark) {
      final double maxA = isWindow ? 0.62 : 0.56;
      final double minA = isWindow ? 0.28 : 0.24;
      final double alpha = (maxA - s * (maxA - minA)).clamp(minA, maxA);
      final Color baseRgb = isWindow ? const Color(0xFF1B2234) : const Color(0xFF1C2336);
      effectiveGlassColor = baseRgb.withValues(alpha: alpha);
    } else {
      final double maxA = isWindow ? 0.74 : 0.68;
      final double minA = isWindow ? 0.34 : 0.28;
      final double alpha = (maxA - s * (maxA - minA)).clamp(minA, maxA);
      effectiveGlassColor = Colors.white.withValues(alpha: alpha);
    }

    final double autoBlur = isWindow ? scope.windowBlurSigma : scope.blurSigma;
    final double effectiveBlur = blur ?? (autoBlur > 0.5 ? autoBlur : (isWindow ? 14.0 : 11.0));
    final double effectiveThickness = thickness ?? ((isWindow ? 18.0 : 16.0) + s * 10.0);

    return base.copyWith(
      glassColor: effectiveGlassColor,
      bodyMode: lgw.GlassBodyMode.clear,
      blur: effectiveBlur,
      saturation: (dark ? 1.06 : 1.08) + s * 0.12,
      thickness: effectiveThickness,
      chromaticAberration: 0.008 + s * 0.008,
      backerColor: backerColor,
    );
  }

  /// Shared horizontal margin for floating toolbar-matched glass chrome (headers, docks, toolbars).
  static double chromeHorizontalMargin(BuildContext context) {
    final w = MediaQuery.sizeOf(context).width;
    return w >= 412 ? 15.0 : (w >= 360 ? 12.0 : 10.0);
  }

  /// Unified floating chrome glass recipe matching `AurexToolbarShell` & `AurexLiquidDockBar`.
  static lgw.LiquidGlassSettings chromeSettings(
    BuildContext context, {
    Color? tint,
    bool clear = true,
    double? blur,
    double? thickness,
  }) {
    return settingsFor(
      context,
      tint: tint,
      clear: clear,
      isWindow: false,
      blur: blur,
      thickness: thickness,
    );
  }

  /// Unified floating window/sheet/dialog/popover glass recipe matching the toolbar & dock
  /// luminous frosted glass aesthetic while preserving crisp text legibility over dense pages.
  static lgw.LiquidGlassSettings windowSettings(
    BuildContext context, {
    Color? tint,
    bool clear = true,
    double? blur,
    double? thickness,
  }) {
    return settingsFor(
      context,
      tint: tint,
      clear: clear,
      isWindow: true,
      blur: blur,
      thickness: thickness,
    );
  }

  /// Unified video player HUD glass recipe driven by the exact same `glassStrength` (0-100%) curve.
  static lgw.LiquidGlassSettings playerSettings(
    BuildContext context, {
    bool highlighted = false,
    Color? accent,
    bool elevated = false,
  }) {
    final scope = AurexGlassScope.of(context);
    final s = scope.glassStrength.clamp(0.0, 1.0);
    final tint = accent ?? scope.accent;
    final double blur = (elevated ? 12.0 : 9.0) + s * (elevated ? 12.0 : 10.0);
    final Color glassColor = highlighted
        ? tint.withValues(alpha: (0.52 - s * 0.18).clamp(0.32, 0.54))
        : (elevated
            ? const Color(0xFF192030).withValues(alpha: (0.62 - s * 0.30).clamp(0.30, 0.64))
            : const Color(0xFF1B2234).withValues(alpha: (0.56 - s * 0.28).clamp(0.26, 0.58)));
    return lgw.LiquidGlassSettings.clear(context).copyWith(
      glassColor: glassColor,
      bodyMode: lgw.GlassBodyMode.clear,
      blur: blur,
      saturation: 1.08 + s * 0.12,
      thickness: (elevated ? 18.0 : 16.0) + s * 8.0,
      chromaticAberration: 0.008 + s * 0.008,
      backerColor: null,
    );
  }
}

class AurexGlassScope extends InheritedWidget {
  final double glassStrength;
  final bool compactUi;
  final Color accent;
  final bool suppressBackdropBlur;

  const AurexGlassScope({
    super.key,
    required this.glassStrength,
    required this.compactUi,
    required this.accent,
    this.suppressBackdropBlur = false,
    required super.child,
  });

  static const _fallback = _GlassScopeData(glassStrength: 0.55, compactUi: false, accent: Color(0xFF0A84FF), suppressBackdropBlur: false);

  static _GlassScopeData of(BuildContext context) {
    final s = context.dependOnInheritedWidgetOfExactType<AurexGlassScope>();
    if (s == null) return _fallback;
    return _GlassScopeData(
      glassStrength: s.glassStrength,
      compactUi: s.compactUi,
      accent: s.accent,
      suppressBackdropBlur: s.suppressBackdropBlur,
    );
  }

  @override
  bool updateShouldNotify(covariant AurexGlassScope old) =>
      old.glassStrength != glassStrength ||
      old.compactUi != compactUi ||
      old.accent != accent ||
      old.suppressBackdropBlur != suppressBackdropBlur;
}

class _GlassScopeData {
  final double glassStrength;
  final bool compactUi;
  final Color accent;
  final bool suppressBackdropBlur;

  const _GlassScopeData({
    required this.glassStrength,
    required this.compactUi,
    required this.accent,
    this.suppressBackdropBlur = false,
  });

  double get rowHeight => compactUi ? 40.0 : 45.0;
  /// Apple Liquid Glass bar/header/pill blur sigma smoothly scaled across 0%..100%.
  /// Keeps live frosted glass even at 0% (never collapses to a solid dark slab).
  double get blurSigma {
    if (suppressBackdropBlur || AurexPerfTier.instance.low || AurexPerfTier.instance.reducedMotion) {
      return 0.0;
    }
    final s = glassStrength.clamp(0.0, 1.0);
    final maxSigma = AurexPerfTier.instance.tier >= AurexPerfTier.tierHigh ? 22.0 : 17.0;
    return 10.0 + s * (maxSigma - 10.0);
  }

  /// Apple Liquid Glass floating window/sheet/dialog/popover blur sigma across 0%..100%.
  double get windowBlurSigma {
    if (suppressBackdropBlur || AurexPerfTier.instance.low || AurexPerfTier.instance.reducedMotion) {
      return 0.0;
    }
    final s = glassStrength.clamp(0.0, 1.0);
    final maxSigma = AurexPerfTier.instance.tier >= AurexPerfTier.tierHigh ? 26.0 : 20.0;
    return 13.0 + s * (maxSigma - 13.0);
  }
}

class AurexPalette {
  final bool dark;
  final Color bg;
  final Color glass;
  final Color nestedFill;
  final Color textPrimary;
  final Color textSecondary;
  final Color textTertiary;
  final Color surfaceVariant;
  final Color highlight;
  final Color separator;
  final Color track;
  final Color shadow;
  final Color good;
  final Color goodText;
  final Color warn;
  final Color warnText;
  final Color bad;
  final Color badText;
  final Color priv;

  const AurexPalette({
    required this.dark, required this.bg, required this.glass, required this.nestedFill,
    required this.textPrimary, required this.textSecondary, required this.textTertiary,
    required this.surfaceVariant, required this.highlight, required this.separator,
    required this.track, required this.shadow, required this.good, required this.goodText,
    required this.warn, required this.warnText, required this.bad, required this.badText, required this.priv,
  });

  static const light = AurexPalette(
    dark: false, bg: Color(0xFFECF0F8), glass: Color(0xADFFFFFF), nestedFill: Color(0x9EFFFFFF),
    textPrimary: Color(0xFF12141C), textSecondary: Color(0xB8202434), textTertiary: Color(0xB83C4664),
    surfaceVariant: Color(0x18141828), highlight: Color(0xF5FFFFFF), separator: Color(0x1A0F172A),
    track: Color(0x21141828), shadow: Color(0x241E2846), good: Color(0xFF34C759), goodText: Color(0xFF1B7434),
    warn: Color(0xFFFF9500), warnText: Color(0xFFA84B00), bad: Color(0xFFFF3B30), badText: Color(0xFFCE0014), priv: Color(0xFF9B51E0),
  );

  static const darkTheme = AurexPalette(
    dark: true, bg: Color(0xFF080A14), glass: Color(0x961F263B), nestedFill: Color(0x8C23293E),
    textPrimary: Color(0xFFF4F6FC), textSecondary: Color(0xC7E2E6F8), textTertiary: Color(0xBDB8C0DC),
    surfaceVariant: Color(0x1CFFFFFF), highlight: Color(0x42FFFFFF), separator: Color(0x21FFFFFF),
    track: Color(0x2EFFFFFF), shadow: Color(0xA6000000), good: Color(0xFF30D158), goodText: Color(0xFF3AE068),
    warn: Color(0xFFFF9F0A), warnText: Color(0xFFFFB340), bad: Color(0xFFFF453A), badText: Color(0xFFFF5A52), priv: Color(0xFFAF52DE),
  );

  static AurexPalette of(BuildContext context) =>
      Theme.of(context).brightness == Brightness.dark ? darkTheme : light;

  Color scrim([double? opacity]) {
    final base = opacity ?? 0.56;
    final scaled = dark ? base : (base * 0.52);
    return Colors.black.withAlpha((scaled.clamp(0.0, 1.0) * 255).round());
  }

  Color glassFill(double strength) {
    final s = strength.clamp(0.0, 1.0);
    return dark
        ? const Color(0xFF202638).withAlpha(((0.46 + s * 0.24).clamp(0.38, 0.76) * 255).round())
        : Colors.white.withAlpha(((0.52 + s * 0.28).clamp(0.44, 0.86) * 255).round());
  }

  Color groupedFill(double strength) {
    final s = strength.clamp(0.0, 1.0);
    return dark
        ? const Color(0xFF1D2234).withAlpha(((0.74 - s * 0.30).clamp(0.42, 0.78) * 255).round())
        : Colors.white.withAlpha(((0.80 - s * 0.30).clamp(0.48, 0.84) * 255).round());
  }
}

class AurexAccents {
  static const List<int> redesignPresets = [0xFF0A84FF, 0xFF7D5CFF, 0xFFFF375F, 0xFFFF9F0A, 0xFF30B050];
  static const List<int> presets = [
    0xFF0A84FF, 0xFF7D5CFF, 0xFFFF375F, 0xFFFF9F0A,
    0xFF30B050, 0xFF5E5CE6, 0xFF12A38F, 0xFFFF453A,
  ];
}

class WallpaperPreset {
  final String id;
  final String name;
  final Color dark1, dark2, dark3, light1, light2, light3;

  const WallpaperPreset({
    required this.id, required this.name,
    required this.dark1, required this.dark2, required this.dark3,
    required this.light1, required this.light2, required this.light3,
  });

  static const List<WallpaperPreset> all = [
    WallpaperPreset(id: 'daybreak', name: 'Daybreak', dark1: DaybreakWall.dark1, dark2: DaybreakWall.dark2, dark3: DaybreakWall.dark3, light1: DaybreakWall.light1, light2: DaybreakWall.light2, light3: DaybreakWall.light3),
    WallpaperPreset(id: 'aurora', name: 'Aurora', dark1: Color(0xFF0E4D64), dark2: Color(0xFF1E6F5C), dark3: Color(0xFF2B2D7A), light1: Color(0xFF9DF0E4), light2: Color(0xFFB5D8FF), light3: Color(0xFFD8C4FF)),
    WallpaperPreset(id: 'sunset', name: 'Sunset', dark1: Color(0xFF7A284B), dark2: Color(0xFF8C3E1C), dark3: Color(0xFF3A1F5D), light1: Color(0xFFFFC1B6), light2: Color(0xFFFFDDA8), light3: Color(0xFFE3C2FF)),
    WallpaperPreset(id: 'midnight', name: 'Midnight', dark1: Color(0xFF1D2A78), dark2: Color(0xFF4A2370), dark3: Color(0xFF14486E), light1: Color(0xFFA8CBFF), light2: Color(0xFFC5D5EA), light3: Color(0xFFDCE6F4)),
  ];

  static WallpaperPreset byId(String id) => all.firstWhere((w) => w.id == id, orElse: () => all.first);
}

// ── Shared 24fps Seamless Daybreak Aurora Clock ──────────────────────────────

class _DaybreakClock extends ChangeNotifier {
  _DaybreakClock._();
  static final _DaybreakClock instance = _DaybreakClock._();

  static const double _loopMs = 14000.0;
  static const double _twoPi = 2.0 * math.pi;

  Ticker? _ticker;
  Timer? _resumeScrollTimer;
  int _activeConsumers = 0;
  int _modalPauseCount = 0;
  bool _inForeground = true;
  bool _scrolling = false;

  double _accumPhase = 0.0;
  int _lastPhaseMs = 0;
  int _lastEmitMs = 0;

  double get phase => _accumPhase;

  void setForeground(bool fg) {
    if (_inForeground == fg) return;
    _inForeground = fg;
    if (fg) _lastPhaseMs = DateTime.now().millisecondsSinceEpoch;
    _syncTicker();
  }

  void setScrolling(bool active) {
    if (active) {
      _resumeScrollTimer?.cancel();
      _resumeScrollTimer = null;
      if (!_scrolling) { _scrolling = true; _syncTicker(); }
    } else if (_scrolling) {
      _resumeScrollTimer?.cancel();
      _resumeScrollTimer = Timer(const Duration(milliseconds: 450), () {
        _scrolling = false;
        _lastPhaseMs = DateTime.now().millisecondsSinceEpoch;
        _syncTicker();
      });
    }
  }

  void attachConsumer() { _activeConsumers++; _syncTicker(); }
  void detachConsumer() { if (_activeConsumers > 0) _activeConsumers--; _syncTicker(); }
  void pushModalPause() { _modalPauseCount++; _syncTicker(); }
  void popModalPause() {
    if (_modalPauseCount > 0) _modalPauseCount--;
    if (_modalPauseCount == 0) _lastPhaseMs = DateTime.now().millisecondsSinceEpoch;
    _syncTicker();
  }

  void _syncTicker() {
    final pt = AurexPerfTier.instance;
    final wantRunning = _activeConsumers > 0 &&
        _modalPauseCount == 0 &&
        _inForeground &&
        !_scrolling &&
        !pt.low &&
        !pt.reducedMotion &&
        !pt.powerSaveMode;
    if (wantRunning) {
      if (_ticker == null) {
        _lastPhaseMs = DateTime.now().millisecondsSinceEpoch;
        _lastEmitMs = 0;
        _ticker = Ticker(_onTick)..start();
      }
    } else if (_ticker != null) {
      _ticker?.stop();
      _ticker?.dispose();
      _ticker = null;
    }
  }

  /// Target aurora FPS when cool (default 30 fps = exact 4-frame cadence on 120 Hz).
  /// Override with `--dart-define=AUREX_AURORA_FPS=15` for A/B GPU/battery testing.
  static const int _coolFps = int.fromEnvironment('AUREX_AURORA_FPS', defaultValue: 30);

  void _onTick(Duration elapsed) {
    final elapsedMs = elapsed.inMilliseconds;
    final pt = AurexPerfTier.instance;
    final int coolIntervalMs = _coolFps <= 0 ? 33 : (1000 / _coolFps).round().clamp(16, 125);
    // 30 fps (33 ms, 4-frame cadence on 120 Hz) when cool; throttle to 12 fps (83 ms) when warm.
    final minIntervalMs = pt.thermalWarm ? 83 : coolIntervalMs;
    if (_lastEmitMs != 0 && (elapsedMs - _lastEmitMs) < minIntervalMs) return;
    _lastEmitMs = elapsedMs;
    final nowMs = DateTime.now().millisecondsSinceEpoch;
    if (_lastPhaseMs == 0) {
      _lastPhaseMs = nowMs;
    } else {
      final dt = nowMs - _lastPhaseMs;
      _lastPhaseMs = nowMs;
      if (dt > 0 && dt <= 240) {
        final clamped = dt > 120 ? 120 : dt;
        _accumPhase = (_accumPhase + (clamped / _loopMs) * _twoPi) % _twoPi;
      }
    }
    notifyListeners();
  }
}

class DaybreakBackdrop extends StatefulWidget {
  final bool dark;
  final bool pureOled;
  final bool privateMode;
  final bool musicGlow;
  final bool animate;
  final String wallpaperId;
  final String customImagePath;
  final double customDim;
  final double customBlur;
  final int wallpaperRev;
  final Widget child;

  const DaybreakBackdrop({
    super.key,
    required this.dark,
    this.pureOled = false,
    this.privateMode = false,
    this.musicGlow = false,
    this.animate = true,
    this.wallpaperId = 'daybreak',
    this.customImagePath = '',
    this.customDim = 0.35,
    this.customBlur = 0.0,
    this.wallpaperRev = 0,
    required this.child,
  });

  static ui.FragmentProgram? _program;
  static Future<void>? _loadFuture;

  static void setScrolling(bool scrolling) => _DaybreakClock.instance.setScrolling(scrolling);
  static void pushModalPause() => _DaybreakClock.instance.pushModalPause();
  static void popModalPause() => _DaybreakClock.instance.popModalPause();

  static Future<void> prewarm() {
    if (_program != null) return Future<void>.value();
    return _loadFuture ??= ui.FragmentProgram.fromAsset('shaders/daybreak.frag')
        .then((prog) { _program = prog; })
        .catchError((_) { _loadFuture = null; });
  }

  @override
  State<DaybreakBackdrop> createState() => _DaybreakBackdropState();
}

class _DaybreakBackdropState extends State<DaybreakBackdrop> with WidgetsBindingObserver {
  ui.FragmentShader? _shader;
  bool _clockAttached = false;

  bool get _wantsClock =>
      widget.animate &&
      !widget.pureOled &&
      AurexPerfTier.instance.useShaders &&
      !AurexPerfTier.instance.reducedMotion &&
      !(!widget.privateMode && widget.customImagePath.isNotEmpty);

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    AurexPerfTier.instance.addListener(_onPerfTierChanged);
    _initShader();
    _syncClockAttachment();
  }

  void _syncClockAttachment() {
    if (_wantsClock && !_clockAttached) {
      _clockAttached = true;
      _DaybreakClock.instance.attachConsumer();
    } else if (!_wantsClock && _clockAttached) {
      _clockAttached = false;
      _DaybreakClock.instance.detachConsumer();
    }
  }

  void _initShader() {
    final prog = DaybreakBackdrop._program;
    if (prog != null) { _shader = prog.fragmentShader(); return; }
    DaybreakBackdrop.prewarm().then((_) {
      if (!mounted) return;
      final loaded = DaybreakBackdrop._program;
      if (loaded != null && _shader == null) setState(() => _shader = loaded.fragmentShader());
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) =>
      _DaybreakClock.instance.setForeground(state == AppLifecycleState.resumed);

  @override
  void didUpdateWidget(covariant DaybreakBackdrop oldWidget) {
    super.didUpdateWidget(oldWidget);
    _syncClockAttachment();
  }

  void _onPerfTierChanged() {
    _syncClockAttachment();
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    AurexPerfTier.instance.removeListener(_onPerfTierChanged);
    WidgetsBinding.instance.removeObserver(this);
    if (_clockAttached) { _clockAttached = false; _DaybreakClock.instance.detachConsumer(); }
    _shader?.dispose();
    _shader = null;
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final wp = WallpaperPreset.byId(widget.wallpaperId);
    final effDark = widget.dark || widget.privateMode;
    final base = widget.privateMode
        ? DaybreakWall.darkBase
        : (widget.dark ? (widget.pureOled ? Colors.black : DaybreakWall.darkBase) : DaybreakWall.lightBase);
    final hasCustomImg = !widget.privateMode && !widget.pureOled && widget.customImagePath.isNotEmpty;

    final Color c1 = widget.privateMode ? const Color(0xFF5328A8) : (widget.musicGlow ? const Color(0xFF8C1D42) : (effDark ? wp.dark1 : wp.light1));
    final Color c2 = widget.privateMode ? const Color(0xFF752EB8) : (widget.musicGlow ? const Color(0xFF4D1E7A) : (effDark ? wp.dark2 : wp.light2));
    final Color c3 = widget.privateMode ? const Color(0xFF1E2D73) : (widget.musicGlow ? const Color(0xFF14244E) : (effDark ? wp.dark3 : wp.light3));

    final shader = _shader;
    final dpr = MediaQuery.devicePixelRatioOf(context);
    final lightGpu = AurexPerfTier.instance.lightGpu;
    final allowAnim = widget.animate &&
        AurexPerfTier.instance.useShaders &&
        !AurexPerfTier.instance.reducedMotion &&
        !MediaQuery.disableAnimationsOf(context);

    return ColoredBox(
      color: base,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (hasCustomImg)
            Positioned.fill(
              child: RepaintBoundary(
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    ListenableBuilder(
                      listenable: StartWallpaperEngine.instance,
                      builder: (ctx, _) {
                        final isLand = MediaQuery.orientationOf(ctx) == Orientation.landscape;
                        final crop = StartWallpaperEngine.instance.rectForOrientation(landscape: isLand);
                        return Image.file(
                          File(widget.customImagePath),
                          key: ValueKey('wp_${widget.wallpaperRev}'),
                          fit: BoxFit.cover,
                          alignment: crop.alignment,
                          cacheWidth: 1080,
                          filterQuality: FilterQuality.medium,
                          errorBuilder: (_, __, ___) => const SizedBox.expand(),
                        );
                      },
                    ),
                    if (widget.customBlur > 0.5 && !lightGpu && !AurexPerfTier.instance.reducedMotion)
                      ClipRect(
                        child: BackdropFilter(
                          filter: GlassSurface.cachedBlur(widget.customBlur),
                          child: const SizedBox.expand(),
                        ),
                      ),
                    ColoredBox(color: (widget.dark ? Colors.black : Colors.white).withAlpha((widget.customDim.clamp(0.0, 0.8) * 255).round())),
                  ],
                ),
              ),
            )
          else if (!widget.pureOled && widget.animate)
            Positioned.fill(
              child: RepaintBoundary(
                child: IgnorePointer(
                  child: (shader != null && !lightGpu)
                      ? CustomPaint(
                          painter: _DaybreakShaderPainter(
                            shader: shader, clock: _DaybreakClock.instance, animate: allowAnim,
                            strength: 1.0, dpr: dpr, base: base, c1: c1, c2: c2, c3: c3,
                          ),
                          isComplex: true,
                          willChange: false,
                          size: Size.infinite,
                        )
                      : CustomPaint(painter: _DaybreakFallbackPainter(dark: effDark, c1: c1, c2: c2, c3: c3)),
                ),
              ),
            ),
          widget.child,
        ],
      ),
    );
  }
}

class _DaybreakShaderPainter extends CustomPainter {
  final ui.FragmentShader shader;
  final _DaybreakClock clock;
  final bool animate;
  final double strength, dpr;
  final Color base, c1, c2, c3;

  _DaybreakShaderPainter({
    required this.shader, required this.clock, required this.animate, required this.strength,
    required this.dpr, required this.base, required this.c1, required this.c2, required this.c3,
  }) : super(repaint: animate ? clock : null);

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 1 || size.height <= 1) return;
    shader
      ..setFloat(0, size.width)
      ..setFloat(1, size.height)
      ..setFloat(2, animate ? clock.phase : 0.0)
      ..setFloat(3, strength)
      ..setFloat(4, dpr)
      ..setFloat(5, base.r)..setFloat(6, base.g)..setFloat(7, base.b)
      ..setFloat(8, c1.r)..setFloat(9, c1.g)..setFloat(10, c1.b)
      ..setFloat(11, c2.r)..setFloat(12, c2.g)..setFloat(13, c2.b)
      ..setFloat(14, c3.r)..setFloat(15, c3.g)..setFloat(16, c3.b);
    canvas.drawRect(Offset.zero & size, Paint()..shader = shader);
  }

  @override
  bool shouldRepaint(covariant _DaybreakShaderPainter old) =>
      old.shader != shader || old.animate != animate || old.strength != strength ||
      old.base != base || old.c1 != c1 || old.c2 != c2 || old.c3 != c3 || old.dpr != dpr;
}

class _DaybreakFallbackPainter extends CustomPainter {
  final bool dark;
  final Color c1, c2, c3;
  const _DaybreakFallbackPainter({required this.dark, required this.c1, required this.c2, required this.c3});

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w <= 0 || h <= 0) return;
    void wash(Offset center, double rx, double ry, Color col, double alpha) {
      canvas.save();
      canvas.translate(center.dx, center.dy);
      canvas.scale(1.0, ry / rx);
      final rect = Rect.fromCircle(center: Offset.zero, radius: rx);
      canvas.drawCircle(
        Offset.zero,
        rx,
        Paint()
          ..shader = RadialGradient(
            stops: const [0.0, 0.72, 1.0],
            colors: [col.withAlpha((alpha * 255).round()), col.withAlpha((alpha * 42).round()), col.withAlpha(0)],
          ).createShader(rect),
      );
      canvas.restore();
    }
    wash(Offset(w * 0.14, h * 0.08), w * 0.74, h * 0.44, c1, dark ? 0.78 : 0.88);
    wash(Offset(w * 0.92, h * 0.34), w * 0.64, h * 0.44, c2, dark ? 0.74 : 0.86);
    wash(Offset(w * 0.42, h * 0.96), w * 0.86, h * 0.46, c3, dark ? 0.74 : 0.86);
  }

  @override
  bool shouldRepaint(covariant _DaybreakFallbackPainter old) => old.dark != dark || old.c1 != c1 || old.c2 != c2 || old.c3 != c3;
}

// ── Signature Aurex Vault Liquid Glass Edge Painter ──────────────────────────

class _GlassEdgePainter extends CustomPainter {
  final double radius;
  final bool dark;
  final bool subtle;
  final Offset? touchPos;
  final double pressAmt;
  final double rippleAmt;
  final Color? borderAccent;

  const _GlassEdgePainter({
    required this.radius, required this.dark, this.subtle = false,
    this.touchPos, this.pressAmt = 0.0, this.rippleAmt = 0.0, this.borderAccent,
  });

  static const _none = Color(0x00FFFFFF);

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 1 || size.height <= 1) return;
    final rect = Offset.zero & size;
    final effR = radius >= 500 ? size.shortestSide * 0.5 : radius.clamp(0.0, size.shortestSide * 0.5);
    final rrect = RRect.fromRectAndRadius(rect, Radius.circular(effR));
    final maxDim = math.max(size.width, size.height);

    canvas.save();
    canvas.clipRRect(rrect);

    if (touchPos != null && pressAmt > 0.01) {
      final pc = pressAmt.clamp(0.0, 1.0);
      final rad = (maxDim * 0.55).clamp(1.0, 9999.0);
      canvas.drawRect(
        rect,
        Paint()
          ..shader = RadialGradient(
            colors: [Colors.white.withValues(alpha: (dark ? 0.14 : 0.28) * pc), Colors.white.withValues(alpha: (dark ? 0.04 : 0.09) * pc), _none],
            stops: const [0.0, 0.45, 1.0],
          ).createShader(Rect.fromCircle(center: touchPos!, radius: rad)),
      );
    }

    if (touchPos != null && rippleAmt > 0.01 && rippleAmt < 0.99) {
      final fade = (1.0 - rippleAmt) * (1.0 - rippleAmt);
      final ringR = (maxDim * 0.90 * rippleAmt).clamp(4.0, 9999.0);
      final peakA = (dark ? 0.18 : 0.30) * fade;
      canvas.drawCircle(
        touchPos!,
        ringR,
        Paint()
          ..shader = RadialGradient(
            colors: [_none, _none, Colors.white.withValues(alpha: peakA * 0.55), Colors.white.withValues(alpha: peakA), _none],
            stops: const [0.0, 0.72, 0.87, 0.94, 1.0],
          ).createShader(Rect.fromCircle(center: touchPos!, radius: ringR)),
      );
    }

    canvas.drawRect(
      rect,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Colors.white.withValues(alpha: dark ? (subtle ? 0.065 : 0.105) : 0.34), _none],
          stops: const [0.0, 0.36],
        ).createShader(rect),
    );

    const double rimW = 0.9;
    final rimRect = rect.deflate(rimW * 0.5);
    final rimRRect = RRect.fromRectAndRadius(rimRect, Radius.circular((effR - rimW * 0.5).clamp(0.0, effR)));
    final Color rimColor = borderAccent ?? (dark ? Colors.white : const Color(0xFF1E2952));
    final double topAlpha = borderAccent != null ? (dark ? 0.66 : 0.56) : (dark ? (subtle ? 0.28 : 0.38) : 0.26);
    final double midAlpha = borderAccent != null ? (dark ? 0.34 : 0.28) : (dark ? (subtle ? 0.105 : 0.14) : 0.095);
    final double botAlpha = borderAccent != null ? (dark ? 0.46 : 0.38) : (dark ? (subtle ? 0.16 : 0.22) : 0.14);

    canvas.drawRRect(
      rimRRect,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = rimW
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [rimColor.withValues(alpha: topAlpha), rimColor.withValues(alpha: midAlpha), rimColor.withValues(alpha: botAlpha)],
          stops: const [0.0, 0.48, 1.0],
        ).createShader(rect),
    );

    if (touchPos != null && pressAmt > 0.01) {
      final pc = pressAmt.clamp(0.0, 1.0);
      final rad = (maxDim * 0.45).clamp(1.0, 9999.0);
      canvas.drawRRect(
        rimRRect,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = rimW * 1.25
          ..shader = RadialGradient(colors: [Colors.white.withValues(alpha: (dark ? 0.50 : 0.80) * pc), _none])
              .createShader(Rect.fromCircle(center: touchPos!, radius: rad)),
      );
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _GlassEdgePainter old) =>
      old.radius != radius || old.dark != dark || old.subtle != subtle || old.borderAccent != borderAccent ||
      old.touchPos != touchPos || (old.pressAmt - pressAmt).abs() > 0.005 || (old.rippleAmt - rippleAmt).abs() > 0.005;
}

/// Unified snappy long-press hold threshold (300ms vs Flutter's sluggish 500ms default)
/// and tight pointer drift slop matching old Aurex `Theme.kt` `GlowPress`.
const Duration kAurexHoldDuration = Duration(milliseconds: 300);
const double kAurexHoldSlop = 14.0;

enum GlassVariant { liquid, nested, bar, grouped, tinted, tile }

class GlassSurface extends StatefulWidget {
  static final Map<double, ImageFilter> _blurCache = {};

  final Widget child;
  final double radius;
  final EdgeInsetsGeometry? padding;
  final Color? tint;
  final Color? borderAccent;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final double? blur;
  /// When null (default), both `GlassVariant.bar` and `GlassVariant.liquid` run live GPU
  /// `BackdropFilter.grouped` Apple Liquid Glass blur (unless suppressed by an outer blurred
  /// `AurexGlassScope` or `AurexPerfTier.lightGpu`).
  final bool? useBlur;
  final GlassVariant? variant;
  final bool groupedBlur;

  const GlassSurface({
    super.key,
    required this.child,
    this.radius = kCardRadius,
    this.padding,
    this.tint,
    this.borderAccent,
    this.onTap,
    this.onLongPress,
    this.blur,
    this.useBlur,
    this.variant,
    this.groupedBlur = true,
  });

  /// Returns a shared canonical `ImageFilter` per quantized sigma so `BackdropFilter.grouped`
  /// merges every bar/pill/button/window using the active sigma into ONE GPU blur pass!
  static ImageFilter cachedBlur(double sigma) {
    final q = sigma.clamp(0.5, 20.0).roundToDouble();
    return _blurCache.putIfAbsent(q, () => ImageFilter.blur(sigmaX: q, sigmaY: q, tileMode: TileMode.clamp));
  }

  static void trimBlurCache() => _blurCache.clear();

  @override
  State<GlassSurface> createState() => _GlassSurfaceState();
}

class _GlassSurfaceState extends State<GlassSurface> with TickerProviderStateMixin {
  ValueNotifier<Offset?>? _touchPos;
  ValueNotifier<double>? _pressAmt;
  ValueNotifier<double>? _rippleAmt;
  AnimationController? _pressCtrl;
  AnimationController? _rippleCtrl;
  Listenable? _mergedAnim;
  Timer? _holdTimer;
  Offset? _downGlobalPos;
  int? _activePointer;
  bool _holdFired = false;

  bool get _isInteractive => widget.onTap != null || widget.onLongPress != null;

  @override
  void initState() {
    super.initState();
    if (_isInteractive) _ensureNotifiers();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!TickerMode.valuesOf(context).enabled) {
      _resetVisualImmediate();
    }
  }

  @override
  void deactivate() {
    _resetVisualImmediate();
    super.deactivate();
  }

  @override
  void didUpdateWidget(covariant GlassSurface oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_isInteractive && _pressAmt == null) _ensureNotifiers();
    if (!_isInteractive || widget.onLongPress == null) _cancelHold();
    if (!_isInteractive) _resetVisualImmediate();
  }

  void _ensureNotifiers() {
    _touchPos ??= ValueNotifier<Offset?>(null);
    _pressAmt ??= ValueNotifier<double>(0.0);
    _rippleAmt ??= ValueNotifier<double>(0.0);
    _mergedAnim ??= Listenable.merge([_pressAmt!, _rippleAmt!, _touchPos!]);
  }

  AnimationController _ensurePressCtrl() {
    final existing = _pressCtrl;
    if (existing != null) return existing;
    final c = AnimationController.unbounded(vsync: this, value: 0.0);
    c.addListener(() { _pressAmt?.value = c.value; });
    _pressCtrl = c;
    return c;
  }

  AnimationController _ensureRippleCtrl() {
    final existing = _rippleCtrl;
    if (existing != null) return existing;
    final c = AnimationController(vsync: this, duration: const Duration(milliseconds: 320));
    c.addListener(() { _rippleAmt?.value = AurexMotion.easeSpring.transform(c.value); });
    _rippleCtrl = c;
    return c;
  }

  void _cancelHold() {
    _holdTimer?.cancel();
    _holdTimer = null;
    _downGlobalPos = null;
    _activePointer = null;
  }

  @override
  void dispose() {
    _cancelHold();
    _touchPos?.dispose();
    _pressAmt?.dispose();
    _rippleAmt?.dispose();
    _pressCtrl?.dispose();
    _rippleCtrl?.dispose();
    super.dispose();
  }

  void _onDown(PointerDownEvent ev) {
    if (!_isInteractive) return;
    _ensureNotifiers();
    _holdFired = false;
    _activePointer = ev.pointer;
    _downGlobalPos = ev.position;
    _touchPos!.value = ev.localPosition;
    final ctrl = _ensurePressCtrl();
    ctrl.animateWith(SpringSimulation(AurexMotion.springPress, ctrl.value, 1.0, 0.0));
    _holdTimer?.cancel();
    if (widget.onLongPress != null) {
      _holdTimer = Timer(kAurexHoldDuration, () {
        if (!mounted || widget.onLongPress == null) return;
        _holdFired = true;
        _holdTimer = null;
        _onEnd();
        AurexHaptics.hold();
        widget.onLongPress!();
      });
    }
  }

  void _onMove(PointerMoveEvent ev) {
    if (!_isInteractive || ev.pointer != _activePointer) return;
    if (_downGlobalPos != null && (ev.position - _downGlobalPos!).distance > kAurexHoldSlop) {
      _cancelHold();
      _onEnd();
      return;
    }
    if (_pressCtrl == null || _pressCtrl!.value <= 0.01) return;
    _touchPos?.value = ev.localPosition;
  }

  void _onUp(PointerUpEvent ev) {
    if (ev.pointer != _activePointer) return;
    _cancelHold();
    if (!_holdFired && !AurexPerfTier.instance.reducedMotion && !AurexPerfTier.instance.lightGpu) {
      _ensureRippleCtrl().forward(from: 0.0);
    }
    _onEnd();
  }

  void _onCancel(PointerCancelEvent ev) {
    if (ev.pointer != _activePointer) return;
    _cancelHold();
    _holdFired = false;
    _onEnd();
  }

  void _resetVisualImmediate() {
    _cancelHold();
    final ctrl = _pressCtrl;
    if (ctrl != null) {
      ctrl.stop();
      ctrl.value = 0.0;
    }
    final rip = _rippleCtrl;
    if (rip != null) {
      rip.stop();
      rip.value = 0.0;
    }
    if (_pressAmt != null && _pressAmt!.value != 0.0) _pressAmt!.value = 0.0;
    if (_rippleAmt != null && _rippleAmt!.value != 0.0) _rippleAmt!.value = 0.0;
  }

  void _onEnd() {
    final ctrl = _pressCtrl;
    if (ctrl == null) return;
    if (mounted && TickerMode.valuesOf(context).enabled && ctrl.value.abs() > 0.001) {
      ctrl.animateWith(SpringSimulation(AurexMotion.springRelease, ctrl.value, 0.0, 0.0));
    } else {
      ctrl.stop();
      ctrl.value = 0.0;
      if (_pressAmt != null && _pressAmt!.value != 0.0) _pressAmt!.value = 0.0;
    }
  }

  Widget _wrapEdge(Widget inner, bool dark, {bool subtle = false}) {
    final anim = _mergedAnim;
    if (anim != null) {
      return AnimatedBuilder(
        animation: anim,
        child: inner,
        builder: (_, cached) => CustomPaint(
          foregroundPainter: _GlassEdgePainter(
            radius: widget.radius, dark: dark, subtle: subtle, borderAccent: widget.borderAccent,
            touchPos: _touchPos?.value, pressAmt: _pressAmt?.value ?? 0.0, rippleAmt: _rippleAmt?.value ?? 0.0,
          ),
          child: cached,
        ),
      );
    }
    return CustomPaint(
      foregroundPainter: _GlassEdgePainter(radius: widget.radius, dark: dark, subtle: subtle, borderAccent: widget.borderAccent),
      child: inner,
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final dark = p.dark;
    final highContrast = MediaQuery.highContrastOf(context);
    final effectiveVariant = widget.variant ?? (widget.useBlur == false ? GlassVariant.grouped : GlassVariant.liquid);
    final defaultSigma = effectiveVariant == GlassVariant.liquid ? scope.windowBlurSigma : scope.blurSigma;
    final liveSigma = scope.suppressBackdropBlur ? 0.0 : (widget.blur ?? defaultSigma);
    final wantBlur = widget.useBlur ?? (effectiveVariant == GlassVariant.bar || effectiveVariant == GlassVariant.liquid);
    final allowBlur = !highContrast &&
        !scope.suppressBackdropBlur &&
        liveSigma > 0.5 &&
        wantBlur &&
        !AurexPerfTier.instance.low &&
        !AurexPerfTier.instance.reducedMotion &&
        (effectiveVariant == GlassVariant.liquid || effectiveVariant == GlassVariant.bar);
    final br = BorderRadius.circular(widget.radius);
    late final Widget surface;

    if (highContrast) {
      surface = Container(
        clipBehavior: Clip.antiAlias,
        padding: widget.padding,
        decoration: BoxDecoration(
          borderRadius: br,
          color: widget.tint ?? (dark ? const Color(0xFF161B2B) : Colors.white),
          border: Border.all(color: dark ? Colors.white.withAlpha(96) : Colors.black.withAlpha(72), width: 1.2),
        ),
        child: widget.child,
      );
    } else {
      switch (effectiveVariant) {
        case GlassVariant.nested:
          surface = ClipRRect(
            borderRadius: br,
            child: _wrapEdge(Container(padding: widget.padding, decoration: BoxDecoration(borderRadius: br, color: widget.tint ?? p.nestedFill), child: widget.child), dark, subtle: true),
          );
          break;
        case GlassVariant.tinted:
          final baseCol = widget.tint ?? scope.accent;
          final lit = Color.lerp(baseCol, Colors.white, dark ? 0.22 : 0.26)!;
          final deep = Color.lerp(baseCol, Colors.black, dark ? 0.10 : 0.06)!;
          final bool allowTintedRefract = !scope.suppressBackdropBlur &&
              !AurexPerfTier.instance.low &&
              !AurexPerfTier.instance.reducedMotion &&
              widget.useBlur != false;
          Widget buildTintedFallback(Widget? cachedChild, {bool lightweight = false}) => Container(
                decoration: BoxDecoration(
                  borderRadius: br,
                  boxShadow: lightweight
                      ? null
                      : [
                          BoxShadow(
                            color: baseCol.withAlpha(dark ? 115 : 95),
                            blurRadius: 16,
                            spreadRadius: -6,
                            offset: const Offset(0, 8),
                          ),
                        ],
                ),
                child: ClipRRect(
                  borderRadius: br,
                  child: _wrapEdge(
                    Container(
                      padding: widget.padding,
                      decoration: BoxDecoration(
                        borderRadius: br,
                        gradient: LinearGradient(
                          begin: Alignment.topCenter,
                          end: Alignment.bottomCenter,
                          stops: const [0.0, 0.55, 1.0],
                          colors: lightweight
                              ? [
                                  lit.withValues(alpha: dark ? 0.68 : 0.62),
                                  baseCol.withValues(alpha: dark ? 0.64 : 0.58),
                                  deep.withValues(alpha: dark ? 0.68 : 0.62),
                                ]
                              : [lit, baseCol, deep],
                        ),
                      ),
                      child: cachedChild,
                    ),
                    dark,
                  ),
                ),
              );
          if (allowTintedRefract) {
            final tintedSettings = AurexGlassEngine.chromeSettings(
              context,
              tint: baseCol,
              clear: true,
              blur: 7.5,
              thickness: 18.0,
            ).copyWith(
              glassColor: baseCol.withValues(alpha: dark ? 0.56 : 0.52),
            );
            surface = lgw.AdaptiveGlass(
              useOwnLayer: true,
              quality: AurexGlassEngine.qualityFor(context, premium: false),
              shape: AurexGlassEngine.shapeFor(widget.radius),
              settings: tintedSettings,
              isInteractive: _isInteractive,
              child: Container(
                padding: widget.padding,
                child: widget.child,
              ),
            );
          } else {
            surface = buildTintedFallback(widget.child);
          }
          break;
        case GlassVariant.tile:
          final t = widget.tint;
          final isNeutral = t == null || t == Colors.white;
          final tileBase = isNeutral ? p.groupedFill(scope.glassStrength * 0.72) : t.withAlpha(dark ? 62 : 42);
          surface = ClipRRect(
            borderRadius: br,
            child: _wrapEdge(Container(padding: widget.padding, decoration: BoxDecoration(borderRadius: br, color: tileBase), child: widget.child), dark, subtle: true),
          );
          break;
        case GlassVariant.grouped:
          final glow = scope.glassStrength.clamp(0.0, 1.0);
          final List<Color> fillColors = dark
              ? [
                  const Color(0xFF28324C).withValues(alpha: (0.58 - 0.22 * glow).clamp(0.32, 0.68)),
                  const Color(0xFF1B2236).withValues(alpha: (0.62 - 0.22 * glow).clamp(0.36, 0.72)),
                  const Color(0xFF131828).withValues(alpha: (0.68 - 0.20 * glow).clamp(0.42, 0.76)),
                ]
              : [
                  Colors.white.withValues(alpha: (0.78 - 0.22 * glow).clamp(0.50, 0.82)),
                  const Color(0xFFF3F6FE).withValues(alpha: (0.70 - 0.24 * glow).clamp(0.42, 0.76)),
                ];
          final List<double> fillStops = dark ? const [0.0, 0.48, 1.0] : const [0.0, 1.0];
          surface = Container(
            decoration: BoxDecoration(
              borderRadius: br,
              boxShadow: [
                BoxShadow(
                  color: (dark ? Colors.black : const Color(0xFF1E2952)).withValues(alpha: dark ? 0.20 : 0.06),
                  blurRadius: 8,
                  offset: const Offset(0, 3),
                ),
              ],
            ),
            child: ClipRRect(
              borderRadius: br,
              child: _wrapEdge(
                Container(
                  padding: widget.padding,
                  decoration: BoxDecoration(
                    borderRadius: br,
                    color: widget.tint,
                    gradient: widget.tint == null
                        ? LinearGradient(
                            begin: Alignment.topCenter,
                            end: Alignment.bottomCenter,
                            stops: fillStops,
                            colors: fillColors,
                          )
                        : null,
                  ),
                  child: widget.child,
                ),
                dark,
                subtle: true,
              ),
            ),
          );
          break;
        case GlassVariant.bar:
        case GlassVariant.liquid:
          final bodyFill = widget.tint;
          final isWindow = effectiveVariant == GlassVariant.liquid;
          // Prevent double-nested optical refraction inside any live-refracting glass platter.
          final Widget scopedChild = allowBlur
              ? lgw.InheritedGlassSurfaceStyle(
                  surfaceStyle: lgw.GlassSurfaceStyle.solid,
                  child: AurexGlassScope(
                    glassStrength: scope.glassStrength,
                    compactUi: scope.compactUi,
                    accent: scope.accent,
                    suppressBackdropBlur: true,
                    child: widget.child,
                  ),
                )
              : widget.child;

          Widget buildFallback(Widget? cachedChild, {bool lightweight = false}) {
            // Match AdaptiveGlass translucent luminance during route transitions so
            // live glass platters never blink dark on push/pop/swipe.
            final gradColors = lightweight
                ? (dark
                    ? (isWindow
                        ? [
                            const Color(0xFF20283E).withValues(alpha: 0.48),
                            const Color(0xFF141928).withValues(alpha: 0.56),
                          ]
                        : [
                            const Color(0xFF1E263B).withValues(alpha: 0.36),
                            const Color(0xFF141926).withValues(alpha: 0.44),
                          ])
                    : (isWindow
                        ? [
                            Colors.white.withValues(alpha: 0.64),
                            const Color(0xFFEEF3FF).withValues(alpha: 0.56),
                          ]
                        : [
                            Colors.white.withValues(alpha: 0.52),
                            const Color(0xFFEEF3FF).withValues(alpha: 0.44),
                          ]))
                : (dark
                    ? [
                        const Color(0xFF283148).withValues(alpha: (0.86 - 0.30 * scope.glassStrength.clamp(0.0, 1.0)).clamp(0.54, 0.88)),
                        const Color(0xFF141928).withValues(alpha: (0.91 - 0.28 * scope.glassStrength.clamp(0.0, 1.0)).clamp(0.62, 0.92)),
                      ]
                    : [
                        Colors.white.withValues(alpha: (0.92 - 0.24 * scope.glassStrength.clamp(0.0, 1.0)).clamp(0.66, 0.94)),
                        const Color(0xFFEEF3FF).withValues(alpha: (0.88 - 0.26 * scope.glassStrength.clamp(0.0, 1.0)).clamp(0.60, 0.90)),
                      ]);
            return Container(
              decoration: BoxDecoration(
                borderRadius: br,
                boxShadow: lightweight
                    ? null
                    : [
                        BoxShadow(
                          color: (dark ? Colors.black : const Color(0xFF1E2952)).withValues(alpha: dark ? 0.36 : 0.13),
                          blurRadius: 24,
                          offset: const Offset(0, 8),
                        ),
                      ],
              ),
              child: ClipRRect(
                borderRadius: br,
                child: _wrapEdge(
                  Container(
                    padding: widget.padding,
                    decoration: BoxDecoration(
                      borderRadius: br,
                      color: bodyFill,
                      gradient: bodyFill == null ? LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: gradColors) : null,
                    ),
                    child: cachedChild,
                  ),
                  dark,
                  subtle: effectiveVariant == GlassVariant.bar,
                ),
              ),
            );
          }

          if (!allowBlur) {
            surface = buildFallback(scopedChild);
          } else {
            final lgwSettings = isWindow
                ? AurexGlassEngine.windowSettings(
                    context,
                    tint: bodyFill,
                    blur: widget.blur,
                  )
                : AurexGlassEngine.chromeSettings(
                    context,
                    tint: bodyFill,
                    blur: widget.blur,
                  );
            surface = lgw.AdaptiveGlass(
              useOwnLayer: true,
              quality: AurexGlassEngine.qualityFor(context, premium: false),
              shape: AurexGlassEngine.shapeFor(widget.radius),
              settings: lgwSettings,
              isInteractive: _isInteractive,
              platformViewBackdrop: AurexRouteTransitionGuard.homeHasActiveWebView && !isWindow,
              child: Container(
                padding: widget.padding,
                decoration: widget.borderAccent != null
                    ? BoxDecoration(
                        borderRadius: br,
                        border: Border.all(
                          color: widget.borderAccent!.withValues(alpha: dark ? 0.55 : 0.45),
                          width: 1.0,
                        ),
                      )
                    : null,
                child: scopedChild,
              ),
            );
          }
          break;
      }
    }

    if (_isInteractive) {
      final reduceMotion = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
      final targetScale = effectiveVariant == GlassVariant.tinted ? 1.032 : AurexMotion.pressScale;
      final pressAmt = _pressAmt;
      final Widget scaled = (!reduceMotion && pressAmt != null)
          ? ValueListenableBuilder<double>(
              valueListenable: pressAmt,
              child: surface,
              builder: (_, v, child) => Transform.scale(scale: 1.0 + (targetScale - 1.0) * v, child: child),
            )
          : surface;
      return Listener(
        onPointerDown: _onDown,
        onPointerMove: _onMove,
        onPointerUp: _onUp,
        onPointerCancel: _onCancel,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap != null
              ? () {
                  if (_holdFired) {
                    _holdFired = false;
                    return;
                  }
                  _cancelHold();
                  _onEnd();
                  AurexHaptics.tap();
                  widget.onTap!();
                }
              : null,
          child: scaled,
        ),
      );
    }
    return surface;
  }
}

class LiquidGlassBar extends StatelessWidget {
  final Widget child;
  final double height;
  final EdgeInsetsGeometry padding;
  final Color? borderAccent;
  final bool useBlur;

  const LiquidGlassBar({
    super.key,
    required this.child,
    this.height = 50,
    this.padding = const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
    this.borderAccent,
    this.useBlur = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final highContrast = MediaQuery.highContrastOf(context);
    final br = BorderRadius.circular(height * 0.5);
    final bool allowBlur = !highContrast &&
        useBlur &&
        scope.blurSigma > 0.5 &&
        !AurexPerfTier.instance.low &&
        !AurexPerfTier.instance.reducedMotion;

    final Widget scopedChild = allowBlur
        ? lgw.InheritedGlassSurfaceStyle(
            surfaceStyle: lgw.GlassSurfaceStyle.solid,
            child: AurexGlassScope(
              glassStrength: scope.glassStrength,
              compactUi: scope.compactUi,
              accent: scope.accent,
              suppressBackdropBlur: true,
              child: child,
            ),
          )
        : child;

    Widget buildFallback(Widget? cachedChild, {bool lightweight = false}) => Container(
      height: height,
      decoration: BoxDecoration(
        borderRadius: br,
        boxShadow: lightweight
            ? null
            : [
                BoxShadow(
                  color: (borderAccent ?? Colors.black).withValues(alpha: borderAccent != null ? (p.dark ? 0.24 : 0.16) : (p.dark ? 0.36 : 0.14)),
                  blurRadius: 22,
                  offset: const Offset(0, 8),
                ),
              ],
      ),
      child: ClipRRect(
        borderRadius: br,
        child: CustomPaint(
          foregroundPainter: _LiquidBarStreaksPainter(dark: p.dark, borderAccent: borderAccent),
          child: Container(
            padding: padding,
            decoration: BoxDecoration(
              borderRadius: br,
              color: highContrast ? (p.dark ? const Color(0xFF161B2B) : Colors.white) : null,
              gradient: highContrast
                  ? null
                  : LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: lightweight
                          ? (p.dark
                              ? [
                                  const Color(0xFF222B44).withValues(alpha: 0.34),
                                  const Color(0xFF141926).withValues(alpha: 0.42),
                                ]
                              : [
                                  Colors.white.withValues(alpha: 0.50),
                                  const Color(0xFFEEF3FF).withValues(alpha: 0.42),
                                ])
                          : (p.dark
                              ? [
                                  const Color(0xFF2B3554).withValues(alpha: 0.84),
                                  const Color(0xFF121728).withValues(alpha: 0.90),
                                ]
                              : [
                                  Colors.white.withValues(alpha: 0.92),
                                  const Color(0xFFEEF3FF).withValues(alpha: 0.86),
                                ]),
                    ),
            ),
            child: cachedChild,
          ),
        ),
      ),
    );

    if (!allowBlur) return buildFallback(scopedChild);

    final settings = AurexGlassEngine.chromeSettings(
      context,
      tint: borderAccent,
    );

    return SizedBox(
      height: height,
      child: lgw.AdaptiveGlass(
        useOwnLayer: true,
        quality: AurexGlassEngine.qualityFor(context, premium: false),
        shape: lgw.LiquidRoundedSuperellipse(borderRadius: height * 0.5),
        settings: settings,
        child: Container(
          padding: padding,
          decoration: borderAccent != null
              ? BoxDecoration(
                  borderRadius: br,
                  border: Border.all(
                    color: borderAccent!.withValues(alpha: p.dark ? 0.55 : 0.45),
                    width: 1.0,
                  ),
                )
              : null,
          child: scopedChild,
        ),
      ),
    );
  }
}

class _LiquidBarStreaksPainter extends CustomPainter {
  final bool dark;
  final Color? borderAccent;
  const _LiquidBarStreaksPainter({required this.dark, this.borderAccent});

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 4 || size.height <= 4) return;
    final rect = Offset.zero & size;
    final double r = size.shortestSide * 0.5;
    final double strokeW = borderAccent != null ? 1.1 : 0.95;
    final rrect = RRect.fromRectAndRadius(rect.deflate(strokeW * 0.5), Radius.circular(r - strokeW * 0.5));
    final Color rimColor = borderAccent ?? (dark ? Colors.white : const Color(0xFF1E2952));
    final double topA = borderAccent != null ? (dark ? 0.68 : 0.58) : (dark ? 0.36 : 0.24);
    final double midA = borderAccent != null ? (dark ? 0.34 : 0.30) : (dark ? 0.12 : 0.09);
    final double botA = borderAccent != null ? (dark ? 0.46 : 0.40) : (dark ? 0.20 : 0.14);
    canvas.drawRRect(
      rrect,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = strokeW
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [rimColor.withValues(alpha: topA), rimColor.withValues(alpha: midA), rimColor.withValues(alpha: botA)],
          stops: const [0.0, 0.50, 1.0],
        ).createShader(rect),
    );

    final insetX = math.min(size.width * 0.14, r * 0.72);
    final streakW = (size.width - insetX * 2).clamp(0.0, size.width);
    if (streakW > 12.0) {
      final topRect = Rect.fromLTWH(insetX, 1.0, streakW, 1.15);
      canvas.drawRect(
        topRect,
        Paint()
          ..shader = LinearGradient(
            colors: [
              Colors.transparent,
              Colors.white.withValues(alpha: dark ? 0.46 : 0.94),
              Colors.transparent,
            ],
          ).createShader(topRect),
      );
      final botRect = Rect.fromLTWH(insetX * 1.25, size.height - 2.1, (size.width - insetX * 2.5).clamp(0.0, size.width), 1.1);
      canvas.drawRect(
        botRect,
        Paint()
          ..shader = LinearGradient(
            colors: [
              Colors.transparent,
              const Color(0xFF8BE2FF).withValues(alpha: dark ? 0.24 : 0.48),
              Colors.transparent,
            ],
          ).createShader(botRect),
      );
    }
  }

  @override
  bool shouldRepaint(covariant _LiquidBarStreaksPainter old) => old.dark != dark || old.borderAccent != borderAccent;
}

class GlowPress extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final double radius;
  final bool enabled;
  final bool haptic;
  final bool swell;
  final bool scaleOnPress;

  const GlowPress({
    super.key,
    required this.child,
    this.onTap,
    this.onLongPress,
    this.radius = kTileRadius,
    this.enabled = true,
    this.haptic = true,
    this.swell = false,
    this.scaleOnPress = true,
  });

  @override
  State<GlowPress> createState() => _GlowPressState();
}

class _GlowPressState extends State<GlowPress> with SingleTickerProviderStateMixin {
  final ValueNotifier<double> _press = ValueNotifier<double>(0.0);
  final ValueNotifier<bool> _pressed = ValueNotifier<bool>(false);
  AnimationController? _ctrl;
  Timer? _holdTimer;
  Offset? _downGlobalPos;
  int? _activePointer;
  bool _holdFired = false;
  bool _reduceMotion = false;

  bool get _active => widget.enabled && (widget.onTap != null || widget.onLongPress != null);

  AnimationController _ensureCtrl() {
    final existing = _ctrl;
    if (existing != null) return existing;
    final c = AnimationController.unbounded(vsync: this, value: 0.0);
    c.addListener(() { _press.value = c.value; });
    _ctrl = c;
    return c;
  }

  void _cancelHold() {
    _holdTimer?.cancel();
    _holdTimer = null;
    _downGlobalPos = null;
    _activePointer = null;
  }

  void _resetVisualImmediate() {
    _cancelHold();
    if (_pressed.value) _pressed.value = false;
    final c = _ctrl;
    if (c != null) {
      c.stop();
      c.value = 0.0;
    }
    if (_press.value != 0.0) _press.value = 0.0;
  }

  void _releaseVisual() {
    if (_pressed.value) _pressed.value = false;
    final c = _ctrl;
    if (c == null) {
      if (_press.value != 0.0) _press.value = 0.0;
      return;
    }
    if (mounted && TickerMode.valuesOf(context).enabled && c.value.abs() > 0.001) {
      c.animateTo(0.0, duration: AurexMotion.pressUp, curve: AurexMotion.routeCurve);
    } else {
      c.stop();
      c.value = 0.0;
      if (_press.value != 0.0) _press.value = 0.0;
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!TickerMode.valuesOf(context).enabled) {
      _resetVisualImmediate();
    }
  }

  @override
  void deactivate() {
    _resetVisualImmediate();
    super.deactivate();
  }

  @override
  void didUpdateWidget(covariant GlowPress oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!_active || widget.onLongPress == null) {
      _cancelHold();
      if (!_active) _releaseVisual();
    }
  }

  @override
  void dispose() {
    _cancelHold();
    _press.dispose();
    _pressed.dispose();
    _ctrl?.dispose();
    super.dispose();
  }

  void _onPointerDown(PointerDownEvent ev) {
    if (!_active) return;
    _holdFired = false;
    _activePointer = ev.pointer;
    _downGlobalPos = ev.position;
    _pressed.value = true;
    if (!_reduceMotion) {
      final c = _ensureCtrl();
      c.animateTo(1.0, duration: AurexMotion.pressDown, curve: AurexMotion.routeCurve);
    }
    _holdTimer?.cancel();
    if (widget.onLongPress != null) {
      _holdTimer = Timer(kAurexHoldDuration, () {
        if (!mounted || !widget.enabled || widget.onLongPress == null) return;
        _holdFired = true;
        _holdTimer = null;
        _releaseVisual();
        if (widget.haptic) AurexHaptics.hold();
        widget.onLongPress!();
      });
    }
  }

  void _onPointerMove(PointerMoveEvent ev) {
    if (ev.pointer != _activePointer) return;
    if (_downGlobalPos != null && (ev.position - _downGlobalPos!).distance > kAurexHoldSlop) {
      _cancelHold();
      _releaseVisual();
    }
  }

  void _onPointerUp(PointerUpEvent ev) {
    if (ev.pointer != _activePointer) return;
    _cancelHold();
    _releaseVisual();
  }

  void _onPointerCancel(PointerCancelEvent ev) {
    if (ev.pointer != _activePointer) return;
    _cancelHold();
    _holdFired = false;
    _releaseVisual();
  }

  @override
  Widget build(BuildContext context) {
    final active = _active;
    final dark = Theme.of(context).brightness == Brightness.dark;
    final reduceMotion = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    _reduceMotion = reduceMotion;
    final targetScale = widget.swell ? 1.032 : AurexMotion.pressScale;

    Widget body = widget.child;
    if (active && !widget.swell) {
      final BorderRadius? br = widget.radius > 0 ? BorderRadius.circular(widget.radius) : null;
      if (reduceMotion) {
        final glowColor = dark
            ? Colors.white.withValues(alpha: 0.095)
            : const Color(0xFF0F172A).withValues(alpha: 0.065);
        body = ValueListenableBuilder<bool>(
          valueListenable: _pressed,
          child: body,
          builder: (_, pressed, child) {
            if (!pressed) return child!;
            return DecoratedBox(
              position: DecorationPosition.foreground,
              decoration: BoxDecoration(borderRadius: br, color: glowColor),
              child: child,
            );
          },
        );
      } else {
        body = ValueListenableBuilder<double>(
          valueListenable: _press,
          child: body,
          builder: (_, t, child) {
            final a = t.clamp(0.0, 1.0);
            if (a <= 0.004) return child!;
            return DecoratedBox(
              position: DecorationPosition.foreground,
              decoration: BoxDecoration(
                borderRadius: br,
                color: dark
                    ? Colors.white.withValues(alpha: 0.095 * a)
                    : const Color(0xFF0F172A).withValues(alpha: 0.065 * a),
              ),
              child: child,
            );
          },
        );
      }
    }
    if (!reduceMotion && widget.scaleOnPress) {
      body = ValueListenableBuilder<double>(
        valueListenable: _press,
        child: body,
        builder: (_, t, child) => Transform.scale(scale: 1.0 + (targetScale - 1.0) * t, child: child),
      );
    }
    if (!widget.enabled) {
      body = Opacity(opacity: 0.42, child: body);
    }

    if (!active) return body;
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerDown: _onPointerDown,
      onPointerMove: _onPointerMove,
      onPointerUp: _onPointerUp,
      onPointerCancel: _onPointerCancel,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onLongPress: widget.onLongPress != null ? () {} : null,
        onTap: widget.onTap != null
            ? () {
                if (_holdFired) {
                  _holdFired = false;
                  return;
                }
                _cancelHold();
                _releaseVisual();
                if (widget.haptic) AurexHaptics.tap();
                widget.onTap!();
              }
            : null,
        child: body,
      ),
    );
  }
}


// ── Aurex Vault Signature Frosted Header Bar & Sheet Scroll Overlay ─────────

/// Universal Aurex Vault-matched full-width edge-to-edge frosted glass header bar.
/// Extends cleanly all the way to the top edge (under the status bar) with hardware
/// `ProgressiveBlur`, balanced translucent vertical gradient, and a crisp 0.7dp bottom hairline.
class AurexGlassHeaderBar extends StatelessWidget {
  final Widget child;
  final EdgeInsetsGeometry padding;
  final bool includeTopSafeArea;
  final double topRadius;
  final bool showBottomBorder;

  const AurexGlassHeaderBar({
    super.key,
    required this.child,
    this.padding = const EdgeInsets.fromLTRB(16, 10, 16, 12),
    this.includeTopSafeArea = true,
    this.topRadius = 0.0,
    this.showBottomBorder = true,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final dark = p.dark;
    final highContrast = MediaQuery.highContrastOf(context);
    final glow = scope.glassStrength.clamp(0.0, 1.0);
    final bool allowBlur = !highContrast &&
        !AurexPerfTier.instance.low &&
        !AurexPerfTier.instance.reducedMotion;
    final double sigma = allowBlur
        ? (scope.blurSigma > 0.5
            ? scope.blurSigma
            : (AurexPerfTier.instance.tier >= AurexPerfTier.tierHigh ? 16.0 : 12.0))
        : 0.0;
    final bool useBlur = allowBlur && sigma > 0.5;
    final Color rimCol = dark
        ? Colors.white.withValues(alpha: 0.14)
        : const Color(0xFF0F172A).withValues(alpha: 0.09);

    // Suppress nested BackdropFilters inside header buttons so the header renders
    // as one clean, zero-flash Apple glass pass with zero double-blur.
    final Widget scopedChild = useBlur
        ? lgw.InheritedGlassSurfaceStyle(
            surfaceStyle: lgw.GlassSurfaceStyle.solid,
            child: AurexGlassScope(
              glassStrength: scope.glassStrength,
              compactUi: scope.compactUi,
              accent: scope.accent,
              suppressBackdropBlur: true,
              child: child,
            ),
          )
        : child;

    final Color frostTop = dark
        ? const Color(0xFF1A2033).withValues(
            alpha: useBlur ? (0.38 + (1.0 - glow) * 0.48).clamp(0.36, 0.94) : 0.84,
          )
        : Colors.white.withValues(
            alpha: useBlur ? (0.50 + (1.0 - glow) * 0.38).clamp(0.48, 0.96) : 0.90,
          );
    final Color frostBot = dark
        ? const Color(0xFF141929).withValues(
            alpha: useBlur ? (0.24 + (1.0 - glow) * 0.58).clamp(0.22, 0.90) : 0.76,
          )
        : const Color(0xFFF3F6FD).withValues(
            alpha: useBlur ? (0.34 + (1.0 - glow) * 0.48).clamp(0.32, 0.92) : 0.84,
          );

    final Widget inner = DecoratedBox(
      decoration: BoxDecoration(
        color: highContrast ? (dark ? const Color(0xFF141826) : Colors.white) : null,
        gradient: highContrast
            ? null
            : LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [frostTop, frostBot],
              ),
        border: Border(
          bottom: BorderSide(
            color: showBottomBorder ? rimCol : Colors.transparent,
            width: 0.7,
          ),
        ),
      ),
      child: includeTopSafeArea
          ? SafeArea(
              bottom: false,
              child: Padding(padding: padding, child: scopedChild),
            )
          : Padding(padding: padding, child: scopedChild),
    );

    final Widget filtered = useBlur
        ? Stack(
            fit: StackFit.passthrough,
            children: [
              Positioned.fill(
                child: IgnorePointer(
                  child: lgw.ProgressiveBlur(
                    maxSigma: sigma.clamp(10.0, 16.0),
                    direction: lgw.ProgressiveBlurDirection.topToBottom,
                    falloff: 1.2,
                  ),
                ),
              ),
              inner,
            ],
          )
        : inner;

    if (topRadius > 0.0) {
      return ClipRRect(
        borderRadius: BorderRadius.vertical(top: Radius.circular(topRadius)),
        clipBehavior: Clip.antiAlias,
        child: filtered,
      );
    }
    return ClipRect(child: filtered);
  }
}

/// Modal-sheet scroll-under overlay matching Aurex Vault's `AurexGlassSheetHeader` 1:1:
/// floats an `AurexGlassHeaderBar` with matching top radius above the scrollable sheet body.
class AurexSheetScrollOverlay extends StatelessWidget {
  final Widget header;
  final Widget scrollableBody;
  final double topRadius;
  final EdgeInsetsGeometry headerPadding;

  const AurexSheetScrollOverlay({
    super.key,
    required this.header,
    required this.scrollableBody,
    this.topRadius = kSheetRadius,
    this.headerPadding = const EdgeInsets.fromLTRB(16, 10, 16, 10),
  });

  @override
  Widget build(BuildContext context) {
    return ClipRRect(
      borderRadius: BorderRadius.vertical(top: Radius.circular(topRadius)),
      child: Stack(
        children: [
          scrollableBody,
          Positioned(
            top: 0,
            left: 0,
            right: 0,
            child: AurexGlassHeaderBar(
              includeTopSafeArea: false,
              topRadius: topRadius,
              padding: headerPadding,
              child: header,
            ),
          ),
        ],
      ),
    );
  }
}

/// Isolates `MediaQuery.viewInsetsOf(context).bottom` inside a leaf widget so opening/closing
/// the soft keyboard never rebuilds heavy glass parent trees — zero IME frame drops or jumps.
class AurexKeyboardAvoid extends StatelessWidget {
  final Widget child;
  final double extraBottom;
  final double factor;

  const AurexKeyboardAvoid({
    super.key,
    required this.child,
    this.extraBottom = 0.0,
    this.factor = 1.0,
  });

  @override
  Widget build(BuildContext context) {
    final kb = MediaQuery.viewInsetsOf(context).bottom;
    return Padding(
      padding: EdgeInsets.only(bottom: kb * factor + extraBottom),
      child: child,
    );
  }
}

/// Conditionally subscribes to `MediaQuery.viewInsetsOf(context).bottom` ONLY when [active]
/// is true. When [active] is false (e.g. a modal/dialog or another route is on top), the inner
/// subscriber is unmounted so background routes incur zero rebuilds on 120Hz IME frames.
class AurexKeyboardInsetBuilder extends StatelessWidget {
  final bool active;
  final Widget? child;
  final Widget Function(BuildContext context, double kbBottom, Widget? child) builder;

  const AurexKeyboardInsetBuilder({
    super.key,
    required this.active,
    required this.builder,
    this.child,
  });

  @override
  Widget build(BuildContext context) {
    if (!active) return builder(context, 0.0, child);
    return _ActiveKeyboardInsetReader(builder: builder, child: child);
  }
}

class _ActiveKeyboardInsetReader extends StatelessWidget {
  final Widget? child;
  final Widget Function(BuildContext context, double kbBottom, Widget? child) builder;

  const _ActiveKeyboardInsetReader({required this.builder, this.child});

  @override
  Widget build(BuildContext context) {
    return builder(context, MediaQuery.viewInsetsOf(context).bottom, child);
  }
}

/// Pass-through wrapper kept for API compatibility across horizontal chip/card strips.
/// `ShaderMask(BlendMode.dstIn)` edge fades caused thumbnails/cards to dissolve into the
/// Daybreak background glow at scroll boundaries and added an offscreen `saveLayer` pass.
class AurexHorizontalFade extends StatelessWidget {
  final Widget child;
  final double fadeStop;

  const AurexHorizontalFade({
    super.key,
    required this.child,
    this.fadeStop = 0.04,
  });

  @override
  Widget build(BuildContext context) => child;
}

