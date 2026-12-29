import 'package:flutter/material.dart';
import '../../theme/apple_icons.dart';
import '../../theme/aurex_components.dart';
import '../../theme/aurex_theme.dart';
import '../../theme/glass_fx.dart';
import 'perf_tools.dart';

enum ShotExportFormat {
  png('PNG', 'png', 'image/png'),
  jpg('JPG', 'jpg', 'image/jpeg');

  final String label;
  final String ext;
  final String mime;
  const ShotExportFormat(this.label, this.ext, this.mime);
}

class ShotStroke {
  final Color color;
  final double widthFrac;
  final int alpha;
  final List<Offset> normPoints;

  ShotStroke({
    required this.color,
    required this.widthFrac,
    required this.alpha,
    required this.normPoints,
  });

  Map<String, dynamic> toMap() => {
        'color': color.toARGB32(),
        'width': widthFrac,
        'alpha': alpha,
        'points': normPoints.map((pt) => {'x': pt.dx, 'y': pt.dy}).toList(),
      };
}

/// Pure-Dart crop geometry & pixel readout matching Kotlin `ShotUi.kt`.
class ShotCropGeometry {
  final int widthPx;
  final int heightPx;
  final double topFrac;
  final double bottomFrac;

  const ShotCropGeometry({
    required this.widthPx,
    required this.heightPx,
    required this.topFrac,
    required this.bottomFrac,
  });

  int get cropTopPx => (heightPx * topFrac).round().clamp(0, heightPx > 0 ? heightPx - 1 : 0);
  int get cropBottomPx => (heightPx * bottomFrac).round().clamp(cropTopPx + 1, heightPx > 0 ? heightPx : 1);
  int get croppedHeightPx => (cropBottomPx - cropTopPx).clamp(1, heightPx > 0 ? heightPx : 1);
  bool get hasCrop => topFrac > 0.005 || bottomFrac < 0.995;

  String dimensionsLabel({required int pages}) {
    final base = '$widthPx × $croppedHeightPx px';
    if (hasCrop) return '$base · Cropped';
    if (pages > 1) return '$base · $pages pages';
    return base;
  }
}

/// Floating Liquid Glass Long-Screenshot Capture HUD matching Kotlin `ShotUi.kt` (`ShotHud`):
///  - Top floating status capsule with pulsing dot, live page counter & percentage
///  - Right-edge capture progress rail with live scroll position dot
///  - Bottom floating Liquid Glass control capsule (`Cancel` + `Done`)
class ShotHudOverlay extends StatefulWidget {
  final int pages;
  final int maxPages;
  final double coverage;
  final bool manualMode;
  final Color accent;
  final VoidCallback onToggleMode;
  final VoidCallback onCancel;
  final VoidCallback onDone;

  const ShotHudOverlay({
    super.key,
    required this.pages,
    required this.maxPages,
    this.coverage = 0.0,
    this.manualMode = false,
    required this.accent,
    required this.onToggleMode,
    required this.onCancel,
    required this.onDone,
  });

  @override
  State<ShotHudOverlay> createState() => _ShotHudOverlayState();
}

class _ShotHudOverlayState extends State<ShotHudOverlay> with SingleTickerProviderStateMixin {
  late final AnimationController _pulseCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 620),
  );

  @override
  void initState() {
    super.initState();
    if (!AurexPerfTier.instance.reducedMotion) {
      _pulseCtrl.repeat(reverse: true);
    }
  }

  @override
  void dispose() {
    _pulseCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final dark = p.dark;
    final maxP = widget.maxPages.clamp(1, 50);
    final rawCov = widget.coverage > 0.0
        ? widget.coverage
        : (widget.pages <= 0 ? 0.06 : (widget.pages / maxP));
    final cov = rawCov.clamp(0.06, 1.0);
    final pct = (cov * 100).round().clamp(0, 100);
    final isManual = widget.manualMode;
    final dotColor = isManual ? const Color(0xFFFF9F0A) : widget.accent;
    final statusText = widget.pages > 0
        ? (isManual ? 'Manual · Page ${widget.pages}' : 'Auto · Page ${widget.pages}/$maxP')
        : 'Preparing screenshot…';
    final subText = isManual
        ? 'Scroll page manually · $pct% captured'
        : '$pct% captured · Tap Manual to scroll';

    return Stack(
      fit: StackFit.expand,
      children: [
        // Top floating status pill
        Positioned(
          top: 12,
          left: 16,
          right: 16,
          child: Center(
            child: LiquidWindowDrag(
              maxPullDp: 28,
              child: GlassSurface(
                radius: 99,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    AnimatedBuilder(
                      animation: _pulseCtrl,
                      builder: (_, __) => Container(
                        width: 8,
                        height: 8,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          color: dotColor.withValues(
                            alpha: isManual ? 1.0 : (0.35 + 0.65 * _pulseCtrl.value),
                          ),
                        ),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          statusText,
                          style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600),
                        ),
                        if (widget.pages > 0)
                          Text(
                            subText,
                            style: TextStyle(color: p.textTertiary, fontSize: 11),
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),

        // Right-edge capture progress rail
        Positioned(
          right: 8,
          top: 0,
          bottom: 0,
          child: IgnorePointer(
            child: Center(
              child: SizedBox(
                width: 14,
                height: 200,
                child: Stack(
                  alignment: Alignment.topCenter,
                  children: [
                    Container(
                      width: 4,
                      height: 200,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(99),
                        color: dark
                            ? Colors.white.withValues(alpha: 0.24)
                            : Colors.black.withValues(alpha: 0.16),
                      ),
                      alignment: Alignment.topCenter,
                      child: AnimatedContainer(
                        duration: const Duration(milliseconds: 200),
                        width: 4,
                        height: 200 * cov,
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(99),
                          color: widget.accent,
                        ),
                      ),
                    ),
                    AnimatedPositioned(
                      duration: const Duration(milliseconds: 160),
                      top: (186 * cov).clamp(0.0, 186.0),
                      child: Container(
                        width: 14,
                        height: 14,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          color: dark ? Colors.white : widget.accent,
                          border: Border.all(
                            color: dark ? Colors.black.withValues(alpha: 0.25) : Colors.white,
                            width: 1.5,
                          ),
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),

        // Bottom Liquid Glass control capsule (Cancel + Done)
        Positioned(
          left: 16,
          right: 16,
          bottom: comfortableNavBottomPadding(context, extra: 12),
          child: Center(
            child: LiquidWindowDrag(
              maxPullDp: 28,
              child: GlassSurface(
                radius: 28,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(6),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    GlassIconButton(
                      icon: AppleIcons.close,
                      semanticLabel: 'Cancel screenshot',
                      size: 42,
                      iconSize: 17,
                      filled: false,
                      onTap: widget.onCancel,
                    ),
                    const SizedBox(width: 6),
                    GlassPillButton(
                      text: isManual ? 'Auto' : 'Manual',
                      icon: isManual ? AppleIcons.autoScroll : AppleIcons.pause,
                      onTap: widget.onToggleMode,
                    ),
                    const SizedBox(width: 6),
                    GlassPillButton(
                      text: 'Done',
                      icon: AppleIcons.check,
                      accent: true,
                      accentColor: widget.accent,
                      onTap: widget.onDone,
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ],
    );
  }
}
