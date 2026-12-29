import 'dart:async';
import 'dart:ui';
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import 'core/aurex_prefs.dart';
import 'core/browser_controller.dart';
import 'core/browser_models.dart';
import 'core/engines/app_log.dart';
import 'core/engines/aurex_http.dart';
import 'core/engines/dns_engine.dart';
import 'core/extractors/image_extractor.dart';
import 'core/engines/perf_tools.dart';
import 'core/native_bridge.dart';
import 'theme/aurex_components.dart';
import 'theme/aurex_theme.dart';
import 'ui/audio_player_screen.dart';
import 'ui/aurex_toolbar.dart';
import 'ui/browser_screen.dart';
import 'ui/inline_mini_player.dart';
import 'ui/media_hub_screen.dart';

/// App-wide 120 FPS scroll behavior: natural Apple-grade bouncing physics
/// with Android's StretchingOverscrollIndicator disabled (prevents GPU layer stretch
/// and BackdropFilter invalidation during overscroll).
class AurexScrollBehavior extends MaterialScrollBehavior {
  const AurexScrollBehavior();

  @override
  ScrollPhysics getScrollPhysics(BuildContext context) =>
      const AurexBouncingScrollPhysics(decelerationRate: ScrollDecelerationRate.normal);

  @override
  Widget buildOverscrollIndicator(BuildContext context, Widget child, ScrollableDetails details) => child;
}

Future<void> main() async {
  StartupTimer.markAppStart();
  WidgetsFlutterBinding.ensureInitialized();
  // Keep Flutter pointer resampling OFF so AndroidViewSurface (Chromium WebView)
  // receives raw 120Hz MotionEvents without double-resampling beat/jitter.
  GestureBinding.instance.resamplingEnabled = false;
  await lgw.LiquidGlassWidgets.initialize();
  unawaited(AurexLiquidDockBar.prewarm());

  PaintingBinding.instance.imageCache.maximumSizeBytes = 64 * 1024 * 1024;
  PaintingBinding.instance.imageCache.maximumSize = 240;

  unawaited(AppLog.init());
  AppLog.startFrameMonitor();

  FlutterError.onError = (FlutterErrorDetails details) {
    FlutterError.presentError(details);
    AppLog.recordFlutterError(details);
  };
  PlatformDispatcher.instance.onError = (Object error, StackTrace stack) {
    AppLog.recordFatalCrash('DartUncaught', '$error\n$stack');
    return true;
  };

  SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  unawaited(NativeBridge.setImmersiveSystemBars(false));
  SystemChrome.setSystemUIOverlayStyle(const SystemUiOverlayStyle(
    statusBarColor: Colors.transparent,
    systemNavigationBarColor: Colors.transparent,
    systemNavigationBarDividerColor: Colors.transparent,
    systemNavigationBarContrastEnforced: false,
  ));

  // Overlap native launch intent IPC with SharedPreferences disk load;
  // GPU fragment shaders prewarm automatically once AurexPerfTier confirms High tier + API 33+.
  final bootParallel = await Future.wait<Object?>([
    AurexPrefs.init(),
    NativeBridge.consumeInitialUrl(),
    NativeBridge.consumeInitialMediaHub(),
    NativeBridge.isStandalonePlayer(),
    NativeBridge.consumeInitialShareDownloadUrl(),
    NativeBridge.consumeInitialWebAppPlay(),
  ]);
  final isStandalonePlayer = bootParallel[3] == true;
  final initialWebAppPlay = bootParallel[5] as Map<String, dynamic>?;
  final controller = BrowserController();
  await controller.init(
    initialUrl: isStandalonePlayer ? null : (bootParallel[1] as String?),
    initialShareDownloadUrl: isStandalonePlayer ? null : (bootParallel[4] as String?),
    initialMediaHub: !isStandalonePlayer && bootParallel[2] == true,
  );
  if (isStandalonePlayer && initialWebAppPlay != null) {
    unawaited(controller.handleWebAppPlayRequest(initialWebAppPlay));
  }
  if (controller.cloudAccount.photoUrl.isNotEmpty) {
    unawaited(GoogleAvatarCache.prefetch(controller.cloudAccount.photoUrl));
  }
  WidgetsBinding.instance.addPostFrameCallback((_) {
    StartupTimer.markFirstFrame();
  });
  runApp(AurexBrowserApp(controller: controller, standalonePlayer: isStandalonePlayer));
}

