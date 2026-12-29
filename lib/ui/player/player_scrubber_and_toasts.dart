part of '../player_hud_widgets.dart';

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

