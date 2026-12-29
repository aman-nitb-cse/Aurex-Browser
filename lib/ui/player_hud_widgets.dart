import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' show DisplayFeatureType;
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import '../core/engines/haptics_engine.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/player_prefs_engine.dart';
import '../core/engines/subtitle_engine.dart';
import '../core/native_bridge.dart';
import '../core/sponsor_block.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
import '../theme/aurex_theme.dart';

/// Unified Aurex Video Player HUD ported 1:1 from `Aurex-browser-old/PlayerActivity.kt`.
/// Shared identically by [VideoPlayerScreen] (local & online ExoPlayer) and
/// [InlineWebPlayerOverlay] (inline web playback), plus [AurexLiquidPlayerOrb] for Mini-PiP.

const int kPlayerAutoHideMs = 3200;
const double kPlayerSpeedStep = 0.25;
const double kPlayerSpeedMin = 0.25;
const double kPlayerSpeedMax = 4.0;
const List<double> kPlayerSpeedPresets = [0.5, 1.0, 1.25, 1.5, 1.75, 2.0];
const List<int> kPlayerSleepOptions = [0, 5, 10, 15, 30, 45, 60, 90];
const List<String> kPlayerAspectLabels = ['Fit', 'Crop', 'Fill'];

// Exact old PlayerActivity.kt PlayerSizing colors
const Color kPlayerButtonBg = Color(0xD1181C26);
const Color kPlayerButtonBorder = Color(0x29FFFFFF);
const Color kPlayerSpeedBg = Color(0xFF1C3558);
const Color kPlayerSpeedText = Color(0xFFB5D8FF);
const Color kPlayerGlassBg = Color(0xD1181C26);

enum AurexPlayerPanel { none, speed, quality, audio, subs, sleep, more }

/// Responsive, compact player sizing optimized for compact phones, standard phones,
/// tall/curved-corner displays, foldables, and tablets in portrait & landscape.
class PlayerMetrics {
  final double outerMargin;
  final double gap;
  final double button;
  final double icon;
  final double play;
  final double timeSp;
  final double titleSp;
  final double pillHeight;
  final double pillMinWidth;
  final double pillHPad;
  final double rotateIconSize;

  const PlayerMetrics({
    required this.outerMargin,
    required this.gap,
    required this.button,
    required this.icon,
    required this.play,
    required this.timeSp,
    required this.titleSp,
    required this.pillHeight,
    required this.pillMinWidth,
    required this.pillHPad,
    required this.rotateIconSize,
  });

  factory PlayerMetrics.forSize(Size size) {
    final s = math.min(size.width, size.height).clamp(300.0, 900.0);
    final outerMargin = (s * 0.038).clamp(14.0, 22.0);
    final gap = (s * 0.020).clamp(7.0, 12.0);
    final button = (s * 0.096).clamp(36.0, 44.0);
    final icon = (button * 0.45).clamp(16.5, 20.0);
    final play = (s * 0.145).clamp(52.0, 68.0);
    final timeSp = (s * 0.029).clamp(11.5, 13.5);
    final titleSp = (s * 0.035).clamp(13.5, 16.0);
    final pillHeight = (button * 0.78).clamp(29.0, 34.0);
    final pillMinWidth = (button * 1.12).clamp(42.0, 52.0);
    final pillHPad = (gap * 1.25).clamp(9.0, 13.0);
    final rotateIconSize = (button * 0.52).clamp(19.0, 23.0);
    return PlayerMetrics(
      outerMargin: outerMargin,
      gap: gap,
      button: button,
      icon: icon,
      play: play,
      timeSp: timeSp,
      titleSp: titleSp,
      pillHeight: pillHeight,
      pillMinWidth: pillMinWidth,
      pillHPad: pillHPad,
      rotateIconSize: rotateIconSize,
    );
  }
}

/// True fullscreen insets: reclaims hidden status bar & nav bar space while
/// providing symmetric, comfortable horizontal margins in landscape and placing
/// the entire portrait top bar cleanly below any physical camera cutout.
class AurexPlayerInsets {
  final double top;
  final double bottom;
  final double left;
  final double right;

  const AurexPlayerInsets({
    required this.top,
    required this.bottom,
    required this.left,
    required this.right,
  });

  static AurexPlayerInsets of(BuildContext context, {required bool isLandscape, double outerMargin = 15.0}) {
    final size = MediaQuery.sizeOf(context);
    final viewPadding = MediaQuery.viewPaddingOf(context);
    final features = MediaQuery.displayFeaturesOf(context);

    double cutoutTop = 0.0;
    double cutoutBottom = 0.0;
    double cutoutLeft = 0.0;
    double cutoutRight = 0.0;

    for (final f in features) {
      if (f.type != DisplayFeatureType.cutout && f.type != DisplayFeatureType.unknown) {
        continue;
      }
      final b = f.bounds;
      if (b.isEmpty) continue;
      if (b.top <= 4.0 && b.bottom < size.height * 0.35) {
        cutoutTop = math.max(cutoutTop, b.bottom);
      }
      if (b.bottom >= size.height - 4.0 && b.top > size.height * 0.65) {
        cutoutBottom = math.max(cutoutBottom, size.height - b.top);
      }
      if (b.left <= 4.0 && b.right < size.width * 0.35) {
        cutoutLeft = math.max(cutoutLeft, b.right);
      }
      if (b.right >= size.width - 4.0 && b.left > size.width * 0.65) {
        cutoutRight = math.max(cutoutRight, size.width - b.left);
      }
    }

    final baseV = isLandscape ? 14.0 : 16.0;

    // Portrait: push the entire top bar (close orb, title, action capsule) cleanly
    // below the camera cutout / status bar so icons & title stay perfectly aligned
    // with zero camera overlap.
    final double topInset;
    if (!isLandscape) {
      final safeTop = cutoutTop > 0
          ? cutoutTop + 8.0
          : (viewPadding.top > 0 ? viewPadding.top.clamp(0.0, 52.0) + 6.0 : 20.0);
      topInset = math.max(safeTop, baseV);
    } else {
      topInset = cutoutTop > 0 ? math.max(cutoutTop + 6.0, baseV) : baseV;
    }

    // Keep left/right controls & seek bar endpoints outside Android's system
    // edge back-swipe zone, and lift bottom controls safely above the system
    // swipe-up home/close gesture zone so closing never triggers accidental taps.
    final double leftInset;
    final double rightInset;
    if (isLandscape) {
      final sideCutout = math.max(cutoutLeft, cutoutRight);
      final baseH = math.max(outerMargin, 28.0);
      final balancedSide = sideCutout > 0 ? sideCutout.clamp(baseH, 40.0) : baseH;
      leftInset = balancedSide;
      rightInset = balancedSide;
    } else {
      final safeEdge = math.max(outerMargin, 24.0);
      leftInset = cutoutLeft > 0 ? math.max(cutoutLeft + 8.0, safeEdge) : safeEdge;
      rightInset = cutoutRight > 0 ? math.max(cutoutRight + 8.0, safeEdge) : safeEdge;
    }

    final double sysBottom = math.max(viewPadding.bottom, cutoutBottom);
    final double safeBottom = math.max(
      sysBottom + (isLandscape ? 12.0 : 16.0),
      isLandscape ? 28.0 : 34.0,
    );

    return AurexPlayerInsets(
      top: topInset,
      bottom: safeBottom,
      left: leftInset,
      right: rightInset,
    );
  }
}

double snapPlayerSpeed(double target) {
  final clamped = target.clamp(kPlayerSpeedMin, kPlayerSpeedMax);
  return (clamped * 4.0).round() / 4.0;
}

String formatPlayerSpeed(double v) {
  final rounded = (v * 100).round() / 100.0;
  if ((rounded - rounded.roundToDouble()).abs() < 0.005) {
    return '${rounded.round()}x';
  }
  final s = rounded.toStringAsFixed(2);
  final trimmed = s.endsWith('0') ? s.substring(0, s.length - 1) : s;
  return '${trimmed}x';
}

String formatPlayerDurationMs(int ms) {
  if (ms <= 0) return '00:00';
  final total = ms ~/ 1000;
  final h = total ~/ 3600;
  final m = (total % 3600) ~/ 60;
  final s = total % 60;
  String two(int n) => n < 10 ? '0$n' : '$n';
  return h > 0 ? '$h:${two(m)}:${two(s)}' : '${two(m)}:${two(s)}';
}

String playerQualityTag(String label) {
  final clean = label.trim().toUpperCase();
  if (clean == 'AUTO') return 'SMART';
  if (clean.contains('HDR')) return 'HDR';
  final base = clean.split(' ').first;
  int h = int.tryParse(base.replaceAll('P', '')) ?? 0;
  if (h == 0) {
    if (base == '8K') {
      h = 4320;
    } else if (base == '4K') {
      h = 2160;
    } else if (base == '2K') {
      h = 1440;
    }
  }
  if (h >= 4320) return '8K';
  if (h >= 2160) return 'UHD';
  if (h >= 1440) return 'QHD';
  if (h >= 1080) return 'FHD';
  if (h >= 720) return 'HD';
  if (h > 0) return 'SD';
  return '';
}

class PlayerQualityChoice {
  final String id;
  final String label;
  final String tag;
  final bool selected;

  const PlayerQualityChoice({
    required this.id,
    required this.label,
    required this.tag,
    required this.selected,
  });
}

class PlayerTrackChoice {
  final String id;
  final String label;
  final String? detail;
  final bool selected;

  const PlayerTrackChoice({
    required this.id,
    required this.label,
    this.detail,
    required this.selected,
  });
}

/// Authentic Apple iOS 26 Liquid Glass surface for the video player HUD:
/// real-time GPU optical edge bending, RGB chromatic dispersion, per-pixel adaptive
/// luminance contrast protection (so white text stays razor-sharp even over bright
/// white video scenes), and 3D Fresnel specular rim lighting.
/// Immutable playback progress snapshot pushed via [ValueNotifier] so 450ms
/// progress ticks repaint only the seekbar, time labels, and subtitle cues
/// without rebuilding the entire player HUD or Liquid Glass layers.
class PlayerProgressSnapshot {
  final int positionMs;
  final int bufferedMs;
  final int durationMs;

  const PlayerProgressSnapshot({
    required this.positionMs,
    required this.bufferedMs,
    required this.durationMs,
  });
}

/// Marks subtrees wrapped in a shared [lgw.AdaptiveLiquidGlassLayer] so
/// standard [_PlayerLiquidGlass] widgets can use [lgw.AdaptiveGlass.grouped]
/// (single GPU backdrop pass) while standalone orbs (e.g. Mini-PiP) still
/// safely create their own layer.
class _PlayerSharedGlassLayerScope extends InheritedWidget {
  const _PlayerSharedGlassLayerScope({required super.child});

  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<_PlayerSharedGlassLayerScope>() != null;

  @override
  bool updateShouldNotify(covariant _PlayerSharedGlassLayerScope oldWidget) => false;
}

/// Shared Liquid Glass layer wrapper for unified Audio & Video players.
/// Wraps [child] in a single [lgw.AdaptiveLiquidGlassLayer] + shared scope
/// so every [AurexLiquidPlayerOrb], [AurexLiquidPlayPauseDisc], and
/// [AurexPlayerPillButton] shares one GPU backdrop pass.
class AurexPlayerGlassLayer extends StatelessWidget {
  final Color accent;
  final Widget child;

  const AurexPlayerGlassLayer({
    super.key,
    required this.accent,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    final glassScope = AurexGlassScope.of(context);
    final reduceGlass = MediaQuery.disableAnimationsOf(context) ||
        glassScope.blurSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;
    if (reduceGlass) return child;
    return lgw.AdaptiveLiquidGlassLayer(
      settings: AurexGlassEngine.playerSettings(context, accent: accent),
      quality: AurexGlassEngine.qualityFor(context, premium: false),
      child: _PlayerSharedGlassLayerScope(child: child),
    );
  }
}

/// Unified sleek left-anchored mini progress bar shared by [MiniAudioPlayerBar]
/// and [WebAudioMiniPill]. Matches [AurexPlayerScrubber]'s visual language:
/// recessed track, accent-to-brightTip gradient, and soft accent bloom while
/// playing — always anchored strictly to the left.
class AurexMiniProgressBar extends StatelessWidget {
  final double progress;
  final Color accent;
  final Color trackColor;
  final bool playing;
  final double height;

  const AurexMiniProgressBar({
    super.key,
    required this.progress,
    required this.accent,
    required this.trackColor,
    required this.playing,
    this.height = 3.0,
  });

  @override
  Widget build(BuildContext context) {
    return TweenAnimationBuilder<double>(
      tween: Tween<double>(end: progress.clamp(0.0, 1.0)),
      duration: const Duration(milliseconds: 320),
      curve: Curves.easeOutCubic,
      builder: (_, v, __) {
        final frac = v.clamp(0.0, 1.0);
        final brightTip = Color.lerp(accent, Colors.white, 0.28)!;
        return SizedBox(
          height: height,
          width: double.infinity,
          child: DecoratedBox(
            decoration: BoxDecoration(
              color: trackColor,
              borderRadius: BorderRadius.circular(99),
            ),
            child: Align(
              alignment: Alignment.centerLeft,
              child: FractionallySizedBox(
                alignment: Alignment.centerLeft,
                widthFactor: frac,
                heightFactor: 1.0,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      colors: [accent, brightTip],
                    ),
                    borderRadius: BorderRadius.circular(99),
                    boxShadow: playing && frac > 0.01
                        ? [
                            BoxShadow(
                              color: accent.withAlpha(118),
                              blurRadius: 5,
                              spreadRadius: -0.5,
                            ),
                          ]
                        : null,
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

class _PlayerLiquidGlass extends StatelessWidget {
  final Widget child;
  final double radius;
  final double? width;
  final double? height;
  final BoxConstraints? constraints;
  final EdgeInsetsGeometry? padding;
  final AlignmentGeometry? alignment;
  final bool highlighted;
  final Color? accent;
  final bool elevated;

  const _PlayerLiquidGlass({
    required this.child,
    required this.radius,
    this.width,
    this.height,
    this.constraints,
    this.padding,
    this.alignment,
    this.highlighted = false,
    this.accent,
    this.elevated = false,
  });

  @override
  Widget build(BuildContext context) {
    final scope = AurexGlassScope.of(context);
    final effectiveSigma = scope.blurSigma;
    final reduce = MediaQuery.disableAnimationsOf(context) ||
        effectiveSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;
    final tint = accent ?? const Color(0xFF0A84FF);
    final rimColor = highlighted ? Color.lerp(tint, Colors.white, 0.62)! : Colors.white;
    final br = BorderRadius.circular(radius);

    if (reduce) {
      final Color topColor = highlighted
          ? Color.lerp(tint, Colors.white, 0.16)!.withValues(alpha: 0.78)
          : const Color(0xFF1F273B).withValues(alpha: elevated ? 0.80 : 0.72);
      final Color bottomColor = highlighted
          ? Color.lerp(tint, const Color(0xFF101626), 0.48)!.withValues(alpha: 0.86)
          : const Color(0xFF101522).withValues(alpha: elevated ? 0.88 : 0.80);
      return DecoratedBox(
        decoration: BoxDecoration(
          borderRadius: br,
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: elevated ? 0.44 : 0.30),
              blurRadius: elevated ? 24 : 14,
              offset: Offset(0, elevated ? 8 : 4),
            ),
          ],
        ),
        child: CustomPaint(
          foregroundPainter: _PlayerGlassRimPainter(
            radius: radius,
            rimColor: rimColor,
            highlighted: highlighted,
          ),
          child: Container(
            width: width,
            height: height,
            constraints: constraints,
            padding: padding,
            alignment: alignment,
            decoration: BoxDecoration(
              borderRadius: br,
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [topColor, bottomColor],
              ),
            ),
            child: child,
          ),
        ),
      );
    }

    final settings = AurexGlassEngine.playerSettings(
      context,
      highlighted: highlighted,
      accent: tint,
      elevated: elevated,
    );

    final Widget innerContent = Container(
      width: width,
      height: height,
      constraints: constraints,
      padding: padding,
      alignment: alignment,
      child: lgw.InheritedGlassSurfaceStyle(
        surfaceStyle: lgw.GlassSurfaceStyle.solid,
        child: child,
      ),
    );

    final inSharedLayer = _PlayerSharedGlassLayerScope.of(context);
    if (inSharedLayer && !highlighted && !elevated) {
      return lgw.AdaptiveGlass.grouped(
        quality: AurexGlassEngine.qualityFor(context, premium: false),
        shape: AurexGlassEngine.shapeFor(radius),
        child: innerContent,
      );
    }

    return lgw.AdaptiveGlass(
      useOwnLayer: true,
      quality: AurexGlassEngine.qualityFor(context, premium: false),
      shape: AurexGlassEngine.shapeFor(radius),
      settings: settings,
      child: innerContent,
    );
  }
}

class _PlayerGlassRimPainter extends CustomPainter {
  final double radius;
  final Color rimColor;
  final bool highlighted;

  const _PlayerGlassRimPainter({
    required this.radius,
    required this.rimColor,
    required this.highlighted,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.isEmpty) return;
    final rect = Offset.zero & size;
    final rrect = RRect.fromRectAndRadius(rect.deflate(0.45), Radius.circular(radius));

    final sheenPaint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.36],
        colors: [
          Colors.white.withValues(alpha: highlighted ? 0.16 : 0.08),
          Colors.transparent,
        ],
      ).createShader(rect);
    canvas.drawRRect(rrect, sheenPaint);

    final borderPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.0
      ..shader = LinearGradient(
        begin: Alignment.topCenter,
        end: Alignment.bottomCenter,
        stops: const [0.0, 0.48, 1.0],
        colors: [
          rimColor.withValues(alpha: highlighted ? 0.68 : 0.46),
          rimColor.withValues(alpha: highlighted ? 0.20 : 0.10),
          rimColor.withValues(alpha: highlighted ? 0.32 : 0.20),
        ],
      ).createShader(rect);
    canvas.drawRRect(rrect, borderPaint);
  }

  @override
  bool shouldRepaint(covariant _PlayerGlassRimPainter old) =>
      old.radius != radius || old.rimColor != rimColor || old.highlighted != highlighted;
}

/// Circular Liquid Glass orb used in player HUD and Mini-PiP.
class AurexLiquidPlayerOrb extends StatelessWidget {
  final Widget child;
  final double size;
  final bool active;
  final Color? accent;
  final String? tooltip;
  final VoidCallback onTap;

  const AurexLiquidPlayerOrb({
    super.key,
    required this.child,
    this.size = 38,
    this.active = false,
    this.accent,
    this.tooltip,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final radius = size * 0.5;
    final btn = GlowPress(
      onTap: onTap,
      radius: radius,
      haptic: false,
      child: _PlayerLiquidGlass(
        width: size,
        height: size,
        radius: radius,
        highlighted: active,
        accent: accent,
        alignment: Alignment.center,
        child: child,
      ),
    );
    if (tooltip != null) {
      return Semantics(label: tooltip, button: true, child: btn);
    }
    return btn;
  }
}

/// Exact port of `PlayPauseDisc` from `Aurex-browser-old/PlayerActivity.kt`:
/// 60° rotation + scale 0.4..1.0 morph (180ms EaseEmphasizedStd) + spring pop (0.90 -> 1.0),
/// firing exact `Hx.toggleOn` / `Hx.toggleOff` on tap.
class AurexLiquidPlayPauseDisc extends StatefulWidget {
  final bool playing;
  final bool ended;
  final double diameter;
  final VoidCallback onTap;

  const AurexLiquidPlayPauseDisc({
    super.key,
    required this.playing,
    this.ended = false,
    this.diameter = 68,
    required this.onTap,
  });