class AurexBrowserApp extends StatefulWidget {
  final BrowserController controller;
  final bool standalonePlayer;
  const AurexBrowserApp({super.key, required this.controller, this.standalonePlayer = false});

  @override
  State<AurexBrowserApp> createState() => _AurexBrowserAppState();
}

class _AurexBrowserAppState extends State<AurexBrowserApp> with WidgetsBindingObserver {
  final GlobalKey<NavigatorState> _navKey = GlobalKey<NavigatorState>();
  late final _AurexMediaRouteObserver _routeObserver = _AurexMediaRouteObserver(widget.controller);
  int _cachedAccent = -1;
  bool _cachedOled = false;
  bool _shadersPrewarmed = false;
  ThemeData? _cachedLight;
  ThemeData? _cachedDark;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    AurexPerfTier.instance.addListener(_syncImageCacheTier);
    _syncImageCacheTier();
  }

  void _syncImageCacheTier() {
    final cache = PaintingBinding.instance.imageCache;
    switch (AurexPerfTier.instance.tier) {
      case AurexPerfTier.tierLow:
        cache.maximumSizeBytes = 32 * 1024 * 1024;
        cache.maximumSize = 120;
        break;
      case AurexPerfTier.tierBalanced:
        cache.maximumSizeBytes = 64 * 1024 * 1024;
        cache.maximumSize = 240;
        break;
      default:
        cache.maximumSizeBytes = 96 * 1024 * 1024;
        cache.maximumSize = 320;
        break;
    }
    if (!_shadersPrewarmed && AurexPerfTier.instance.useShaders) {
      _shadersPrewarmed = true;
      unawaited(DaybreakBackdrop.prewarm());
    }
  }

  @override
  void dispose() {
    AurexPerfTier.instance.removeListener(_syncImageCacheTier);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    AppLog.crumb('Lifecycle', state.name);
    if (state == AppLifecycleState.resumed) {
      unawaited(AurexPerfTier.instance.refreshFromSystem());
    }
  }

  @override
  void didChangeLocales(List<Locale>? locales) {
    unawaited(widget.controller.lang.onSystemLocaleChanged().then((_) {
      widget.controller.notifyThemeChanged();
    }));
  }

  @override
  void didHaveMemoryPressure() {
    AppLog.recordMemoryPressure();
    PaintingBinding.instance.imageCache.clear();
    trimGlassCaches();
    AurexHttp.trim();
    DnsEngine.instance.trimCache();
    AurexImageCache.instance.trim(aggressive: true);
    unawaited(NativeBridge.releasePrewarmedPlayer());
  }

  void _ensureThemes(Color accent, bool pureOled) {
    final av = accent.toARGB32();
    if (_cachedLight != null && _cachedDark != null && _cachedAccent == av && _cachedOled == pureOled) return;
    _cachedAccent = av;
    _cachedOled = pureOled;
    const pageTransitions = PageTransitionsTheme(
      builders: <TargetPlatform, PageTransitionsBuilder>{
        TargetPlatform.android: AurexPageTransitionsBuilder(),
        TargetPlatform.iOS: AurexPageTransitionsBuilder(),
        TargetPlatform.macOS: AurexPageTransitionsBuilder(),
        TargetPlatform.linux: AurexPageTransitionsBuilder(),
        TargetPlatform.windows: AurexPageTransitionsBuilder(),
      },
    );
    _cachedLight = ThemeData(
      useMaterial3: true,
      brightness: Brightness.light,
      colorSchemeSeed: accent,
      scaffoldBackgroundColor: DaybreakWall.lightBase,
      pageTransitionsTheme: pageTransitions,
      splashColor: Colors.transparent,
      highlightColor: Colors.transparent,
      hoverColor: Colors.transparent,
      focusColor: Colors.transparent,
      splashFactory: NoSplash.splashFactory,
    );
    _cachedDark = ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      colorSchemeSeed: accent,
      scaffoldBackgroundColor: pureOled ? Colors.black : DaybreakWall.darkBase,
      pageTransitionsTheme: pageTransitions,
      splashColor: Colors.transparent,
      highlightColor: Colors.transparent,
      hoverColor: Colors.transparent,
      focusColor: Colors.transparent,
      splashFactory: NoSplash.splashFactory,
    );
  }

  @override
  Widget build(BuildContext context) {
    final c = widget.controller;
    return ListenableBuilder(
      listenable: Listenable.merge([c.themeRevision, AurexPerfTier.instance]),
      builder: (context, _) {
        _ensureThemes(c.accentColor, c.pureOled);
        return AurexGlassScope(
          glassStrength: c.glassStrength,
          compactUi: c.compactUi,
          accent: c.accentColor,
          child: MaterialApp(
            navigatorKey: _navKey,
            navigatorObservers: [_routeObserver],
            title: widget.standalonePlayer ? 'Aurex Player' : (kDebugMode ? 'Aurex Debug' : 'Aurex Browser'),
            debugShowCheckedModeBanner: false,
            scrollBehavior: const AurexScrollBehavior(),
            themeMode: c.effectiveThemeMode,
            theme: _cachedLight,
            darkTheme: _cachedDark,
            builder: (ctx, child) {
              final isDark = Theme.of(ctx).brightness == Brightness.dark;
              final overlayStyle = SystemUiOverlayStyle(
                statusBarColor: Colors.transparent,
                statusBarIconBrightness: isDark ? Brightness.light : Brightness.dark,
                statusBarBrightness: isDark ? Brightness.dark : Brightness.light,
                systemNavigationBarColor: Colors.transparent,
                systemNavigationBarDividerColor: Colors.transparent,
                systemNavigationBarIconBrightness: isDark ? Brightness.light : Brightness.dark,
                systemNavigationBarContrastEnforced: false,
              );
              return lgw.LiquidGlassWidgets.wrap(
                adaptiveQuality: false,
                respectSystemAccessibility: true,
                brightnessResolver: Theme.maybeBrightnessOf,
                theme: const lgw.GlassThemeData.ios27(),
                child: AnnotatedRegion<SystemUiOverlayStyle>(
                  value: overlayStyle,
                  child: NotificationListener<ScrollNotification>(
                    onNotification: (n) {
                      if (n is ScrollStartNotification) {
                        DaybreakBackdrop.setScrolling(true);
                      } else if (n is ScrollEndNotification) {
                        DaybreakBackdrop.setScrolling(false);
                      }
                      return false;
                    },
                    child: Directionality(
                      textDirection: c.lang.isRtl ? TextDirection.rtl : TextDirection.ltr,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          child ?? const SizedBox.shrink(),
                          if (!widget.standalonePlayer)
                            _AppFloatingMediaLayer(ctrl: c, navKey: _navKey),
                        ],
                      ),
                    ),
                  ),
                ),
              );
            },
            home: widget.standalonePlayer
                ? MediaHubScreen(ctrl: c, standalone: true)
                : BrowserScreen(ctrl: c),
          ),
        );
      },
    );
  }
}

