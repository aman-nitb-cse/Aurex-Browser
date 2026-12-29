import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/haptics_engine.dart';
import '../core/engines/media_coordinator.dart';
import '../core/engines/player_prefs_engine.dart';
import '../core/engines/subtitle_engine.dart';
import '../core/engines/web_video_adapter.dart';
import '../core/native_bridge.dart';
import '../core/sponsor_block.dart';
import '../theme/aurex_theme.dart';
import 'player_hud_widgets.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
/// Unified Aurex Inline Web Player Overlay rendered inside `BrowserScreen`'s `Stack`
/// above the live WebView. Uses the EXACT SAME [AurexUnifiedPlayerHud] as
/// [VideoPlayerScreen] so online web playback and local/ExoPlayer playback have
/// 100% identical buttons, zero-delay gestures, haptics, animations, panels, and behavior.
class InlineWebPlayerOverlay extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final AurexWebViewController web;
  final VoidCallback onClose;
  final VoidCallback onMinimizeToMiniPip;
  final VoidCallback onEnterSystemPip;
  final VoidCallback onHandoffToExo;

  const InlineWebPlayerOverlay({
    super.key,
    required this.ctrl,
    required this.tab,
    required this.web,
    required this.onClose,
    required this.onMinimizeToMiniPip,
    required this.onEnterSystemPip,
    required this.onHandoffToExo,
  });

  @override
  State<InlineWebPlayerOverlay> createState() => _InlineWebPlayerOverlayState();
}