  @override
  State<AurexLiquidPlayPauseDisc> createState() => _AurexLiquidPlayPauseDiscState();
}

class _AurexLiquidPlayPauseDiscState extends State<AurexLiquidPlayPauseDisc>
    with TickerProviderStateMixin {
  late final AnimationController _morphCtrl;
  late final AnimationController _popCtrl;

  @override
  void initState() {
    super.initState();
    _morphCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 180),
      value: widget.playing ? 1.0 : 0.0,
    );
    _popCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 220),
      value: 1.0,
    );
  }

  @override
  void didUpdateWidget(covariant AurexLiquidPlayPauseDisc oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.playing != widget.playing) {
      if (widget.playing) {
        _morphCtrl.forward();
      } else {
        _morphCtrl.reverse();
      }
      _popCtrl.forward(from: 0.0);
    }
  }

  @override
  void dispose() {
    _morphCtrl.dispose();
    _popCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final radius = widget.diameter * 0.5;
    final iconSize = widget.diameter * 0.45;
    final reduce = MediaQuery.disableAnimationsOf(context);
    return GlowPress(
      onTap: () {
        HapticsEngine.fire(widget.playing ? Hx.toggleOff : Hx.toggleOn);
        widget.onTap();
      },
      radius: radius,
      swell: true,
      haptic: false,
      child: RepaintBoundary(
        child: AnimatedBuilder(
          animation: Listenable.merge([_morphCtrl, _popCtrl]),
          builder: (context, _) {
            final popT = _popCtrl.value;
            final popScale = (!reduce && popT < 1.0)
                ? 0.90 + 0.10 * AurexMotion.easeSpring.transform(popT)
                : 1.0;
            final t = AurexMotion.easeApple.transform(_morphCtrl.value).clamp(0.0, 1.0);
            return Transform.scale(
              scale: popScale,
              child: _PlayerLiquidGlass(
                width: widget.diameter,
                height: widget.diameter,
                radius: radius,
                elevated: true,
                alignment: Alignment.center,
                child: reduce
                    ? Padding(
                        padding: EdgeInsets.only(left: (widget.playing || widget.ended) ? 0 : 2.0),
                        child: AppleIcon(
                          widget.playing
                              ? AppleIcons.pause
                              : (widget.ended ? AppleIcons.replay : AppleIcons.playArrow),
                          size: iconSize,
                          color: Colors.white,
                        ),
                      )
                    : Stack(
                        alignment: Alignment.center,
                        children: [
                          if (t < 0.995)
                            Opacity(
                              opacity: (1.0 - t).clamp(0.0, 1.0),
                              child: Transform.rotate(
                                angle: (math.pi / 3) * t,
                                child: Transform.scale(
                                  scale: 1.0 - 0.6 * t,
                                  child: Padding(
                                    padding: EdgeInsets.only(left: widget.ended ? 0.0 : 2.0),
                                    child: AppleIcon(
                                      widget.ended ? AppleIcons.replay : AppleIcons.playArrow,
                                      size: iconSize,
                                      color: Colors.white,
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          if (t > 0.005)
                            Opacity(
                              opacity: t,
                              child: Transform.rotate(
                                angle: -(math.pi / 3) * (1.0 - t),
                                child: Transform.scale(
                                  scale: 0.4 + 0.6 * t,
                                  child: AppleIcon(
                                    AppleIcons.pause,
                                    size: iconSize,
                                    color: Colors.white,
                                  ),
                                ),
                              ),
                            ),
                        ],
                      ),
              ),
            );
          },
        ),
      ),
    );
  }
}

/// Exact port of `RotateToggleIcon` from `Aurex-browser-old/PlayerActivity.kt` (24dp icon, 90° spin swap).
class AurexRotateToggleButton extends StatefulWidget {
  final bool isLandscape;
  final double size;
  final double iconSize;
  final VoidCallback onTap;

  const AurexRotateToggleButton({
    super.key,
    required this.isLandscape,
    this.size = 44,
    this.iconSize = 24,
    required this.onTap,
  });

  @override
  State<AurexRotateToggleButton> createState() => _AurexRotateToggleButtonState();
}

class _AurexRotateToggleButtonState extends State<AurexRotateToggleButton>
    with SingleTickerProviderStateMixin {
  late bool _prevLandscape;
  late final AnimationController _swapCtrl;

  @override
  void initState() {
    super.initState();
    _prevLandscape = widget.isLandscape;
    _swapCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 260),
      value: 1.0,
    );
  }

  @override
  void didUpdateWidget(covariant AurexRotateToggleButton oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.isLandscape != widget.isLandscape) {
      _prevLandscape = oldWidget.isLandscape;
      _swapCtrl.forward(from: 0.0).whenComplete(() {
        if (mounted) _prevLandscape = widget.isLandscape;
      });
    }
  }

  @override
  void dispose() {
    _swapCtrl.dispose();
    super.dispose();
  }

  AppleIconData _symbol(bool landscape) =>
      landscape ? AppleIcons.rotateToPortrait : AppleIcons.rotateToLandscape;

  @override
  Widget build(BuildContext context) {
    final reduce = MediaQuery.disableAnimationsOf(context);
    if (reduce) {
      return AurexLiquidPlayerOrb(
        size: widget.size,
        tooltip: widget.isLandscape ? 'Switch to portrait' : 'Switch to landscape',
        onTap: widget.onTap,
        child: AppleIcon(_symbol(widget.isLandscape), size: widget.iconSize, color: Colors.white),
      );
    }
    final s = widget.isLandscape ? -1.0 : 1.0;
    return AurexLiquidPlayerOrb(
      size: widget.size,
      tooltip: widget.isLandscape ? 'Switch to portrait' : 'Switch to landscape',
      onTap: widget.onTap,
      child: AnimatedBuilder(
        animation: _swapCtrl,
        builder: (context, _) {
          final e = AurexMotion.easeApple.transform(_swapCtrl.value).clamp(0.0, 1.0);
          final showPrev = e < 0.995 && _prevLandscape != widget.isLandscape;
          return SizedBox(
            width: widget.iconSize,
            height: widget.iconSize,
            child: Stack(
              alignment: Alignment.center,
              children: [
                if (showPrev)
                  Opacity(
                    opacity: (1.0 - e * 1.4).clamp(0.0, 1.0),
                    child: Transform.rotate(
                      angle: s * (math.pi / 2) * e,
                      child: Transform.scale(
                        scale: 1.0 - 0.25 * e,
                        child: AppleIcon(_symbol(_prevLandscape), size: widget.iconSize, color: Colors.white),
                      ),
                    ),
                  ),
                Opacity(
                  opacity: showPrev ? ((e - 0.15) / 0.85).clamp(0.0, 1.0) : 1.0,
                  child: Transform.rotate(
                    angle: showPrev ? -s * (math.pi / 2) * (1.0 - e) : 0.0,
                    child: Transform.scale(
                      scale: showPrev ? (0.75 + 0.25 * e) : 1.0,
                      child: AppleIcon(_symbol(widget.isLandscape), size: widget.iconSize, color: Colors.white),
                    ),
                  ),
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

/// Top-right unified Liquid Glass action capsule (`[Fit/Crop/Fill | Lock | CC | More]`).
class _PlayerTopCapsule extends StatelessWidget {
  final double height;
  final List<Widget> children;

  const _PlayerTopCapsule({required this.height, required this.children});

  @override
  Widget build(BuildContext context) {
    final radius = height * 0.5;
    return _PlayerLiquidGlass(
      height: height,
      radius: radius,
      padding: const EdgeInsets.symmetric(horizontal: 3),
      child: Row(mainAxisSize: MainAxisSize.min, children: children),
    );
  }
}

class _PlayerCapsuleIconBtn extends StatelessWidget {
  final AppleIconData icon;
  final double size;
  final double iconSize;
  final bool active;
  final Color accent;
  final String tooltip;
  final VoidCallback onTap;

  const _PlayerCapsuleIconBtn({
    super.key,
    required this.icon,
    required this.size,
    required this.iconSize,
    required this.active,
    required this.accent,
    required this.tooltip,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: tooltip,
      button: true,
      child: GlowPress(
        onTap: onTap,
        radius: size * 0.5,
        haptic: false,
        child: Container(
          width: size,
          height: size,
          decoration: active
              ? BoxDecoration(
                  color: accent.withValues(alpha: 0.36),
                  shape: BoxShape.circle,
                  border: Border.all(color: Colors.white.withValues(alpha: 0.38), width: 0.7),
                )
              : null,
          alignment: Alignment.center,
          child: AppleIcon(
            icon,
            size: iconSize,
            color: active ? Colors.white : Colors.white.withValues(alpha: 0.94),
          ),
        ),
      ),
    );
  }
}

/// Compact Liquid Glass pill button for bottom bar Speed & Quality controls.
class AurexPlayerPillButton extends StatelessWidget {
  final String text;
  final bool highlighted;
  final Color? accent;
  final double height;
  final double minWidth;
  final double? fixedWidth;
  final double hPad;
  final VoidCallback onTap;

  const AurexPlayerPillButton({
    super.key,
    required this.text,
    this.highlighted = false,
    this.accent,
    this.height = 30,
    this.minWidth = 44,
    this.fixedWidth,
    this.hPad = 10,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final fg = highlighted ? kPlayerSpeedText : Colors.white;
    final radius = height * 0.5;
    final label = Text(
      text,
      maxLines: 1,
      softWrap: false,
      textAlign: TextAlign.center,
      style: TextStyle(
        color: fg,
        fontSize: 12,
        fontWeight: FontWeight.w600,
        letterSpacing: -0.1,
        fontFeatures: const [FontFeature.tabularFigures()],
      ),
    );
    return GlowPress(
      onTap: onTap,
      radius: radius,
      haptic: false,
      child: _PlayerLiquidGlass(
        width: fixedWidth,
        constraints: fixedWidth == null ? BoxConstraints(minWidth: minWidth) : null,
        height: height,
        radius: radius,
        padding: EdgeInsets.symmetric(horizontal: fixedWidth != null ? 6 : hPad),
        highlighted: highlighted,
        accent: accent,
        alignment: Alignment.center,
        child: fixedWidth != null
            ? FittedBox(fit: BoxFit.scaleDown, child: label)
            : label,
      ),
    );
  }
}

/// Liquid Glass HUD pill (top-center HUD message & double-tap side seek badge).
class AurexPlayerHudPill extends StatelessWidget {
  final Widget child;
  final double radius;
  final EdgeInsetsGeometry padding;
  final VoidCallback? onTap;

  const AurexPlayerHudPill({
    super.key,
    required this.child,
    this.radius = 20,
    this.padding = const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final body = _PlayerLiquidGlass(
      radius: radius,
      padding: padding,
      elevated: true,
      child: child,
    );
    if (onTap != null) {
      return GlowPress(onTap: onTap, radius: radius, haptic: false, child: body);
    }
    return body;
  }
}

/// Resolves a SponsorBlock segment color so it never visually collides with
/// the player's completed/played [accent] progress bar (e.g. electric-blue
/// `outro`/`preview` on a blue accent theme, or green `sponsor` on green).
Color resolveSponsorBlockColor(
  int rawColorValue,
  Color accent, {
  String category = '',
}) {
  final raw = Color(rawColorValue);
  final accHsl = HSLColor.fromColor(accent);
  // Neutral / monochrome accents never collide with vivid SponsorBlock hues.
  if (accHsl.saturation < 0.14) return raw;

  final rawHsl = HSLColor.fromColor(raw);
  double hueDelta(double a, double b) {
    final d = (a - b).abs();
    return d > 180.0 ? 360.0 - d : d;
  }

  if (hueDelta(rawHsl.hue, accHsl.hue) >= 38.0) return raw;

  // Deterministic category offset so two clashing categories (e.g. outro & preview)
  // remap to distinct high-contrast hues rather than collapsing to the same color.
  const fallbacks = <Color>[
    Color(0xFFFFB800), // Amber Gold
    Color(0xFFFF4D6D), // Coral Rose
    Color(0xFF00E676), // Mint Emerald
    Color(0xFFFF7A1A), // Warm Tangerine
    Color(0xFF00E5FF), // Vivid Cyan
    Color(0xFFB366FF), // Electric Violet
  ];
  final startIdx = switch (category) {
    'sponsor' => 0,
    'selfpromo' => 1,
    'interaction' => 2,
    'intro' => 3,
    'outro' => 0,
    'preview' => 1,
    'filler' => 4,
    'music_offtopic' => 5,
    _ => (rawColorValue.abs()) % fallbacks.length,
  };
  for (int i = 0; i < fallbacks.length; i++) {
    final cand = fallbacks[(startIdx + i) % fallbacks.length];
    if (hueDelta(HSLColor.fromColor(cand).hue, accHsl.hue) >= 52.0) {
      return cand;
    }
  }
  return fallbacks[startIdx % fallbacks.length];
}

/// Liquid Glass morphing progress scrubber with smooth spring expansion,
/// accent-luminous played bar, conflict-guarded SponsorBlock segments, and
/// a 3D frosted jewel scrubber orb.
class AurexPlayerScrubber extends StatefulWidget {
  final double fraction;
  final double buffered;
  final Color accent;
  final List<SbSegment> sponsorSegments;
  final double durationSec;
  final VoidCallback onScrubStart;
  final ValueChanged<double> onScrub;
  final ValueChanged<double> onScrubEnd;

  const AurexPlayerScrubber({
    super.key,
    required this.fraction,
    this.buffered = 0.0,
    required this.accent,
    this.sponsorSegments = const [],
    this.durationSec = 0.0,
    required this.onScrubStart,
    required this.onScrub,
    required this.onScrubEnd,
  });

  @override
  State<AurexPlayerScrubber> createState() => _AurexPlayerScrubberState();
}

class _AurexPlayerScrubberState extends State<AurexPlayerScrubber>
    with SingleTickerProviderStateMixin {
  int _lastDetent = -1;
  bool _dragging = false;
  late final AnimationController _dragCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 170),
    reverseDuration: const Duration(milliseconds: 220),
  );
  late final Animation<double> _dragCurve = CurvedAnimation(
    parent: _dragCtrl,
    curve: Curves.easeOutCubic,
    reverseCurve: Curves.easeOutCubic,
  );

  @override
  void dispose() {
    _dragCtrl.dispose();
    super.dispose();
  }

  void _setDragging(bool active) {
    if (_dragging == active) return;
    _dragging = active;
    if (active) {
      _dragCtrl.forward();
    } else {
      _dragCtrl.reverse();
    }
  }

  double _fracFrom(double dx, double width) {
    const pad = 10.0;
    final usable = (width - pad * 2).clamp(1.0, double.infinity);
    return ((dx - pad) / usable).clamp(0.0, 1.0);
  }

  void _tickDetent(double f) {
    final step = (f * 25).round();
    if (step != _lastDetent) {
      _lastDetent = step;
      if (step == 0 || step == 25) {
        HapticsEngine.fire(Hx.threshold);
      } else {
        HapticsEngine.fire(Hx.tick);
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (_, box) {
        final w = box.maxWidth.isFinite ? box.maxWidth : 160.0;
        return GestureDetector(
          behavior: HitTestBehavior.opaque,
          onHorizontalDragStart: (d) {
            _setDragging(true);
            _lastDetent = -1;
            HapticsEngine.fire(Hx.dragStart);
            widget.onScrubStart();
            final f = _fracFrom(d.localPosition.dx, w);
            _tickDetent(f);
            widget.onScrub(f);
          },
          onHorizontalDragUpdate: (d) {
            final f = _fracFrom(d.localPosition.dx, w);
            _tickDetent(f);
            widget.onScrub(f);
          },
          onHorizontalDragEnd: (_) {
            _setDragging(false);
            HapticsEngine.fire(Hx.dragEnd);
            widget.onScrubEnd(widget.fraction);
          },
          onHorizontalDragCancel: () {
            if (_dragging) {
              _setDragging(false);
              HapticsEngine.fire(Hx.dragEnd);
              widget.onScrubEnd(widget.fraction);
            }
          },
          onTapDown: (d) {
            HapticsEngine.fire(Hx.tick);
            widget.onScrubStart();
            widget.onScrubEnd(_fracFrom(d.localPosition.dx, w));
          },
          child: SizedBox(
            height: 34,
            child: AnimatedBuilder(
              animation: _dragCurve,
              builder: (_, __) => CustomPaint(
                painter: _AurexScrubPainter(
                  fraction: widget.fraction,
                  buffered: widget.buffered,
                  accent: widget.accent,
                  dragT: _dragCurve.value,
                  sponsorSegments: widget.sponsorSegments,
                  durationSec: widget.durationSec,
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}

class _AurexScrubPainter extends CustomPainter {
  final double fraction;
  final double buffered;
  final Color accent;
  final double dragT;
  final List<SbSegment> sponsorSegments;
  final double durationSec;

  const _AurexScrubPainter({
    required this.fraction,
    required this.buffered,
    required this.accent,
    required this.dragT,
    this.sponsorSegments = const [],
    this.durationSec = 0.0,
  });

  @override
  void paint(Canvas canvas, Size size) {
    const pad = 10.0;
    final h = 4.2 + 2.6 * dragT;
    final cy = size.height / 2.0;
    final tw = (size.width - pad * 2).clamp(1.0, double.infinity);
    final trackRect = Rect.fromLTWH(pad, cy - h / 2, tw, h);
    final trackRRect = RRect.fromRectAndRadius(trackRect, Radius.circular(h / 2));

    // 1. Recessed Liquid Glass track channel (legible on both bright & dark scenes)
    canvas.drawRRect(
      trackRRect.shift(const Offset(0, 0.75)),
      Paint()..color = const Color(0x52000000),
    );
    canvas.drawRRect(
      trackRRect,
      Paint()..color = Colors.white.withValues(alpha: 0.20 + 0.04 * dragT),
    );

    final clampedFrac = fraction.clamp(0.0, 1.0);
    final clampedBuf = buffered.clamp(0.0, 1.0);
    final fw = tw * clampedFrac;

    // 2. Soft ambient accent bloom beneath the played bar
    if (fw > 2.0) {
      final glowRect = Rect.fromLTWH(pad, cy - h / 2, fw, h);
      canvas.drawRRect(
        RRect.fromRectAndRadius(glowRect, Radius.circular(h / 2)),
        Paint()
          ..color = accent.withValues(alpha: 0.22 + 0.26 * dragT)
          ..maskFilter = MaskFilter.blur(BlurStyle.normal, 3.5 + 3.0 * dragT),
      );
    }

    // 3. Clipped interior: buffered bar, accent played bar, & SponsorBlock segments
    canvas.save();
    canvas.clipRRect(trackRRect);

    if (clampedBuf > 0.01) {
      canvas.drawRect(
        Rect.fromLTWH(pad, cy - h / 2, tw * clampedBuf, h),
        Paint()..color = Colors.white.withValues(alpha: 0.30),
      );
    }

    if (fw > 0.5) {
      final playedRect = Rect.fromLTWH(pad, cy - h / 2, fw, h);
      final brightTip = Color.lerp(accent, Colors.white, 0.28)!;
      canvas.drawRect(
        playedRect,
        Paint()
          ..shader = LinearGradient(
            colors: [accent, brightTip],
          ).createShader(playedRect),
      );
      // Top liquid-glass specular sheen along the completed bar
      canvas.drawRect(
        Rect.fromLTWH(pad, cy - h / 2, fw, math.max(1.0, h * 0.26)),
        Paint()..color = Colors.white.withValues(alpha: 0.34),
      );
    }

    if (sponsorSegments.isNotEmpty && durationSec > 0.5) {
      final edgePaint = Paint()..color = const Color(0xCC000000);
      final sheenPaint = Paint()..color = Colors.white.withValues(alpha: 0.34);
      for (final seg in sponsorSegments) {
        final sFrac = (seg.startSec / durationSec).clamp(0.0, 1.0);
        final eFrac = (seg.endSec / durationSec).clamp(0.0, 1.0);
        if (eFrac <= sFrac) continue;
        final sx = pad + tw * sFrac;
        final sw = math.max(3.0, tw * (eFrac - sFrac));
        final segColor = resolveSponsorBlockColor(
          seg.colorValue,
          accent,
          category: seg.category,
        );
        // Slightly soften already-passed segments so the completed accent bar stays clear
        final alreadyPassed = eFrac <= clampedFrac;
        canvas.drawRect(
          Rect.fromLTWH(sx, cy - h / 2, sw, h),
          Paint()..color = segColor.withValues(alpha: alreadyPassed ? 0.72 : 0.96),
        );
        canvas.drawRect(
          Rect.fromLTWH(sx, cy - h / 2, sw, math.max(0.9, h * 0.22)),
          sheenPaint,
        );
        // Crisp dark hairline separators at segment boundaries so segments never blend into played bar
        if (sx > pad + 1.0) {
          canvas.drawRect(Rect.fromLTWH(sx - 0.5, cy - h / 2, 1.0, h), edgePaint);
        }
        if (sx + sw < pad + tw - 1.0) {
          canvas.drawRect(Rect.fromLTWH(sx + sw - 0.5, cy - h / 2, 1.0, h), edgePaint);
        }
      }
    }
    canvas.restore();

    // Subtle glass rim around the entire track channel
    canvas.drawRRect(
      trackRRect,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.65
        ..color = Colors.white.withValues(alpha: 0.18 + 0.08 * dragT),
    );

    // 4. Liquid Glass Jewel Scrubber Orb (Circular Tip)
    final cx = pad + fw;
    final center = Offset(cx, cy);
    final thumbR = 6.6 + 2.9 * dragT;

    // 4a. Luminous accent halo while scrubbing
    if (dragT > 0.01) {
      canvas.drawCircle(
        center,
        thumbR + 3.2 * dragT,
        Paint()
          ..color = accent.withValues(alpha: 0.42 * dragT)
          ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 5.5),
      );
    }

    // 4b. Soft contact drop shadow
    canvas.drawCircle(
      Offset(cx, cy + 1.5),
      thumbR,
      Paint()
        ..color = const Color(0x6E000000)
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 2.6),
    );

    // 4c. 3D Frosted Crystal Orb body
    final orbRect = Rect.fromCircle(center: center, radius: thumbR);
    canvas.drawCircle(
      center,
      thumbR,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [
            Colors.white,
            Color.lerp(Colors.white, accent, 0.16)!,
          ],
        ).createShader(orbRect),
    );

    // 4d. Crisp accent-tinted glass rim
    canvas.drawCircle(
      center,
      thumbR - 0.6,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.25
        ..color = Color.lerp(accent, Colors.white, 0.22)!.withValues(alpha: 0.85),
    );

    // 4e. Luminous accent center gem
    final coreR = 2.3 + 0.85 * dragT;
    final coreRect = Rect.fromCircle(center: center, radius: coreR);
    canvas.drawCircle(
      center,
      coreR,
      Paint()
        ..shader = RadialGradient(
          center: const Alignment(-0.3, -0.35),
          radius: 1.0,
          colors: [Color.lerp(accent, Colors.white, 0.35)!, accent],
        ).createShader(coreRect),
    );

    // 4f. Top-left specular glass glint
    canvas.drawCircle(
      Offset(cx - thumbR * 0.32, cy - thumbR * 0.32),
      thumbR * 0.22,
      Paint()..color = Colors.white.withValues(alpha: 0.88),
    );
  }

  @override
  bool shouldRepaint(covariant _AurexScrubPainter old) =>
      old.fraction != fraction ||
      old.buffered != buffered ||
      old.accent != accent ||
      old.dragT != dragT ||
      old.sponsorSegments != sponsorSegments ||
      old.durationSec != durationSec;
}

/// Unified Liquid Glass SponsorBlock toast shared across Browser Chrome,
/// Inline Web Player, and Native ExoPlayer HUDs.
class AurexSponsorBlockToast extends StatelessWidget {
  final SbSkipNotice? notice;
  final bool darkPlayer;
  final VoidCallback onAction;
  final VoidCallback? onDismiss;

  const AurexSponsorBlockToast({
    super.key,
    required this.notice,
    this.darkPlayer = true,
    required this.onAction,
    this.onDismiss,
  });

  @override
  Widget build(BuildContext context) {
    final reduce = MediaQuery.disableAnimationsOf(context);
    final n = notice;
    return AnimatedSwitcher(
      duration: Duration(milliseconds: reduce ? 0 : 220),
      reverseDuration: Duration(milliseconds: reduce ? 0 : 160),
      switchInCurve: Curves.easeOutCubic,
      switchOutCurve: Curves.easeInCubic,
      transitionBuilder: (child, anim) {
        if (reduce) return FadeTransition(opacity: anim, child: child);
        return FadeTransition(
          opacity: anim,
          child: SlideTransition(
            position: Tween<Offset>(
              begin: const Offset(0, 0.28),
              end: Offset.zero,
            ).animate(anim),
            child: ScaleTransition(
              scale: Tween<double>(begin: 0.94, end: 1.0).animate(anim),
              child: child,
            ),
          ),
        );
      },
      child: n == null
          ? const SizedBox.shrink(key: ValueKey('sb_empty'))
          : _buildPill(context, n),
    );
  }

  Widget _buildPill(BuildContext context, SbSkipNotice n) {
    final p = AurexPalette.of(context);
    final catColor = resolveSponsorBlockColor(
      n.colorValue,
      Theme.of(context).colorScheme.primary,
      category: n.category,
    );
    final textPrimary = darkPlayer ? Colors.white : p.textPrimary;
    final durLabel = n.durationSec >= 0.5
        ? SponsorBlockEngine.formatSegmentDuration(n.durationSec)
        : '';
    final labelText = durLabel.isNotEmpty ? '${n.label} · $durLabel' : n.label;

    final content = Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 6.5,
          height: 6.5,
          decoration: BoxDecoration(
            color: catColor,
            shape: BoxShape.circle,
            boxShadow: [
              BoxShadow(
                color: catColor.withValues(alpha: 0.62),
                blurRadius: 4.5,
              ),
            ],
          ),
        ),
        const SizedBox(width: 6),
        Flexible(
          child: Text(
            labelText,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              color: textPrimary,
              fontSize: 11.5,
              fontWeight: FontWeight.w600,
              letterSpacing: -0.15,
              decoration: TextDecoration.none,
            ),
          ),
        ),
        const SizedBox(width: 6),
        GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () {
            HapticsEngine.fire(Hx.tap);
            onAction();
          },
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 8.5, vertical: 3),
            decoration: BoxDecoration(
              color: catColor.withValues(alpha: darkPlayer ? 0.24 : 0.16),
              borderRadius: BorderRadius.circular(99),
              border: Border.all(
                color: catColor.withValues(alpha: 0.52),
                width: 0.8,
              ),
            ),
            child: Text(
              n.manualPrompt ? 'Skip' : 'Undo',
              style: TextStyle(
                color: darkPlayer ? Colors.white : catColor,
                fontSize: 11.0,
                fontWeight: FontWeight.w700,
                letterSpacing: -0.1,
                decoration: TextDecoration.none,
              ),
            ),
          ),
        ),
      ],
    );

    final key = ValueKey('sb_${n.uuid}_${n.manualPrompt}_${n.label}');
    final Widget pill = darkPlayer
        ? _PlayerLiquidGlass(
            radius: 99,
            elevated: true,
            padding: const EdgeInsets.fromLTRB(9, 4, 4, 4),
            child: content,
          )
        : GlassSurface(
            variant: GlassVariant.liquid,
            radius: 99,
            padding: const EdgeInsets.fromLTRB(9, 4, 4, 4),
            child: content,
          );

    if (onDismiss == null) {
      return KeyedSubtree(key: key, child: pill);
    }
    return _SwipeDismissToastPill(
      key: key,
      onDismiss: onDismiss!,
      child: pill,
    );
  }
}

/// 1:1 finger-tracking swipe-to-dismiss wrapper (left, right, or down) with
/// spring snap-back on release and zero accidental close button next to Undo.
class _SwipeDismissToastPill extends StatefulWidget {
  final VoidCallback onDismiss;
  final Widget child;

  const _SwipeDismissToastPill({
    super.key,
    required this.onDismiss,
    required this.child,
  });

  @override
  State<_SwipeDismissToastPill> createState() => _SwipeDismissToastPillState();
}

class _SwipeDismissToastPillState extends State<_SwipeDismissToastPill>
    with SingleTickerProviderStateMixin {
  late final AnimationController _snapCtrl;
  Offset _offset = Offset.zero;
  Offset _snapFrom = Offset.zero;
  bool _dismissed = false;

  @override
  void initState() {
    super.initState();
    _snapCtrl = AnimationController.unbounded(vsync: this, value: 1.0)
      ..addListener(() {
        if (!mounted) return;
        final t = _snapCtrl.value;
        setState(() {
          _offset = Offset.lerp(_snapFrom, Offset.zero, t) ?? Offset.zero;
        });
      });
  }

  @override
  void dispose() {
    _snapCtrl.dispose();
    super.dispose();
  }

  void _onPanUpdate(DragUpdateDetails d) {
    if (_dismissed) return;
    _snapCtrl.stop();
    setState(() {
      final nx = _offset.dx + d.delta.dx;
      final ny = (_offset.dy + d.delta.dy).clamp(-10.0, 90.0);
      _offset = Offset(nx, ny);
    });
  }

  void _onPanEnd(DragEndDetails d) {
    if (_dismissed) return;
    final vx = d.velocity.pixelsPerSecond.dx;
    final vy = d.velocity.pixelsPerSecond.dy;
    final shouldDismiss = _offset.dx.abs() > 42.0 ||
        vx.abs() > 380.0 ||
        _offset.dy > 34.0 ||
        vy > 360.0;
    if (shouldDismiss) {
      _dismissed = true;
      HapticsEngine.fire(Hx.tick);
      widget.onDismiss();
      return;
    }
    _snapFrom = _offset;
    _snapCtrl.value = 0.0;
    _snapCtrl.animateWith(SpringSimulation(AurexMotion.springFluid, 0.0, 1.0, 0.0));
  }

  @override
  Widget build(BuildContext context) {
    final dist = (_offset.dx.abs() + _offset.dy.clamp(0.0, 90.0)).clamp(0.0, 120.0);
    final opacity = (1.0 - (dist / 135.0)).clamp(0.25, 1.0);
    return GestureDetector(
      behavior: HitTestBehavior.translucent,
      onPanUpdate: _onPanUpdate,
      onPanEnd: _onPanEnd,
      child: Transform.translate(
        offset: _offset,
        child: Opacity(
          opacity: opacity,
          child: widget.child,
        ),
      ),
    );
  }
}

/// Compact Liquid Glass floating panel matching Aurex Browser chrome.
class _LiquidFloatingPanel extends StatelessWidget {
  final Widget child;
  final double width;

  const _LiquidFloatingPanel({required this.child, this.width = 240});

  @override
  Widget build(BuildContext context) {
    final maxW = (MediaQuery.sizeOf(context).width - 24).clamp(192.0, width);
    return RepaintBoundary(
      child: _PlayerLiquidGlass(
        width: maxW,
        radius: 20,
        padding: const EdgeInsets.fromLTRB(10, 10, 10, 10),
        elevated: true,
        child: child,
      ),
    );
  }
}

class _PanelHeader extends StatelessWidget {
  final String title;
  final String subtitle;
  final AppleIconData icon;
  final Color accent;
  final VoidCallback? onBack;
  final VoidCallback onClose;

  const _PanelHeader({
    required this.title,
    required this.subtitle,
    required this.icon,
    required this.accent,
    this.onBack,
    required this.onClose,
  });

  static const _textShadows = [Shadow(color: Color(0x66000000), blurRadius: 4, offset: Offset(0, 1))];

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: Row(
        children: [
          if (onBack != null) ...[
            GlowPress(
              onTap: onBack!,
              radius: 13,
              haptic: false,
              child: Container(
                width: 28,
                height: 28,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: Colors.black.withValues(alpha: 0.26),
                  border: Border.all(color: Colors.white.withValues(alpha: 0.22), width: 0.8),
                ),
                alignment: Alignment.center,
                child: const AppleIcon(AppleIcons.arrowBack, size: 15, color: Colors.white),
              ),
            ),
            const SizedBox(width: 8),
          ] else ...[
            Container(
              width: 30,
              height: 30,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(9),
                color: accent.withValues(alpha: 0.28),
                border: Border.all(color: accent.withValues(alpha: 0.52), width: 0.8),
              ),
              alignment: Alignment.center,
              child: AppleIcon(icon, size: 15, color: Color.lerp(accent, Colors.white, 0.45)!),
            ),
            const SizedBox(width: 9),
          ],
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    color: Colors.white,
                    fontSize: 13.5,
                    fontWeight: FontWeight.w700,
                    letterSpacing: -0.15,
                    shadows: _textShadows,
                  ),
                ),
                if (subtitle.isNotEmpty)
                  Text(
                    subtitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: Colors.white.withValues(alpha: 0.82),
                      fontSize: 11,
                      fontWeight: FontWeight.w500,
                      shadows: _textShadows,
                    ),
                  ),
              ],
            ),
          ),
          const SizedBox(width: 6),
          GlowPress(
            onTap: onClose,
            radius: 13,
            haptic: false,
            child: Container(
              width: 26,
              height: 26,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: Colors.black.withValues(alpha: 0.26),
                border: Border.all(color: Colors.white.withValues(alpha: 0.22), width: 0.8),
              ),
              alignment: Alignment.center,
              child: AppleIcon(AppleIcons.close, size: 12, color: Colors.white.withValues(alpha: 0.92)),
            ),
          ),
        ],
      ),
    );
  }
}