/// Tracks pushed PageRoutes (Settings, sub-settings, Library, etc.) so active
/// web video/audio automatically floats as PiP / compact audio pill over them,
/// and hides cleanly on dedicated full-screen media routes.
class _AurexMediaRouteObserver extends NavigatorObserver {
  final BrowserController ctrl;
  final List<PageRoute<dynamic>> _pageStack = <PageRoute<dynamic>>[];
  bool _syncScheduled = false;
  bool _wasVideoFs = false;
  Route<dynamic>? _deferredRoute;
  AnimationStatusListener? _deferredListener;

  _AurexMediaRouteObserver(this.ctrl);

  static const Set<String> _hiddenRouteNames = <String>{
    'VideoPlayerScreen',
    'AudioPlayerScreen',
    'MediaHubScreen',
    'ScreenshotPreviewScreen',
    'VaultVideoPlayerScreen',
  };

  bool _shouldHideFor(PageRoute<dynamic> route) {
    final name = route.settings.name ?? '';
    if (_hiddenRouteNames.contains(name)) return true;
    if (route.runtimeType.toString().contains('PlayerPageRoute')) return true;
    return false;
  }

  bool _isFullscreenVideoRoute(PageRoute<dynamic> route) {
    final name = route.settings.name ?? '';
    if (name == 'VideoPlayerScreen' || name == 'VaultVideoPlayerScreen') return true;
    if (route.runtimeType.toString().contains('PlayerPageRoute')) return true;
    return false;
  }