class _InlineWebPlayerOverlayState extends State<InlineWebPlayerOverlay>
    with TickerProviderStateMixin {
  final GlobalKey<AurexUnifiedPlayerHudState> _hudKey = GlobalKey();
  late final WebVideoAdapter _adapter;
  late final AnimationController _enterCtrl;
  late final AnimationController _pipMorphCtrl;
  bool _exiting = false;
  bool _rotating = false;
  bool _forcedLandscape = false;
  bool _userOverrodeOrientation = false;
  bool _appliedAutoOrientation = false;
  bool? _lastLandscape;
  int _aspectMode = 0; // 0 = Fit ('contain'), 1 = Crop ('cover'), 2 = Fill ('fill')
  PlayerConfig _cfg = PlayerPrefsEngine.instance.config;

  List<WebQualityOption> _qualities = const [];
  bool _loadingQualities = false;
  String _activeQualityLabel = 'Auto';

  List<WebAudioOption> _audioTracks = const [];
  String _activeAudioLabel = 'Default';

  List<WebCaptionOption> _captions = const [];
  bool _captionsOn = false;
  String _pickedSubLabel = '';
  List<SubtitleCue> _pickedSubCues = const [];
  bool _usingPickedSub = false;
  bool _controlsVisible = true;
  int _subSizeIdx = 1;
  int _subColorIdx = 0;
  int _subBgIdx = 0;
  int _subPosIdx = 1;
  bool _subBold = true;
  int _subOffsetMs = 0;

  String _sbVideoId = '';
  List<SbSegment> _sbSegments = const [];
  final Set<String> _sbSkippedUuids = {};
  SbSkipNotice? _sbNotice;
  Timer? _sbNoticeTimer;
  int _qSwitchLockPosMs = -1;
  int _qSwitchLockDurMs = 0;
  bool _qSwitchLockPlaying = false;
  int _qSwitchLockUntilMs = 0;

  static String _fitStringForMode(int mode) {
    if (mode == 1) return 'cover';
    if (mode == 2) return 'fill';
    return 'contain';
  }

  @override
  void initState() {
    super.initState();
    HapticsEngine.fire(Hx.windowOpen);
    _adapter = WebVideoAdapter(widget.web);
    _adapter.addListener(_onAdapterTick);
    _enterCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 220),
      reverseDuration: const Duration(milliseconds: 180),
    )..forward();
    _pipMorphCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 180),
    );
    NativeBridge.setKeepScreenOn(true);
    if (widget.tab.incognito) {
      NativeBridge.setWindowSecure(true);
    }
    final sb = widget.ctrl.sponsorBlockEngine;
    if (sb.enabled) {
      final vid = SponsorBlockEngine.extractYoutubeVideoId(widget.tab.url) ?? '';
      if (vid.isNotEmpty) {
        _sbVideoId = vid;
        final cached = sb.peekSegments(vid);
        if (cached != null && cached.isNotEmpty) {
          _sbSegments = cached;
        }
      }
    }
    unawaited(_enter());
    unawaited(_loadPrefs());
    unawaited(_loadSponsorBlock());
  }

  Future<bool> _applyRespectedOrientation(int w, int h) async {
    if (w <= 0 || h <= 0 || _userOverrodeOrientation || _appliedAutoOrientation || widget.ctrl.inPipMode) {
      return _forcedLandscape;
    }
    _appliedAutoOrientation = true;
    final wantLandscape = _cfg.autoLandscape && w >= h;
    final ctrl = widget.ctrl;
    final alreadyTarget = mounted &&
        (MediaQuery.orientationOf(context) == Orientation.landscape) == wantLandscape;
    final needsCover = !alreadyTarget &&
        ctrl.fullscreenPhase == FullscreenPhase.active &&
        !_rotating &&
        !_exiting;
    if (needsCover) {
      _rotating = true;
      ctrl.setFullscreenPhase(FullscreenPhase.rotating, reason: 'auto_orientation');
      await ctrl.waitNextFrame();
      if (!mounted || _exiting) {
        _rotating = false;
        return _forcedLandscape;
      }
    }
    if (wantLandscape) {
      _forcedLandscape = true;
      await NativeBridge.setPlayerOrientationPolicy(true);
      await SystemChrome.setPreferredOrientations(const [
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
      ]);
    } else {
      _forcedLandscape = false;
      await NativeBridge.setPlayerOrientationPolicy(false);
      await SystemChrome.setPreferredOrientations(const [
        DeviceOrientation.portraitUp,
      ]);
    }
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    await NativeBridge.setImmersiveSystemBars(true);
    if (needsCover) {
      await ctrl.waitForFullscreenSettled(
        wantLandscape: wantLandscape,
        wantImmersive: true,
      );
      if (mounted && !_exiting) {
        unawaited(_adapter.setFit(_fitStringForMode(_aspectMode)));
        await ctrl.waitNextFrame();
        await ctrl.waitNextFrame();
      }
      _rotating = false;
      if (mounted && !_exiting) {
        ctrl.setFullscreenPhase(FullscreenPhase.active, reason: 'auto_orientation_settled');
      }
    }
    if (mounted) setState(() {});
    return wantLandscape;
  }

  Future<void> _restoreBrowserOrientation() async {
    await NativeBridge.setPlayerOrientationPolicy(false);
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    await NativeBridge.setImmersiveSystemBars(false);
    await SystemChrome.setPreferredOrientations(const [DeviceOrientation.portraitUp]);
  }

  Future<void> _loadPrefs() async {
    final cfg = await PlayerPrefsEngine.instance.load();
    final subStyle = await SubtitleEngine.loadStylePrefs();
    if (!mounted) return;
    _cfg = cfg;
    _subSizeIdx = subStyle.sizeIdx;
    _subColorIdx = subStyle.colorIdx;
    _subBgIdx = subStyle.bgIdx;
    _subPosIdx = subStyle.posIdx;
    _subBold = subStyle.bold;
    final priv = widget.tab.incognito;
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;
    final savedAspect = cfg.aspectFor(isLand, privateMode: priv);
    _aspectMode = savedAspect;
    unawaited(_adapter.setFit(_fitStringForMode(savedAspect)));
    final savedSpeed = cfg.speedFor(priv);
    if (cfg.rememberSpeed && (savedSpeed - 1.0).abs() > 0.02) {
      unawaited(_adapter.setRate(savedSpeed));
    }
    final savedB = cfg.brightnessFor(priv);
    if (cfg.rememberBrightness && savedB >= 0.02) {
      unawaited(NativeBridge.setWindowBrightness(savedB.clamp(0.02, 1.0)));
    }
    final savedV = cfg.volumeFor(priv);
    if (cfg.rememberVolume && savedV >= 0.0) {
      unawaited(NativeBridge.setMediaVolume(savedV.clamp(0.0, 1.0)));
    }
    final inf = _adapter.info;
    if (inf.w > 0 && inf.h > 0) {
      unawaited(_applyRespectedOrientation(inf.w, inf.h));
    }
    if (mounted) setState(() {});
  }

  Future<void> _enter() async {
    final ctrl = widget.ctrl;
    final sw = Stopwatch()..start();
    await ctrl.waitNextFrame();
    if (!mounted || _exiting) return;
    debugPrint('[AurexTiming][Fullscreen] enter_cover_painted=${sw.elapsedMilliseconds}ms');

    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    await NativeBridge.setImmersiveSystemBars(true);
    await _adapter.enterPlayer(keepPlaying: true);
    if (!mounted || _exiting) return;

    final inf = _adapter.info;
    bool wantLand = false;
    if (inf.w > 0 && inf.h > 0) {
      wantLand = await _applyRespectedOrientation(inf.w, inf.h);
    }
    if (!mounted || _exiting) return;

    await ctrl.waitForFullscreenSettled(
      wantLandscape: _appliedAutoOrientation ? wantLand : null,
      wantImmersive: true,
    );
    if (!mounted || _exiting) return;
    final videoReady = await _adapter.waitUntilVideoIsolatedAndReady();
    if (!mounted || _exiting) return;
    await ctrl.waitNextFrame();
    await ctrl.waitNextFrame();
    if (!mounted || _exiting) return;

    debugPrint('[AurexTiming][Fullscreen] enter_revealed=${sw.elapsedMilliseconds}ms wantLand=$wantLand videoReady=$videoReady');
    ctrl.setFullscreenPhase(FullscreenPhase.active, reason: 'enter_settled');
    unawaited(_refreshQualities(silent: true));
    unawaited(_refreshAudioTracks());
    unawaited(_refreshCaptions());
  }

  Future<void> _refreshQualities({bool silent = false}) async {
    if (!silent && mounted) setState(() => _loadingQualities = true);
    final list = await _adapter.loadQualities();
    if (!mounted) return;
    String activeLbl = _activeQualityLabel;
    final activeOpt = list.where((q) => q.active).toList();
    if (activeOpt.isNotEmpty) activeLbl = activeOpt.first.label;
    setState(() {
      _qualities = list;
      _loadingQualities = false;
      _activeQualityLabel = activeLbl;
    });
  }

  Future<void> _refreshAudioTracks() async {
    final list = await _adapter.loadAudioTracks();
    if (!mounted) return;
    String activeLbl = 'Default';
    final activeOpt = list.where((a) => a.active).toList();
    if (activeOpt.isNotEmpty) activeLbl = activeOpt.first.label;
    setState(() {
      _audioTracks = list;
      _activeAudioLabel = activeLbl;
    });
  }

  Future<void> _refreshCaptions() async {
    final list = await _adapter.loadCaptions();
    if (!mounted) return;
    setState(() {
      _captions = list;
      _captionsOn = _usingPickedSub || list.any((c) => c.active);
    });
  }

  Future<void> _pickSubtitleFile() async {
    final res = await NativeBridge.pickSubtitleFile();
    if (!mounted || res['ok'] != true) return;
    final rawName = (res['name'] as String?)?.trim() ?? 'Subtitles';
    final content = (res['content'] as String?) ?? '';
    final cues = SubtitleEngine.parse(content);
    if (cues.isEmpty) {
      widget.ctrl.notify('No valid subtitles found in $rawName');
      return;
    }
    final cleanName = rawName.replaceAll(
      RegExp(r'\.(?:srt|vtt|webvtt|ass|ssa|ttml|dfxp|sbv)$', caseSensitive: false),
      '',
    );
    final label = cleanName.isNotEmpty ? cleanName : rawName;
    unawaited(_adapter.setCaption('off'));
    setState(() {
      _pickedSubLabel = label;
      _pickedSubCues = cues;
      _usingPickedSub = true;
      _captionsOn = true;
    });
    widget.ctrl.notify('Loaded subtitles · $label');
  }

  Future<void> _loadSponsorBlock() async {
    final sb = widget.ctrl.sponsorBlockEngine;
    if (!sb.enabled) {
      if (_sbSegments.isNotEmpty || _sbNotice != null) {
        if (mounted) {
          setState(() {
            _sbSegments = const [];
            _sbNotice = null;
          });
        }
      }
      return;
    }
    final vid = SponsorBlockEngine.extractYoutubeVideoId(widget.tab.url) ?? '';
    if (vid.isEmpty) {
      if (_sbVideoId.isNotEmpty || _sbSegments.isNotEmpty) {
        _sbVideoId = '';
        _sbSkippedUuids.clear();
        if (mounted) setState(() => _sbSegments = const []);
      }
      return;
    }
    if (vid == _sbVideoId && _sbSegments.isNotEmpty) return;
    _sbVideoId = vid;
    _sbSkippedUuids.clear();
    final segs = await sb.fetchSegments(vid);
    if (!mounted || _sbVideoId != vid) return;
    setState(() => _sbSegments = segs);
  }

  void _checkSponsorBlock(double currentSec) {
    final sb = widget.ctrl.sponsorBlockEngine;
    if (!sb.enabled || _sbSegments.isEmpty) return;
    for (final seg in _sbSegments) {
      if (currentSec >= seg.startSec && currentSec < seg.endSec - 0.8) {
        final action = sb.actionOf(seg.category);
        if (action == SbAction.off || action == SbAction.show) continue;
        final cat = SbCategory.byId(seg.category);
        final label = cat?.title ?? 'Segment';
        final colorVal = cat?.colorValue ?? seg.colorValue;

        if (action == SbAction.skip) {
          if (_sbSkippedUuids.contains(seg.uuid)) return;
          _sbSkippedUuids.add(seg.uuid);
          unawaited(_adapter.seekAbs(seg.endSec));
          sb.recordSkip(seg.duration);
          if (sb.showToast) {
            _showSbNotice(SbSkipNotice(
              label: 'Skipped $label',
              backToSec: seg.startSec,
              skipToSec: seg.endSec,
              manualPrompt: false,
              colorValue: colorVal,
              uuid: seg.uuid,
              category: seg.category,
              durationSec: seg.duration,
            ));
          }
          return;
        } else if (action == SbAction.manual) {
          if (_sbSkippedUuids.contains(seg.uuid)) return;
          if (_sbNotice?.manualPrompt != true || _sbNotice?.uuid != seg.uuid) {
            _showSbNotice(SbSkipNotice(
              label: 'Skip $label',
              backToSec: seg.startSec,
              skipToSec: seg.endSec,
              manualPrompt: true,
              colorValue: colorVal,
              uuid: seg.uuid,
              category: seg.category,
              durationSec: seg.duration,
            ));
          }
          return;
        }
      }
    }
  }

  void _showSbNotice(SbSkipNotice notice) {
    _sbNoticeTimer?.cancel();
    if (mounted) setState(() => _sbNotice = notice);
    _sbNoticeTimer = Timer(Duration(seconds: notice.manualPrompt ? 8 : 5), () {
      if (mounted && _sbNotice == notice) {
        setState(() => _sbNotice = null);
      }
    });
  }

  void _dismissSbNotice() {
    _sbNoticeTimer?.cancel();
    if (_sbNotice != null && mounted) {
      setState(() => _sbNotice = null);
    }
  }

  void _handleSbNoticeAction() {
    final n = _sbNotice;
    if (n == null) return;
    _sbNoticeTimer?.cancel();
    setState(() => _sbNotice = null);
    if (n.uuid.isNotEmpty) _sbSkippedUuids.add(n.uuid);
    if (n.manualPrompt) {
      unawaited(_adapter.seekAbs(n.skipToSec));
      final dur = n.durationSec > 0 ? n.durationSec : (n.skipToSec - n.backToSec).clamp(0.0, 600.0);
      widget.ctrl.sponsorBlockEngine.recordSkip(dur);
    } else {
      unawaited(_adapter.seekAbs(n.backToSec));
    }
  }

  void _onAdapterTick() {
    if (!mounted) return;
    final inf = _adapter.info;
    if (!_appliedAutoOrientation && inf.w > 0 && inf.h > 0) {
      unawaited(_applyRespectedOrientation(inf.w, inf.h));
    }
    final curVid = SponsorBlockEngine.extractYoutubeVideoId(widget.tab.url) ?? '';
    if (curVid != _sbVideoId) {
      unawaited(_loadSponsorBlock());
    }
    if (inf.playing && !inf.inAd && _sbSegments.isNotEmpty) {
      _checkSponsorBlock(inf.time);
    }
    setState(() {});
  }

  Future<void> _toggleOrientation() async {
    if (_exiting || _rotating) return;
    _rotating = true;
    _userOverrodeOrientation = true;
    final ctrl = widget.ctrl;
    final sw = Stopwatch()..start();
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;
    _forcedLandscape = !isLand;
    ctrl.setFullscreenPhase(FullscreenPhase.rotating, reason: 'toggle_orientation');
    await ctrl.waitNextFrame();
    if (!mounted || _exiting) {
      _rotating = false;
      return;
    }
    if (_forcedLandscape) {
      await NativeBridge.setPlayerOrientationPolicy(true);
      await SystemChrome.setPreferredOrientations(const [
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
      ]);
    } else {
      await NativeBridge.setPlayerOrientationPolicy(false);
      await SystemChrome.setPreferredOrientations(const [
        DeviceOrientation.portraitUp,
      ]);
    }
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    await NativeBridge.setImmersiveSystemBars(true);
    await ctrl.waitForFullscreenSettled(
      wantLandscape: _forcedLandscape,
      wantImmersive: true,
    );
    if (!mounted || _exiting) {
      _rotating = false;
      return;
    }
    final modeStr = _fitStringForMode(_aspectMode);
    unawaited(_adapter.setFit(modeStr));
    await ctrl.waitNextFrame();
    await ctrl.waitNextFrame();
    _rotating = false;
    if (mounted && !_exiting) {
      debugPrint('[AurexTiming][Fullscreen] rotate_revealed=${sw.elapsedMilliseconds}ms land=$_forcedLandscape');
      ctrl.setFullscreenPhase(FullscreenPhase.active, reason: 'rotate_settled');
    }
  }

  Future<void> _morphToPip({required bool systemPip}) async {
    if (_exiting) return;
    _exiting = true;
    HapticsEngine.fire(Hx.windowClose);
    if (mounted && !MediaQuery.disableAnimationsOf(context)) {
      await _pipMorphCtrl.forward().orCancel.catchError((_) {});
    }
    await _restoreBrowserOrientation();
    if (systemPip) {
      widget.onEnterSystemPip();
    } else {
      widget.onMinimizeToMiniPip();
    }
  }

  void _handoffToExo() {
    if (_exiting) return;
    _exiting = true;
    // Keep current landscape & immersiveSticky orientation intact for VideoPlayerScreen.
    widget.onHandoffToExo();
  }

  Future<void> _handleExit() async {
    if (_exiting) return;
    _exiting = true;
    final ctrl = widget.ctrl;
    final sw = Stopwatch()..start();
    HapticsEngine.fire(Hx.windowClose);
    final wasLandscape = _forcedLandscape ||
        (mounted && MediaQuery.orientationOf(context) == Orientation.landscape);
    ctrl.setFullscreenPhase(FullscreenPhase.exiting, reason: 'handle_exit');
    await ctrl.waitNextFrame();
    debugPrint('[AurexTiming][Fullscreen] exit_cover_painted=${sw.elapsedMilliseconds}ms wasLand=$wasLandscape');
    await _adapter.exitPlayer();
    unawaited(ctrl.finishFullscreenExit(
      tabId: widget.tab.id,
      wasLandscape: wasLandscape,
      timingWatch: sw,
    ));
    widget.onClose();
  }

  void _applyWebZoom(double z) {
    final safe = z.clamp(1.0, 4.0).toStringAsFixed(3);
    final modeStr = _fitStringForMode(_aspectMode);
    unawaited(widget.web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.fit){window.__lqPip.fit("$modeStr",$safe);}}catch(e){}})()',
    ));
  }

  @override
  void dispose() {
    _sbNoticeTimer?.cancel();
    _adapter.removeListener(_onAdapterTick);
    _adapter.dispose();
    _enterCtrl.dispose();
    _pipMorphCtrl.dispose();
    if (widget.tab.incognito) {
      widget.ctrl.syncWindowSecurity();
    }
    NativeBridge.setKeepScreenOn(false);
    NativeBridge.setWindowBrightness(-1.0);
    if (!_exiting) {
      unawaited(widget.ctrl.finishFullscreenExit(
        tabId: widget.tab.id,
        wasLandscape: _forcedLandscape,
      ));
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final inf = _adapter.info;
    final title = inf.title.isNotEmpty ? inf.title : widget.tab.displayTitle;
    final accent = widget.ctrl.accentColor;
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;

    if (_lastLandscape != null && _lastLandscape != isLand) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        final saved = PlayerPrefsEngine.instance.config.aspectFor(isLand, privateMode: widget.tab.incognito);
        if (saved != _aspectMode) {
          setState(() => _aspectMode = saved);
          unawaited(_adapter.setFit(_fitStringForMode(saved)));
        }
      });
    }
    _lastLandscape = isLand;

    final qualityOptions = _qualities.isEmpty
        ? const [
            PlayerQualityChoice(id: 'auto', label: 'Auto', tag: 'SMART', selected: true),
          ]
        : _qualities
            .map((q) => PlayerQualityChoice(
                  id: q.id,
                  label: q.label,
                  tag: playerQualityTag(q.label),
                  selected: q.active || q.label == _activeQualityLabel,
                ))
            .toList();

    final audioOptions = _audioTracks
        .map((a) => PlayerTrackChoice(id: a.id, label: a.label, selected: a.active))
        .toList();

    final insets = AurexPlayerInsets.of(context, isLandscape: isLand);
    final int livePosMs = () {
      final rawPos = (inf.time * 1000).round();
      final now = DateTime.now().millisecondsSinceEpoch;
      if (_qSwitchLockPosMs >= 0 && now < _qSwitchLockUntilMs) {
        if (rawPos > 0 && (rawPos - _qSwitchLockPosMs).abs() <= 3500 && rawPos != _qSwitchLockPosMs) {
          _qSwitchLockPosMs = -1;
          return rawPos;
        }
        return _qSwitchLockPosMs;
      }
      _qSwitchLockPosMs = -1;
      if (rawPos <= 0 && inf.dur <= 0 && widget.tab.mediaState.currentTimeSec > 0) {
        return (widget.tab.mediaState.currentTimeSec * 1000).round();
      }
      return rawPos;
    }();

    final subOptions = <PlayerTrackChoice>[
      if (_pickedSubCues.isNotEmpty)
        PlayerTrackChoice(
          id: 'picked_file',
          label: _pickedSubLabel.isNotEmpty ? _pickedSubLabel : 'Subtitle file',
          detail: 'File',
          selected: _usingPickedSub,
        ),
      ..._captions.map((c) => PlayerTrackChoice(
            id: c.id,
            label: c.label,
            selected: !_usingPickedSub && c.active,
          )),
    ];

    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (didPop, _) {
        if (didPop) return;
        if (_hudKey.currentState?.handleBackPress() == true) return;
        unawaited(_handleExit());
      },
        child: AnimatedBuilder(
          animation: Listenable.merge([_enterCtrl, _pipMorphCtrl]),
          builder: (context, child) {
            final enterVal = _enterCtrl.value;
            final pipVal = _pipMorphCtrl.value;
            final settled = enterVal >= 0.999 && pipVal <= 0.001;
            final enterT = settled ? 1.0 : AurexMotion.easeApple.transform(enterVal);
            final pipT = settled ? 0.0 : AurexMotion.easeExit.transform(pipVal);
            final scale = settled ? 1.0 : (0.962 + 0.038 * enterT) * (1.0 - 0.14 * pipT);
            final radius = settled ? 0.0 : 24.0 * pipT;
            // Constant widget tree structure across open, steady-state, and PiP morph.
            return Transform.scale(
              scale: scale,
              alignment: Alignment.center,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(radius),
                clipBehavior: radius > 0.5 ? Clip.antiAlias : Clip.none,
                child: FadeTransition(
                  opacity: _enterCtrl,
                  child: child!,
                ),
              ),
            );
          },
          child: Material(
            color: Colors.transparent,
            child: lgw.GlassBackdropGroup(
              child: Stack(
                fit: StackFit.expand,
                children: [
                  AurexUnifiedPlayerHud(
                    key: _hudKey,
                    title: title,
                    playing: inf.ended
                        ? false
                        : ((_qSwitchLockPosMs >= 0 && DateTime.now().millisecondsSinceEpoch < _qSwitchLockUntilMs)
                            ? (_qSwitchLockPlaying || inf.playing)
                            : inf.playing),
                    ended: inf.ended,
                    buffering: !inf.ended && inf.buffering && !(_qSwitchLockPosMs >= 0 && DateTime.now().millisecondsSinceEpoch < _qSwitchLockUntilMs),
                    positionMs: livePosMs,
                    durationMs: () {
                      final rawDur = (inf.dur * 1000).round();
                      if (rawDur > 0) return rawDur;
                      if (_qSwitchLockDurMs > 0) return _qSwitchLockDurMs;
                      final tabDur = (widget.tab.mediaState.durationSec * 1000).round();
                      return tabDur > 0 ? tabDur : 0;
                    }(),
                    speed: inf.rate,
                    aspectMode: _aspectMode,
                    isLocal: false,
                    secure: widget.tab.incognito,
                    accent: accent,
                    config: _cfg,
                    sponsorSegments: widget.ctrl.sponsorBlockEngine.showSeekbar ? _sbSegments : const [],
                    sponsorNotice: _sbNotice,
                    onSponsorNoticeAction: _handleSbNoticeAction,
                    onSponsorNoticeDismiss: _dismissSbNotice,
                    hasPrev: inf.hasPrev,
                    hasNext: inf.hasNext,
                    onPrev: _adapter.prevTrack,
                    onNext: _adapter.nextTrack,
                    onTogglePlay: _adapter.togglePlay,
                    onSeekToMs: (ms) => _adapter.seekAbs(ms / 1000.0),
                    onSeekByMs: (deltaMs) => _adapter.seekBy(deltaMs / 1000.0),
                    onSetSpeed: (sp, {required bool persist}) {
                      unawaited(_adapter.setRate(sp));
                      if (persist) unawaited(PlayerPrefsEngine.instance.saveSpeedIfEnabled(sp, privateMode: widget.tab.incognito));
                    },
                    onSetAspectMode: (mode) {
                      setState(() => _aspectMode = mode.clamp(0, 2));
                      unawaited(_adapter.setFit(_fitStringForMode(_aspectMode)));
                    },
                    onToggleOrientation: _toggleOrientation,
                    onClose: () => unawaited(_handleExit()),
                    onMinimizeToMiniPip: () => unawaited(_morphToPip(systemPip: false)),
                    onEnterSystemPip: () => unawaited(_morphToPip(systemPip: true)),
                    onOpenNative4k: _handoffToExo,
                    onZoomChanged: _applyWebZoom,
                    activeQualityLabel: _activeQualityLabel.isEmpty ? 'Auto' : _activeQualityLabel,
                    loadingQualities: _loadingQualities,
                    qualityOptions: qualityOptions,
                    onOpenQualityPanel: () => unawaited(_refreshQualities(silent: _qualities.isNotEmpty)),
                    onSelectQuality: (choice) {
                      setState(() {
                        _activeQualityLabel = choice.label;
                        _qSwitchLockPosMs = (inf.time * 1000).round();
                        _qSwitchLockDurMs = (inf.dur * 1000).round();
                        _qSwitchLockPlaying = inf.playing;
                        _qSwitchLockUntilMs = DateTime.now().millisecondsSinceEpoch + 3200;
                      });
                      final matched = _qualities.where((q) => q.id == choice.id).toList();
                      if (choice.id != 'auto' || matched.isNotEmpty) {
                        unawaited(_adapter.setQuality(choice.id));
                        Future<void>.delayed(const Duration(milliseconds: 900), () {
                          if (mounted && !_exiting) unawaited(_refreshQualities(silent: true));
                        });
                      }
                    },
                    activeAudioLabel: _activeAudioLabel,
                    audioOptions: audioOptions,
                    onOpenAudioPanel: () => unawaited(_refreshAudioTracks()),
                    onSelectAudio: (choice) {
                      setState(() => _activeAudioLabel = choice.label);
                      unawaited(_adapter.setAudioTrack(choice.id));
                    },
                    captionsOn: _captionsOn,
                    subtitleOptions: subOptions,
                    onOpenSubtitlesPanel: () => unawaited(_refreshCaptions()),
                    onPickSubtitleFile: _pickSubtitleFile,
                    onSelectSubtitle: (choice) {
                      if (choice == null) {
                        setState(() {
                          _usingPickedSub = false;
                          _captionsOn = false;
                        });
                        unawaited(_adapter.setCaption('off'));
                      } else if (choice.id == 'picked_file') {
                        setState(() {
                          _usingPickedSub = true;
                          _captionsOn = true;
                        });
                        unawaited(_adapter.setCaption('off'));
                      } else {
                        setState(() {
                          _usingPickedSub = false;
                          _captionsOn = true;
                        });
                        unawaited(_adapter.setCaption(choice.id));
                      }
                    },
                    subSizeIdx: _subSizeIdx,
                    subColorIdx: _subColorIdx,
                    subBgIdx: _subBgIdx,
                    subPosIdx: _subPosIdx,
                    subBold: _subBold,
                    subOffsetMs: _subOffsetMs,
                    onSubtitleStyleChanged: (s, c, b, pos, bold) {
                      setState(() {
                        _subSizeIdx = s;
                        _subColorIdx = c;
                        _subBgIdx = b;
                        _subPosIdx = pos;
                        _subBold = bold;
                      });
                      unawaited(SubtitleEngine.saveStylePrefs(
                        sizeIdx: s,
                        colorIdx: c,
                        bgIdx: b,
                        posIdx: pos,
                        bold: bold,
                      ));
                    },
                    onSubtitleOffsetChanged: (ms) => setState(() => _subOffsetMs = ms),
                    subtitleOverlay: (_captionsOn && _usingPickedSub && _pickedSubCues.isNotEmpty)
                        ? AurexSubtitleOverlay(
                            cues: _pickedSubCues,
                            positionMs: livePosMs,
                            offsetMs: _subOffsetMs,
                            sizeIdx: _subSizeIdx,
                            colorIdx: _subColorIdx,
                            bgIdx: _subBgIdx,
                            posIdx: _subPosIdx,
                            bold: _subBold,
                            landscape: isLand,
                            controlsVisible: _controlsVisible,
                            bottomInset: insets.bottom,
                          )
                        : null,
                    onControlsVisibleChanged: (v) {
                      setState(() => _controlsVisible = v);
                      if (!v && !widget.ctrl.isPipChromeHidden) {
                        unawaited(NativeBridge.setImmersiveSystemBars(true));
                      }
                    },
                  ),
                ],
              ),
            ),
          ),
        ),
      );
  }
}