class _PanelOptionChip extends StatelessWidget {
  final String label;
  final String tag;
  final bool selected;
  final Color accent;
  final VoidCallback onTap;

  const _PanelOptionChip({
    required this.label,
    this.tag = '',
    required this.selected,
    required this.accent,
    required this.onTap,
  });

  static const _chipShadows = [Shadow(color: Color(0x55000000), blurRadius: 3, offset: Offset(0, 1))];

  @override
  Widget build(BuildContext context) {
    final brightAccent = Color.lerp(accent, Colors.white, 0.45)!;
    return GlowPress(
      onTap: onTap,
      radius: 13,
      haptic: false,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 8),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(13),
          gradient: selected
              ? LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    accent.withValues(alpha: 0.46),
                    accent.withValues(alpha: 0.24),
                  ],
                )
              : null,
          color: selected ? null : Colors.black.withValues(alpha: 0.24),
          border: Border.all(
            color: selected
                ? accent.withValues(alpha: 0.78)
                : Colors.white.withValues(alpha: 0.18),
            width: selected ? 1.0 : 0.75,
          ),
        ),
        child: Row(
          children: [
            Expanded(
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: Colors.white,
                  fontSize: 12.5,
                  fontWeight: selected ? FontWeight.w700 : FontWeight.w600,
                  shadows: _chipShadows,
                ),
              ),
            ),
            if (tag.isNotEmpty) ...[
              const SizedBox(width: 4),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(6),
                  color: selected
                      ? brightAccent.withValues(alpha: 0.26)
                      : Colors.black.withValues(alpha: 0.28),
                ),
                child: Text(
                  tag,
                  style: TextStyle(
                    color: selected ? brightAccent : Colors.white.withValues(alpha: 0.88),
                    fontSize: 9.5,
                    fontWeight: FontWeight.w700,
                    letterSpacing: 0.2,
                  ),
                ),
              ),
            ],
            if (selected) ...[
              const SizedBox(width: 4),
              AppleIcon(AppleIcons.check, size: 12, color: brightAccent),
            ],
          ],
        ),
      ),
    );
  }
}

class _MoreMenuRow extends StatelessWidget {
  final AppleIconData icon;
  final String title;
  final String? value;
  final bool active;
  final Color accent;
  final bool chevron;
  final VoidCallback onTap;