  void _clearDeferredListener() {
    final r = _deferredRoute;
    final l = _deferredListener;
    _deferredRoute = null;
    _deferredListener = null;
    if (r is PageRoute<dynamic> && l != null) {
      r.animation?.removeStatusListener(l);
    }
  }

  void _syncNow() {
    final depth = (_pageStack.length - 1).clamp(0, 99);
    final hide = _pageStack.isNotEmpty && _shouldHideFor(_pageStack.last);
    if (_pageStack.isNotEmpty) {
      final top = _pageStack.last;
      final label = (top.settings.name?.isNotEmpty == true) ? top.settings.name! : (depth == 0 ? 'BrowserScreen' : top.runtimeType.toString());
      AppLog.setRoute(label);
    }
    ctrl.onAppRouteChanged(depth: depth, hideOverlay: hide);
    final isVideoFs = _pageStack.isNotEmpty && _isFullscreenVideoRoute(_pageStack.last);
    if (_wasVideoFs && !isVideoFs && !ctrl.inInlineWebPlayer) {
      unawaited(NativeBridge.setImmersiveSystemBars(false));
    }
    _wasVideoFs = isVideoFs;
  }

  void _scheduleSync() {
    if (_syncScheduled) return;
    _syncScheduled = true;
    SchedulerBinding.instance.addPostFrameCallback((_) {
      _syncScheduled = false;
      _syncNow();
    });
  }

  void _syncAfterRouteStatus(PageRoute<dynamic> route, AnimationStatus target) {
    _clearDeferredListener();
    final anim = route.animation;
    if (anim == null || anim.status == target) {
      _scheduleSync();
      return;
    }
    void onStatus(AnimationStatus status) {
      if (status == target) {
        _clearDeferredListener();
        _scheduleSync();
      } else if (target == AnimationStatus.completed && status == AnimationStatus.dismissed) {
        // Push was cancelled / popped before completing.
        _clearDeferredListener();
        _scheduleSync();
      }
    }

    _deferredRoute = route;
    _deferredListener = onStatus;
    anim.addStatusListener(onStatus);
  }

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (route is PageRoute<dynamic>) {
      final wasRoot = _pageStack.length <= 1;
      _pageStack.add(route);
      if (_shouldHideFor(route)) {
        _clearDeferredListener();
        _scheduleSync();
      } else if (wasRoot && _pageStack.length == 2) {
        // Wait for the pushed route (e.g. Settings) to finish sliding in before
        // reparenting the live WebView into Mini-PiP — prevents solid-black BrowserScreen
        // and SurfaceFlinger GPU stalls mid-transition.
        _syncAfterRouteStatus(route, AnimationStatus.completed);
      } else {
        _clearDeferredListener();
        _scheduleSync();
      }
    }
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (route is PageRoute<dynamic>) {
      _pageStack.remove(route);
      if (_pageStack.length <= 1 && !_shouldHideFor(route)) {
        // Wait for the popping route to finish sliding out before reparenting the
        // live WebView back from Mini-PiP — prevents YouTube header flashes inside
        // PiP and mid-slide GPU stalls.
        _syncAfterRouteStatus(route, AnimationStatus.dismissed);
      } else {
        _clearDeferredListener();
        _scheduleSync();
      }
    }
  }

  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (route is PageRoute<dynamic>) {
      _pageStack.remove(route);
      _clearDeferredListener();
      _scheduleSync();
    }
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    if (oldRoute is PageRoute<dynamic>) {
      final idx = _pageStack.indexOf(oldRoute);
      if (idx >= 0) {
        if (newRoute is PageRoute<dynamic>) {
          _pageStack[idx] = newRoute;
        } else {
          _pageStack.removeAt(idx);
        }
      }
    } else if (newRoute is PageRoute<dynamic>) {
      _pageStack.add(newRoute);
    }
    _clearDeferredListener();
    _scheduleSync();
  }
}

