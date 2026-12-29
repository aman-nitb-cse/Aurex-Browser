part of '../player_hud_widgets.dart';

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