  const _MoreMenuRow({
    required this.icon,
    required this.title,
    this.value,
    this.active = false,
    required this.accent,
    this.chevron = false,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final brightAccent = Color.lerp(accent, Colors.white, 0.36)!;
    return GlowPress(
      onTap: onTap,
      radius: 11,
      haptic: false,
      child: Container(
        height: 36,
        padding: const EdgeInsets.symmetric(horizontal: 9),
        decoration: active
            ? BoxDecoration(
                borderRadius: BorderRadius.circular(11),
                color: accent.withValues(alpha: 0.24),
                border: Border.all(color: accent.withValues(alpha: 0.48), width: 0.7),
              )
            : null,
        child: Row(
          children: [
            AppleIcon(icon, size: 16, color: active ? brightAccent : Colors.white.withValues(alpha: 0.90)),
            const SizedBox(width: 9),
            Expanded(
              child: Text(
                title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: Colors.white,
                  fontSize: 12.5,
                  fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                ),
              ),
            ),
            if (value != null && value!.isNotEmpty) ...[
              const SizedBox(width: 6),
              Text(
                value!,
                style: TextStyle(
                  color: active ? brightAccent : Colors.white.withValues(alpha: 0.62),
                  fontSize: 11.5,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ],
            if (chevron) ...[
              const SizedBox(width: 4),
              AppleIcon(AppleIcons.chevronRight, size: 15, color: Colors.white.withValues(alpha: 0.50)),
            ],
          ],
        ),
      ),
    );
  }
}

/// THE SINGLE UNIFIED AUREX VIDEO PLAYER HUD
/// Ported 1:1 from `Aurex-browser-old/PlayerActivity.kt` so local, online ExoPlayer,
/// and inline web playback share 100% identical touch response, gestures, haptics,
/// buttons, animations, panels, lock/unlock-in-place, Night mode, and Sleep timer.
class AurexUnifiedPlayerHud extends StatefulWidget {
  final String title;
  final bool playing;
  final bool ended;
  final bool buffering;
  final int positionMs;
  final int bufferedMs;
  final int durationMs;
  final ValueListenable<PlayerProgressSnapshot>? progressListenable;
  final double speed;
  final int aspectMode; // 0 = Fit, 1 = Crop, 2 = Fill
  final bool isLocal;
  final bool secure;
  final Color accent;
  final PlayerConfig config;

  // Playlist / Next / Prev
  final bool hasPrev;
  final bool hasNext;
  final VoidCallback? onPrev;
  final VoidCallback? onNext;

  // Core playback callbacks
  final VoidCallback onTogglePlay;
  final ValueChanged<int> onSeekToMs;
  final ValueChanged<int> onSeekByMs;
  final void Function(double speed, {required bool persist}) onSetSpeed;
  final ValueChanged<int> onSetAspectMode;
  final VoidCallback onToggleOrientation;
  final VoidCallback onClose;
  final VoidCallback? onMinimizeToMiniPip;
  final VoidCallback? onEnterSystemPip;
  final VoidCallback? onDownload;
  final VoidCallback? onOpenNative4k;
  final ValueChanged<double>? onZoomChanged;
  final VoidCallback? onSleepTimerExpired;

  // Tracks & Panels
  final String activeQualityLabel;
  final bool loadingQualities;
  final List<PlayerQualityChoice> qualityOptions;
  final ValueChanged<PlayerQualityChoice> onSelectQuality;
  final VoidCallback? onOpenQualityPanel;

  final String activeAudioLabel;
  final List<PlayerTrackChoice> audioOptions;
  final ValueChanged<PlayerTrackChoice>? onSelectAudio;
  final VoidCallback? onOpenAudioPanel;

  final bool captionsOn;
  final List<PlayerTrackChoice> subtitleOptions;
  final ValueChanged<PlayerTrackChoice?>? onSelectSubtitle;
  final VoidCallback? onOpenSubtitlesPanel;
  final VoidCallback? onPickSubtitleFile;
  final int subSizeIdx;
  final int subColorIdx;
  final int subBgIdx;
  final int subPosIdx;
  final bool subBold;
  final int subOffsetMs;
  final void Function(int sizeIdx, int colorIdx, int bgIdx, int posIdx, bool bold)? onSubtitleStyleChanged;
  final ValueChanged<int>? onSubtitleOffsetChanged;

  // Optional custom overlay (e.g., external subtitle cues or error card)
  final Widget? subtitleOverlay;
  final String? errorText;
  final bool recovering;
  final VoidCallback? onRetry;
  final VoidCallback? onOpenInBrowser;

  // SponsorBlock seekbar segments & toast
  final List<SbSegment> sponsorSegments;
  final SbSkipNotice? sponsorNotice;
  final VoidCallback? onSponsorNoticeAction;
  final VoidCallback? onSponsorNoticeDismiss;

  // External visibility/back hooks
  final ValueChanged<bool>? onControlsVisibleChanged;
  final ValueChanged<bool>? onLockedChanged;

  const AurexUnifiedPlayerHud({
    super.key,
    required this.title,
    required this.playing,
    this.ended = false,
    required this.buffering,
    required this.positionMs,
    this.bufferedMs = 0,
    required this.durationMs,
    this.progressListenable,
    required this.speed,
    required this.aspectMode,
    required this.isLocal,
    this.secure = false,
    required this.accent,
    required this.config,
    this.hasPrev = false,
    this.hasNext = false,
    this.onPrev,
    this.onNext,
    required this.onTogglePlay,
    required this.onSeekToMs,
    required this.onSeekByMs,
    required this.onSetSpeed,
    required this.onSetAspectMode,
    required this.onToggleOrientation,
    required this.onClose,
    this.onMinimizeToMiniPip,
    this.onEnterSystemPip,
    this.onDownload,
    this.onOpenNative4k,
    this.onZoomChanged,
    this.onSleepTimerExpired,
    required this.activeQualityLabel,
    this.loadingQualities = false,
    required this.qualityOptions,
    required this.onSelectQuality,
    this.onOpenQualityPanel,
    this.activeAudioLabel = 'Default',
    this.audioOptions = const [],
    this.onSelectAudio,
    this.onOpenAudioPanel,
    this.captionsOn = false,
    this.subtitleOptions = const [],
    this.onSelectSubtitle,
    this.onOpenSubtitlesPanel,
    this.onPickSubtitleFile,
    this.subSizeIdx = 1,
    this.subColorIdx = 0,
    this.subBgIdx = 0,
    this.subPosIdx = 1,
    this.subBold = true,
    this.subOffsetMs = 0,
    this.onSubtitleStyleChanged,
    this.onSubtitleOffsetChanged,
    this.subtitleOverlay,
    this.errorText,
    this.recovering = false,
    this.onRetry,
    this.onOpenInBrowser,
    this.sponsorSegments = const [],
    this.sponsorNotice,
    this.onSponsorNoticeAction,
    this.onSponsorNoticeDismiss,
    this.onControlsVisibleChanged,
    this.onLockedChanged,
  });

  @override
  State<AurexUnifiedPlayerHud> createState() => AurexUnifiedPlayerHudState();
}

class AurexUnifiedPlayerHudState extends State<AurexUnifiedPlayerHud>
    with TickerProviderStateMixin {
  // Exact PlayerActivity.kt Cinema bloom (175ms EaseApple, 0.962 -> 1.0)
  late final AnimationController _bloomCtrl;
  // Unified LiquidFloatingWindow panel controller (exact match to browser 3-dot menu)
  late final AnimationController _panelCtrl;
  late final Animation<double> _panelOpacity;
  final ValueNotifier<bool> _panelShown = ValueNotifier<bool>(false);
  AurexPlayerPanel _renderedPanel = AurexPlayerPanel.none;
  bool _panelIsBottom = false;

  // Controls & Panels
  bool _controlsVisible = true;
  bool _barsMounted = true;
  Timer? _barsUnmountTimer;
  bool _rotating = false;
  bool _locked = false;
  bool _lockHintVisible = false;
  bool _lockOrbMounted = false;
  Timer? _lockOrbUnmountTimer;
  Offset? _lockAt;
  final GlobalKey _lockBtnKey = GlobalKey();
  final GlobalKey _rootKey = GlobalKey();

  AurexPlayerPanel _panel = AurexPlayerPanel.none;
  bool _panelOpenedFromMore = false;
  int _subsTab = 0; // 0 = Tracks, 1 = Style
  bool _showRemaining = false;
  bool _nightMode = false;

  // Sleep timer
  int _sleepMinutes = 0;
  DateTime? _sleepEndsAt;
  Timer? _sleepTimer;

  // Scrubbing & Zoom
  double? _scrubMs;
  double _zoom = 1.0;

  // Brightness & Volume state
  double _brightness = 0.64;
  double _volume = 0.65;
  bool _brightnessLoaded = false;

  // Top-center HUD pill & Double-tap side seek pill
  String? _hudMessage;
  bool _hudPillMounted = false;
  Timer? _hudTimer;
  Timer? _hudUnmountTimer;
  int _dblTapSide = 0; // -1 left, 1 right, 0 none
  bool _dblTapMounted = false;
  int _dblTapLastSide = 1; // sticky side during smooth exit
  int _dblTapAccSec = 0;
  int _dblTapLastAccSec = 10; // sticky value during smooth exit
  Timer? _dblTapClearTimer;
  Timer? _dblTapUnmountTimer;
  late final AnimationController _dblTapPulseCtrl;

  Timer? _autoHideTimer;
  Timer? _lockHintTimer;

  // Raw zero-delay pointer state machine (orientation-normalized for portrait & landscape)
  final Map<int, Offset> _pointers = {};
  Offset _downPos = Offset.zero;
  Offset _lockPos = Offset.zero;
  bool _downInEdge = false;
  int _gestureMode = 0; // 0 none, 1 h-seek, 2 brightness, 3 volume, 4 pinch
  int _gestureGen = 0;
  int _startSeekMs = 0;
  int _previewSeekMs = 0;
  int _lastSeekStep = -999999;
  double _startBrightness = 0.64;
  double _startVolume = 0.65;
  int _lastLevelStep = -1;
  double _pinchStartDist = 0.0;
  double _pinchStartZoom = 1.0;
  int _lastZoomStep = -1;

  // Zero-delay tap & double-tap tracking
  int _lastTapAtMs = 0;
  double _lastTapX = -999.0;
  bool _controlsBeforeFirstTap = true;

  // Hold speed
  Timer? _holdTimer;
  bool _holdActive = false;
  double _preHoldSpeed = 1.0;

  bool? _lastLandscape;

  /// Allows parent `PopScope` to close an open panel or warn when locked.
  bool handleBackPress() {
    if (_panel != AurexPlayerPanel.none) {
      _closePanel();
      return true;
    }
    if (_locked) {
      HapticsEngine.fire(Hx.warn);
      _showLockHint();
      return true;
    }
    return false;
  }

  @override
  void initState() {
    super.initState();
    _bloomCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 175),
    )..forward();
    _dblTapPulseCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 260),
    );
    _panelCtrl = AnimationController.unbounded(vsync: this, value: 0.0)
      ..addListener(() {
        if (_panelCtrl.value <= 0.01 && (_panel == AurexPlayerPanel.none || _locked) && _panelShown.value && mounted) {
          _panelShown.value = false;
        }
      });
    _panelOpacity = _ClampedHudAnimation(_panelCtrl);
    _loadInitialLevels();
    _armAutoHide();
  }

  @override
  void didUpdateWidget(covariant AurexUnifiedPlayerHud oldWidget) {
    super.didUpdateWidget(oldWidget);
    final justEnded = !oldWidget.ended && widget.ended;
    final startedPlaying = !oldWidget.playing && widget.playing;
    final finishedBuffering = oldWidget.buffering && !widget.buffering && widget.playing;
    if (justEnded) {
      _autoHideTimer?.cancel();
      if (!_locked && !_controlsVisible) {
        _setControlsVisible(true);
      }
    } else if ((startedPlaying || finishedBuffering) && _controlsVisible) {
      _armAutoHide();
    } else if (oldWidget.playing && !widget.playing) {
      _autoHideTimer?.cancel();
    }
  }

  void _syncPanelAnim() {
    final open = _panel != AurexPlayerPanel.none && !_locked;
    final reduced = (MediaQuery.maybeDisableAnimationsOf(context) ?? false) ||
        AurexPerfTier.instance.reducedMotion ||
        AurexPerfTier.instance.lightGpu;
    if (open) {
      _renderedPanel = _panel;
      _panelIsBottom = _panel == AurexPlayerPanel.speed || _panel == AurexPlayerPanel.quality;
      _panelShown.value = true;
      _panelCtrl.stop();
      if (reduced) {
        _panelCtrl.animateTo(
          1.0,
          duration: const Duration(milliseconds: 95),
          curve: AurexMotion.easeOutStrong,
        );
      } else {
        _panelCtrl.animateWith(SpringSimulation(AurexMotion.springBloom, _panelCtrl.value, 1.0, 0.0));
      }
    } else if (_panelShown.value) {
      _panelCtrl.stop();
      _panelCtrl.animateTo(
        0.0,
        duration: reduced ? const Duration(milliseconds: 95) : const Duration(milliseconds: 160),
        curve: AurexMotion.easeExit,
      );
    }
  }

  Future<void> _loadInitialLevels() async {
    if (_brightnessLoaded) return;
    _brightnessLoaded = true;
    final cfg = widget.config;
    final savedB = cfg.brightnessFor(widget.secure);
    if (cfg.rememberBrightness && savedB >= 0.02) {
      _brightness = savedB.clamp(0.02, 1.0);
    } else {
      final liveB = await NativeBridge.getWindowBrightness();
      if (mounted) _brightness = liveB.clamp(0.02, 1.0);
    }
    final savedV = cfg.volumeFor(widget.secure);
    if (cfg.rememberVolume && savedV >= 0.0) {
      _volume = savedV.clamp(0.0, 1.0);
    } else {
      final liveV = await NativeBridge.getMediaVolume();
      if (mounted) _volume = liveV.clamp(0.0, 1.0);
    }
  }

  void _refreshLiveLevelsForGesture(int gen) {
    NativeBridge.getMediaVolume().then((liveV) {
      if (!mounted || gen != _gestureGen) return;
      final v = liveV.clamp(0.0, 1.0);
      _volume = v;
      if (_gestureMode == 0) {
        _startVolume = v;
      }
    });
    NativeBridge.getWindowBrightness().then((liveB) {
      if (!mounted || gen != _gestureGen) return;
      final b = liveB.clamp(0.02, 1.0);
      _brightness = b;
      if (_gestureMode == 0) {
        _startBrightness = b;
      }
    });
  }

  @override
  void dispose() {
    _bloomCtrl.dispose();
    _dblTapPulseCtrl.dispose();
    _panelCtrl.dispose();
    _panelShown.dispose();
    _autoHideTimer?.cancel();
    _barsUnmountTimer?.cancel();
    _hudTimer?.cancel();
    _hudUnmountTimer?.cancel();
    _dblTapClearTimer?.cancel();
    _dblTapUnmountTimer?.cancel();
    _lockHintTimer?.cancel();
    _lockOrbUnmountTimer?.cancel();
    _holdTimer?.cancel();
    _sleepTimer?.cancel();
    super.dispose();
  }

  void _syncBarsMounted(bool visible) {
    _barsUnmountTimer?.cancel();
    if (visible) {
      _barsMounted = true;
    } else {
      _barsUnmountTimer = Timer(const Duration(milliseconds: 220), () {
        if (mounted && !(_controlsVisible && !_locked && !_rotating)) {
          setState(() => _barsMounted = false);
        }
      });
    }
  }

  void _scheduleHudUnmount() {
    _hudUnmountTimer?.cancel();
    _hudUnmountTimer = Timer(const Duration(milliseconds: 200), () {
      if (mounted && _hudMessage == null) {
        setState(() => _hudPillMounted = false);
      }
    });
  }

  void _scheduleLockOrbUnmount() {
    _lockOrbUnmountTimer?.cancel();
    _lockOrbUnmountTimer = Timer(const Duration(milliseconds: 200), () {
      if (mounted && !_lockHintVisible) {
        setState(() => _lockOrbMounted = false);
      }
    });
  }

  void _setControlsVisible(bool visible) {
    if (_controlsVisible == visible) return;
    setState(() {
      _controlsVisible = visible;
      _syncBarsMounted(visible && !_locked && !_rotating);
    });
    widget.onControlsVisibleChanged?.call(visible);
  }

  void _armAutoHide() {
    _autoHideTimer?.cancel();
    if (_panel != AurexPlayerPanel.none || _locked || _scrubMs != null) return;
    _autoHideTimer = Timer(const Duration(milliseconds: kPlayerAutoHideMs), () {
      if (mounted &&
          widget.playing &&
          _controlsVisible &&
          _panel == AurexPlayerPanel.none &&
          _scrubMs == null &&
          !_locked &&
          !_holdActive) {
        _setControlsVisible(false);
      }
    });
  }

  void _showHud(String text, {int durationMs = 1100}) {
    _hudTimer?.cancel();
    _hudUnmountTimer?.cancel();
    setState(() {
      _hudMessage = text;
      _hudPillMounted = true;
    });
    if (durationMs > 0) {
      _hudTimer = Timer(Duration(milliseconds: durationMs), () {
        if (mounted) {
          setState(() => _hudMessage = null);
          _scheduleHudUnmount();
        }
      });
    }
  }

  void _clearHudAfter(int ms) {
    _hudTimer?.cancel();
    if (ms <= 0) {
      if (_hudMessage != null) {
        setState(() => _hudMessage = null);
        _scheduleHudUnmount();
      }
      return;
    }
    _hudTimer = Timer(Duration(milliseconds: ms), () {
      if (mounted) {
        setState(() => _hudMessage = null);
        _scheduleHudUnmount();
      }
    });
  }

  void _showLockHint() {
    _lockHintTimer?.cancel();
    _lockOrbUnmountTimer?.cancel();
    setState(() {
      _lockHintVisible = true;
      _lockOrbMounted = true;
    });
    _lockHintTimer = Timer(const Duration(milliseconds: 2500), () {
      if (mounted && _locked) {
        setState(() => _lockHintVisible = false);
        _scheduleLockOrbUnmount();
      }
    });
  }

  void _captureLockPosition() {
    final lockBox = _lockBtnKey.currentContext?.findRenderObject() as RenderBox?;
    final rootBox = _rootKey.currentContext?.findRenderObject() as RenderBox?;
    if (lockBox != null && rootBox != null) {
      final globalCenter = lockBox.localToGlobal(lockBox.size.center(Offset.zero));
      _lockAt = rootBox.globalToLocal(globalCenter);
    }
  }

  void _lockScreen() {
    _captureLockPosition();
    HapticsEngine.fire(Hx.toggleOn);
    _autoHideTimer?.cancel();
    _lockOrbUnmountTimer?.cancel();
    setState(() {
      _panel = AurexPlayerPanel.none;
      _locked = true;
      _controlsVisible = false;
      _lockHintVisible = false;
      _lockOrbMounted = false;
      _syncBarsMounted(false);
    });
    _syncPanelAnim();
    widget.onControlsVisibleChanged?.call(false);
    widget.onLockedChanged?.call(true);
    _showHud('Locked', durationMs: 950);
  }

  void _unlockScreen() {
    HapticsEngine.fire(Hx.toggleOff);
    _lockHintTimer?.cancel();
    _lockOrbUnmountTimer?.cancel();
    setState(() {
      _locked = false;
      _lockHintVisible = false;
      _lockOrbMounted = false;
      _controlsVisible = true;
      _syncBarsMounted(true);
    });
    widget.onControlsVisibleChanged?.call(true);
    widget.onLockedChanged?.call(false);
    _showHud('Unlocked', durationMs: 950);
    _armAutoHide();
  }

  void _cycleAspect(bool isLandscape) {
    HapticsEngine.fire(Hx.tick);
    final next = (widget.aspectMode + 1) % 3;
    if (_zoom != 1.0) {
      _zoom = 1.0;
      widget.onZoomChanged?.call(1.0);
    }
    widget.onSetAspectMode(next);
    unawaited(PlayerPrefsEngine.instance.saveAspect(next, isLandscape: isLandscape, privateMode: widget.secure));
    _showHud(kPlayerAspectLabels[next], durationMs: 950);
    _armAutoHide();
  }

  Future<void> _performSmoothRotate() async {
    if (_rotating) return;
    HapticsEngine.fire(Hx.press);
    _autoHideTimer?.cancel();
    setState(() {
      _rotating = true;
      _panel = AurexPlayerPanel.none;
      _controlsVisible = false;
      _syncBarsMounted(false);
    });
    _syncPanelAnim();
    widget.onControlsVisibleChanged?.call(false);
    await Future<void>.delayed(const Duration(milliseconds: 75));
    if (!mounted) return;
    widget.onToggleOrientation();
    Future<void>.delayed(const Duration(milliseconds: 220), () {
      if (mounted) {
        setState(() {
          _rotating = false;
          _controlsVisible = true;
          _syncBarsMounted(true);
        });
        widget.onControlsVisibleChanged?.call(true);
        _armAutoHide();
      }
    });
  }

  void _openPanel(AurexPlayerPanel target, {bool fromMore = false}) {
    if (_panel == target) {
      _closePanel();
      return;
    }
    HapticsEngine.fire(Hx.windowOpen);
    _autoHideTimer?.cancel();
    setState(() {
      _panel = target;
      _panelOpenedFromMore = fromMore;
    });
    _syncPanelAnim();
    if (target == AurexPlayerPanel.quality) {
      widget.onOpenQualityPanel?.call();
    } else if (target == AurexPlayerPanel.audio) {
      widget.onOpenAudioPanel?.call();
    } else if (target == AurexPlayerPanel.subs) {
      _subsTab = 0;
      widget.onOpenSubtitlesPanel?.call();
    }
  }

  void _closePanel() {
    if (_panel == AurexPlayerPanel.none) return;
    HapticsEngine.fire(Hx.windowClose);
    setState(() => _panel = AurexPlayerPanel.none);
    _syncPanelAnim();
    _armAutoHide();
  }

  void _setSleepMinutes(int mins) {
    _sleepTimer?.cancel();
    if (mins <= 0) {
      HapticsEngine.fire(Hx.toggleOff);
      setState(() {
        _sleepMinutes = 0;
        _sleepEndsAt = null;
      });
      _showHud('Sleep timer off', durationMs: 950);
      return;
    }
    HapticsEngine.fire(Hx.toggleOn);
    final endsAt = DateTime.now().add(Duration(minutes: mins));
    setState(() {
      _sleepMinutes = mins;
      _sleepEndsAt = endsAt;
    });
    _showHud('Sleep in ${mins}m', durationMs: 1100);
    _sleepTimer = Timer(Duration(minutes: mins), () {
      if (!mounted) return;
      setState(() {
        _sleepMinutes = 0;
        _sleepEndsAt = null;
      });
      if (widget.playing) {
        widget.onTogglePlay();
      }
      widget.onSleepTimerExpired?.call();
      _showHud('Sleep timer · paused', durationMs: 1800);
    });
  }

  String _sleepRemainingLabel() {
    final end = _sleepEndsAt;
    if (_sleepMinutes <= 0 || end == null) return 'Off';
    final rem = end.difference(DateTime.now()).inMinutes;
    return '${rem.clamp(1, 90)}m left';
  }

  // ── Zero-Delay Raw Pointer State Machine (Portrait & Landscape Optimized) ──

  void _onPointerDown(PointerDownEvent e, Size size, AurexPlayerInsets insets, bool isLandscape) {
    _pointers[e.pointer] = e.localPosition;
    if (_pointers.length == 2) {
      _holdTimer?.cancel();
      if (_holdActive) {
        _holdActive = false;
        widget.onSetSpeed(_preHoldSpeed, persist: false);
      }
      if (_locked || _panel != AurexPlayerPanel.none) return;
      final pts = _pointers.values.toList();
      _pinchStartDist = (pts[0] - pts[1]).distance.clamp(10.0, 4000.0);
      _pinchStartZoom = _zoom;
      _lastZoomStep = (_zoom * 5).round();
      _gestureMode = 4;
      HapticsEngine.fire(Hx.dragStart);
      return;
    }
    if (_pointers.length > 1) return;

    final p = e.localPosition;
    _downPos = p;
    _lockPos = p;
    _gestureMode = 0;
    final gen = ++_gestureGen;
    final edgeX = isLandscape ? math.max(insets.left, 32.0) : 26.0;
    final edgeTop = math.max(insets.top + 8.0, 44.0);
    final edgeBottom = math.max(insets.bottom + 8.0, 48.0);
    _downInEdge = p.dx < edgeX ||
        p.dx > size.width - edgeX ||
        p.dy < edgeTop ||
        p.dy > size.height - edgeBottom;

    if (!_downInEdge && !_locked && _panel == AurexPlayerPanel.none && widget.config.swipeGestures) {
      // Sync live hardware volume & system brightness before gesture locks in
      _refreshLiveLevelsForGesture(gen);
    }

    _holdTimer?.cancel();
    if (!_downInEdge && !_locked && _panel == AurexPlayerPanel.none) {
      _holdTimer = Timer(const Duration(milliseconds: 380), () {
        if (!mounted || _pointers.length != 1 || _gestureMode != 0) return;
        HapticsEngine.fire(Hx.hold);
        _preHoldSpeed = widget.speed;
        _holdActive = true;
        final holdSp = widget.config.holdSpeed;
        widget.onSetSpeed(holdSp, persist: false);
        _showHud(PlayerPrefsEngine.holdSpeedLabel(holdSp), durationMs: 0);
      });
    }
  }

  int get _livePositionMs => widget.progressListenable?.value.positionMs ?? widget.positionMs;
  int get _liveDurationMs => widget.progressListenable?.value.durationMs ?? widget.durationMs;

  void _onPointerMove(PointerMoveEvent e, Size size, bool isLandscape) {
    if (!_pointers.containsKey(e.pointer)) return;
    _pointers[e.pointer] = e.localPosition;

    // 2-finger pinch zoom (1.0 .. 4.0)
    if (_pointers.length == 2 && _gestureMode == 4) {
      final pts = _pointers.values.toList();
      final dist = (pts[0] - pts[1]).distance;
      if (_pinchStartDist > 10.0) {
        final nextZoom = (_pinchStartZoom * (dist / _pinchStartDist)).clamp(1.0, 4.0);
        if ((nextZoom - _zoom).abs() > 0.01) {
          _zoom = nextZoom;
          widget.onZoomChanged?.call(_zoom);
          final step = (_zoom * 5).round();
          if (step != _lastZoomStep) {
            _lastZoomStep = step;
            HapticsEngine.fire((_zoom <= 1.02 || _zoom >= 3.98) ? Hx.threshold : Hx.tick);
          }
          _showHud('${_zoom.toStringAsFixed(1)}×', durationMs: 0);
        }
      }
      return;
    }

    if (_pointers.length != 1 || _downInEdge || _holdActive || _locked || _panel != AurexPlayerPanel.none) {
      return;
    }
    if (!widget.config.swipeGestures) return;

    final liveDur = _liveDurationMs;
    final livePos = _livePositionMs;
    final tx = e.localPosition.dx - _downPos.dx;
    final ty = e.localPosition.dy - _downPos.dy;
    const slop = 16.0;

    if (_gestureMode == 0 && (tx.abs() > slop || ty.abs() > slop)) {
      final absX = tx.abs();
      final absY = ty.abs();
      // Require clear directional intent (prevents diagonal thumb curve in portrait
      // from accidentally triggering horizontal seek instead of vertical level, or vice versa)
      final bool lockHorizontal = liveDur > 0 &&
          ((absX > slop && absX >= absY * 1.25) || (absX > slop * 1.65 && absX > absY));
      final bool lockVertical =
          (absY > slop && absY >= absX * 1.15) || (absY > slop * 1.65 && absY >= absX);

      if (lockHorizontal || lockVertical) {
        _holdTimer?.cancel();
        _lockPos = e.localPosition;
        HapticsEngine.fire(Hx.dragStart);
        if (lockHorizontal) {
          _gestureMode = 1;
          _startSeekMs = livePos;
          _previewSeekMs = livePos;
          _lastSeekStep = _startSeekMs ~/ (liveDur <= 30000 ? 1000 : 2500);
          _autoHideTimer?.cancel();
        } else if (_downPos.dx < size.width * 0.5) {
          _gestureMode = 2;
          _startBrightness = _brightness;
          _lastLevelStep = (_brightness * 20).round();
        } else {
          _gestureMode = 3;
          _startVolume = _volume;
          _lastLevelStep = (_volume * 20).round();
        }
      }
    }

    if (_gestureMode == 0) return;

    // Measure from _lockPos so there is zero jump at gesture start
    final dx = e.localPosition.dx - _lockPos.dx;
    final dy = e.localPosition.dy - _lockPos.dy;
    final shortSide = math.min(size.width, size.height).clamp(300.0, 600.0);

    if (_gestureMode == 1 && liveDur > 0) {
      // Orientation-normalized seek span: consistent dp/sec in portrait & landscape
      final seekSpanPx = isLandscape
          ? size.width.clamp(480.0, 1200.0)
          : (size.width * 1.65).clamp(560.0, 780.0);
      final fullSpanMs = liveDur <= 60000
          ? math.max(liveDur.toDouble(), 15000.0)
          : 90000.0;
      final deltaMs = ((dx / seekSpanPx) * fullSpanMs).round();
      final target = (_startSeekMs + deltaMs).clamp(0, liveDur);
      _previewSeekMs = target;
      final stepUnit = liveDur <= 30000 ? 1000 : 2500;
      final step = target ~/ stepUnit;
      if (step != _lastSeekStep) {
        _lastSeekStep = step;
        HapticsEngine.fire((target <= 0 || target >= liveDur) ? Hx.threshold : Hx.tick);
      }
      final diffSec = ((target - _startSeekMs) / 1000.0).round();
      final sign = diffSec >= 0 ? '+' : '';
      setState(() => _scrubMs = target.toDouble());
      _showHud('${formatPlayerDurationMs(target)}  ($sign${diffSec}s)', durationMs: 0);
    } else if (_gestureMode == 2) {
      // Orientation-normalized vertical travel (~250-300dp for 0->100% in both orientations)
      final vSpan = isLandscape
          ? (size.height * 0.68).clamp(210.0, 320.0)
          : (shortSide * 0.72).clamp(230.0, 340.0);
      final nextB = (_startBrightness - (dy / vSpan)).clamp(0.02, 1.0);
      _brightness = nextB;
      final step = (nextB * 20).round();
      if (step != _lastLevelStep) {
        _lastLevelStep = step;
        HapticsEngine.fire((step <= 0 || step >= 20) ? Hx.threshold : Hx.tick);
      }
      NativeBridge.setWindowBrightness(nextB);
      _showHud('Brightness ${(nextB * 100).round()}%', durationMs: 0);
    } else if (_gestureMode == 3) {
      final vSpan = isLandscape
          ? (size.height * 0.68).clamp(210.0, 320.0)
          : (shortSide * 0.72).clamp(230.0, 340.0);
      final nextV = (_startVolume - (dy / vSpan)).clamp(0.0, 1.0);
      _volume = nextV;
      final step = (nextV * 20).round();
      if (step != _lastLevelStep) {
        _lastLevelStep = step;
        HapticsEngine.fire((step <= 0 || step >= 20) ? Hx.threshold : Hx.tick);
      }
      NativeBridge.setMediaVolume(nextV);
      _showHud('Volume ${(nextV * 100).round()}%', durationMs: 0);
    }
  }

  void _onPointerUp(PointerEvent e, Size size, {bool cancelled = false}) {
    _pointers.remove(e.pointer);
    _holdTimer?.cancel();

    if (_holdActive) {
      _holdActive = false;
      HapticsEngine.fire(Hx.dragEnd);
      widget.onSetSpeed(_preHoldSpeed, persist: false);
      _clearHudAfter(0);
      return;
    }

    if (_pointers.isNotEmpty) return;

    if (_gestureMode == 1) {
      final target = _previewSeekMs;
      _gestureMode = 0;
      HapticsEngine.fire(Hx.dragEnd);
      setState(() => _scrubMs = null);
      widget.onSeekToMs(target);
      _clearHudAfter(420);
      _armAutoHide();
      return;
    }
    if (_gestureMode == 2) {
      _gestureMode = 0;
      HapticsEngine.fire(Hx.dragEnd);
      unawaited(PlayerPrefsEngine.instance.saveBrightnessIfEnabled(_brightness, privateMode: widget.secure));
      _clearHudAfter(750);
      return;
    }
    if (_gestureMode == 3) {
      _gestureMode = 0;
      HapticsEngine.fire(Hx.dragEnd);
      unawaited(PlayerPrefsEngine.instance.saveVolumeIfEnabled(_volume, privateMode: widget.secure));
      _clearHudAfter(750);
      return;
    }
    if (_gestureMode == 4) {
      _gestureMode = 0;
      HapticsEngine.fire(Hx.dragEnd);
      _clearHudAfter(750);
      return;
    }

    if (cancelled || _downInEdge) return;

    // ZERO-DELAY SINGLE TAP / SEAMLESS DOUBLE TAP (exact PlayerActivity.kt logic)
    if (_locked) {
      HapticsEngine.fire(Hx.tick);
      if (_lockHintVisible) {
        _lockHintTimer?.cancel();
        setState(() => _lockHintVisible = false);
        _scheduleLockOrbUnmount();
      } else {
        _showLockHint();
      }
      return;
    }

    if (_panel != AurexPlayerPanel.none) {
      _closePanel();
      return;
    }

    final now = DateTime.now().millisecondsSinceEpoch;
    final dx = e.localPosition.dx;
    if (now - _lastTapAtMs <= 280 && (dx - _lastTapX).abs() < 140.0) {
      // Double tap detected! Restore controlsVisible to pre-first-tap state seamlessly.
      _lastTapAtMs = now;
      _lastTapX = dx;
      _setControlsVisible(_controlsBeforeFirstTap);
      if (_controlsBeforeFirstTap) _armAutoHide();
      HapticsEngine.fire(Hx.tap);

      final side = dx < size.width * 0.5 ? -1 : 1;
      final stepSec = widget.config.doubleTapSeekSec;
      final nextAcc = (_dblTapSide == side) ? (_dblTapAccSec + stepSec) : stepSec;
      _dblTapUnmountTimer?.cancel();
      setState(() {
        _dblTapSide = side;
        _dblTapMounted = true;
        _dblTapLastSide = side;
        _dblTapAccSec = nextAcc;
        _dblTapLastAccSec = nextAcc;
      });
      _dblTapPulseCtrl.forward(from: 0.0);
      widget.onSeekByMs(side * stepSec * 1000);
      _dblTapClearTimer?.cancel();
      _dblTapClearTimer = Timer(const Duration(milliseconds: 760), () {
        if (mounted) {
          setState(() {
            _dblTapSide = 0;
            _dblTapAccSec = 0;
          });
          _dblTapUnmountTimer?.cancel();
          _dblTapUnmountTimer = Timer(const Duration(milliseconds: 230), () {
            if (mounted && _dblTapSide == 0) {
              setState(() => _dblTapMounted = false);
            }
          });
        }
      });
    } else {
      // Instant single tap (0ms latency!)
      _controlsBeforeFirstTap = _controlsVisible;
      _lastTapAtMs = now;
      _lastTapX = dx;
      HapticsEngine.fire(Hx.tick);
      final nextVis = !_controlsVisible;
      _setControlsVisible(nextVis);
      if (nextVis) {
        _armAutoHide();
      } else {
        _autoHideTimer?.cancel();
      }
    }
  }

  // ── Unified Floating Panels (SPEED, QUALITY, AUDIO, SUBS, SLEEP, MORE) ────

  Widget _buildActivePanel(AurexPlayerPanel panel, bool isLandscape, {bool includeFitLock = false}) {
    final accent = widget.accent;
    switch (panel) {
      case AurexPlayerPanel.none:
        return const SizedBox.shrink();

      case AurexPlayerPanel.speed:
        final canDec = widget.speed > kPlayerSpeedMin + 0.01;
        final canInc = widget.speed < kPlayerSpeedMax - 0.01;
        final isNotNormal = (widget.speed - 1.0).abs() > 0.01;
        final brightAccent = Color.lerp(accent, Colors.white, 0.32)!;
        return _LiquidFloatingPanel(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _PanelHeader(
                title: 'Playback speed',
                subtitle: 'Step ±0.25x · ${formatPlayerSpeed(widget.speed)}',
                icon: AppleIcons.speed,
                accent: accent,
                onClose: _closePanel,
              ),
              Container(
                padding: const EdgeInsets.all(4),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(14),
                  color: Colors.white.withValues(alpha: 0.09),
                  border: Border.all(color: Colors.white.withValues(alpha: 0.14), width: 0.8),
                ),
                child: Row(
                  children: [
                    if (canDec)
                      GlowPress(
                        onTap: () {
                          HapticsEngine.fire(Hx.tick);
                          widget.onSetSpeed(snapPlayerSpeed(widget.speed - kPlayerSpeedStep), persist: true);
                        },
                        radius: 10,
                        haptic: false,
                        child: Container(
                          width: 34,
                          height: 34,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(10),
                            color: Colors.white.withValues(alpha: 0.13),
                            border: Border.all(color: Colors.white.withValues(alpha: 0.16), width: 0.7),
                          ),
                          alignment: Alignment.center,
                          child: const AppleIcon(AppleIcons.remove, size: 15, color: Colors.white),
                        ),
                      )
                    else
                      Opacity(
                        opacity: 0.34,
                        child: Container(
                          width: 34,
                          height: 34,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(10),
                            color: Colors.white.withValues(alpha: 0.13),
                            border: Border.all(color: Colors.white.withValues(alpha: 0.16), width: 0.7),
                          ),
                          alignment: Alignment.center,
                          child: const AppleIcon(AppleIcons.remove, size: 15, color: Colors.white),
                        ),
                      ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: GlowPress(
                        onTap: isNotNormal
                            ? () {
                                HapticsEngine.fire(Hx.tap);
                                widget.onSetSpeed(1.0, persist: true);
                              }
                            : () {},
                        radius: 10,
                        haptic: false,
                        child: SizedBox(
                          height: 34,
                          child: Center(
                            child: Column(
                              mainAxisAlignment: MainAxisAlignment.center,
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Text(
                                  formatPlayerSpeed(widget.speed),
                                  style: TextStyle(
                                    color: isNotNormal ? brightAccent : Colors.white,
                                    fontSize: 14,
                                    fontWeight: FontWeight.w700,
                                    height: 1.05,
                                  ),
                                ),
                                if (isNotNormal)
                                  Text(
                                    'Tap for 1x',
                                    style: TextStyle(
                                      color: Colors.white.withValues(alpha: 0.56),
                                      fontSize: 8.5,
                                      fontWeight: FontWeight.w500,
                                      height: 1.1,
                                    ),
                                  ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                    const SizedBox(width: 6),
                    if (canInc)
                      GlowPress(
                        onTap: () {
                          HapticsEngine.fire(Hx.tick);
                          widget.onSetSpeed(snapPlayerSpeed(widget.speed + kPlayerSpeedStep), persist: true);
                        },
                        radius: 10,
                        haptic: false,
                        child: Container(
                          width: 34,
                          height: 34,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(10),
                            color: Colors.white.withValues(alpha: 0.13),
                            border: Border.all(color: Colors.white.withValues(alpha: 0.16), width: 0.7),
                          ),
                          alignment: Alignment.center,
                          child: const AppleIcon(AppleIcons.add, size: 15, color: Colors.white),
                        ),
                      )
                    else
                      Opacity(
                        opacity: 0.34,
                        child: Container(
                          width: 34,
                          height: 34,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(10),
                            color: Colors.white.withValues(alpha: 0.13),
                            border: Border.all(color: Colors.white.withValues(alpha: 0.16), width: 0.7),
                          ),
                          alignment: Alignment.center,
                          child: const AppleIcon(AppleIcons.add, size: 15, color: Colors.white),
                        ),
                      ),
                  ],
                ),
              ),
              const SizedBox(height: 7),
              for (var r = 0; r < kPlayerSpeedPresets.length; r += 2) ...[
                if (r > 0) const SizedBox(height: 5),
                Row(
                  children: [
                    Expanded(
                      child: _PanelOptionChip(
                        label: formatPlayerSpeed(kPlayerSpeedPresets[r]),
                        tag: kPlayerSpeedPresets[r] == 1.0 ? 'Normal' : '',
                        selected: (widget.speed - kPlayerSpeedPresets[r]).abs() < 0.01,
                        accent: accent,
                        onTap: () {
                          HapticsEngine.fire(Hx.tap);
                          widget.onSetSpeed(kPlayerSpeedPresets[r], persist: true);
                          _closePanel();
                        },
                      ),
                    ),
                    const SizedBox(width: 5),
                    if (r + 1 < kPlayerSpeedPresets.length)
                      Expanded(
                        child: _PanelOptionChip(
                          label: formatPlayerSpeed(kPlayerSpeedPresets[r + 1]),
                          tag: kPlayerSpeedPresets[r + 1] == 1.0 ? 'Normal' : '',
                          selected: (widget.speed - kPlayerSpeedPresets[r + 1]).abs() < 0.01,
                          accent: accent,
                          onTap: () {
                            HapticsEngine.fire(Hx.tap);
                            widget.onSetSpeed(kPlayerSpeedPresets[r + 1], persist: true);
                            _closePanel();
                          },
                        ),
                      )
                    else
                      const Spacer(),
                  ],
                ),
              ],
            ],
          ),
        );

      case AurexPlayerPanel.quality:
        final maxH = (MediaQuery.sizeOf(context).height - 150).clamp(110.0, 220.0);
        final opts = widget.qualityOptions;
        final autoOpts = opts.where((o) => o.id.toLowerCase() == 'auto' || o.label.toLowerCase() == 'auto').toList();
        final resOpts = opts.where((o) => o.id.toLowerCase() != 'auto' && o.label.toLowerCase() != 'auto').toList();
        return _LiquidFloatingPanel(
          width: 268,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _PanelHeader(
                title: 'Quality',
                subtitle: 'Current · ${widget.activeQualityLabel}',
                icon: AppleIcons.highQuality,
                accent: accent,
                onClose: _closePanel,
              ),
              if (widget.loadingQualities && opts.isEmpty)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 16),
                  child: SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white70),
                  ),
                )
              else
                ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: maxH),
                  child: SingleChildScrollView(
                    physics: const AurexBouncingScrollPhysics(),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        for (var a = 0; a < autoOpts.length; a++) ...[
                          if (a > 0) const SizedBox(height: 5),
                          _PanelOptionChip(
                            label: autoOpts[a].label,
                            tag: autoOpts[a].tag,
                            selected: autoOpts[a].selected,
                            accent: accent,
                            onTap: () {
                              HapticsEngine.fire(Hx.tap);
                              widget.onSelectQuality(autoOpts[a]);
                              _closePanel();
                            },
                          ),
                        ],
                        if (autoOpts.isNotEmpty && resOpts.isNotEmpty) const SizedBox(height: 5),
                        for (var r = 0; r < resOpts.length; r += 2) ...[
                          if (r > 0) const SizedBox(height: 5),
                          Row(
                            children: [
                              Expanded(
                                child: _PanelOptionChip(
                                  label: resOpts[r].label,
                                  tag: resOpts[r].tag,
                                  selected: resOpts[r].selected,
                                  accent: accent,
                                  onTap: () {
                                    HapticsEngine.fire(Hx.tap);
                                    widget.onSelectQuality(resOpts[r]);
                                    _closePanel();
                                  },
                                ),
                              ),
                              const SizedBox(width: 5),
                              if (r + 1 < resOpts.length)
                                Expanded(
                                  child: _PanelOptionChip(
                                    label: resOpts[r + 1].label,
                                    tag: resOpts[r + 1].tag,
                                    selected: resOpts[r + 1].selected,
                                    accent: accent,
                                    onTap: () {
                                      HapticsEngine.fire(Hx.tap);
                                      widget.onSelectQuality(resOpts[r + 1]);
                                      _closePanel();
                                    },
                                  ),
                                )
                              else
                                const Spacer(),
                            ],
                          ),
                        ],
                      ],
                    ),
                  ),
                ),
            ],
          ),
        );

      case AurexPlayerPanel.audio:
        final maxH = (MediaQuery.sizeOf(context).height - 150).clamp(110.0, 220.0);
        return _LiquidFloatingPanel(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _PanelHeader(
                title: 'Audio track',
                subtitle: widget.activeAudioLabel,
                icon: AppleIcons.audiotrack,
                accent: accent,
                onBack: _panelOpenedFromMore
                    ? () {
                        HapticsEngine.fire(Hx.tick);
                        setState(() {
                          _panel = AurexPlayerPanel.more;
                          _renderedPanel = AurexPlayerPanel.more;
                          _panelOpenedFromMore = false;
                          _panelIsBottom = false;
                        });
                      }
                    : null,
                onClose: _closePanel,
              ),
              if (widget.audioOptions.isEmpty)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 10),
                  child: Text(
                    'Default audio track',
                    style: TextStyle(color: Colors.white.withValues(alpha: 0.72), fontSize: 12.5),
                  ),
                )
              else
                ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: maxH),
                  child: SingleChildScrollView(
                    physics: const AurexBouncingScrollPhysics(),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        for (var i = 0; i < widget.audioOptions.length; i++) ...[
                          if (i > 0) const SizedBox(height: 5),
                          _PanelOptionChip(
                            label: widget.audioOptions[i].label,
                            tag: widget.audioOptions[i].detail ?? '',
                            selected: widget.audioOptions[i].selected,
                            accent: accent,
                            onTap: () {
                              HapticsEngine.fire(Hx.tap);
                              widget.onSelectAudio?.call(widget.audioOptions[i]);
                              _closePanel();
                            },
                          ),
                        ],
                      ],
                    ),
                  ),
                ),
            ],
          ),
        );

      case AurexPlayerPanel.subs:
        final maxH = (MediaQuery.sizeOf(context).height - 160).clamp(130.0, 260.0);
        final hasStyle = widget.onSubtitleStyleChanged != null || widget.onSubtitleOffsetChanged != null;
        final activeTrack = widget.captionsOn
            ? widget.subtitleOptions.cast<PlayerTrackChoice?>().firstWhere((o) => o!.selected, orElse: () => null)
            : null;
        final subSubtitle = widget.captionsOn
            ? (activeTrack?.label ?? 'On')
            : 'Off';
        const sizes = ['S', 'M', 'L', 'XL'];
        const colorDots = [Colors.white, Color(0xFFFFE042), Color(0xFF7CE8FF), Color(0xFF5BF58B)];
        const bgs = ['Dark', 'Soft', 'Clear'];
        const positions = ['Low', 'Mid', 'High'];
        final brightAccent = Color.lerp(accent, Colors.white, 0.36)!;
        final offsetNonZero = widget.subOffsetMs != 0;

        Widget compactRow(String label, Widget control) {
          return Row(
            children: [
              SizedBox(
                width: 38,
                child: Text(
                  label,
                  style: TextStyle(
                    color: Colors.white.withValues(alpha: 0.60),
                    fontSize: 10.5,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              const SizedBox(width: 6),
              Expanded(child: control),
            ],
          );
        }

        Widget segmentedStrip({
          required List<String> labels,
          required int selectedIndex,
          required ValueChanged<int> onSelect,
        }) {
          return Container(
            height: 28,
            padding: const EdgeInsets.all(2),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(9),
              color: Colors.black.withValues(alpha: 0.24),
              border: Border.all(color: Colors.white.withValues(alpha: 0.13), width: 0.7),
            ),
            child: Row(
              children: [
                for (var i = 0; i < labels.length; i++) ...[
                  if (i > 0) const SizedBox(width: 2),
                  Expanded(
                    child: GlowPress(
                      onTap: () {
                        HapticsEngine.fire(Hx.tick);
                        onSelect(i);
                      },
                      radius: 7,
                      haptic: false,
                      child: AnimatedContainer(
                        duration: const Duration(milliseconds: 140),
                        curve: AurexMotion.easeApple,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(7),
                          color: selectedIndex == i ? accent.withValues(alpha: 0.42) : Colors.transparent,
                          border: selectedIndex == i
                              ? Border.all(color: accent.withValues(alpha: 0.74), width: 0.75)
                              : null,
                        ),
                        alignment: Alignment.center,
                        child: Text(
                          labels[i],
                          maxLines: 1,
                          style: TextStyle(
                            color: selectedIndex == i ? Colors.white : Colors.white.withValues(alpha: 0.72),
                            fontSize: 10.5,
                            fontWeight: selectedIndex == i ? FontWeight.w700 : FontWeight.w600,
                          ),
                        ),
                      ),
                    ),
                  ),
                ],
              ],
            ),
          );
        }

        return _LiquidFloatingPanel(
          width: 244,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _PanelHeader(
                title: 'Subtitles',
                subtitle: subSubtitle,
                icon: AppleIcons.closedCaption,
                accent: accent,
                onClose: _closePanel,
              ),
              if (hasStyle) ...[
                Container(
                  padding: const EdgeInsets.all(2.5),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(10),
                    color: Colors.black.withValues(alpha: 0.26),
                    border: Border.all(color: Colors.white.withValues(alpha: 0.14), width: 0.7),
                  ),
                  child: Row(
                    children: [
                      for (var t = 0; t < 2; t++) ...[
                        if (t > 0) const SizedBox(width: 2.5),
                        Expanded(
                          child: GlowPress(
                            onTap: () {
                              if (_subsTab == t) return;
                              HapticsEngine.fire(Hx.tick);
                              setState(() => _subsTab = t);
                            },
                            radius: 8,
                            haptic: false,
                            child: AnimatedContainer(
                              duration: const Duration(milliseconds: 150),
                              curve: AurexMotion.easeApple,
                              height: 25,
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(8),
                                color: _subsTab == t ? accent.withValues(alpha: 0.38) : Colors.transparent,
                                border: _subsTab == t
                                    ? Border.all(color: accent.withValues(alpha: 0.72), width: 0.75)
                                    : null,
                              ),
                              alignment: Alignment.center,
                              child: Text(
                                t == 0 ? 'Tracks' : 'Style',
                                style: TextStyle(
                                  color: _subsTab == t ? Colors.white : Colors.white.withValues(alpha: 0.70),
                                  fontSize: 11,
                                  fontWeight: _subsTab == t ? FontWeight.w700 : FontWeight.w600,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(height: 7),
              ],
              ConstrainedBox(
                constraints: BoxConstraints(maxHeight: maxH),
                child: SingleChildScrollView(
                  physics: const AurexBouncingScrollPhysics(),
                  child: _subsTab == 0 || !hasStyle
                      ? Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            if (widget.onPickSubtitleFile != null) ...[
                              GlowPress(
                                onTap: () {
                                  HapticsEngine.fire(Hx.tap);
                                  _closePanel();
                                  widget.onPickSubtitleFile!();
                                },
                                radius: 11,
                                haptic: false,
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6.5),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(11),
                                    color: accent.withValues(alpha: 0.20),
                                    border: Border.all(color: accent.withValues(alpha: 0.52), width: 0.8),
                                  ),
                                  child: Row(
                                    children: [
                                      AppleIcon(AppleIcons.folderZip, size: 14, color: brightAccent),
                                      const SizedBox(width: 6),
                                      const Expanded(
                                        child: Text(
                                          'Load file',
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(
                                            color: Colors.white,
                                            fontSize: 11.8,
                                            fontWeight: FontWeight.w700,
                                          ),
                                        ),
                                      ),
                                      Text(
                                        'SRT · VTT',
                                        style: TextStyle(
                                          color: brightAccent.withValues(alpha: 0.88),
                                          fontSize: 9.2,
                                          fontWeight: FontWeight.w700,
                                          letterSpacing: 0.2,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                              const SizedBox(height: 5),
                            ],
                            _PanelOptionChip(
                              label: 'Off',
                              selected: !widget.captionsOn,
                              accent: accent,
                              onTap: () {
                                HapticsEngine.fire(Hx.tap);
                                widget.onSelectSubtitle?.call(null);
                                _closePanel();
                              },
                            ),
                            for (final opt in widget.subtitleOptions) ...[
                              const SizedBox(height: 4),
                              _PanelOptionChip(
                                label: opt.label,
                                tag: opt.detail ?? '',
                                selected: widget.captionsOn && opt.selected,
                                accent: accent,
                                onTap: () {
                                  HapticsEngine.fire(Hx.tap);
                                  widget.onSelectSubtitle?.call(opt);
                                  _closePanel();
                                },
                              ),
                            ],
                          ],
                        )
                      : Column(
                          mainAxisSize: MainAxisSize.min,
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            if (widget.onSubtitleStyleChanged != null) ...[
                              compactRow(
                                'Size',
                                Row(
                                  children: [
                                    Expanded(
                                      child: segmentedStrip(
                                        labels: sizes,
                                        selectedIndex: widget.subSizeIdx,
                                        onSelect: (i) => widget.onSubtitleStyleChanged!(
                                          i,
                                          widget.subColorIdx,
                                          widget.subBgIdx,
                                          widget.subPosIdx,
                                          widget.subBold,
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 4),
                                    GlowPress(
                                      onTap: () {
                                        HapticsEngine.fire(Hx.tick);
                                        widget.onSubtitleStyleChanged!(
                                          widget.subSizeIdx,
                                          widget.subColorIdx,
                                          widget.subBgIdx,
                                          widget.subPosIdx,
                                          !widget.subBold,
                                        );
                                      },
                                      radius: 9,
                                      haptic: false,
                                      child: AnimatedContainer(
                                        duration: const Duration(milliseconds: 140),
                                        curve: AurexMotion.easeApple,
                                        width: 28,
                                        height: 28,
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(9),
                                          color: widget.subBold
                                              ? accent.withValues(alpha: 0.42)
                                              : Colors.black.withValues(alpha: 0.24),
                                          border: Border.all(
                                            color: widget.subBold
                                                ? accent.withValues(alpha: 0.78)
                                                : Colors.white.withValues(alpha: 0.14),
                                            width: widget.subBold ? 0.9 : 0.7,
                                          ),
                                        ),
                                        alignment: Alignment.center,
                                        child: const Text(
                                          'B',
                                          style: TextStyle(
                                            color: Colors.white,
                                            fontSize: 11.5,
                                            fontWeight: FontWeight.w900,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                              const SizedBox(height: 6),
                              compactRow(
                                'Color',
                                Container(
                                  height: 28,
                                  padding: const EdgeInsets.symmetric(horizontal: 4),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(9),
                                    color: Colors.black.withValues(alpha: 0.24),
                                    border: Border.all(color: Colors.white.withValues(alpha: 0.13), width: 0.7),
                                  ),
                                  child: Row(
                                    mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                                    children: [
                                      for (var i = 0; i < colorDots.length; i++)
                                        GlowPress(
                                          onTap: () {
                                            HapticsEngine.fire(Hx.tick);
                                            widget.onSubtitleStyleChanged!(
                                              widget.subSizeIdx,
                                              i,
                                              widget.subBgIdx,
                                              widget.subPosIdx,
                                              widget.subBold,
                                            );
                                          },
                                          radius: 12,
                                          haptic: false,
                                          child: AnimatedContainer(
                                            duration: const Duration(milliseconds: 140),
                                            curve: AurexMotion.easeApple,
                                            width: 22,
                                            height: 22,
                                            decoration: BoxDecoration(
                                              shape: BoxShape.circle,
                                              border: Border.all(
                                                color: widget.subColorIdx == i
                                                    ? Colors.white.withValues(alpha: 0.92)
                                                    : Colors.transparent,
                                                width: 1.6,
                                              ),
                                            ),
                                            alignment: Alignment.center,
                                            child: Container(
                                              width: 13,
                                              height: 13,
                                              decoration: BoxDecoration(
                                                color: colorDots[i],
                                                shape: BoxShape.circle,
                                                boxShadow: [
                                                  BoxShadow(
                                                    color: colorDots[i].withValues(alpha: 0.45),
                                                    blurRadius: 4,
                                                  ),
                                                ],
                                              ),
                                            ),
                                          ),
                                        ),
                                    ],
                                  ),
                                ),
                              ),
                              const SizedBox(height: 6),
                              compactRow(
                                'Bg',
                                segmentedStrip(
                                  labels: bgs,
                                  selectedIndex: widget.subBgIdx,
                                  onSelect: (i) => widget.onSubtitleStyleChanged!(
                                    widget.subSizeIdx,
                                    widget.subColorIdx,
                                    i,
                                    widget.subPosIdx,
                                    widget.subBold,
                                  ),
                                ),
                              ),
                              const SizedBox(height: 6),
                              compactRow(
                                'Pos',
                                segmentedStrip(
                                  labels: positions,
                                  selectedIndex: widget.subPosIdx,
                                  onSelect: (i) => widget.onSubtitleStyleChanged!(
                                    widget.subSizeIdx,
                                    widget.subColorIdx,
                                    widget.subBgIdx,
                                    i,
                                    widget.subBold,
                                  ),
                                ),
                              ),
                            ],
                            if (widget.onSubtitleOffsetChanged != null) ...[
                              const SizedBox(height: 6),
                              compactRow(
                                'Sync',
                                Container(
                                  height: 28,
                                  padding: const EdgeInsets.all(2),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(9),
                                    color: Colors.black.withValues(alpha: 0.24),
                                    border: Border.all(color: Colors.white.withValues(alpha: 0.13), width: 0.7),
                                  ),
                                  child: Row(
                                    children: [
                                      GlowPress(
                                        onTap: () {
                                          HapticsEngine.fire(Hx.tick);
                                          widget.onSubtitleOffsetChanged!((widget.subOffsetMs - 250).clamp(-15000, 15000));
                                        },
                                        radius: 7,
                                        haptic: false,
                                        child: Container(
                                          width: 28,
                                          height: 24,
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(7),
                                            color: Colors.white.withValues(alpha: 0.12),
                                          ),
                                          alignment: Alignment.center,
                                          child: const AppleIcon(AppleIcons.remove, size: 13, color: Colors.white),
                                        ),
                                      ),
                                      Expanded(
                                        child: GlowPress(
                                          onTap: offsetNonZero
                                              ? () {
                                                  HapticsEngine.fire(Hx.tap);
                                                  widget.onSubtitleOffsetChanged!(0);
                                                }
                                              : () {},
                                          radius: 7,
                                          haptic: false,
                                          child: Center(
                                            child: Text(
                                              SubtitleEngine.formatOffset(widget.subOffsetMs),
                                              style: TextStyle(
                                                color: offsetNonZero ? brightAccent : Colors.white,
                                                fontSize: 11.2,
                                                fontWeight: FontWeight.w700,
                                                fontFeatures: const [FontFeature.tabularFigures()],
                                              ),
                                            ),
                                          ),
                                        ),
                                      ),
                                      GlowPress(
                                        onTap: () {
                                          HapticsEngine.fire(Hx.tick);
                                          widget.onSubtitleOffsetChanged!((widget.subOffsetMs + 250).clamp(-15000, 15000));
                                        },
                                        radius: 7,
                                        haptic: false,
                                        child: Container(
                                          width: 28,
                                          height: 24,
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(7),
                                            color: Colors.white.withValues(alpha: 0.12),
                                          ),
                                          alignment: Alignment.center,
                                          child: const AppleIcon(AppleIcons.add, size: 13, color: Colors.white),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ],
                          ],
                        ),
                ),
              ),
            ],
          ),
        );

      case AurexPlayerPanel.sleep:
        return _LiquidFloatingPanel(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _PanelHeader(
                title: 'Sleep timer',
                subtitle: _sleepRemainingLabel(),
                icon: AppleIcons.bedtime,
                accent: accent,
                onBack: _panelOpenedFromMore
                    ? () {
                        HapticsEngine.fire(Hx.tick);
                        setState(() {
                          _panel = AurexPlayerPanel.more;
                          _renderedPanel = AurexPlayerPanel.more;
                          _panelOpenedFromMore = false;
                          _panelIsBottom = false;
                        });
                      }
                    : null,
                onClose: _closePanel,
              ),
              for (var r = 0; r < kPlayerSleepOptions.length; r += 2) ...[
                if (r > 0) const SizedBox(height: 5),
                Row(
                  children: [
                    Expanded(
                      child: _PanelOptionChip(
                        label: kPlayerSleepOptions[r] == 0 ? 'Off' : '${kPlayerSleepOptions[r]}m',
                        selected: _sleepMinutes == kPlayerSleepOptions[r],
                        accent: accent,
                        onTap: () {
                          _setSleepMinutes(kPlayerSleepOptions[r]);
                          _closePanel();
                        },
                      ),
                    ),
                    const SizedBox(width: 5),
                    if (r + 1 < kPlayerSleepOptions.length)
                      Expanded(
                        child: _PanelOptionChip(
                          label: '${kPlayerSleepOptions[r + 1]}m',
                          selected: _sleepMinutes == kPlayerSleepOptions[r + 1],
                          accent: accent,
                          onTap: () {
                            _setSleepMinutes(kPlayerSleepOptions[r + 1]);
                            _closePanel();
                          },
                        ),
                      )
                    else
                      const Spacer(),
                  ],
                ),
              ],
            ],
          ),
        );

      case AurexPlayerPanel.more:
        return _LiquidFloatingPanel(
          width: 214,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _PanelHeader(
                title: 'More',
                subtitle: '',
                icon: AppleIcons.moreVert,
                accent: accent,
                onClose: _closePanel,
              ),
              if (includeFitLock) ...[
                _MoreMenuRow(
                  icon: widget.aspectMode == 0
                      ? AppleIcons.fitScreen
                      : (widget.aspectMode == 1 ? AppleIcons.crop : AppleIcons.fullscreen),
                  title: 'Aspect',
                  value: kPlayerAspectLabels[widget.aspectMode],
                  active: widget.aspectMode != 0,
                  accent: accent,
                  onTap: () => _cycleAspect(isLandscape),
                ),
                _MoreMenuRow(
                  icon: AppleIcons.lock,
                  title: 'Lock screen',
                  accent: accent,
                  onTap: _lockScreen,
                ),
              ],
              _MoreMenuRow(
                icon: AppleIcons.nightMode,
                title: 'Night mode',
                value: _nightMode ? 'On' : 'Off',
                active: _nightMode,
                accent: accent,
                onTap: () {
                  final next = !_nightMode;
                  HapticsEngine.fire(next ? Hx.toggleOn : Hx.toggleOff);
                  setState(() => _nightMode = next);
                  _showHud(next ? 'Night mode on' : 'Night mode off', durationMs: 900);
                },
              ),
              _MoreMenuRow(
                icon: AppleIcons.bedtime,
                title: 'Sleep timer',
                value: _sleepRemainingLabel(),
                active: _sleepMinutes > 0,
                accent: accent,
                chevron: true,
                onTap: () => _openPanel(AurexPlayerPanel.sleep, fromMore: true),
              ),
              if (widget.onDownload != null && !widget.isLocal) ...[
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  child: Divider(height: 1, color: Colors.white.withValues(alpha: 0.12)),
                ),
                _MoreMenuRow(
                  icon: AppleIcons.download,
                  title: 'Download',
                  accent: accent,
                  onTap: () {
                    HapticsEngine.fire(Hx.success);
                    _closePanel();
                    widget.onDownload!();
                  },
                ),
              ],
            ],
          ),
        );
    }
  }

  Positioned _buildDoubleTapSeekPill(
    Size size,
    AurexPlayerInsets insets,
    PlayerMetrics m,
    bool reduce,
  ) {
    final int activeSide = _dblTapSide != 0 ? _dblTapSide : _dblTapLastSide;
    final bool seekVisible = _dblTapSide != 0;
    final int displaySec = _dblTapAccSec > 0 ? _dblTapAccSec : _dblTapLastAccSec;
    final double halfW = size.width * 0.5;
    final double centerClear = m.play * 0.5 +
        ((widget.hasPrev || widget.hasNext) ? (m.button + m.gap * 2.0) : 0.0) +
        10.0;
    final double leftStart = insets.left + 10.0;
    final double leftEnd = math.max(leftStart + 104.0, halfW - centerClear);
    final double rightOuterClear = size.width >= 520.0
        ? (insets.right + m.button + 12.0)
        : (insets.right + 10.0);
    final double rightEnd = size.width - rightOuterClear;
    final double rightStart = math.min(rightEnd - 104.0, halfW + centerClear);
    final double boxLeft = activeSide < 0 ? leftStart : rightStart;
    final double boxWidth = activeSide < 0
        ? math.max(104.0, leftEnd - leftStart)
        : math.max(104.0, rightEnd - rightStart);
    final Duration visDur = Duration(
      milliseconds: reduce ? 0 : (seekVisible ? 210 : 190),
    );
    final Curve visCurve =
        seekVisible ? AurexMotion.easeSpring : AurexMotion.easeExit;
    return Positioned(
      left: boxLeft,
      width: boxWidth,
      top: 0,
      bottom: 0,
      child: IgnorePointer(
        child: Center(
          child: AnimatedSlide(
            duration: visDur,
            curve: visCurve,
            offset: seekVisible
                ? Offset.zero
                : Offset(activeSide < 0 ? 0.16 : -0.16, 0.0),
            child: AnimatedScale(
              duration: visDur,
              curve: visCurve,
              scale: seekVisible ? 1.0 : 0.86,
              child: lgw.GlassMaterialize(
                visible: seekVisible,
                duration: Duration(milliseconds: reduce ? 0 : 180),
                exitDuration: Duration(milliseconds: reduce ? 0 : 190),
                scaleFrom: 1.0,
                contentSigma: 0.0,
                child: AnimatedBuilder(
                  animation: _dblTapPulseCtrl,
                  builder: (context, _) {
                    final double p = reduce ? 0.0 : _dblTapPulseCtrl.value;
                    final double kick = math.sin(p * math.pi) * (1.0 - p * 0.35);
                    final double nudgeX = activeSide * kick * 7.0;
                    final double pulseScale = 1.0 + kick * 0.065;
                    final double iconTilt = activeSide * kick * 0.38;
                    return Transform.translate(
                      offset: Offset(nudgeX, 0.0),
                      child: Transform.scale(
                        scale: pulseScale,
                        child: AurexPlayerHudPill(
                          radius: 24,
                          padding: const EdgeInsets.symmetric(
                            horizontal: 16,
                            vertical: 10,
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (activeSide < 0) ...[
                                Transform.rotate(
                                  angle: iconTilt,
                                  child: const AppleIcon(
                                    AppleIcons.seekBack10,
                                    size: 19,
                                    color: Colors.white,
                                  ),
                                ),
                                const SizedBox(width: 7),
                              ],
                              AnimatedSwitcher(
                                duration: Duration(milliseconds: reduce ? 0 : 140),
                                switchInCurve: AurexMotion.easeApple,
                                switchOutCurve: AurexMotion.easeExit,
                                transitionBuilder: (child, anim) {
                                  final slide = Tween<Offset>(
                                    begin: Offset(activeSide * 0.22, 0.0),
                                    end: Offset.zero,
                                  ).animate(anim);
                                  return FadeTransition(
                                    opacity: anim,
                                    child: SlideTransition(
                                      position: slide,
                                      child: child,
                                    ),
                                  );
                                },
                                child: Text(
                                  activeSide < 0 ? '-${displaySec}s' : '+${displaySec}s',
                                  key: ValueKey('${activeSide}_$displaySec'),
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 14,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: -0.1,
                                    fontFeatures: [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ),
                              if (activeSide > 0) ...[
                                const SizedBox(width: 7),
                                Transform.rotate(
                                  angle: iconTilt,
                                  child: const AppleIcon(
                                    AppleIcons.seekFwd10,
                                    size: 19,
                                    color: Colors.white,
                                  ),
                                ),
                              ],
                            ],
                          ),
                        ),
                      ),
                    );
                  },
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final isLandscape = MediaQuery.orientationOf(context) == Orientation.landscape;
    if (_lastLandscape != null && _lastLandscape != isLandscape) {
      // Reset any in-flight gesture cleanly when orientation flips
      _pointers.clear();
      _gestureMode = 0;
      _holdTimer?.cancel();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        HapticsEngine.fire(Hx.tick);
      });
    }
    _lastLandscape = isLandscape;

    final reduce = MediaQuery.disableAnimationsOf(context);
    final glassScope = AurexGlassScope.of(context);
    final reduceGlass = reduce ||
        glassScope.blurSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;

    final showBars = _controlsVisible && !_locked && !_rotating;
    final exitMs = _rotating ? 65 : 105;
    final topDur = Duration(milliseconds: reduce ? 0 : (showBars ? 145 : exitMs));
    final botDur = Duration(milliseconds: reduce ? 0 : (showBars ? 165 : exitMs));
    final midDur = Duration(milliseconds: reduce ? 0 : (showBars ? 175 : exitMs));

    return AnimatedBuilder(
      animation: _bloomCtrl,
      builder: (context, child) {
        if (reduce || _bloomCtrl.value >= 0.999) return child!;
        final t = AurexMotion.easeApple.transform(_bloomCtrl.value);
        return Opacity(
          opacity: t.clamp(0.0, 1.0),
          child: Transform.scale(scale: 0.962 + 0.038 * t, child: child),
        );
      },
      child: LayoutBuilder(
        builder: (context, box) {
          final size = Size(box.maxWidth, box.maxHeight);
          final m = PlayerMetrics.forSize(size);
          final insets = AurexPlayerInsets.of(context, isLandscape: isLandscape, outerMargin: m.outerMargin);
          final rowW = (size.width - insets.left - insets.right).clamp(200.0, 2000.0);

          // Responsive adaptive thresholds across all screen widths
          final showAudioBtn = widget.audioOptions.length > 1;
          final capsuleBtnSize = (m.button - 4.0).clamp(32.0, 38.0);
          final capsuleCount = showAudioBtn ? 5 : 4;
          final moveFitLockToMore = (rowW - m.button - capsuleBtnSize * capsuleCount - m.gap * 2) < (rowW * 0.16);
          final hideTotalTime = rowW < 340.0;
          final showQualityPill = !widget.isLocal;
          final showCenterControls = showBars && _panel == AurexPlayerPanel.none;

          // Unlock orb position: exact lockAt coordinates (fallback to top-right capsule)
          final unlockCenter = _lockAt ?? Offset(size.width - insets.right - m.button * 1.4, insets.top + m.button * 0.5);
          final unlockLeft = (unlockCenter.dx - m.button * 0.5).clamp(insets.left, size.width - insets.right - m.button);
          final unlockTop = (unlockCenter.dy - m.button * 0.5).clamp(insets.top, size.height - insets.bottom - m.button);

          final Widget stackWidget = Stack(
            key: _rootKey,
            fit: StackFit.expand,
            children: [
              // 1. ZERO-DELAY RAW POINTER GESTURE LAYER (underneath controls, covers entire video)
              Positioned.fill(
                child: Listener(
                  behavior: HitTestBehavior.translucent,
                  onPointerDown: (e) => _onPointerDown(e, size, insets, isLandscape),
                  onPointerMove: (e) => _onPointerMove(e, size, isLandscape),
                  onPointerUp: (e) => _onPointerUp(e, size),
                  onPointerCancel: (e) => _onPointerUp(e, size, cancelled: true),
                ),
              ),

              // 2. External Subtitle Cues Overlay (if provided)
              if (widget.subtitleOverlay != null) widget.subtitleOverlay!,

              // 3. Top & Bottom Scrim Gradients
              IgnorePointer(
                child: AnimatedOpacity(
                  duration: topDur,
                  curve: AurexMotion.easeApple,
                  opacity: showBars ? 1.0 : 0.0,
                  child: Column(
                    children: [
                      Container(
                        height: insets.top + m.button + 32,
                        decoration: const BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.topCenter,
                            end: Alignment.bottomCenter,
                            stops: [0.0, 0.55, 1.0],
                            colors: [Color(0xAD000000), Color(0x3D000000), Color(0x00000000)],
                          ),
                        ),
                      ),
                      const Spacer(),
                      Container(
                        height: insets.bottom + m.button + 36,
                        decoration: const BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.bottomCenter,
                            end: Alignment.topCenter,
                            stops: [0.0, 0.55, 1.0],
                            colors: [Color(0xAD000000), Color(0x3D000000), Color(0x00000000)],
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),

              // 4. TOP BAR (145ms enter slide-in from -1/6, 105ms/65ms exit)
              if (showBars || _barsMounted)
                Positioned(
                top: insets.top,
                left: insets.left,
                right: insets.right,
                child: IgnorePointer(
                  ignoring: !showBars,
                  child: AnimatedSlide(
                    duration: topDur,
                    curve: AurexMotion.easeApple,
                    offset: showBars ? Offset.zero : const Offset(0, -0.17),
                    child: lgw.GlassMaterialize(
                      visible: showBars,
                      duration: topDur,
                      exitDuration: topDur,
                      scaleFrom: 1.0,
                      contentSigma: 0.0,
                      child: SizedBox(
                        height: m.button,
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            AurexLiquidPlayerOrb(
                              size: m.button,
                              tooltip: 'Close',
                              onTap: () {
                                HapticsEngine.fire(Hx.tap);
                                widget.onClose();
                              },
                              child: AppleIcon(
                                AppleIcons.close,
                                size: m.icon,
                                color: Colors.white,
                              ),
                            ),
                            SizedBox(width: m.gap),
                            Expanded(
                              child: AnimatedOpacity(
                                duration: topDur,
                                curve: AurexMotion.easeApple,
                                opacity: showBars ? 1.0 : 0.0,
                                child: Align(
                                  alignment: Alignment.centerLeft,
                                  child: Text(
                                    widget.title,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: const Color(0xFFF7F8FC),
                                      fontSize: m.titleSp,
                                      fontWeight: FontWeight.w600,
                                      letterSpacing: -0.2,
                                      height: 1.15,
                                      shadows: const [
                                        Shadow(color: Color(0x73000000), blurRadius: 8, offset: Offset(0, 1)),
                                      ],
                                    ),
                                  ),
                                ),
                              ),
                            ),
                            SizedBox(width: m.gap),
                            _PlayerTopCapsule(
                              height: m.button,
                              children: [
                                if (!moveFitLockToMore) ...[
                                  _PlayerCapsuleIconBtn(
                                    icon: widget.aspectMode == 0
                                        ? AppleIcons.fitScreen
                                        : (widget.aspectMode == 1 ? AppleIcons.crop : AppleIcons.fullscreen),
                                    size: capsuleBtnSize,
                                    iconSize: m.icon * 0.92,
                                    active: widget.aspectMode != 0,
                                    accent: widget.accent,
                                    tooltip: 'Aspect: ${kPlayerAspectLabels[widget.aspectMode]}',
                                    onTap: () => _cycleAspect(isLandscape),
                                  ),
                                  _PlayerCapsuleIconBtn(
                                    key: _lockBtnKey,
                                    icon: AppleIcons.lock,
                                    size: capsuleBtnSize,
                                    iconSize: m.icon * 0.92,
                                    active: false,
                                    accent: widget.accent,
                                    tooltip: 'Lock screen',
                                    onTap: _lockScreen,
                                  ),
                                ],
                                if (showAudioBtn)
                                  _PlayerCapsuleIconBtn(
                                    icon: AppleIcons.audiotrack,
                                    size: capsuleBtnSize,
                                    iconSize: m.icon * 0.92,
                                    active: _panel == AurexPlayerPanel.audio,
                                    accent: widget.accent,
                                    tooltip: 'Audio track',
                                    onTap: () => _openPanel(AurexPlayerPanel.audio),
                                  ),
                                _PlayerCapsuleIconBtn(
                                  icon: AppleIcons.closedCaption,
                                  size: capsuleBtnSize,
                                  iconSize: m.icon * 0.92,
                                  active: widget.captionsOn || _panel == AurexPlayerPanel.subs,
                                  accent: widget.accent,
                                  tooltip: 'Subtitles',
                                  onTap: () => _openPanel(AurexPlayerPanel.subs),
                                ),
                                _PlayerCapsuleIconBtn(
                                  icon: AppleIcons.moreVert,
                                  size: capsuleBtnSize,
                                  iconSize: m.icon * 0.92,
                                  active: _panel == AurexPlayerPanel.more,
                                  accent: widget.accent,
                                  tooltip: 'More options',
                                  onTap: () => _openPanel(AurexPlayerPanel.more),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),

              // 5. CENTER PLAY/PAUSE DISC (+ Prev/Next) & LIQUID GLASS BUFFERING ORB
              if (widget.buffering)
                Center(
                  child: IgnorePointer(
                    child: _AurexLiquidBufferOrb(
                      accent: widget.accent,
                      diameter: m.play,
                    ),
                  ),
                )
              else if (showBars || _barsMounted)
                Center(
                  child: IgnorePointer(
                    ignoring: !showCenterControls,
                    child: AnimatedScale(
                      duration: midDur,
                      curve: AurexMotion.easeApple,
                      scale: showCenterControls ? 1.0 : 0.88,
                      child: lgw.GlassMaterialize(
                        visible: showCenterControls,
                        duration: midDur,
                        exitDuration: midDur,
                        scaleFrom: 1.0,
                        contentSigma: 0.0,
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            if (widget.hasPrev && widget.onPrev != null) ...[
                              AurexLiquidPlayerOrb(
                                size: m.button,
                                tooltip: 'Previous',
                                onTap: () {
                                  HapticsEngine.fire(Hx.tap);
                                  widget.onPrev!();
                                  _armAutoHide();
                                },
                                child: AppleIcon(AppleIcons.skipPrevious, size: m.icon, color: Colors.white),
                              ),
                              SizedBox(width: m.gap * 2.2),
                            ],
                            AurexLiquidPlayPauseDisc(
                              playing: widget.playing,
                              ended: widget.ended,
                              diameter: m.play,
                              onTap: () {
                                widget.onTogglePlay();
                                _armAutoHide();
                              },
                            ),
                            if (widget.hasNext && widget.onNext != null) ...[
                              SizedBox(width: m.gap * 2.2),
                              AurexLiquidPlayerOrb(
                                size: m.button,
                                tooltip: 'Next',
                                onTap: () {
                                  HapticsEngine.fire(Hx.tap);
                                  widget.onNext!();
                                  _armAutoHide();
                                },
                                child: AppleIcon(AppleIcons.skipNext, size: m.icon, color: Colors.white),
                              ),
                            ],
                          ],
                        ),
                      ),
                    ),
                  ),
                ),

              // 6. CENTER-RIGHT ROTATE BUTTON (24dp icon, smooth rotate choreography)
              if (showBars || _barsMounted)
                Positioned(
                right: insets.right,
                top: (size.height - m.button) * 0.5,
                child: IgnorePointer(
                  ignoring: !showCenterControls,
                  child: AnimatedScale(
                    duration: midDur,
                    curve: AurexMotion.easeApple,
                    scale: showCenterControls ? 1.0 : 0.88,
                    child: lgw.GlassMaterialize(
                      visible: showCenterControls,
                      duration: midDur,
                      exitDuration: midDur,
                      scaleFrom: 1.0,
                      contentSigma: 0.0,
                      child: AurexRotateToggleButton(
                        isLandscape: isLandscape,
                        size: m.button,
                        iconSize: m.rotateIconSize,
                        onTap: _performSmoothRotate,
                      ),
                    ),
                  ),
                ),
              ),

              // 7. BOTTOM BAR (145ms enter slide-in from +1/6, 105ms/65ms exit)
              if (showBars || _barsMounted)
                Positioned(
                left: insets.left,
                right: insets.right,
                bottom: insets.bottom,
                child: IgnorePointer(
                  ignoring: !showBars,
                  child: AnimatedSlide(
                    duration: botDur,
                    curve: AurexMotion.easeApple,
                    offset: showBars ? Offset.zero : const Offset(0, 0.17),
                    child: lgw.GlassMaterialize(
                      visible: showBars,
                      duration: botDur,
                      exitDuration: botDur,
                      scaleFrom: 1.0,
                      contentSigma: 0.0,
                      child: SizedBox(
                        height: m.button,
                        child: Builder(
                          builder: (_) {
                            final speedPillW = (m.pillMinWidth + 8.0).clamp(50.0, 58.0);
                            final qualityPillW = (m.pillMinWidth + 10.0).clamp(52.0, 60.0);
                            Widget buildProgressRow(PlayerProgressSnapshot snap) {
                              final rawDur = snap.durationMs;
                              final durMs = rawDur > 0 ? rawDur : 1;
                              final posMs = (_scrubMs?.round() ?? snap.positionMs).clamp(0, durMs);
                              final progFrac = (posMs / durMs).clamp(0.0, 1.0);
                              final bufFrac = (!widget.isLocal && rawDur > 0)
                                  ? (snap.bufferedMs / rawDur).clamp(0.0, 1.0)
                                  : 0.0;
                              final remMs = (durMs - posMs).clamp(0, durMs);
                              final rightTimeLabel = _showRemaining
                                  ? '-${formatPlayerDurationMs(remMs)}'
                                  : formatPlayerDurationMs(rawDur);
                              final hasHours = durMs >= 3600000;
                              final leftTimeW = hasHours ? (m.timeSp * 4.55) : (m.timeSp * 3.55);
                              final rightTimeW = hasHours ? (m.timeSp * 4.95) : (m.timeSp * 3.95);
                              return Row(
                                children: [
                                  GestureDetector(
                                    behavior: HitTestBehavior.opaque,
                                    onTap: () {
                                      HapticsEngine.fire(Hx.tick);
                                      setState(() => _showRemaining = !_showRemaining);
                                      _armAutoHide();
                                    },
                                    child: SizedBox(
                                      width: hideTotalTime ? rightTimeW : leftTimeW,
                                      child: Align(
                                        alignment: Alignment.centerLeft,
                                        child: Text(
                                          hideTotalTime && _showRemaining
                                              ? rightTimeLabel
                                              : formatPlayerDurationMs(posMs),
                                          maxLines: 1,
                                          softWrap: false,
                                          style: TextStyle(
                                            color: Colors.white,
                                            fontSize: m.timeSp,
                                            fontWeight: FontWeight.w600,
                                            fontFeatures: const [FontFeature.tabularFigures()],
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                  SizedBox(width: m.gap),
                                  Expanded(
                                    child: AurexPlayerScrubber(
                                      fraction: progFrac,
                                      buffered: bufFrac,
                                      accent: widget.accent,
                                      sponsorSegments: widget.sponsorSegments,
                                      durationSec: rawDur / 1000.0,
                                      onScrubStart: () => _autoHideTimer?.cancel(),
                                      onScrub: (f) => setState(() => _scrubMs = f * durMs),
                                      onScrubEnd: (f) {
                                        setState(() => _scrubMs = null);
                                        widget.onSeekToMs((f * durMs).round());
                                        _armAutoHide();
                                      },
                                    ),
                                  ),
                                  if (!hideTotalTime) ...[
                                    SizedBox(width: m.gap),
                                    GestureDetector(
                                      behavior: HitTestBehavior.opaque,
                                      onTap: () {
                                        HapticsEngine.fire(Hx.tick);
                                        setState(() => _showRemaining = !_showRemaining);
                                        _armAutoHide();
                                      },
                                      child: SizedBox(
                                        width: rightTimeW,
                                        child: Align(
                                          alignment: Alignment.centerRight,
                                          child: Text(
                                            rightTimeLabel,
                                            maxLines: 1,
                                            softWrap: false,
                                            style: TextStyle(
                                              color: const Color(0xD9F0ECE8),
                                              fontSize: m.timeSp,
                                              fontWeight: FontWeight.w600,
                                              fontFeatures: const [FontFeature.tabularFigures()],
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ],
                                ],
                              );
                            }

                            final Widget progressWidget = widget.progressListenable != null
                                ? ValueListenableBuilder<PlayerProgressSnapshot>(
                                    valueListenable: widget.progressListenable!,
                                    builder: (_, snap, __) => buildProgressRow(snap),
                                  )
                                : buildProgressRow(PlayerProgressSnapshot(
                                    positionMs: widget.positionMs,
                                    bufferedMs: widget.bufferedMs,
                                    durationMs: widget.durationMs,
                                  ));

                            return Row(
                              children: [
                                Expanded(
                                  child: AnimatedOpacity(
                                    duration: botDur,
                                    curve: AurexMotion.easeApple,
                                    opacity: showBars ? 1.0 : 0.0,
                                    child: progressWidget,
                                  ),
                                ),
                                SizedBox(width: m.gap),
                                AurexPlayerPillButton(
                                  text: formatPlayerSpeed(widget.speed),
                                  highlighted: true,
                                  accent: widget.accent,
                                  height: m.pillHeight,
                                  fixedWidth: speedPillW,
                                  onTap: () => _openPanel(AurexPlayerPanel.speed),
                                ),
                                if (showQualityPill) ...[
                                  const SizedBox(width: 5),
                                  AurexPlayerPillButton(
                                    text: widget.activeQualityLabel.isEmpty ? 'Auto' : widget.activeQualityLabel,
                                    highlighted: _panel == AurexPlayerPanel.quality,
                                    accent: widget.accent,
                                    height: m.pillHeight,
                                    fixedWidth: qualityPillW,
                                    onTap: () => _openPanel(AurexPlayerPanel.quality),
                                  ),
                                ],
                              ],
                            );
                          },
                        ),
                      ),
                    ),
                  ),
                ),
              ),

              // 8. UNIFIED FLOATING PANEL (exact LiquidFloatingWindow bloom & exit animation)
              ValueListenableBuilder<bool>(
                valueListenable: _panelShown,
                builder: (context, shown, _) {
                  if (!shown) return const SizedBox.shrink();
                  return Positioned(
                    right: insets.right,
                    top: _panelIsBottom ? null : (insets.top + m.button + 6),
                    bottom: _panelIsBottom ? (insets.bottom + m.button + 6) : null,
                    child: IgnorePointer(
                      ignoring: _panel == AurexPlayerPanel.none || _locked,
                      child: FadeTransition(
                        opacity: _panelOpacity,
                        child: SlideTransition(
                          position: Tween<Offset>(
                            begin: Offset(0, _panelIsBottom ? 0.04 : -0.04),
                            end: Offset.zero,
                          ).animate(_panelCtrl),
                          child: ScaleTransition(
                            scale: Tween<double>(begin: 0.95, end: 1.0).animate(_panelCtrl),
                            alignment: _panelIsBottom ? Alignment.bottomRight : Alignment.topRight,
                            child: _buildActivePanel(_renderedPanel, isLandscape, includeFitLock: moveFitLockToMore),
                          ),
                        ),
                      ),
                    ),
                  );
                },
              ),

              // 9. LOCKED UNLOCK ORB AT EXACT `lockAt` POSITION (exact PlayerActivity.kt)
              if (_locked && (_lockHintVisible || _lockOrbMounted))
                Positioned(
                  left: unlockLeft,
                  top: unlockTop,
                  child: IgnorePointer(
                    ignoring: !_lockHintVisible,
                    child: AnimatedScale(
                      duration: Duration(milliseconds: reduce ? 0 : 140),
                      curve: AurexMotion.easeSpring,
                      scale: _lockHintVisible ? 1.0 : 0.82,
                      child: lgw.GlassMaterialize(
                        visible: _lockHintVisible,
                        duration: Duration(milliseconds: reduce ? 0 : 140),
                        exitDuration: Duration(milliseconds: reduce ? 0 : 160),
                        scaleFrom: 1.0,
                        contentSigma: 0.0,
                        child: AurexLiquidPlayerOrb(
                          size: m.button,
                          active: true,
                          accent: widget.accent,
                          tooltip: 'Unlock screen',
                          onTap: _unlockScreen,
                          child: AppleIcon(AppleIcons.lockOpen, size: m.icon, color: Colors.white),
                        ),
                      ),
                    ),
                  ),
                ),

              // 10. TOP-CENTER HUD PILL (compact offset below top bar)
              if (_hudMessage != null || _hudPillMounted)
                Positioned(
                top: insets.top + m.button + 10,
                left: 0,
                right: 0,
                child: IgnorePointer(
                  child: Center(
                    child: AnimatedScale(
                      duration: Duration(milliseconds: reduce ? 0 : (_hudMessage != null ? 120 : 160)),
                      curve: _hudMessage != null ? AurexMotion.easeSpring : AurexMotion.easeExit,
                      scale: _hudMessage != null ? 1.0 : 0.86,
                      child: lgw.GlassMaterialize(
                        visible: _hudMessage != null,
                        duration: Duration(milliseconds: reduce ? 0 : 120),
                        exitDuration: Duration(milliseconds: reduce ? 0 : 160),
                        scaleFrom: 1.0,
                        contentSigma: 0.0,
                        child: _hudMessage == null
                            ? const SizedBox.shrink()
                            : AurexPlayerHudPill(
                                radius: 18,
                                padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
                                child: Text(
                                  _hudMessage!,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 13,
                                    fontWeight: FontWeight.w700,
                                    fontFeatures: [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ),
                      ),
                    ),
                  ),
                ),
              ),

              // 11. DOUBLE-TAP SIDE SEEK PILL (centered on vertical midline in left/right open quadrant)
              if (_dblTapSide != 0 || _dblTapMounted)
                _buildDoubleTapSeekPill(size, insets, m, reduce),

              // 11b. SPONSORBLOCK TOAST (SKIP / UNDO) — smoothly tracks bottom bar height
              AnimatedPositioned(
                duration: botDur,
                curve: AurexMotion.easeApple,
                left: insets.left,
                right: insets.right,
                bottom: insets.bottom + (showBars ? (m.button + 14.0) : 16.0),
                child: IgnorePointer(
                  ignoring: widget.sponsorNotice == null,
                  child: Align(
                    alignment: Alignment.bottomLeft,
                    child: AurexSponsorBlockToast(
                      notice: widget.sponsorNotice,
                      darkPlayer: true,
                      onAction: () => widget.onSponsorNoticeAction?.call(),
                      onDismiss: widget.onSponsorNoticeDismiss,
                    ),
                  ),
                ),
              ),

              // 12. NIGHT MODE WARM EXTRA-DIM VEIL (exact PlayerActivity.kt 0xFF0A0602 @ 50%, 260ms, 0 touch!)
              Positioned.fill(
                child: IgnorePointer(
                  child: AnimatedOpacity(
                    duration: Duration(milliseconds: reduce ? 0 : 260),
                    opacity: _nightMode ? 0.50 : 0.0,
                    child: const ColoredBox(color: Color(0xFF0A0602)),
                  ),
                ),
              ),

              // 13. ERROR / RECOVERY CARD
              if (widget.recovering || widget.errorText != null)
                Center(
                  child: AurexPlayerHudPill(
                    radius: 20,
                    padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
                    child: widget.recovering
                        ? Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              SizedBox(
                                width: 16,
                                height: 16,
                                child: CircularProgressIndicator(strokeWidth: 2, color: widget.accent),
                              ),
                              const SizedBox(width: 10),
                              const Text(
                                'Refreshing stream…',
                                style: TextStyle(color: Colors.white, fontSize: 13, fontWeight: FontWeight.w600),
                              ),
                            ],
                          )
                        : Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              const AppleIcon(AppleIcons.errorOutline, size: 26, color: Color(0xFFFF453A)),
                              const SizedBox(height: 6),
                              const Text(
                                "Can't play this video",
                                style: TextStyle(color: Colors.white, fontSize: 13.5, fontWeight: FontWeight.w700),
                              ),
                              const SizedBox(height: 4),
                              ConstrainedBox(
                                constraints: const BoxConstraints(maxWidth: 260),
                                child: Text(
                                  widget.errorText ?? 'Playback error',
                                  textAlign: TextAlign.center,
                                  maxLines: 3,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(color: Colors.white.withValues(alpha: 0.72), fontSize: 11.5),
                                ),
                              ),
                              if (widget.onRetry != null || widget.onOpenInBrowser != null) ...[
                                const SizedBox(height: 10),
                                Wrap(
                                  spacing: 8,
                                  runSpacing: 8,
                                  alignment: WrapAlignment.center,
                                  children: [
                                    if (widget.onRetry != null)
                                      AurexPlayerPillButton(
                                        text: 'Retry',
                                        highlighted: true,
                                        onTap: () {
                                          HapticsEngine.fire(Hx.tap);
                                          widget.onRetry!();
                                        },
                                      ),
                                    if (widget.onOpenInBrowser != null)
                                      AurexPlayerPillButton(
                                        text: 'Open in Browser',
                                        onTap: () {
                                          HapticsEngine.fire(Hx.tap);
                                          widget.onOpenInBrowser!();
                                        },
                                      ),
                                  ],
                                ),
                              ],
                            ],
                          ),
                  ),
                ),
            ],
          );

          final anyGlassMounted = showBars ||
              _barsMounted ||
              widget.buffering ||
              _panelShown.value ||
              (_locked && (_lockHintVisible || _lockOrbMounted)) ||
              _hudMessage != null ||
              _hudPillMounted ||
              _dblTapSide != 0 ||
              _dblTapMounted ||
              widget.sponsorNotice != null ||
              widget.recovering ||
              widget.errorText != null;
          if (reduceGlass || !anyGlassMounted) return stackWidget;
          return lgw.AdaptiveLiquidGlassLayer(
            settings: AurexGlassEngine.playerSettings(context, accent: widget.accent),
            quality: AurexGlassEngine.qualityFor(context, premium: false),
            child: _PlayerSharedGlassLayerScope(child: stackWidget),
          );
        },
      ),
    );
  }
}

class _ClampedHudAnimation extends Animation<double> with AnimationWithParentMixin<double> {
  _ClampedHudAnimation(this.parent);

  @override
  final Animation<double> parent;

  @override
  double get value => parent.value.clamp(0.0, 1.0);
}


/// Authentic Liquid Glass buffering orb matching [AurexLiquidPlayPauseDisc] 1:1
/// in size, optical refraction, specular rim, and elevation.
/// Pure sculpted Liquid Glass rotating buffering ring — a thick, round-capped
/// 280° refracting glass arc (real `lgw.AdaptiveGlass`) with 3D specular bevel
/// and luminous leading liquid highlight that spins smoothly over the video.
class _AurexLiquidBufferOrb extends StatefulWidget {
  final Color accent;
  final double diameter;
  const _AurexLiquidBufferOrb({
    required this.accent,
    this.diameter = 60.0,
  });

  @override
  State<_AurexLiquidBufferOrb> createState() => _AurexLiquidBufferOrbState();
}

class _AurexLiquidBufferOrbState extends State<_AurexLiquidBufferOrb>
    with SingleTickerProviderStateMixin {
  late final AnimationController _spin;

  @override
  void initState() {
    super.initState();
    _spin = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 980),
    )..repeat();
  }

  @override
  void dispose() {
    _spin.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final double d = widget.diameter;
    final double stroke = (d * 0.165).clamp(8.0, 11.0);
    const double sweep = math.pi * 1.56;
    final scope = AurexGlassScope.of(context);
    final reduce = MediaQuery.disableAnimationsOf(context) ||
        scope.blurSigma <= 0.5 ||
        AurexPerfTier.instance.low ||
        AurexPerfTier.instance.reducedMotion;

    final Widget glassBody = reduce
        ? Container(
            width: d,
            height: d,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [
                  Colors.white.withValues(alpha: 0.34),
                  const Color(0xFF1A2236).withValues(alpha: 0.62),
                ],
              ),
            ),
          )
        : lgw.AdaptiveGlass(
            shape: const lgw.LiquidOval(),
            settings: AurexGlassEngine.playerSettings(
              context,
              elevated: true,
              accent: widget.accent,
            ),
            child: SizedBox.square(dimension: d),
          );

    return RepaintBoundary(
      child: TweenAnimationBuilder<double>(
        tween: Tween<double>(begin: 0.0, end: 1.0),
        duration: Duration(milliseconds: reduce ? 0 : 170),
        curve: AurexMotion.easeApple,
        builder: (context, t, child) => Opacity(
          opacity: t,
          child: Transform.scale(scale: 0.86 + 0.14 * t, child: child),
        ),
        child: SizedBox.square(
          dimension: d,
          child: AnimatedBuilder(
            animation: _spin,
            child: glassBody,
            builder: (context, cachedGlass) {
              final double angle = _spin.value * math.pi * 2.0;
              return Stack(
                fit: StackFit.expand,
                children: [
                  // Soft ambient shadow behind the rotating glass arc for bright-video contrast
                  CustomPaint(
                    painter: _AurexGlassBufferShadowPainter(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
                    ),
                  ),
                  // Real refracting Liquid Glass clipped to the rotating sculpted 280° arc
                  ClipPath(
                    clipper: _GlassArcRingClipper(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
                    ),
                    child: cachedGlass!,
                  ),
                  // 3D specular glass bevel, tapered liquid sheen & leading crystal highlight
                  CustomPaint(
                    painter: _AurexGlassBufferRimPainter(
                      startAngle: angle,
                      sweepAngle: sweep,
                      stroke: stroke,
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

Path _buildGlassArcPath(Size size, double startAngle, double sweepAngle, double stroke) {
  final Offset c = Offset(size.width * 0.5, size.height * 0.5);
  final double outerR = (size.shortestSide * 0.5 - 2.0).clamp(12.0, 200.0);
  final double innerR = (outerR - stroke).clamp(4.0, outerR - 2.0);
  final double midR = (outerR + innerR) * 0.5;
  final double capR = (outerR - innerR) * 0.5;
  final double endAngle = startAngle + sweepAngle;

  final Offset endCapCenter = Offset(
    c.dx + midR * math.cos(endAngle),
    c.dy + midR * math.sin(endAngle),
  );
  final Offset startCapCenter = Offset(
    c.dx + midR * math.cos(startAngle),
    c.dy + midR * math.sin(startAngle),
  );

  final Path path = Path()
    ..arcTo(Rect.fromCircle(center: c, radius: outerR), startAngle, sweepAngle, true)
    ..arcTo(Rect.fromCircle(center: endCapCenter, radius: capR), endAngle, math.pi, false)
    ..arcTo(Rect.fromCircle(center: c, radius: innerR), endAngle, -sweepAngle, false)
    ..arcTo(Rect.fromCircle(center: startCapCenter, radius: capR), startAngle + math.pi, math.pi, false)
    ..close();
  return path;
}

class _GlassArcRingClipper extends CustomClipper<Path> {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _GlassArcRingClipper({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  Path getClip(Size size) => _buildGlassArcPath(size, startAngle, sweepAngle, stroke);

  @override
  bool shouldReclip(covariant _GlassArcRingClipper old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

class _AurexGlassBufferShadowPainter extends CustomPainter {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _AurexGlassBufferShadowPainter({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final c = Offset(size.width * 0.5, size.height * 0.5);
    final midR = (size.shortestSide * 0.5 - 2.0) - stroke * 0.5;
    final shadowPaint = Paint()
      ..color = Colors.black.withValues(alpha: 0.32)
      ..style = PaintingStyle.stroke
      ..strokeWidth = stroke + 2.0
      ..strokeCap = StrokeCap.round
      ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 5.5)
      ..isAntiAlias = true;
    canvas.drawArc(
      Rect.fromCircle(center: c.translate(0, 2.0), radius: midR),
      startAngle,
      sweepAngle,
      false,
      shadowPaint,
    );
  }

  @override
  bool shouldRepaint(covariant _AurexGlassBufferShadowPainter old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

class _AurexGlassBufferRimPainter extends CustomPainter {
  final double startAngle;
  final double sweepAngle;
  final double stroke;

  const _AurexGlassBufferRimPainter({
    required this.startAngle,
    required this.sweepAngle,
    required this.stroke,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final c = rect.center;
    final outerR = (size.shortestSide * 0.5 - 2.0).clamp(12.0, 200.0);
    final innerR = (outerR - stroke).clamp(4.0, outerR - 2.0);
    final midR = (outerR + innerR) * 0.5;
    final arcPath = _buildGlassArcPath(size, startAngle, sweepAngle, stroke);

    // 1. Tapered liquid glass internal luminosity (faint tail -> bright crystal leading edge)
    canvas.save();
    canvas.clipPath(arcPath);
    final sheenPaint = Paint()
      ..shader = SweepGradient(
        startAngle: 0.0,
        endAngle: math.pi * 2.0,
        transform: GradientRotation(startAngle),
        colors: [
          Colors.white.withValues(alpha: 0.04),
          Colors.white.withValues(alpha: 0.16),
          Colors.white.withValues(alpha: 0.42),
          Colors.white.withValues(alpha: 0.62),
          Colors.white.withValues(alpha: 0.04),
        ],
        stops: const [0.0, 0.35, 0.68, 0.78, 1.0],
      ).createShader(rect)
      ..isAntiAlias = true;
    canvas.drawPath(arcPath, sheenPaint);
    canvas.restore();

    // 2. Crisp 3D specular glass bevel rim around the sculpted arc
    final rimPaint = Paint()
      ..shader = SweepGradient(
        startAngle: 0.0,
        endAngle: math.pi * 2.0,
        transform: GradientRotation(startAngle),
        colors: [
          Colors.white.withValues(alpha: 0.14),
          Colors.white.withValues(alpha: 0.40),
          Colors.white.withValues(alpha: 0.88),
          Colors.white.withValues(alpha: 0.96),
          Colors.white.withValues(alpha: 0.14),
        ],
        stops: const [0.0, 0.35, 0.68, 0.78, 1.0],
      ).createShader(rect)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.15
      ..isAntiAlias = true;
    canvas.drawPath(arcPath, rimPaint);

    // 3. Soft leading crystal specular glint right on the rounded leading cap
    final endAngle = startAngle + sweepAngle;
    final tipCenter = Offset(
      c.dx + midR * math.cos(endAngle),
      c.dy + midR * math.sin(endAngle),
    );
    final glintR = stroke * 0.46;
    final glintPaint = Paint()
      ..shader = RadialGradient(
        colors: [
          Colors.white.withValues(alpha: 0.95),
          Colors.white.withValues(alpha: 0.35),
          Colors.white.withValues(alpha: 0.0),
        ],
        stops: const [0.0, 0.48, 1.0],
      ).createShader(Rect.fromCircle(center: tipCenter, radius: glintR))
      ..isAntiAlias = true;
    canvas.drawCircle(tipCenter, glintR, glintPaint);
  }

  @override
  bool shouldRepaint(covariant _AurexGlassBufferRimPainter old) =>
      old.startAngle != startAngle || old.sweepAngle != sweepAngle || old.stroke != stroke;
}

/// Shared subtitle cue renderer used by both [VideoPlayerScreen] and
/// [InlineWebPlayerOverlay] for local picked files, sidecars, and remote cues.
class AurexSubtitleOverlay extends StatelessWidget {
  final List<SubtitleCue> cues;
  final int positionMs;
  final int offsetMs;
  final int sizeIdx;
  final int colorIdx;
  final int bgIdx;
  final int posIdx;
  final bool bold;
  final bool landscape;
  final bool controlsVisible;
  final double bottomInset;

  const AurexSubtitleOverlay({
    super.key,
    required this.cues,
    required this.positionMs,
    this.offsetMs = 0,
    required this.sizeIdx,
    required this.colorIdx,
    required this.bgIdx,
    required this.posIdx,
    required this.bold,
    required this.landscape,
    required this.controlsVisible,
    required this.bottomInset,
  });

  @override
  Widget build(BuildContext context) {
    if (cues.isEmpty) return const SizedBox.shrink();
    final lines = SubtitleEngine.activeLinesAt(cues, positionMs, offsetMs: offsetMs);
    if (lines.isEmpty) return const SizedBox.shrink();
    final bgA = (SubtitleEngine.bgAlpha(bgIdx) * 255).round().clamp(0, 255);
    final clearBg = bgIdx == 2;
    final bottomPad = bottomInset +
        SubtitleEngine.bottomOffset(
          posIdx,
          controlsVisible: controlsVisible,
          landscape: landscape,
        );
    final text = lines.join('\n');
    final fontSize = SubtitleEngine.fontSizeSp(sizeIdx) * (landscape ? 1.0 : 0.88);
    final weight = bold ? FontWeight.w700 : FontWeight.w500;
    final textColor = SubtitleEngine.textColor(colorIdx);

    return IgnorePointer(
      child: Align(
        alignment: Alignment.bottomCenter,
        child: AnimatedPadding(
          duration: const Duration(milliseconds: 165),
          curve: AurexMotion.easeApple,
          padding: EdgeInsets.fromLTRB(20, 0, 20, bottomPad),
          child: Container(
            padding: EdgeInsets.symmetric(
              horizontal: clearBg ? 4 : 11,
              vertical: clearBg ? 2 : 5,
            ),
            decoration: clearBg
                ? null
                : BoxDecoration(
                    color: Colors.black.withAlpha(bgA),
                    borderRadius: BorderRadius.circular(10),
                  ),
            child: clearBg
                ? Stack(
                    children: [
                      Text(
                        text,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          fontSize: fontSize,
                          fontWeight: weight,
                          height: 1.28,
                          foreground: Paint()
                            ..style = PaintingStyle.stroke
                            ..strokeWidth = 3.2
                            ..strokeJoin = StrokeJoin.round
                            ..color = Colors.black.withValues(alpha: 0.92),
                        ),
                      ),
                      Text(
                        text,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          color: textColor,
                          fontSize: fontSize,
                          fontWeight: weight,
                          height: 1.28,
                          shadows: const [
                            Shadow(color: Colors.black87, blurRadius: 4, offset: Offset(0, 1)),
                          ],
                        ),
                      ),
                    ],
                  )
                : Text(
                    text,
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      color: textColor,
                      fontSize: fontSize,
                      fontWeight: weight,
                      height: 1.28,
                      shadows: const [
                        Shadow(color: Colors.black87, blurRadius: 3, offset: Offset(0, 1)),
                      ],
                    ),
                  ),
          ),
        ),
      ),
    );
  }
}
