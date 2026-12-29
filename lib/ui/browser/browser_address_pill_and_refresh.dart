part of '../browser_screen.dart';

enum _ToolbarPanAxis { undecided, horizontal, vertical }

/// Two-pill horizontal swipe address bar with right-thumb ergonomic asymmetry,
/// arc-aware axis locking, true 1:1 tracking, EWMA velocity smoothing, and 0ms switch.
class _SwipeableAddressPill extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final AurexPalette palette;
  final Color accent;
  final bool editingUrl;
  final TextEditingController urlCtrl;
  final FocusNode urlFocus;
  final _TabSwipeBridge swipeBridge;
  final VoidCallback onStartEditing;
  final VoidCallback onStopEditing;
  final ValueChanged<String> onUpdateSuggestions;
  final VoidCallback onSubmitUrl;
  final VoidCallback onOpenSiteInfo;
  final void Function({double fromSwipeFrac}) onOpenFullTabs;

  const _SwipeableAddressPill({
    required this.ctrl,
    required this.tab,
    required this.palette,
    required this.accent,
    required this.editingUrl,
    required this.urlCtrl,
    required this.urlFocus,
    required this.swipeBridge,
    required this.onStartEditing,
    required this.onStopEditing,
    required this.onUpdateSuggestions,
    required this.onSubmitUrl,
    required this.onOpenSiteInfo,
    required this.onOpenFullTabs,
  });

  @override
  State<_SwipeableAddressPill> createState() => _SwipeableAddressPillState();
}