/// App-root floating media layer hosting Video Mini-PiP, Web Audio Mini Pill,
/// and native MiniAudioPlayerBar above BrowserScreen AND all pushed Settings /
/// Library routes with zero WebView recreation or animation jitter.
class _AppFloatingMediaLayer extends StatelessWidget {
  final BrowserController ctrl;
  final GlobalKey<NavigatorState> navKey;

  const _AppFloatingMediaLayer({required this.ctrl, required this.navKey});

  void _popToBrowserRoot() {
    navKey.currentState?.popUntil((r) => r.isFirst);
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: ctrl,
      builder: (context, _) {
        final pipData = ctrl.inlinePip;
        // When Android System PiP is active (or entering) while on Settings/sub-route
        // or while an inline PiP video is active, cover the entire window full-bleed
        // with ONLY the playing video so Settings/UI never appears inside System PiP.
        if (ctrl.inPipMode || ctrl.inPipEntering) {
          final hostedId = ctrl.overlayHostedTabId;
          BrowserTab? sysPipTab;
          if (hostedId != null) {
            final idx = ctrl.tabs.indexWhere((t) => t.id == hostedId);
            if (idx >= 0) sysPipTab = ctrl.tabs[idx];
          }
          if (sysPipTab != null) {
            return SizedBox.expand(
              child: ColoredBox(
                color: Colors.black,
                child: TabWebViewHost(
                  key: GlobalObjectKey(sysPipTab.rendererKey),
                  ctrl: ctrl,
                  tab: sysPipTab,
                  pipMode: true,
                ),
              ),
            );
          }
          return const SizedBox.shrink();
        }
        if (ctrl.hideFloatingMediaOverlay || ctrl.audioPlayerScreenOpen) {
          return const SizedBox.shrink();
        }
        final showWebAudioPill = !ctrl.inInlineWebPlayer &&
            !ctrl.audioState.active &&
            !ctrl.ttsState.active &&
            pipData == null &&
            ctrl.webAudioPillTab != null;
        final showNativeAudioBar = !ctrl.inInlineWebPlayer &&
            ctrl.audioState.active &&
            !ctrl.ttsState.active;

        if (pipData == null && !showWebAudioPill && !showNativeAudioBar) {
          return const SizedBox.shrink();
        }

        final rawNavBottom = MediaQuery.viewPaddingOf(context).bottom;
        final screenW = MediaQuery.sizeOf(context).width;
        final toolbarBottom = AurexToolbarSpec.bottomMarginFor(context);
        final capsuleH = AurexToolbarSpec.capsuleHeight(
          ctrl.toolbarRows,
          screenWidth: screenW,
        );
        final inSub = ctrl.inSubRoute;

        Widget buildBottomPositioned(Widget pillChild) {
          final double sideMargin = AurexToolbarSpec.horizontalMarginFor(context);
          final viewPad = MediaQuery.viewPaddingOf(context);
          return Positioned(
            left: viewPad.left + sideMargin,
            right: viewPad.right + sideMargin,
            bottom: 0,
            child: AurexKeyboardInsetBuilder(
              active: true,
              child: pillChild,
              builder: (context, kbBottom, child) {
                return ValueListenableBuilder<bool>(
                  valueListenable: ctrl.barVisibleNotifier,
                  builder: (context, barVis, innerChild) {
                    final bool hideWithToolbar =
                        (!inSub && !ctrl.barTop && !barVis) || kbBottom > 24.0;
                    final double effectiveBottom = (inSub || ctrl.barTop)
                        ? (14.0 + rawNavBottom)
                        : (toolbarBottom + capsuleH + 10.0);
                    return IgnorePointer(
                      ignoring: hideWithToolbar,
                      child: AnimatedPadding(
                        duration: AurexMotion.fast,
                        curve: Curves.easeOutCubic,
                        padding: EdgeInsets.only(
                          bottom: hideWithToolbar ? 0.0 : effectiveBottom,
                        ),
                        child: AnimatedSlide(
                          duration: AurexMotion.fast,
                          curve: Curves.easeOutCubic,
                          offset: hideWithToolbar
                              ? const Offset(0, 1.35)
                              : Offset.zero,
                          child: AnimatedOpacity(
                            duration: AurexMotion.fast,
                            curve: Curves.easeOut,
                            opacity: hideWithToolbar ? 0.0 : 1.0,
                            child: innerChild,
                          ),
                        ),
                      ),
                    );
                  },
                  child: child,
                );
              },
            ),
          );
        }

        return Material(
          type: MaterialType.transparency,
          child: lgw.GlassBackdropGroup(
            child: Stack(
              fit: StackFit.expand,
              children: [
              if (pipData != null)
                Builder(builder: (context) {
                  Widget? liveChild;
                  if (pipData.isLiveWeb) {
                    final idx = ctrl.tabs.indexWhere((t) => t.id == pipData.liveWebTabId);
                    if (idx >= 0) {
                      final pipTab = ctrl.tabs[idx];
                      liveChild = TabWebViewHost(
                        key: GlobalObjectKey(pipTab.rendererKey),
                        ctrl: ctrl,
                        tab: pipTab,
                        pipMode: true,
                      );
                    }
                  }
                  return InlineMiniPlayerOverlay(
                    key: ValueKey('inline_overlay_${pipData.id}'),
                    ctrl: ctrl,
                    data: pipData,
                    liveWebChild: liveChild,
                    onReturnToBrowserRoot: _popToBrowserRoot,
                  );
                }),
              if (showWebAudioPill && pipData == null)
                Builder(builder: (context) {
                  final pillTab = ctrl.webAudioPillTab;
                  if (pillTab == null) return const SizedBox.shrink();
                  // Keep the playing WebView mounted with a real 320x180 16:9 surface
                  // (never 2x2 or Offstage!) so Android hardware MediaCodec never stalls
                  // and the page viewport never collapses, while Transform.scale + Opacity
                  // keeps it completely invisible and non-interactive on screen.
                  return Positioned(
                    left: 0,
                    top: 0,
                    child: IgnorePointer(
                      child: Opacity(
                        opacity: 0.01,
                        child: Transform.scale(
                          scale: 0.01,
                          alignment: Alignment.topLeft,
                          child: SizedBox(
                            width: 320,
                            height: 180,
                            child: TabWebViewHost(
                              key: GlobalObjectKey(pillTab.rendererKey),
                              ctrl: ctrl,
                              tab: pillTab,
                              pipMode: true,
                            ),
                          ),
                        ),
                      ),
                    ),
                  );
                }),
              if (showWebAudioPill)
                buildBottomPositioned(
                  TweenAnimationBuilder<double>(
                    key: ValueKey('web_audio_pill_in_${ctrl.webAudioPillTabId}'),
                    tween: Tween<double>(begin: 0.0, end: 1.0),
                    duration: const Duration(milliseconds: 280),
                    curve: AurexMotion.easeOutStrong,
                    child: WebAudioMiniPill(
                      ctrl: ctrl,
                      onReturnToBrowserRoot: _popToBrowserRoot,
                    ),
                    builder: (_, t, child) {
                      if (t >= 0.999) return child!;
                      return Opacity(
                        opacity: t.clamp(0.0, 1.0),
                        child: Transform.translate(
                          offset: Offset(0, (1.0 - t) * 18.0),
                          child: Transform.scale(
                            scale: 0.94 + 0.06 * t,
                            alignment: Alignment.bottomCenter,
                            child: child,
                          ),
                        ),
                      );
                    },
                  ),
                ),
              if (showNativeAudioBar)
                buildBottomPositioned(
                  RepaintBoundary(
                    child: MiniAudioPlayerBar(
                      ctrl: ctrl,
                      onOpenFullPlayer: () => navKey.currentState?.push(
                        AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}