class _SwipeableAddressPillState extends State<_SwipeableAddressPill>
    with TickerProviderStateMixin {
  late final AnimationController _dragCtrl;
  late final AnimationController _vDragCtrl;
  Timer? _vResetTimer;
  double _pillWidth = 220.0;
  _ToolbarPanAxis _panAxis = _ToolbarPanAxis.undecided;
  double _rawDx = 0.0;
  double _rawDy = 0.0;
  double _smoothVx = 0.0;
  int _lastUpdateUs = 0;
  bool _crossedThreshold = false;
  bool _isSettlingCommit = false;

  static const double _cardGap = 10.0;
  static const _settleSpring = SpringDescription(mass: 1.0, stiffness: 360.0, damping: 34.0);
  static const _cancelSpring = SpringDescription(mass: 1.0, stiffness: 400.0, damping: 34.0);

  @override
  void initState() {
    super.initState();
    _dragCtrl = AnimationController.unbounded(vsync: this, value: 0.0)
      ..addListener(_syncBridgeDrag);
    _vDragCtrl = AnimationController.unbounded(vsync: this, value: 0.0)
      ..addListener(_syncBridgeVerticalDrag);
    _attachBridge();
  }

  void _syncBridgeVerticalDrag() {
    widget.swipeBridge.verticalDragPx.value = _vDragCtrl.value;
  }

  void _attachBridge() {
    widget.swipeBridge.attach(
      owner: this,
      onPanStart: _handlePanStart,
      onPanUpdate: _handlePanUpdate,
      onPanEnd: _handlePanEnd,
      onPanCancel: _handlePanCancel,
    );
  }

  void _syncBridgeDrag() {
    widget.swipeBridge.dragPx.value = _dragCtrl.value;
  }

  @override
  void didUpdateWidget(covariant _SwipeableAddressPill oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.swipeBridge != widget.swipeBridge) {
      oldWidget.swipeBridge.detach(this);
      _attachBridge();
    }
    if (widget.editingUrl && !oldWidget.editingUrl) {
      _dragCtrl.stop();
      _isSettlingCommit = false;
      _dragCtrl.value = 0.0;
      widget.swipeBridge.dragPx.value = 0.0;
      widget.swipeBridge.armed.value = false;
    }
  }

  @override
  void dispose() {
    _vResetTimer?.cancel();
    widget.swipeBridge.detach(this);
    _dragCtrl.removeListener(_syncBridgeDrag);
    _dragCtrl.dispose();
    _vDragCtrl.removeListener(_syncBridgeVerticalDrag);
    _vDragCtrl.dispose();
    super.dispose();
  }

  double get _travel => math.max(80.0, _pillWidth) + _cardGap;

  double _rubberBand(double offset, double limit) {
    final abs = offset.abs();
    if (abs == 0.0 || limit <= 0.0) return 0.0;
    final damped = (abs * limit) / (abs + limit);
    return offset < 0 ? -damped : damped;
  }

  void _handlePanStart(DragStartDetails d) {
    if (widget.editingUrl) return;
    _vResetTimer?.cancel();
    _dragCtrl.stop();
    _vDragCtrl.stop();
    if (_isSettlingCommit || _dragCtrl.value != 0.0) {
      _isSettlingCommit = false;
      _dragCtrl.value = 0.0;
      widget.swipeBridge.dragPx.value = 0.0;
    }
    if (_vDragCtrl.value != 0.0) {
      _vDragCtrl.value = 0.0;
      widget.swipeBridge.verticalDragPx.value = 0.0;
    }
    _panAxis = _ToolbarPanAxis.undecided;
    _rawDx = 0.0;
    _rawDy = 0.0;
    _smoothVx = 0.0;
    _lastUpdateUs = d.sourceTimeStamp?.inMicroseconds ?? 0;
    _crossedThreshold = false;
    widget.swipeBridge.armed.value = false;
  }

  void _handlePanUpdate(DragUpdateDetails d) {
    if (widget.editingUrl) return;
    _rawDx += d.delta.dx;
    _rawDy += d.delta.dy;

    final nowUs = d.sourceTimeStamp?.inMicroseconds ?? DateTime.now().microsecondsSinceEpoch;
    if (_lastUpdateUs > 0 && nowUs > _lastUpdateUs) {
      final dtSec = (nowUs - _lastUpdateUs) / 1000000.0;
      if (dtSec > 0.001 && dtSec < 0.12) {
        final instVx = d.delta.dx / dtSec;
        _smoothVx = _smoothVx == 0.0 ? instVx : (_smoothVx * 0.45 + instVx * 0.55);
      }
    }
    _lastUpdateUs = nowUs;

    if (_panAxis == _ToolbarPanAxis.undecided) {
      final absX = _rawDx.abs();
      final absY = _rawDy.abs();
      // Right-thumb arc-aware lock: tolerates up to ~57° diagonal swipe before rejecting horizontal.
      if (widget.ctrl.swipeLinkTabSwitch && absX >= 7.0 && absX >= absY * 0.65) {
        _panAxis = _ToolbarPanAxis.horizontal;
      } else if (!widget.swipeBridge.suppressVerticalTray && absY >= 10.0 && absY > absX * 1.25) {
        final validTrayDir = (!widget.ctrl.barTop && _rawDy < 0) || (widget.ctrl.barTop && _rawDy > 0);
        if (validTrayDir) {
          _panAxis = _ToolbarPanAxis.vertical;
        }
      }
    }

    if (_panAxis == _ToolbarPanAxis.vertical) {
      final validDir = (!widget.ctrl.barTop && _rawDy < 0) || (widget.ctrl.barTop && _rawDy > 0);
      final clampedY = validDir ? _rubberBand(_rawDy, 145.0) : 0.0;
      _vDragCtrl.value = clampedY;
      widget.swipeBridge.verticalDragPx.value = clampedY;
      if (validDir && !_crossedThreshold && _rawDy.abs() >= 28.0) {
        _crossedThreshold = true;
        AurexHaptics.threshold();
      } else if (_crossedThreshold && _rawDy.abs() < 20.0) {
        _crossedThreshold = false;
      }
      return;
    }

    if (_panAxis != _ToolbarPanAxis.horizontal) return;

    final travel = _travel;
    widget.swipeBridge.travelWidth = travel;
    final switchDir = _rawDx >= 0 ? -1 : 1;
    final hasNeighbor = widget.ctrl.adjacentModeTab(switchDir) != null;

    // Right-thumb asymmetric arming threshold:
    // Rightward retraction (prev tab) is naturally shorter than leftward extension (next tab).
    final thresh = _rawDx >= 0
        ? math.min(travel * 0.14, 20.0)
        : math.min(travel * 0.19, 28.0);

    if (hasNeighbor && !_crossedThreshold && _rawDx.abs() >= thresh) {
      _crossedThreshold = true;
      widget.swipeBridge.armed.value = true;
      AurexHaptics.threshold();
    } else if (_crossedThreshold && _rawDx.abs() < thresh * 0.72) {
      _crossedThreshold = false;
      widget.swipeBridge.armed.value = false;
    }

    // True 1:1 tracking up to 85% of pill width, then gentle rubber-band (no erratic mid-drag wrap).
    final double vis;
    if (hasNeighbor) {
      final maxLinear = travel * 0.85;
      if (_rawDx.abs() <= maxLinear) {
        vis = _rawDx;
      } else {
        final sign = _rawDx > 0 ? 1.0 : -1.0;
        vis = sign * (maxLinear + _rubberBand(_rawDx.abs() - maxLinear, travel * 0.22));
      }
    } else {
      vis = _rubberBand(_rawDx, 34.0);
    }

    _dragCtrl.value = vis;
  }

  void _handlePanEnd(DragEndDetails d) {
    if (widget.editingUrl) return;
    final releaseVx = d.velocity.pixelsPerSecond.dx;
    final releaseVy = d.velocity.pixelsPerSecond.dy;

    if (_panAxis == _ToolbarPanAxis.vertical) {
      _crossedThreshold = false;
      final openUp = !widget.ctrl.barTop && (_rawDy < -24 || releaseVy < -240);
      final openDown = widget.ctrl.barTop && (_rawDy > 24 || releaseVy > 240);
      _panAxis = _ToolbarPanAxis.undecided;
      if (openUp || openDown) {
        _vResetTimer?.cancel();
        _vDragCtrl.value = 0.0;
        widget.swipeBridge.verticalDragPx.value = 0.0;
        widget.onOpenFullTabs(fromSwipeFrac: 0.0);
      } else {
        final sim = SpringSimulation(
          _cancelSpring,
          _vDragCtrl.value,
          0.0,
          (releaseVy * 0.35).clamp(-1000.0, 1000.0),
        );
        _vDragCtrl.animateWith(sim);
      }
      return;
    }

    // Catch ultra-short, fast vertical or horizontal flicks that released right at the axis-lock boundary.
    if (_panAxis == _ToolbarPanAxis.undecided) {
      final fastVerticalUp = !widget.swipeBridge.suppressVerticalTray &&
          !widget.ctrl.barTop &&
          _rawDy <= -10.0 &&
          releaseVy <= -240.0 &&
          _rawDy.abs() >= _rawDx.abs();
      final fastVerticalDown = !widget.swipeBridge.suppressVerticalTray &&
          widget.ctrl.barTop &&
          _rawDy >= 10.0 &&
          releaseVy >= 240.0 &&
          _rawDy.abs() >= _rawDx.abs();
      if (fastVerticalUp || fastVerticalDown) {
        _panAxis = _ToolbarPanAxis.undecided;
        widget.onOpenFullTabs(fromSwipeFrac: 0.0);
        return;
      }
      if (widget.ctrl.swipeLinkTabSwitch &&
          _rawDx.abs() >= 6.0 &&
          _rawDx.abs() >= _rawDy.abs() * 0.75 &&
          releaseVx.abs() >= 240.0) {
        _panAxis = _ToolbarPanAxis.horizontal;
      } else {
        _panAxis = _ToolbarPanAxis.undecided;
        return;
      }
    }

    final travel = _travel;
    widget.swipeBridge.travelWidth = travel;

    // Deliberate reversal check: only cancel when the user hasn't already dragged
    // past 35% of the pill travel and flicks back in the opposite direction.
    final reversed = _rawDx.abs() < travel * 0.35 &&
        ((_rawDx > 0 && releaseVx < -150.0) || (_rawDx < 0 && releaseVx > 150.0));

    // Fuse EWMA drag velocity with release velocity so thumb lift-off deceleration never drops quick flicks.
    double effectiveVx = releaseVx;
    if (!reversed) {
      if (_rawDx >= 0) {
        effectiveVx = math.max(releaseVx, _smoothVx);
      } else {
        effectiveVx = math.min(releaseVx, _smoothVx);
      }
    }

    int? switchDir;
    if (!reversed) {
      if (_rawDx > 0) {
        // Right swipe -> previous tab (-1): shorter distance & lower velocity for right-thumb retraction.
        final rightDist = _rawDx >= math.min(travel * 0.14, 20.0);
        final rightFlick = _rawDx >= 8.0 && effectiveVx >= 110.0;
        if (rightDist || rightFlick) switchDir = -1;
      } else if (_rawDx < 0) {
        // Left swipe -> next tab (+1): slightly firmer to avoid accidental triggers during leftward reach.
        final leftDist = -_rawDx >= math.min(travel * 0.19, 28.0);
        final leftFlick = -_rawDx >= 10.0 && effectiveVx <= -155.0;
        if (leftDist || leftFlick) switchDir = 1;
      }
    }

    final canSwitch = switchDir != null && widget.ctrl.adjacentModeTab(switchDir) != null;
    widget.swipeBridge.armed.value = false;
    _panAxis = _ToolbarPanAxis.undecided;

    if (canSwitch) {
      final curVis = _dragCtrl.value;
      AurexHaptics.pageSnap();
      widget.ctrl.switchAdjacentModeTab(switchDir);
      widget.swipeBridge.notifyCommit(switchDir);

      if (MediaQuery.disableAnimationsOf(context)) {
        _isSettlingCommit = false;
        _dragCtrl.value = 0.0;
        widget.swipeBridge.dragPx.value = 0.0;
        return;
      }

      // 0ms immediate tab switch: seamlessly continue BOTH the pill and the live page carousel
      // on one critically-damped spring from the exact release offset into 0.0.
      _isSettlingCommit = true;
      final startOffset = curVis + (switchDir == -1 ? -travel : travel);
      _dragCtrl.value = startOffset;
      widget.swipeBridge.dragPx.value = startOffset;
      final settleVel = (effectiveVx * 0.55).clamp(-1600.0, 1600.0);
      final sim = SpringSimulation(_settleSpring, startOffset, 0.0, settleVel);
      _dragCtrl.animateWith(sim).whenComplete(() {
        if (!mounted) return;
        _isSettlingCommit = false;
        if (_dragCtrl.value.abs() < 0.5) {
          _dragCtrl.value = 0.0;
          widget.swipeBridge.dragPx.value = 0.0;
        }
      });
    } else {
      _isSettlingCommit = false;
      if (MediaQuery.disableAnimationsOf(context)) {
        _dragCtrl.value = 0.0;
        widget.swipeBridge.dragPx.value = 0.0;
        return;
      }
      final sim = SpringSimulation(_cancelSpring, _dragCtrl.value, 0.0, (releaseVx * 0.4).clamp(-1100.0, 1100.0));
      _dragCtrl.animateWith(sim);
    }
  }

  void _handlePanCancel() {
    widget.swipeBridge.armed.value = false;
    _vResetTimer?.cancel();
    _crossedThreshold = false;
    _panAxis = _ToolbarPanAxis.undecided;
    _isSettlingCommit = false;
    if (_vDragCtrl.value != 0.0) {
      final sim = SpringSimulation(_cancelSpring, _vDragCtrl.value, 0.0, 0.0);
      _vDragCtrl.animateWith(sim);
    } else {
      widget.swipeBridge.verticalDragPx.value = 0.0;
    }
    if (_dragCtrl.value != 0.0) {
      final sim = SpringSimulation(_cancelSpring, _dragCtrl.value, 0.0, 0.0);
      _dragCtrl.animateWith(sim);
    } else {
      widget.swipeBridge.dragPx.value = 0.0;
    }
  }

  Widget _buildPillCard(BrowserTab t, {required bool isCurrent, required double addrHeight}) {
    final ctrl = widget.ctrl;
    final p = widget.palette;
    final accent = t.incognito ? const Color(0xFFBF5AF2) : widget.accent;
    final loading = !t.isHome && t.progress < 0.99;
    final host = hostOfUrl(t.url);
    final isInternal = t.url.startsWith('https://aurex-ext.local/') ||
        t.url.startsWith('file://') ||
        t.url.startsWith('about:') ||
        t.url.startsWith('data:');
    final security = isInternal
        ? _SiteSecurityLevel.internal
        : (t.url.startsWith('https://') ? _SiteSecurityLevel.secure : _SiteSecurityLevel.insecure);
    final isEditing = isCurrent && widget.editingUrl;

    return Container(
      height: addrHeight,
      decoration: aurexInnerAddressDecoration(
        p,
        incognito: t.incognito,
        focused: isEditing,
        accent: accent,
      ),
      clipBehavior: Clip.antiAlias,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (isCurrent)
            AnimatedBuilder(
              animation: ctrl.downloads,
              builder: (_, __) {
                final active = ctrl.downloads.items.where((d) => d.status == DlStatus.running).toList();
                if (active.isEmpty) return const SizedBox.shrink();
                final avg = (active.fold<double>(0, (s, d) => s + d.progress.clamp(0.0, 1.0)) / active.length).clamp(0.02, 1.0);
                return TweenAnimationBuilder<double>(
                  tween: Tween<double>(end: avg),
                  duration: const Duration(milliseconds: 220),
                  curve: AurexMotion.easeApple,
                  builder: (_, val, __) => FractionallySizedBox(
                    alignment: Alignment.centerLeft,
                    widthFactor: val.clamp(0.02, 1.0),
                    child: DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          stops: const [0.0, 0.85, 1.0],
                          colors: [
                            accent.withValues(alpha: p.dark ? 0.24 : 0.16),
                            accent.withValues(alpha: p.dark ? 0.36 : 0.26),
                            accent.withValues(alpha: p.dark ? 0.50 : 0.36),
                          ],
                        ),
                        border: Border(
                          right: BorderSide(
                            color: accent.withValues(alpha: p.dark ? 0.72 : 0.58),
                            width: 2.0,
                          ),
                        ),
                      ),
                    ),
                  ),
                );
              },
            ),
          if (t.isHome && !isEditing)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 13),
              child: Row(
                children: [
                  AppleIcon(AppleIcons.search, size: 16, color: p.textSecondary),
                  const SizedBox(width: 9),
                  Expanded(
                    child: Text(
                      ctrl.t('Search or enter website'),
                      style: TextStyle(
                        color: p.textSecondary,
                        fontSize: 14.5,
                        fontWeight: FontWeight.w500,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ],
              ),
            )
          else
            Padding(
              padding: EdgeInsets.only(left: isEditing ? 14 : 6, right: 4),
              child: Row(
                children: [
                  if (!isEditing && !t.isHome) ...[
                    Semantics(
                      label: 'Site info and security',
                      button: true,
                      child: GlowPress(
                        radius: 10,
                        haptic: false,
                        onTap: isCurrent
                            ? () {
                                AurexHaptics.tick();
                                widget.onOpenSiteInfo();
                              }
                            : null,
                        child: SizedBox(
                          width: 32,
                          height: 32,
                          child: Center(child: SiteBadge(host: host, size: 19, letter: '')),
                        ),
                      ),
                    ),
                    const SizedBox(width: 4),
                  ],
                  Expanded(
                    child: isEditing
                        ? TextField(
                            controller: widget.urlCtrl,
                            focusNode: widget.urlFocus,
                            autofocus: true,
                            keyboardType: TextInputType.url,
                            textInputAction: TextInputAction.go,
                            autocorrect: false,
                            enableSuggestions: false,
                            style: TextStyle(color: p.textPrimary, fontSize: 15),
                            decoration: InputDecoration(
                              hintText: ctrl.t('Search or enter website'),
                              hintStyle: TextStyle(color: p.textTertiary, fontSize: 14.5),
                              border: InputBorder.none,
                              isDense: true,
                            ),
                            onTap: () {
                              unawaited(SystemChannels.textInput.invokeMethod<void>('TextInput.show').catchError((_) {}));
                            },
                            onChanged: widget.onUpdateSuggestions,
                            onSubmitted: (_) => widget.onSubmitUrl(),
                            onEditingComplete: widget.onSubmitUrl,
                          )
                        : Text(
                            host.isNotEmpty ? host : ctrl.t('New tab'),
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 14.5,
                              fontWeight: FontWeight.w500,
                            ),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                  ),
                  if (isEditing)
                    GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {
                        if (widget.urlCtrl.text.isEmpty) {
                          widget.onStopEditing();
                        } else {
                          widget.urlCtrl.clear();
                          widget.onUpdateSuggestions('');
                        }
                      },
                      child: SizedBox(
                        width: 30,
                        height: 30,
                        child: Center(child: AppleIcon(AppleIcons.close, size: 15, color: p.textTertiary)),
                      ),
                    )
                  else if (!t.isHome)
                    Semantics(
                      label: loading ? 'Stop loading' : 'Reload page',
                      button: true,
                      child: GlowPress(
                        radius: 12,
                        haptic: false,
                        onTap: isCurrent
                            ? () {
                                AurexHaptics.tick();
                                if (loading) {
                                  ctrl.webControllers[t.id]?.stopLoading();
                                } else {
                                  ctrl.webControllers[t.id]?.reload();
                                }
                              }
                            : null,
                        child: SizedBox(
                          width: 34,
                          height: 34,
                          child: Center(
                            child: AnimatedSwitcher(
                              duration: const Duration(milliseconds: 140),
                              switchInCurve: AurexMotion.easeApple,
                              switchOutCurve: AurexMotion.easeExit,
                              child: loading
                                  ? AppleIcon(
                                      AppleIcons.close,
                                      key: const ValueKey('stop_load'),
                                      size: 16,
                                      color: p.textPrimary,
                                    )
                                  : _SecurityReloadGlyph(
                                      key: ValueKey('reload_${security.name}'),
                                      security: security,
                                      ringColor: p.textPrimary.withValues(alpha: 0.88),
                                      lockColor: switch (security) {
                                        _SiteSecurityLevel.secure => p.dark
                                            ? const Color(0xFF34D399)
                                            : const Color(0xFF16A34A),
                                        _SiteSecurityLevel.insecure => p.badText,
                                        _SiteSecurityLevel.internal => accent,
                                      },
                                      size: 21,
                                    ),
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            ),
          if (isCurrent && !t.isHome)
            Positioned(
              left: 16,
              right: 16,
              bottom: 2,
              child: ValueListenableBuilder<double>(
                valueListenable: ctrl.loadProgressNotifier,
                builder: (_, prog, __) {
                  final activeProg = t.progress < 0.99 ? t.progress : prog;
                  if (activeProg >= 0.99) return const SizedBox.shrink();
                  return ClipRRect(
                    borderRadius: BorderRadius.circular(99),
                    child: LinearProgressIndicator(
                      value: activeProg.clamp(0.06, 1.0),
                      minHeight: 2.0,
                      color: accent,
                      backgroundColor: Colors.transparent,
                    ),
                  );
                },
              ),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final addrHeight = AurexToolbarSpec.addressHeightFor(screenWidth: MediaQuery.sizeOf(context).width);

    return SizedBox(
      height: addrHeight,
      child: LayoutBuilder(
        builder: (context, constraints) {
          if (constraints.maxWidth.isFinite && constraints.maxWidth > 20) {
            _pillWidth = constraints.maxWidth;
            widget.swipeBridge.travelWidth = _travel;
          }
          return RawGestureDetector(
            behavior: HitTestBehavior.opaque,
            gestures: widget.editingUrl
                ? const <Type, GestureRecognizerFactory>{}
                : <Type, GestureRecognizerFactory>{
                    TapGestureRecognizer: GestureRecognizerFactoryWithHandlers<TapGestureRecognizer>(
                      () => TapGestureRecognizer(),
                      (TapGestureRecognizer instance) {
                        instance.onTap = widget.onStartEditing;
                      },
                    ),
                    LongPressGestureRecognizer: GestureRecognizerFactoryWithHandlers<LongPressGestureRecognizer>(
                      () => LongPressGestureRecognizer(duration: kAurexHoldDuration),
                      (LongPressGestureRecognizer instance) {
                        instance.onLongPress = () {
                          if (!tab.isHome && tab.url.isNotEmpty) {
                            AurexHaptics.hold();
                            Clipboard.setData(ClipboardData(text: tab.url));
                            ctrl.notify(ctrl.t('Link copied'));
                          }
                        };
                      },
                    ),
                  },
            child: ClipRRect(
              borderRadius: BorderRadius.circular(AurexToolbarSpec.innerRadius),
              child: AnimatedBuilder(
                animation: _dragCtrl,
                child: _buildPillCard(tab, isCurrent: true, addrHeight: addrHeight),
                builder: (_, currentCard) {
                  final dx = _dragCtrl.value;
                  if (dx.abs() < 0.5 || widget.editingUrl) {
                    return currentCard!;
                  }
                  final travel = _travel;
                  final f = (dx.abs() / travel).clamp(0.0, 1.0);
                  final dir = dx > 0 ? 1.0 : -1.0;
                  final neighbor = ctrl.adjacentModeTab(dx > 0 ? -1 : 1);

                  return Stack(
                    fit: StackFit.expand,
                    children: [
                      Transform.translate(
                        offset: Offset(dx, 0),
                        child: Opacity(
                          opacity: (1.0 - 0.40 * f).clamp(0.40, 1.0),
                          child: currentCard!,
                        ),
                      ),
                      if (neighbor != null)
                        Transform.translate(
                          offset: Offset(dx - dir * travel, 0),
                          child: Opacity(
                            opacity: (0.60 + 0.40 * f).clamp(0.0, 1.0),
                            child: IgnorePointer(
                              child: _buildPillCard(neighbor, isCurrent: false, addrHeight: addrHeight),
                            ),
                          ),
                        ),
                    ],
                  );
                },
              ),
            ),
          );
        },
      ),
    );
  }
}

enum _SiteSecurityLevel { secure, insecure, internal }

/// Merged Reload + Connection Security Lock glyph:
/// Outer clockwise reload arrow with a centered mini padlock indicating HTTPS / HTTP / internal security.
class _SecurityReloadGlyph extends StatelessWidget {
  final _SiteSecurityLevel security;
  final Color ringColor;
  final Color lockColor;
  final double size;

  const _SecurityReloadGlyph({
    super.key,
    required this.security,
    required this.ringColor,
    required this.lockColor,
    this.size = 22,
  });

  @override
  Widget build(BuildContext context) {
    return CustomPaint(
      size: Size.square(size),
      painter: _SecurityReloadPainter(
        security: security,
        ringColor: ringColor,
        lockColor: lockColor,
      ),
    );
  }
}

class _SecurityReloadPainter extends CustomPainter {
  final _SiteSecurityLevel security;
  final Color ringColor;
  final Color lockColor;

  const _SecurityReloadPainter({
    required this.security,
    required this.ringColor,
    required this.lockColor,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final s = math.min(size.width, size.height);
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;

    // 1. Outer clockwise reload arc + crisp SF-Symbol-style arrowhead without
    //    offscreen saveLayer allocation so toolbar repaints stay GPU-cheap.
    final ringRadius = s * 0.415;
    final ringStroke = (s * 0.084).clamp(1.5, 2.0);

    final ringPaint = Paint()
      ..color = ringColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = ringStroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..isAntiAlias = true;

    const startAngle = 0.16 * math.pi;
    const sweepAngle = 1.54 * math.pi;
    const endAngle = startAngle + sweepAngle;
    final arcRect = Rect.fromCircle(center: Offset(cx, cy), radius: ringRadius);
    canvas.drawArc(arcRect, startAngle, sweepAngle, false, ringPaint);

    // Smooth filled arrowhead aligned with the arc's clockwise tangent
    final endX = cx + ringRadius * math.cos(endAngle);
    final endY = cy + ringRadius * math.sin(endAngle);
    final dir = endAngle + math.pi * 0.5 + 0.14;
    final perp = dir + math.pi * 0.5;
    final tipFwd = s * 0.13;
    final baseBack = s * 0.08;
    final halfW = s * 0.135;

    final tip = Offset(endX + tipFwd * math.cos(dir), endY + tipFwd * math.sin(dir));
    final baseCenter = Offset(endX - baseBack * math.cos(dir), endY - baseBack * math.sin(dir));
    final leftWing = Offset(baseCenter.dx + halfW * math.cos(perp), baseCenter.dy + halfW * math.sin(perp));
    final rightWing = Offset(baseCenter.dx - halfW * math.cos(perp), baseCenter.dy - halfW * math.sin(perp));

    final headPath = Path()
      ..moveTo(tip.dx, tip.dy)
      ..lineTo(leftWing.dx, leftWing.dy)
      ..lineTo(rightWing.dx, rightWing.dy)
      ..close();
    final headFill = Paint()
      ..color = ringColor
      ..style = PaintingStyle.fill
      ..isAntiAlias = true;
    final headRound = Paint()
      ..color = ringColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = (s * 0.045).clamp(0.75, 1.1)
      ..strokeJoin = StrokeJoin.round
      ..isAntiAlias = true;
    canvas.drawPath(headPath, headFill);
    canvas.drawPath(headPath, headRound);

    // 2. Optically centered, slender Apple-style mini padlock inside the ring
    final bodyW = s * 0.295;
    final bodyH = s * 0.22;
    final shackleR = bodyW * 0.29;
    final shackleStroke = (s * 0.060).clamp(1.1, 1.5);
    final shackleDrop = s * 0.052;
    final totalLockH = bodyH + shackleR + shackleDrop;
    final bodyTop = cy - totalLockH * 0.5 + shackleR + shackleDrop + s * 0.015;

    final bodyRect = RRect.fromRectAndRadius(
      Rect.fromLTWH(cx - bodyW * 0.5, bodyTop, bodyW, bodyH),
      Radius.circular(s * 0.064),
    );
    final bodyPaint = Paint()
      ..color = lockColor
      ..style = PaintingStyle.fill
      ..isAntiAlias = true;
    canvas.drawRRect(bodyRect, bodyPaint);

    final shacklePaint = Paint()
      ..color = lockColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = shackleStroke
      ..strokeCap = StrokeCap.round
      ..isAntiAlias = true;

    if (security == _SiteSecurityLevel.insecure) {
      // Unlatched shackle lifted slightly up-left for HTTP / insecure sites
      final openCenter = Offset(cx - shackleR * 0.20, bodyTop - shackleDrop);
      final shacklePath = Path()
        ..moveTo(openCenter.dx - shackleR, bodyTop + shackleStroke * 0.15)
        ..lineTo(openCenter.dx - shackleR, openCenter.dy)
        ..arcTo(
          Rect.fromCircle(center: openCenter, radius: shackleR),
          math.pi,
          0.74 * math.pi,
          false,
        );
      canvas.drawPath(shacklePath, shacklePaint);
    } else {
      final shackleCenter = Offset(cx, bodyTop - shackleDrop);
      final shacklePath = Path()
        ..moveTo(cx - shackleR, bodyTop + shackleStroke * 0.15)
        ..lineTo(cx - shackleR, shackleCenter.dy)
        ..arcTo(
          Rect.fromCircle(center: shackleCenter, radius: shackleR),
          math.pi,
          math.pi,
          false,
        )
        ..lineTo(cx + shackleR, bodyTop + shackleStroke * 0.15);
      canvas.drawPath(shacklePath, shacklePaint);
    }
  }

  @override
  bool shouldRepaint(covariant _SecurityReloadPainter oldDelegate) =>
      oldDelegate.security != security ||
      oldDelegate.ringColor != ringColor ||
      oldDelegate.lockColor != lockColor;
}

/// Compact icon-only Liquid Glass pull-to-refresh orb with rubber-band drop,
/// spring arm pop, and smooth spin-out animation on release.
class _PullRefreshOrb extends StatefulWidget {
  final ValueListenable<({double progress, bool armed, bool triggered})> listenable;
  final Color accent;
  const _PullRefreshOrb({required this.listenable, required this.accent});

  @override
  State<_PullRefreshOrb> createState() => _PullRefreshOrbState();
}

class _PullRefreshOrbState extends State<_PullRefreshOrb> with SingleTickerProviderStateMixin {
  late final AnimationController _spinCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 620),
  );
  Timer? _hideTimer;
  bool _refreshing = false;
  double _lastAngle = 0.0;

  @override
  void initState() {
    super.initState();
    widget.listenable.addListener(_onPtrChanged);
  }

  @override
  void didUpdateWidget(covariant _PullRefreshOrb oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.listenable != widget.listenable) {
      oldWidget.listenable.removeListener(_onPtrChanged);
      widget.listenable.addListener(_onPtrChanged);
    }
  }

  void _onPtrChanged() {
    final v = widget.listenable.value;
    if (v.triggered) {
      _hideTimer?.cancel();
      setState(() => _refreshing = true);
      _spinCtrl.repeat();
      _hideTimer = Timer(const Duration(milliseconds: 560), () {
        if (!mounted) return;
        _spinCtrl.stop();
        setState(() => _refreshing = false);
      });
    } else if (v.progress > 0.04) {
      if (_refreshing) {
        _hideTimer?.cancel();
        _spinCtrl.stop();
        setState(() => _refreshing = false);
      }
      _lastAngle = v.progress * 5.6;
    }
  }

  @override
  void dispose() {
    widget.listenable.removeListener(_onPtrChanged);
    _hideTimer?.cancel();
    _spinCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<({double progress, bool armed, bool triggered})>(
      valueListenable: widget.listenable,
      builder: (_, ptr, __) {
        final active = _refreshing || ptr.progress > 0.04;
        if (!active) return const SizedBox.shrink();
        final rawP = _refreshing ? 1.0 : ptr.progress.clamp(0.0, 1.3);
        // Rubber-band damping past threshold for physical iOS feel
        final damped = rawP <= 1.0 ? rawP : 1.0 + (rawP - 1.0) * 0.35;
        final opacity = _refreshing ? 1.0 : (rawP * 1.5).clamp(0.0, 1.0);
        final armedOrSpin = _refreshing || ptr.armed;
        final scale = _refreshing
            ? 1.0
            : (0.72 + 0.28 * rawP.clamp(0.0, 1.0)) + (ptr.armed ? 0.10 : 0.0);

        return AnimatedPadding(
          duration: _refreshing ? const Duration(milliseconds: 180) : Duration.zero,
          curve: AurexMotion.easeSpring,
          padding: EdgeInsets.only(top: damped * 34),
          child: Center(
            child: AnimatedOpacity(
              duration: const Duration(milliseconds: 150),
              opacity: opacity,
              child: AnimatedScale(
                duration: const Duration(milliseconds: 170),
                curve: AurexMotion.easeSpring,
                scale: scale,
                child: SizedBox(
                  width: 42,
                  height: 42,
                  child: GlassSurface(
                    radius: 999,
                    variant: armedOrSpin ? GlassVariant.tinted : GlassVariant.bar,
                    tint: armedOrSpin ? widget.accent : null,
                    padding: EdgeInsets.zero,
                    child: Center(
                      child: _refreshing
                          ? AnimatedBuilder(
                              animation: _spinCtrl,
                              builder: (_, child) => Transform.rotate(
                                angle: _lastAngle + _spinCtrl.value * 2 * math.pi,
                                child: child,
                              ),
                              child: const AppleIcon(AppleIcons.refresh, size: 19, color: Colors.white),
                            )
                          : Transform.rotate(
                              angle: ptr.progress * 5.6,
                              child: AppleIcon(
                                AppleIcons.refresh,
                                size: 19,
                                color: ptr.armed ? Colors.white : widget.accent,
                              ),
                            ),
                    ),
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
