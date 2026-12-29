import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import '../core/bridge_contracts.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/haptics_engine.dart';
import '../core/engines/media_coordinator.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/engines/media_url_utils.dart';
import '../core/engines/player_prefs_engine.dart';
import '../core/engines/player_sync_engine.dart';
import '../core/engines/subtitle_engine.dart';
import '../core/extractors/image_extractor.dart';
import '../core/native_bridge.dart';
import '../core/social_extractor.dart';
import '../core/sponsor_block.dart';
import '../theme/aurex_theme.dart';
import 'player_hud_widgets.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
class _PlayerTrackOpt {
  final int groupIndex;
  final int trackIndex;
  final String label;
  final String detail;
  final bool hdr;
  final bool selected;

  const _PlayerTrackOpt({
    required this.groupIndex,
    required this.trackIndex,
    required this.label,
    this.detail = '',
    this.hdr = false,
    this.selected = false,
  });

  static _PlayerTrackOpt fromMap(Map<dynamic, dynamic> m) => _PlayerTrackOpt(
        groupIndex: (m['groupIndex'] as num?)?.toInt() ?? -1,
        trackIndex: (m['trackIndex'] as num?)?.toInt() ?? -1,
        label: (m['label'] as String?) ?? '',
        detail: (m['detail'] as String?) ?? '',
        hdr: (m['hdr'] as bool?) ?? false,
        selected: (m['selected'] as bool?) ?? false,
      );
}

class VideoPlayerScreen extends StatefulWidget {
  final BrowserController ctrl;
  final VideoPlayerLaunchRequest request;

  const VideoPlayerScreen({
    super.key,
    required this.ctrl,
    required this.request,
  });

  @override
  State<VideoPlayerScreen> createState() => _VideoPlayerScreenState();
}

class _VideoPlayerScreenState extends State<VideoPlayerScreen>
    with WidgetsBindingObserver, TickerProviderStateMixin {
  static int _activePlayerCount = 0;
  final GlobalKey<AurexUnifiedPlayerHudState> _hudKey = GlobalKey();
  MethodChannel? _ch;
  late int _queueIndex;
  late final AnimationController _pipMorphCtrl;

  bool _playing = true;
  bool _ended = false;
  bool _buffering = false;
  int _positionMs = 0;
  int _bufferedMs = 0;
  int _durationMs = 0;
  late final ValueNotifier<PlayerProgressSnapshot> _progressNotifier = ValueNotifier(
    const PlayerProgressSnapshot(positionMs: 0, bufferedMs: 0, durationMs: 0),
  );

  void _emitProgress() {
    _progressNotifier.value = PlayerProgressSnapshot(
      positionMs: _positionMs,
      bufferedMs: _bufferedMs,
      durationMs: _durationMs,
    );
  }

  double _speed = 1.0;
  int _aspectMode = 0; // 0 = Fit, 1 = Crop, 2 = Fill (exact old PlayerActivity.kt order)
  bool _captionsOn = false;
  bool _controlsVisible = true;
  bool _pipChromeHidden = false;
  bool _isLandscapeForced = false;
  bool _userOverrodeOrientation = false;
  bool? _lastLandscape;
  int _videoWidth = 0;
  int _videoHeight = 0;
  bool _exiting = false;
  bool _rotationCoverVisible = false;
  int _rotationGen = 0;
  bool _releasedSync = false;
  bool _exitedToMiniPip = false;
  Uint8List? _bridgeFrame;
  String? _localThumbPath;
  bool _firstFrameReady = false;
  bool _posterTimedOut = false;
  bool _startupSpinnerAllowed = false;
  Timer? _startupSpinnerTimer;
  Timer? _bridgeClearTimer;
  PlayerConfig _cfg = PlayerPrefsEngine.instance.config;
  bool get _isPrivate => widget.request.secure || widget.request.incognito;

  List<_PlayerTrackOpt> _videoTracks = const [];
  List<MediaQualityChoice> _onlineChoices = const [];
  String _curUrl = '';
  String _curAudioUrl = '';
  String _curUa = '';
  String _curReferer = '';
  String _curOrigin = '';
  String _curCookie = '';
  bool _hydratingChoices = false;
  bool _resolvingStream = false;
  MediaQualityChoice? _pendingInitialChoice;
  bool _curIsHls = false;
  bool _curIsDash = false;
  bool _autoRecovering = false;
  bool _recoveredOnce = false;
  final Set<String> _triedUrls = {};
  String? _playerError;
  Timer? _stallWatchdog;
  int _stallLastPosMs = -1;
  List<_PlayerTrackOpt> _audioTracks = const [];
  List<_PlayerTrackOpt> _subtitleTracks = const [];
  String _activeQuality = 'Auto';
  bool _videoQualityAuto = true;
  String _activeAudio = 'Default';
  List<SubtitleOption> _extSubOptions = const [];
  List<SubtitleCue> _extSubCues = const [];
  final Map<String, List<SubtitleCue>> _pickedSubCuesMap = {};
  String _activeExtSubId = '';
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

  VideoQueueEntry get _entry =>
      widget.request.queue[_queueIndex.clamp(0, widget.request.queue.length - 1)];
  VideoQueueEntry? get _upNext =>
      (_queueIndex + 1 < widget.request.queue.length) ? widget.request.queue[_queueIndex + 1] : null;

  /// Maps unified aspect (`0=Fit, 1=Crop, 2=Fill`) to `AurexInlinePlayerFactory` (`0=FIT, 1=FILL, 2=ZOOM`).
  static int _toExoResizeMode(int aspectMode) {
    if (aspectMode == 1) return 2; // Crop -> RESIZE_MODE_ZOOM
    if (aspectMode == 2) return 1; // Fill -> RESIZE_MODE_FILL
    return 0; // Fit -> RESIZE_MODE_FIT
  }

  void _onCtrlChanged() {
    if (!mounted) return;
    final hidden = widget.ctrl.isPipChromeHidden;
    if (hidden != _pipChromeHidden) {
      setState(() => _pipChromeHidden = hidden);
    }
  }

  @override
  void initState() {
    super.initState();
    _activePlayerCount++;
    _pipChromeHidden = widget.ctrl.isPipChromeHidden;
    widget.ctrl.addListener(_onCtrlChanged);
    WidgetsBinding.instance.addObserver(this);
    _pipMorphCtrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 180),
    );
    _queueIndex = widget.request.startIndex.clamp(0, widget.request.queue.length - 1);
    _captionsOn = _entry.subtitleUrl.isNotEmpty;
    _videoWidth = _entry.videoWidth;
    _videoHeight = _entry.videoHeight;
    _syncActiveEntryFields(_entry);
    if (_entry.qualityTag.isNotEmpty) _activeQuality = _entry.qualityTag;
    if (_entry.durationMs > 0) _durationMs = _entry.durationMs;
    _cfg = PlayerPrefsEngine.instance.config;
    if (_entry.startPosMs > 0 && (!_entry.isLocal || _cfg.resumePlayback)) {
      _positionMs = _entry.startPosMs;
    }
    final needsInitialResolve = !_entry.isLocal && _entry.url.isEmpty && _entry.pageUrl.isNotEmpty;
    if (needsInitialResolve) {
      _resolvingStream = true;
      _buffering = true;
      _playing = true;
      _startupSpinnerAllowed = true;
    } else {
      // Suppress initial buffering spinner flash during fast/prewarmed startups (<380ms).
      _startupSpinnerTimer = Timer(const Duration(milliseconds: 380), () {
        if (mounted && !_firstFrameReady) {
          setState(() => _startupSpinnerAllowed = true);
        }
      });
    }
    if (_entry.isLocal) {
      final cached = NativeBridge.getCachedMediaThumbSync(_entry.url, isVideo: true) ??
          (_entry.fallbackPath.isNotEmpty
              ? NativeBridge.getCachedMediaThumbSync(_entry.fallbackPath, isVideo: true)
              : null);
      if (cached != null && cached.isNotEmpty) {
        _localThumbPath = cached;
      } else {
        final thumbTarget = _entry.url.isNotEmpty ? _entry.url : _entry.fallbackPath;
        if (thumbTarget.isNotEmpty) {
          unawaited(NativeBridge.getMediaThumb(thumbTarget, isVideo: true).then((path) {
            if (mounted && !_firstFrameReady && path != null && path.isNotEmpty) {
              setState(() => _localThumbPath = path);
            }
          }));
        }
      }
    } else {
      _bridgeFrame = PlayerSyncEngine.instance.takeBridgeFrame();
      if (_bridgeFrame != null) {
        _bridgeClearTimer = Timer(const Duration(milliseconds: 1800), () {
          if (mounted && !_firstFrameReady) {
            setState(() {
              _posterTimedOut = true;
              _bridgeFrame = null;
            });
          }
        });
      } else if (_entry.posterUrl.isNotEmpty && !needsInitialResolve) {
        _bridgeClearTimer = Timer(const Duration(milliseconds: 2400), () {
          if (mounted && !_firstFrameReady) {
            setState(() => _posterTimedOut = true);
          }
        });
      }
    }
    if (_cfg.rememberSpeed) _speed = _cfg.speedFor(_isPrivate).clamp(0.25, 4.0);

    NativeBridge.setKeepScreenOn(true);
    if (_isPrivate) {
      NativeBridge.setWindowSecure(true);
    }
    unawaited(SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky));
    unawaited(NativeBridge.setImmersiveSystemBars(true));
    if (_videoWidth > 0 && _videoHeight > 0) {
      unawaited(_applyRespectedOrientation(_videoWidth, _videoHeight));
    }
    _applySavedPlayerPrefs();
    final sb = widget.ctrl.sponsorBlockEngine;
    if (sb.enabled && !_entry.isLocal) {
      final candidate = _entry.pageUrl.isNotEmpty
          ? _entry.pageUrl
          : (_entry.referer.isNotEmpty ? _entry.referer : _entry.url);
      final vid = SponsorBlockEngine.extractYoutubeVideoId(candidate) ?? '';
      if (vid.isNotEmpty) {
        _sbVideoId = vid;
        final cached = sb.peekSegments(vid);
        if (cached != null && cached.isNotEmpty) {
          _sbSegments = cached;
        }
      }
      if (_durationMs <= 0 && _entry.pageUrl.isNotEmpty) {
        final tabDur = ((_matchingTab(_entry.pageUrl)?.mediaState.durationSec ?? 0.0) * 1000).round();
        if (tabDur > 0) _durationMs = tabDur;
      }
    }
    _emitProgress();
    unawaited(_loadExternalSubtitles());
    if (needsInitialResolve) {
      unawaited(_resolveInitialStream());
    } else {
      unawaited(_hydrateOnlineChoicesIfNeeded());
      _armStallWatchdog();
    }
    unawaited(_loadSponsorBlockForEntry());
  }

  Future<void> _rotateWithCover({
    required bool wantLandscape,
    required String reason,
  }) async {
    if (!mounted || _exiting || widget.ctrl.inPipMode) return;
    final ctrl = widget.ctrl;
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;
    if (isLand == wantLandscape && _isLandscapeForced == wantLandscape) {
      await SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
      await NativeBridge.setImmersiveSystemBars(true);
      return;
    }
    final gen = ++_rotationGen;
    final sw = Stopwatch()..start();
    if (mounted && !_rotationCoverVisible) {
      setState(() => _rotationCoverVisible = true);
    }
    await ctrl.waitNextFrame();
    if (!mounted || _exiting || gen != _rotationGen) return;

    _isLandscapeForced = wantLandscape;
    if (wantLandscape) {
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
      wantLandscape: wantLandscape,
      wantImmersive: true,
    );
    if (!mounted || _exiting || gen != _rotationGen) return;
    await ctrl.waitNextFrame();
    await ctrl.waitNextFrame();
    if (mounted && !_exiting && gen == _rotationGen) {
      debugPrint('[AurexTiming][VideoPlayer] rotate_revealed=${sw.elapsedMilliseconds}ms reason=$reason land=$wantLandscape');
      setState(() => _rotationCoverVisible = false);
    }
  }

  Future<void> _applyRespectedOrientation(int w, int h) async {
    if (w <= 0 || h <= 0 || _userOverrodeOrientation || widget.ctrl.inPipMode) return;
    final wantLandscape = _cfg.autoLandscape && w >= h;
    await _rotateWithCover(wantLandscape: wantLandscape, reason: 'auto_orientation');
  }

  Future<void> _restoreBrowserOrientation() async {
    final wasLandscape = _isLandscapeForced ||
        (mounted && MediaQuery.orientationOf(context) == Orientation.landscape);
    await widget.ctrl.finishFullscreenExit(wasLandscape: wasLandscape);
  }

  Future<void> _exitPlayerCleanly() async {
    if (_exiting) return;
    _exiting = true;
    final sw = Stopwatch()..start();
    HapticsEngine.fire(Hx.windowClose);
    final wasLandscape = _isLandscapeForced ||
        (mounted && MediaQuery.orientationOf(context) == Orientation.landscape);
    int pos = _positionMs;
    try {
      final livePos = await _ch
          ?.invokeMethod<int>('getPositionMs')
          .timeout(const Duration(milliseconds: 120));
      if (livePos != null && livePos >= 0) pos = livePos;
    } catch (_) {}
    _positionMs = pos;
    if (!_isPrivate && _durationMs > 3000) {
      if (_entry.resumeKey.isNotEmpty) {
        widget.ctrl.recordLocalResume(_entry.resumeKey, pos, _durationMs);
      } else if (!_entry.isLocal && _entry.pageUrl.isNotEmpty) {
        widget.ctrl.recordOnlineWatchProgress(
          pageUrl: _entry.pageUrl,
          title: _entry.title,
          posSec: pos / 1000.0,
          durSec: _durationMs / 1000.0,
          thumbnailUrl: _entry.posterUrl,
          streamUrl: _curUrl,
          audioUrl: _curAudioUrl,
          ua: _curUa,
          referer: _curReferer,
          origin: _curOrigin,
          cookie: _curCookie,
          isHls: _curIsHls,
          isDash: _curIsDash,
          qualityTag: _activeQuality != 'Auto' ? _activeQuality : _entry.qualityTag,
          force: true,
        );
      }
    }
    if (!_entry.isLocal && !_exitedToMiniPip && !_releasedSync) {
      _releasedSync = true;
      unawaited(PlayerSyncEngine.instance.release(posMs: pos, resumePlaying: _playing, seek: true));
    }
    // Cover the underlying browser surface before popping and restoring orientation
    // so no stretched or half-rotated frame is ever visible during exit.
    widget.ctrl.setFullscreenPhase(FullscreenPhase.exiting, reason: 'video_player_exit');
    await widget.ctrl.waitNextFrame();
    if (mounted && Navigator.of(context).canPop()) {
      Navigator.of(context).pop();
    }
    unawaited(widget.ctrl.finishFullscreenExit(
      wasLandscape: wasLandscape,
      timingWatch: sw,
    ));
  }

  Future<void> _applySavedPlayerPrefs() async {
    final cfg = await PlayerPrefsEngine.instance.load();
    if (!mounted) return;
    _cfg = cfg;
    final priv = _isPrivate;
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;
    final savedAspect = cfg.aspectFor(isLand, privateMode: priv);
    if (savedAspect != _aspectMode) {
      _aspectMode = savedAspect;
      unawaited(_ch?.invokeMethod<void>('setResizeMode', {'mode': _toExoResizeMode(_aspectMode), 'animate': false}));
    }
    final savedSpeed = cfg.speedFor(priv);
    if (cfg.rememberSpeed && (_speed - savedSpeed).abs() > 0.02) {
      _speed = savedSpeed.clamp(0.25, 4.0);
      unawaited(_ch?.invokeMethod<void>('setSpeed', {'speed': _speed}));
    }
    final savedB = cfg.brightnessFor(priv);
    if (cfg.rememberBrightness && savedB >= 0.02) {
      unawaited(NativeBridge.setWindowBrightness(savedB.clamp(0.02, 1.0)));
    }
    final savedV = cfg.volumeFor(priv);
    if (cfg.rememberVolume && savedV >= 0.0) {
      unawaited(NativeBridge.setMediaVolume(savedV.clamp(0.0, 1.0)));
    }
    if (_videoWidth > 0 && _videoHeight > 0) {
      await _applyRespectedOrientation(_videoWidth, _videoHeight);
    }
    if (mounted) setState(() {});
  }

  Future<void> _minimizeToMiniPip() async {
    if (_exiting) return;
    if (widget.request.secure) {
      widget.ctrl.notify('Mini-PiP disabled for Private Vault');
      return;
    }
    _exiting = true;
    _exitedToMiniPip = true;
    HapticsEngine.fire(Hx.windowClose);
    final cur = _entry;
    int pos = _positionMs;
    int vw = _videoWidth;
    int vh = _videoHeight;
    final morphFuture = (mounted && !MediaQuery.disableAnimationsOf(context))
        ? _pipMorphCtrl.forward().orCancel.catchError((_) {})
        : Future<void>.value();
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
    await Future.wait<void>([morphFuture, handoffFuture]);
    widget.ctrl.openInlineMiniPip(
      url: _curUrl.isNotEmpty ? _curUrl : cur.url,
      audioUrl: _curAudioUrl,
      pageUrl: cur.pageUrl,
      title: cur.title,
      ua: _curUa.isNotEmpty ? _curUa : cur.ua,
      referer: _curReferer.isNotEmpty ? _curReferer : cur.referer,
      origin: _curOrigin.isNotEmpty ? _curOrigin : cur.origin,
      cookie: _curCookie.isNotEmpty ? _curCookie : cur.cookie,
      subtitleUrl: cur.subtitleUrl,
      startPosMs: pos,
      isHls: _curIsHls,
      isDash: _curIsDash,
      videoWidth: vw,
      videoHeight: vh,
      incognito: widget.request.incognito,
    );
    PlayerSyncEngine.instance.markHandoffToMiniPip(true);
    final wasLandscape = _isLandscapeForced ||
        (mounted && MediaQuery.orientationOf(context) == Orientation.landscape);
    if (wasLandscape) {
      await _restoreBrowserOrientation();
    } else {
      unawaited(_restoreBrowserOrientation());
    }
    if (mounted && Navigator.of(context).canPop()) {
      Navigator.of(context).pop();
    }
  }

  Future<void> _enterSystemPip() async {
    HapticsEngine.fire(Hx.windowClose);
    if (mounted && !MediaQuery.disableAnimationsOf(context)) {
      await _pipMorphCtrl.forward().orCancel.catchError((_) {});
      if (mounted) _pipMorphCtrl.reset();
    }
    widget.ctrl.triggerSystemPip();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused &&
        !widget.request.bgPlay &&
        !widget.ctrl.isPipChromeHidden &&
        _playing) {
      _ch?.invokeMethod<void>('pause');
    } else if (state == AppLifecycleState.resumed &&
        !_exiting &&
        !widget.ctrl.isPipChromeHidden) {
      unawaited(NativeBridge.setImmersiveSystemBars(true));
    }
  }

  void _cancelStallWatchdog() {
    _stallWatchdog?.cancel();
    _stallWatchdog = null;
  }

  void _armStallWatchdog({bool force = false}) {
    if (!mounted ||
        _entry.isLocal ||
        _resolvingStream ||
        _autoRecovering ||
        _playerError != null ||
        !_playing ||
        _ended ||
        (_firstFrameReady && !_buffering)) {
      _cancelStallWatchdog();
      return;
    }
    if (!force && _stallWatchdog != null && _stallWatchdog!.isActive) return;
    _stallWatchdog?.cancel();
    final hadFirstFrame = _firstFrameReady;
    final startPos = _positionMs;
    final timeoutMs = (!hadFirstFrame && _onlineChoices.isEmpty) ? 3500 : 6500;
    _stallWatchdog = Timer(Duration(milliseconds: timeoutMs), () {
      if (!mounted ||
          _entry.isLocal ||
          _resolvingStream ||
          _autoRecovering ||
          _playerError != null ||
          !_playing ||
          _ended) {
        return;
      }
      if ((_firstFrameReady && !_buffering) || (_positionMs - startPos).abs() >= 400) {
        return;
      }
      unawaited(_handlePlayerError({
        'isExpired': !hadFirstFrame,
        'message': hadFirstFrame ? 'Stream stalled · tap Retry' : 'Stream timed out · refreshing…',
      }));
    });
  }

  void _openCurrentInBrowser() {
    final page = _entry.pageUrl.trim();
    if (page.isEmpty) return;
    widget.ctrl.resumeOnlineWatchInBrowser(
      OnlineWatchItem(
        pageUrl: page,
        title: _entry.title,
        positionSec: _positionMs / 1000.0,
        durationSec: _durationMs / 1000.0,
        updatedAtMs: DateTime.now().millisecondsSinceEpoch,
      ),
    );
    if (mounted) Navigator.of(context).maybePop();
  }

  @override
  void dispose() {
    widget.ctrl.removeListener(_onCtrlChanged);
    WidgetsBinding.instance.removeObserver(this);
    _cancelStallWatchdog();
    _qualitySwitchGuardTimer?.cancel();
    _startupSpinnerTimer?.cancel();
    _bridgeClearTimer?.cancel();
    _sbNoticeTimer?.cancel();
    _pipMorphCtrl.dispose();
    _progressNotifier.dispose();
    _ch?.setMethodCallHandler(null);
    if (!_isPrivate && _durationMs > 3000) {
      if (_entry.resumeKey.isNotEmpty) {
        widget.ctrl.recordLocalResume(_entry.resumeKey, _positionMs, _durationMs);
      } else if (!_entry.isLocal && _entry.pageUrl.isNotEmpty) {
        widget.ctrl.recordOnlineWatchProgress(
          pageUrl: _entry.pageUrl,
          title: _entry.title,
          posSec: _positionMs / 1000.0,
          durSec: _durationMs / 1000.0,
          thumbnailUrl: _entry.posterUrl,
          streamUrl: _curUrl,
          audioUrl: _curAudioUrl,
          ua: _curUa,
          referer: _curReferer,
          origin: _curOrigin,
          cookie: _curCookie,
          isHls: _curIsHls,
          isDash: _curIsDash,
          qualityTag: _activeQuality != 'Auto' ? _activeQuality : _entry.qualityTag,
          force: true,
        );
      }
    }
    if (!_entry.isLocal && !_releasedSync && !PlayerSyncEngine.instance.consumeMiniPipHandoff()) {
      _releasedSync = true;
      unawaited(PlayerSyncEngine.instance.release(posMs: _positionMs, resumePlaying: _playing, seek: true));
    }
    _activePlayerCount = (_activePlayerCount - 1).clamp(0, 99);
    if (_isPrivate) {
      widget.ctrl.syncWindowSecurity();
    }
    if (_activePlayerCount == 0) {
      NativeBridge.setKeepScreenOn(false);
      NativeBridge.setWindowBrightness(-1.0);
      MediaCoordinator.instance.releaseIfOwner(MediaOwner.playerVideo);
      if (!_exiting) {
        unawaited(_restoreBrowserOrientation());
      }
    }
    super.dispose();
  }

  Future<void> _togglePlay() async {
    final wasEnded = _ended;
    final next = await _ch?.invokeMethod<bool>('toggle');
    if (mounted && next != null) {
      setState(() {
        _playing = next;
        if (next) {
          _ended = false;
          if (wasEnded) _positionMs = 0;
        }
      });
      if (next && wasEnded) _emitProgress();
    }
  }

  Future<void> _seekToMs(int ms) async {
    await _ch?.invokeMethod<void>('seekTo', {'positionMs': ms});
    if (mounted) {
      _positionMs = ms;
      _emitProgress();
      if (_ended && _durationMs > 0 && ms < _durationMs - 250) {
        setState(() => _ended = false);
      }
    }
  }

  Future<void> _seekByMs(int deltaMs) async {
    await _ch?.invokeMethod<void>('seekBy', {'deltaMs': deltaMs});
  }

  Future<void> _setSpeed(double s, {required bool persist}) async {
    final clamped = s.clamp(0.25, 4.0);
    setState(() => _speed = clamped);
    await _ch?.invokeMethod<void>('setSpeed', {'speed': clamped});
    if (persist) {
      unawaited(PlayerPrefsEngine.instance.saveSpeedIfEnabled(clamped, privateMode: _isPrivate));
    }
  }

  Future<void> _setAspect(int mode) async {
    setState(() => _aspectMode = mode.clamp(0, 2));
    await _ch?.invokeMethod<void>('setResizeMode', {'mode': _toExoResizeMode(_aspectMode), 'animate': true});
  }

  List<MediaQualityChoice> get _onlineVideoChoices =>
      _onlineChoices.where((c) => !c.isAudioOnly).toList();

  void _syncActiveEntryFields(VideoQueueEntry e) {
    _onlineChoices = e.streamChoices;
    _curUrl = e.url;
    _curAudioUrl = e.audioUrl;
    _curUa = e.ua;
    _curReferer = e.referer;
    _curOrigin = e.origin;
    _curCookie = e.cookie;
    _curIsHls = e.isHls;
    _curIsDash = e.isDash;
    _recoveredOnce = false;
    _autoRecovering = false;
    _triedUrls.clear();
    if (_curUrl.isNotEmpty) _triedUrls.add(_curUrl);
    _playerError = null;
  }

  BrowserTab? _matchingTab(String pageUrl) {
    if (pageUrl.isEmpty) return null;
    for (final t in widget.ctrl.tabs) {
      if (t.url == pageUrl) return t;
    }
    return widget.ctrl.focusedTab;
  }

  Future<void> _resolveInitialStream() async {
    final page = _entry.pageUrl.trim();
    if (page.isEmpty) return;
    try {
      await SiteQualityPrefs.load();
      final extracted = await widget.ctrl
          .extractOnlineWatchStream(page)
          .timeout(const Duration(seconds: 9), onTimeout: () => const ExtractedPageMedia());
      if (!mounted || _entry.pageUrl.trim() != page) return;
      final vids = extracted.choices
          .where((c) => !c.isAudioOnly && !isAudioStreamUrl(c.url))
          .toList();
      if (vids.isEmpty) {
        setState(() {
          _resolvingStream = false;
          _buffering = false;
          _playerError = "Couldn't start stream · tap Retry";
        });
        return;
      }
      final best = widget.ctrl.pickBestPlayableChoice(vids, page);
      final resolvedReferer = best.referer.isNotEmpty ? best.referer : page;
      final freshThumb = extracted.thumbnailUrl.trim();
      widget.ctrl.updateOnlineWatchStreamSnapshot(
        pageUrl: page,
        streamUrl: best.url,
        audioUrl: best.audioUrl,
        ua: best.ua,
        referer: resolvedReferer,
        origin: best.origin,
        cookie: best.cookie,
        isHls: best.isHls,
        isDash: best.isDash,
        qualityTag: best.label,
        thumbnailUrl: freshThumb,
      );
      final effDurMs = extracted.durationSec > 0 ? extracted.durationSec * 1000 : _durationMs;
      final startPosMs = (effDurMs > 0 && _positionMs >= (effDurMs * 0.96).round()) ? 0 : _positionMs;
      setState(() {
        _onlineChoices = extracted.choices;
        _curUrl = best.url;
        _curAudioUrl = best.audioUrl;
        _curUa = best.ua;
        _curReferer = resolvedReferer;
        _curOrigin = best.origin;
        _curCookie = best.cookie;
        _curIsHls = best.isHls;
        _curIsDash = best.isDash;
        _activeQuality = best.label.isNotEmpty ? best.label : _activeQuality;
        if (effDurMs > 0) _durationMs = effDurMs;
        _resolvingStream = false;
        _playerError = null;
      });
      if (_ch != null) {
        await _loadResolvedChoice(best, startPosMs);
      } else {
        _pendingInitialChoice = best;
      }
      _armStallWatchdog(force: true);
    } catch (_) {
      if (!mounted || _entry.pageUrl.trim() != page) return;
      setState(() {
        _resolvingStream = false;
        _buffering = false;
        _playerError = "Couldn't start stream · tap Retry";
      });
    }
  }

  String _safeReferer(String url, String rawReferer, String page) {
    if (rawReferer.isNotEmpty) return rawReferer;
    if (url.toLowerCase().contains('googlevideo.com')) return '';
    return page;
  }

  Future<void> _loadResolvedChoice(MediaQualityChoice best, int startPosMs) async {
    final page = _entry.pageUrl.trim();
    final resolvedReferer = _safeReferer(best.url, best.referer, page);
    _triedUrls.add(best.url);
    await _ch?.invokeMethod<void>('loadSource', {
      'url': best.url,
      'fallbackPath': _entry.fallbackPath,
      'fileName': _entry.fileName,
      'audioUrl': best.audioUrl,
      'subtitleUrl': best.subtitleTracks.isNotEmpty ? best.subtitleTracks.first.url : _entry.subtitleUrl,
      'startPosMs': startPosMs,
      'resumeKey': _isPrivate ? '' : _entry.resumeKey,
      'ua': best.ua,
      'referer': resolvedReferer,
      'origin': best.origin,
      'cookie': best.cookie,
      'isHls': best.isHls,
      'isDash': best.isDash,
    });
  }

  Future<void> _hydrateOnlineChoicesIfNeeded() async {
    if (_hydratingChoices || _entry.isLocal || _entry.pageUrl.isEmpty || _onlineChoices.length > 1) {
      return;
    }
    _hydratingChoices = true;
    final page = _entry.pageUrl;
    try {
      final tab = _matchingTab(page);
      final wv = tab != null ? widget.ctrl.webControllers[tab.id] : null;
      final sniffed = tab != null
          ? <DetectedStream>[...tab.ytCapturedStreams, ...tab.detectedStreams]
          : const <DetectedStream>[];
      final res = await SocialMediaExtractor.extractRichForPage(
        page,
        webController: wv,
        sniffedStreams: sniffed,
        ua: _curUa,
      ).timeout(const Duration(seconds: 9));
      if (!mounted || _entry.pageUrl != page) return;
      final merged = <MediaQualityChoice>[...res.choices];
      final seen = merged.map((c) => '${c.url}|${c.audioUrl}|${c.isAudioOnly}').toSet();
      if (tab != null && tab.detectedStreams.isNotEmpty && merged.length < 3) {
        final batches = await Future.wait<List<MediaQualityChoice>>(
          tab.detectedStreams.take(3).map(
                (s) => widget.ctrl.downloads
                    .inspectStreamQualities(s)
                    .catchError((_) => const <MediaQualityChoice>[]),
              ),
        );
        for (final b in batches) {
          for (final c in b) {
            if (seen.add('${c.url}|${c.audioUrl}|${c.isAudioOnly}')) merged.add(c);
          }
        }
      }
      if (mounted && _entry.pageUrl == page && merged.isNotEmpty) {
        setState(() => _onlineChoices = merged);
      }
    } catch (_) {
    } finally {
      _hydratingChoices = false;
    }
  }

  int _qualitySwitchGen = 0;
  bool _qualitySwitching = false;
  int _qualitySwitchLockPosMs = -1;
  Timer? _qualitySwitchGuardTimer;

  void _beginQualitySwitchGuard(int keepPosMs) {
    _qualitySwitchGuardTimer?.cancel();
    _qualitySwitching = true;
    _qualitySwitchLockPosMs = keepPosMs;
    _qualitySwitchGuardTimer = Timer(const Duration(seconds: 5), () {
      if (!mounted) return;
      setState(() {
        _qualitySwitching = false;
        _qualitySwitchLockPosMs = -1;
      });
    });
  }

  void _endQualitySwitchGuard() {
    _qualitySwitchGuardTimer?.cancel();
    _qualitySwitchGuardTimer = null;
    _qualitySwitching = false;
    _qualitySwitchLockPosMs = -1;
  }

  Future<void> _selectOnlineQuality(MediaQualityChoice c,
      {int? overridePosMs, bool silent = false}) async {
    if (overridePosMs == null && c.url.isNotEmpty && c.url == _curUrl && c.audioUrl == _curAudioUrl) {
      if (_activeQuality != c.label && mounted) {setState(() => _activeQuality = c.label);}
      return;
    }
    final gen = ++_qualitySwitchGen;
    final livePos = overridePosMs ?? (await _ch?.invokeMethod<int>('getPositionMs') ?? _positionMs);
    final keepPos = livePos > 0 ? livePos : _positionMs;
    if (!mounted || gen != _qualitySwitchGen) return;
    final ref = _safeReferer(c.url, c.referer, _entry.pageUrl.isNotEmpty ? _entry.pageUrl : _curReferer);
    final org = c.origin.isNotEmpty ? c.origin : _curOrigin;
    if (c.url.isNotEmpty) _triedUrls.add(c.url);
    // Preserve user's selected audio language across quality switches when available
    var nextAudioUrl = c.audioUrl;
    if (_activeAudio != 'Default' && c.audioTracks.isNotEmpty) {
      for (final at in c.audioTracks) {
        if (at.label == _activeAudio && at.url.isNotEmpty) {
          nextAudioUrl = at.url;
          break;
        }
      }
    }
    setState(() {
      _curUrl = c.url;
      _curAudioUrl = nextAudioUrl;
      if (c.ua.isNotEmpty) _curUa = c.ua;
      if (ref.isNotEmpty) _curReferer = ref;
      _curOrigin = org;
      if (c.cookie.isNotEmpty) _curCookie = c.cookie;
      _curIsHls = c.isHls;
      _curIsDash = c.isDash;
      _activeQuality = c.label;
      _positionMs = keepPos;
      _beginQualitySwitchGuard(keepPos);
      _playerError = null;
    });
    _emitProgress();
    await _ch?.invokeMethod<void>('loadSource', {
      'url': _curUrl,
      'audioUrl': _curAudioUrl,
      'subtitleUrl': _entry.subtitleUrl,
      'startPosMs': keepPos,
      'resumeKey': _isPrivate ? '' : _entry.resumeKey,
      'ua': _curUa,
      'referer': _curReferer,
      'origin': _curOrigin,
      'cookie': _curCookie,
      'isHls': _curIsHls,
      'isDash': _curIsDash,
      'isQualitySwitch': true,
      'preservePlayState': true,
      'speed': _speed,
    });
    if (!silent && mounted && gen == _qualitySwitchGen) {
      widget.ctrl.notify('Quality · ${c.label}');
    }
  }


  MediaQualityChoice? _nextUntriedChoice(List<MediaQualityChoice> pool) {
    final untried = pool
        .where((c) => !c.isAudioOnly && c.url.isNotEmpty && !_triedUrls.contains(c.url))
        .toList();
    if (untried.isEmpty) return null;
    final adaptive = untried.where((c) => c.isHls || c.isDash).toList();
    return adaptive.isNotEmpty ? adaptive.first : untried.first;
  }

  Future<void> _handlePlayerError(Map<dynamic, dynamic> m) async {
    _cancelStallWatchdog();
    final isExpired = m['isExpired'] == true;
    final isFileMissing = m['isFileMissing'] == true;
    final msg = ((m['message'] as String?) ?? 'Playback error').trim();
    final page = _entry.pageUrl;
    if (_curUrl.isNotEmpty) _triedUrls.add(_curUrl);
    if (isFileMissing && _entry.isLocal) {
      final deadUrl = _entry.url;
      final deadFb = _entry.fallbackPath;
      widget.ctrl.localVideos.removeWhere((v) => v.uri == deadUrl || (deadFb.isNotEmpty && v.filePath == deadFb));
      widget.ctrl.localResumeMap.remove(deadUrl);
      if (_entry.resumeKey.isNotEmpty) widget.ctrl.localResumeMap.remove(_entry.resumeKey);
      if (deadFb.isNotEmpty) widget.ctrl.localResumeMap.remove(deadFb);
      unawaited(widget.ctrl.refreshMediaHub(force: true));
    }
    if (!_entry.isLocal && !_autoRecovering) {
      final exactPos = await _ch?.invokeMethod<int>('getPositionMs') ?? _positionMs;
      if (!mounted) return;
      final fallback = _nextUntriedChoice(_onlineVideoChoices);
      if (fallback != null && (!isExpired || fallback.isHls || fallback.isDash || fallback.audioUrl.isEmpty)) {
        await _selectOnlineQuality(fallback, overridePosMs: exactPos, silent: true);
        _armStallWatchdog(force: true);
        return;
      }
      if (page.isNotEmpty && !_recoveredOnce) {
        _recoveredOnce = true;
        setState(() {
          _autoRecovering = true;
          _playerError = null;
        });
        if (isExpired && _firstFrameReady) {
          widget.ctrl.notify('Link expired · refreshing stream…');
        }
        try {
          // If a background extraction already finished for this page, use it immediately; otherwise force refresh.
          final preCached = SocialMediaExtractor.peekCached(page);
          final hasFreshCached = preCached != null &&
              preCached.choices.any((c) => !c.isAudioOnly && c.url.isNotEmpty && !_triedUrls.contains(c.url));
          final fresh = hasFreshCached
              ? preCached
              : await widget.ctrl
                  .extractOnlineWatchStream(page, forceRefresh: true)
                  .timeout(const Duration(seconds: 11), onTimeout: () => const ExtractedPageMedia());
          if (!mounted) return;
          final vids = fresh.choices.where((c) => !c.isAudioOnly && !isAudioStreamUrl(c.url)).toList();
          if (vids.isNotEmpty) {
            final picked = _nextUntriedChoice(vids) ?? vids.first;
            final pickedRef = _safeReferer(picked.url, picked.referer, page);
            if (!_isPrivate) {
              widget.ctrl.updateOnlineWatchStreamSnapshot(
                pageUrl: page,
                streamUrl: picked.url,
                audioUrl: picked.audioUrl,
                ua: picked.ua,
                referer: pickedRef,
                origin: picked.origin,
                cookie: picked.cookie,
                isHls: picked.isHls,
                isDash: picked.isDash,
                qualityTag: picked.label,
                thumbnailUrl: fresh.thumbnailUrl.isNotEmpty ? fresh.thumbnailUrl : _entry.posterUrl,
              );
            }
            setState(() {
              _onlineChoices = fresh.choices;
              _autoRecovering = false;
            });
            await _selectOnlineQuality(picked, overridePosMs: exactPos, silent: true);
            _armStallWatchdog(force: true);
            return;
          }
        } catch (_) {}
        if (mounted) {
          setState(() {
            _autoRecovering = false;
            _buffering = false;
            _playerError = isExpired ? 'Stream expired · tap Retry to refresh' : msg;
          });
        }
        return;
      }
    }
    if (mounted) {
      setState(() {
        _buffering = false;
        _playerError = msg;
      });
    }
  }

  Future<void> _retryPlayback() async {
    _cancelStallWatchdog();
    _recoveredOnce = false;
    final exactPos = await _ch?.invokeMethod<int>('getPositionMs') ?? _positionMs;
    if (!mounted) return;
    setState(() {
      _playerError = null;
      _buffering = true;
    });
    final page = _entry.pageUrl;
    if (page.isNotEmpty && !_entry.isLocal) {
      try {
        final fresh = await widget.ctrl
            .extractOnlineWatchStream(page, forceRefresh: true)
            .timeout(const Duration(seconds: 11), onTimeout: () => const ExtractedPageMedia());
        if (!mounted) return;
        final vids = fresh.choices.where((c) => !c.isAudioOnly && !isAudioStreamUrl(c.url)).toList();
        if (vids.isNotEmpty) {
          final picked = _nextUntriedChoice(vids) ?? vids.first;
          final pickedRef = _safeReferer(picked.url, picked.referer, page);
          if (!_isPrivate) {
            widget.ctrl.updateOnlineWatchStreamSnapshot(
              pageUrl: page,
              streamUrl: picked.url,
              audioUrl: picked.audioUrl,
              ua: picked.ua,
              referer: pickedRef,
              origin: picked.origin,
              cookie: picked.cookie,
              isHls: picked.isHls,
              isDash: picked.isDash,
              qualityTag: picked.label,
              thumbnailUrl: fresh.thumbnailUrl.isNotEmpty ? fresh.thumbnailUrl : _entry.posterUrl,
            );
          }
          setState(() => _onlineChoices = fresh.choices);
          await _selectOnlineQuality(picked, overridePosMs: exactPos, silent: true);
          _armStallWatchdog(force: true);
          return;
        }
      } catch (_) {}
    }
    await _ch?.invokeMethod<void>('loadSource', {
      'url': _curUrl.isNotEmpty ? _curUrl : _entry.url,
      'fallbackPath': _entry.fallbackPath,
      'fileName': _entry.fileName,
      'audioUrl': _curAudioUrl,
      'subtitleUrl': _entry.subtitleUrl,
      'startPosMs': exactPos,
      'resumeKey': _isPrivate ? '' : _entry.resumeKey,
      'ua': _curUa,
      'referer': _curReferer,
      'origin': _curOrigin,
      'cookie': _curCookie,
      'isHls': _curIsHls,
      'isDash': _curIsDash,
      'exactSeek': true,
    });
    _armStallWatchdog(force: true);
  }

  void _downloadCurrentVideo() {
    final cur = _entry;
    final dlUrl = _curUrl.isNotEmpty ? _curUrl : cur.url;
    if (cur.isLocal || !dlUrl.startsWith('http')) return;
    final low = dlUrl.toLowerCase();
    widget.ctrl.downloads.startDownload(
      url: dlUrl,
      audioUrl: _curAudioUrl,
      title: cur.title,
      qualityLabel: _activeQuality != 'Auto' ? _activeQuality : '',
      userAgent: _curUa.isNotEmpty ? _curUa : cur.ua,
      referer: _curReferer.isNotEmpty ? _curReferer : cur.referer,
      origin: _curOrigin.isNotEmpty ? _curOrigin : cur.origin,
      sourcePageUrl: cur.pageUrl.isNotEmpty ? cur.pageUrl : cur.referer,
      cookie: _curCookie.isNotEmpty ? _curCookie : cur.cookie,
      isHls: _curIsHls ||
          low.contains('.m3u8') ||
          low.contains('mpegurl') ||
          low.contains('/master.txt'),
      isDash: _curIsDash || low.contains('.mpd') || low.contains('dash+xml'),
    );
    widget.ctrl.notify(
      _activeQuality != 'Auto'
          ? '${widget.ctrl.t('Download started')} · $_activeQuality'
          : widget.ctrl.t('Download started'),
    );
  }

  List<MediaTrackOption> get _onlineAudioTracks {
    for (final c in _onlineChoices) {
      if (c.url == _curUrl && c.audioTracks.isNotEmpty) return c.audioTracks;
    }
    for (final c in _onlineChoices) {
      if (c.audioTracks.isNotEmpty) return c.audioTracks;
    }
    return const [];
  }

  Future<void> _selectOnlineAudioTrack(MediaTrackOption tr) async {
    if (tr.url.isEmpty || tr.url == _curAudioUrl) {
      if (_activeAudio != tr.label && mounted) setState(() => _activeAudio = tr.label);
      return;
    }
    final gen = ++_qualitySwitchGen;
    final livePos = await _ch?.invokeMethod<int>('getPositionMs') ?? _positionMs;
    final keepPos = livePos > 0 ? livePos : _positionMs;
    if (!mounted || gen != _qualitySwitchGen) return;
    setState(() {
      _curAudioUrl = tr.url;
      _activeAudio = tr.label;
      _positionMs = keepPos;
      _beginQualitySwitchGuard(keepPos);
      _playerError = null;
    });
    _emitProgress();
    await _ch?.invokeMethod<void>('loadSource', {
      'url': _curUrl,
      'audioUrl': _curAudioUrl,
      'subtitleUrl': _entry.subtitleUrl,
      'startPosMs': keepPos,
      'resumeKey': _isPrivate ? '' : _entry.resumeKey,
      'ua': _curUa,
      'referer': _curReferer,
      'origin': _curOrigin,
      'cookie': _curCookie,
      'isHls': _curIsHls,
      'isDash': _curIsDash,
      'title': _entry.title,
      'isQualitySwitch': true,
      'preferFastKeyframes': true,
    });
    widget.ctrl.notify('Audio · ${tr.label}');
  }

  Future<void> _selectVideoTrackByIndex(int idx) async {
    if (idx < 0 || idx >= _videoTracks.length) {
      setState(() {
        _videoQualityAuto = true;
        _activeQuality = 'Auto';
        _beginQualitySwitchGuard(_positionMs);
      });
      await _ch?.invokeMethod<void>('selectVideoTrack', {'groupIndex': -1, 'trackIndex': -1});
      return;
    }
    final chosen = _videoTracks[idx];
    setState(() {
      _videoQualityAuto = false;
      _activeQuality = chosen.label;
      _beginQualitySwitchGuard(_positionMs);
    });
    await _ch?.invokeMethod<void>('selectVideoTrack', {
      'groupIndex': chosen.groupIndex,
      'trackIndex': chosen.trackIndex,
    });
  }

  Future<void> _selectAudioTrackByIndex(int idx) async {
    if (idx < 0 || idx >= _audioTracks.length) return;
    final chosen = _audioTracks[idx];
    setState(() => _activeAudio = chosen.label);
    await _ch?.invokeMethod<void>('selectAudioTrack', {
      'groupIndex': chosen.groupIndex,
      'trackIndex': chosen.trackIndex,
    });
  }

  Future<void> _loadQueueIndex(int idx) async {
    if (idx < 0 || idx >= widget.request.queue.length) return;
    if (!_isPrivate && _entry.resumeKey.isNotEmpty && _durationMs > 10000) {
      widget.ctrl.recordLocalResume(_entry.resumeKey, _positionMs, _durationMs);
    }
    final next = widget.request.queue[idx];
    setState(() {
      _queueIndex = idx;
      _syncActiveEntryFields(next);
      _positionMs = next.startPosMs;
      _bufferedMs = 0;
      _durationMs = next.durationMs;
      _activeQuality = next.qualityTag.isNotEmpty ? next.qualityTag : 'Auto';
      _videoTracks = const [];
      _audioTracks = const [];
      _subtitleTracks = const [];
      _extSubOptions = const [];
      _extSubCues = const [];
      _pickedSubCuesMap.clear();
      _activeExtSubId = '';
      _subOffsetMs = 0;
      _playing = true;
      _ended = false;
    });
    _emitProgress();
    await _ch?.invokeMethod<void>('loadSource', {
      'url': next.url,
      'fallbackPath': next.fallbackPath,
      'fileName': next.fileName,
      'audioUrl': next.audioUrl,
      'subtitleUrl': next.subtitleUrl,
      'title': next.title,
      'startPosMs': (!next.isLocal || _cfg.resumePlayback) ? next.startPosMs : 0,
      'resumeKey': _isPrivate ? '' : next.resumeKey,
      'resumePlayback': _cfg.resumePlayback,
      'ua': next.ua,
      'referer': next.referer,
      'origin': next.origin,
      'cookie': next.cookie,
      'isHls': next.isHls,
      'isDash': next.isDash,
    });
    unawaited(_loadExternalSubtitles());
    unawaited(_loadSponsorBlockForEntry());
  }

  Future<void> _loadSponsorBlockForEntry() async {
    final sb = widget.ctrl.sponsorBlockEngine;
    if (!sb.enabled || _entry.isLocal) {
      _sbVideoId = '';
      _sbSkippedUuids.clear();
      if (mounted && (_sbSegments.isNotEmpty || _sbNotice != null)) {
        setState(() {
          _sbSegments = const [];
          _sbNotice = null;
        });
      }
      return;
    }
    final candidate = _entry.pageUrl.isNotEmpty
        ? _entry.pageUrl
        : (_entry.referer.isNotEmpty ? _entry.referer : _entry.url);
    final vid = SponsorBlockEngine.extractYoutubeVideoId(candidate) ?? '';
    if (vid.isEmpty) {
      _sbVideoId = '';
      _sbSkippedUuids.clear();
      if (mounted && _sbSegments.isNotEmpty) setState(() => _sbSegments = const []);
      return;
    }
    if (vid == _sbVideoId && _sbSegments.isNotEmpty) return;
    _sbVideoId = vid;
    _sbSkippedUuids.clear();
    final segs = await sb.fetchSegments(vid);
    if (!mounted || _sbVideoId != vid) return;
    setState(() => _sbSegments = segs);
  }

  void _checkSponsorBlock(int posMs) {
    final sb = widget.ctrl.sponsorBlockEngine;
    if (!sb.enabled || _sbSegments.isEmpty) return;
    final currentSec = posMs / 1000.0;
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
          unawaited(_seekToMs((seg.endSec * 1000).round()));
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
      unawaited(_seekToMs((n.skipToSec * 1000).round()));
      final dur = n.durationSec > 0 ? n.durationSec : (n.skipToSec - n.backToSec).clamp(0.0, 600.0);
      widget.ctrl.sponsorBlockEngine.recordSkip(dur);
    } else {
      unawaited(_seekToMs((n.backToSec * 1000).round()));
    }
  }

  Future<void> _toggleOrientation() async {
    _userOverrodeOrientation = true;
    final isLand = MediaQuery.orientationOf(context) == Orientation.landscape;
    await _rotateWithCover(
      wantLandscape: !(isLand || _isLandscapeForced),
      reason: 'toggle_orientation',
    );
  }

  void _syncNativeSubtitleStyle() {
    unawaited(_ch?.invokeMethod<void>('setSubtitleStyle', {
      'sizeSp': SubtitleEngine.fontSizeSp(_subSizeIdx),
      'colorArgb': SubtitleEngine.textColor(_subColorIdx).toARGB32(),
      'bgAlpha': SubtitleEngine.bgAlpha(_subBgIdx),
      'posIdx': _subPosIdx,
      'bold': _subBold,
    }));
  }

  Future<void> _loadExternalSubtitles() async {
    final style = await SubtitleEngine.loadStylePrefs();
    if (!mounted) return;
    _subSizeIdx = style.sizeIdx;
    _subColorIdx = style.colorIdx;
    _subBgIdx = style.bgIdx;
    _subPosIdx = style.posIdx;
    _subBold = style.bold;
    _syncNativeSubtitleStyle();

    final cur = _entry;
    final found = <SubtitleOption>[];
    final seenKeys = <String>{};
    void addOpt(SubtitleOption o) {
      final k = o.url.isNotEmpty
          ? o.url
          : '${o.lang.toLowerCase()}|${o.label.toLowerCase()}|${o.isAuto ? 1 : 0}';
      if (seenKeys.add(k)) found.add(o);
    }
    if (cur.subtitleUrl.isNotEmpty) {
      addOpt(SubtitleOption(
        id: 'direct:${cur.subtitleUrl}',
        label: SubtitleEngine.labelFromUrl(cur.subtitleUrl, 0),
        lang: '',
        url: cur.subtitleUrl,
        isLocal: !cur.subtitleUrl.startsWith('http'),
      ));
    }
    for (var i = 0; i < cur.subtitleTracks.length; i++) {
      final st = cur.subtitleTracks[i];
      if (st.url.isEmpty) continue;
      addOpt(SubtitleOption(
        id: 'entry_sub_$i',
        label: st.label.isNotEmpty ? st.label : SubtitleEngine.labelFromUrl(st.url, i),
        lang: st.language,
        url: st.url,
        isAuto: !st.isDefault && st.label.toLowerCase().contains('auto'),
        isLocal: !st.url.startsWith('http'),
      ));
    }
    for (final c in _onlineChoices) {
      for (var i = 0; i < c.subtitleTracks.length; i++) {
        final st = c.subtitleTracks[i];
        if (st.url.isEmpty) continue;
        addOpt(SubtitleOption(
          id: 'choice_sub_${st.language}_$i',
          label: st.label.isNotEmpty ? st.label : SubtitleEngine.labelFromUrl(st.url, i),
          lang: st.language,
          url: st.url,
          isAuto: !st.isDefault && st.label.toLowerCase().contains('auto'),
          isLocal: false,
        ));
      }
      if (c.subtitleTracks.isNotEmpty) break;
    }
    if (cur.isLocal) {
      for (final s in await SubtitleEngine.findLocalSidecars(cur.url)) {addOpt(s);}
    } else {
      final ytCandidate = cur.pageUrl.isNotEmpty
          ? cur.pageUrl
          : (cur.referer.isNotEmpty ? cur.referer : cur.url);
      final ytId = MediaToolsEngine.ytThumbIdOf(ytCandidate) ?? MediaToolsEngine.ytThumbIdOf(cur.url);
      if (ytId != null && ytId.length == 11) {
        for (final ytSub in await SubtitleEngine.fetchYoutubeTracks(ytId)) {
          final langKey = '${ytSub.lang.toLowerCase()}|${ytSub.isAuto ? 1 : 0}';
          final dup = found.any((f) => f.lang.toLowerCase() == ytSub.lang.toLowerCase() && f.isAuto == ytSub.isAuto && f.lang.isNotEmpty);
          if (!dup && seenKeys.add(langKey)) addOpt(ytSub);
        }
      } else if (_curIsHls && _curUrl.startsWith('http') && _subtitleTracks.isEmpty) {
        for (final hs in await SubtitleEngine.parseHlsSubtitles(_curUrl, ua: _curUa, referer: _curReferer, cookie: _curCookie)) {
          addOpt(hs);
        }
      }
    }
    if (!mounted) return;
    setState(() => _extSubOptions = found);
    if (_captionsOn && found.isNotEmpty && _subtitleTracks.isEmpty) {
      await _selectExternalSubtitle(found.first);
    }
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
    final id = 'picked:${DateTime.now().millisecondsSinceEpoch}';
    _pickedSubCuesMap[id] = cues;
    final opt = SubtitleOption(
      id: id,
      label: label,
      lang: '',
      url: '',
      isLocal: true,
    );
    setState(() {
      _extSubOptions = [
        opt,
        ..._extSubOptions.where((o) => !o.id.startsWith('picked:') || o.label != label),
      ];
      _extSubCues = cues;
      _activeExtSubId = id;
      _captionsOn = true;
    });
    unawaited(_ch?.invokeMethod<void>('selectSubtitleTrack', {'groupIndex': -1, 'trackIndex': -1}));
    widget.ctrl.notify('Loaded subtitles · $label');
  }

  Future<void> _selectExternalSubtitle(SubtitleOption opt) async {
    final cachedPicked = _pickedSubCuesMap[opt.id];
    final cur = _entry;
    final cues = cachedPicked ??
        (opt.isLocal
            ? await SubtitleEngine.parseFile(opt.url)
            : await SubtitleEngine.fetchRemote(opt.url,
                ua: cur.ua, referer: cur.referer, cookie: cur.cookie));
    if (!mounted) return;
    setState(() {
      _extSubCues = cues;
      _activeExtSubId = opt.id;
      _captionsOn = cues.isNotEmpty;
    });
    if (cues.isNotEmpty) {
      await _ch?.invokeMethod<void>('selectSubtitleTrack', {'groupIndex': -1, 'trackIndex': -1});
    }
  }

  Widget _buildSubtitleCueOverlay({required bool landscape, required double bottomInset}) {
    if (!_captionsOn || _extSubCues.isEmpty) return const SizedBox.shrink();
    return ValueListenableBuilder<PlayerProgressSnapshot>(
      valueListenable: _progressNotifier,
      builder: (_, prog, __) => AurexSubtitleOverlay(
        cues: _extSubCues,
        positionMs: prog.positionMs,
        offsetMs: _subOffsetMs,
        sizeIdx: _subSizeIdx,
        colorIdx: _subColorIdx,
        bgIdx: _subBgIdx,
        posIdx: _subPosIdx,
        bold: _subBold,
        landscape: landscape,
        controlsVisible: _controlsVisible,
        bottomInset: bottomInset,
      ),
    );
  }

  String _qualityShortLabel() => MediaToolsEngine.playerText(_activeQuality);

  List<PlayerQualityChoice> _buildQualityOptions() {
    if (_onlineVideoChoices.length > 1) {
      return List.generate(_onlineVideoChoices.length, (i) {
        final c = _onlineVideoChoices[i];
        return PlayerQualityChoice(
          id: 'online:$i',
          label: MediaToolsEngine.playerText(c.label),
          tag: playerQualityTag(c.label),
          selected: c.url == _curUrl || _activeQuality == c.label,
        );
      });
    }
    return [
      PlayerQualityChoice(
        id: 'track:-1',
        label: 'Auto',
        tag: 'SMART',
        selected: _videoQualityAuto,
      ),
      ...List.generate(_videoTracks.length, (i) {
        final tr = _videoTracks[i];
        return PlayerQualityChoice(
          id: 'track:$i',
          label: tr.label,
          tag: tr.hdr ? 'HDR' : playerQualityTag(tr.label),
          selected: !_videoQualityAuto && (tr.selected || _activeQuality == tr.label),
        );
      }),
    ];
  }

  List<PlayerTrackChoice> _buildAudioOptions() {
    final onlineAuds = _onlineAudioTracks;
    if (onlineAuds.length > 1) {
      return List.generate(onlineAuds.length, (i) {
        final tr = onlineAuds[i];
        return PlayerTrackChoice(
          id: 'online_audio:$i',
          label: tr.label,
          detail: tr.isDefault ? 'Original' : (tr.language.isNotEmpty ? tr.language.toUpperCase() : null),
          selected: tr.url == _curAudioUrl || (_curAudioUrl.isEmpty && tr.isDefault),
        );
      });
    }
    return List.generate(_audioTracks.length, (i) {
      final tr = _audioTracks[i];
      return PlayerTrackChoice(
        id: '$i',
        label: tr.label,
        detail: tr.detail.isNotEmpty ? tr.detail : null,
        selected: tr.selected || _activeAudio == tr.label,
      );
    });
  }

  List<PlayerTrackChoice> _buildSubtitleOptions() {
    final out = <PlayerTrackChoice>[];
    for (var i = 0; i < _subtitleTracks.length; i++) {
      final tr = _subtitleTracks[i];
      out.add(PlayerTrackChoice(
        id: 'native:$i',
        label: tr.label,
        detail: 'Embedded',
        selected: _captionsOn && _activeExtSubId.isEmpty && tr.selected,
      ));
    }
    for (var i = 0; i < _extSubOptions.length; i++) {
      final opt = _extSubOptions[i];
      out.add(PlayerTrackChoice(
        id: 'ext:$i',
        label: opt.label,
        detail: opt.id.startsWith('picked:')
            ? 'File'
            : (opt.isAuto ? 'Auto' : (opt.isLocal ? 'Local' : 'Web')),
        selected: _captionsOn && _activeExtSubId == opt.id,
      ));
    }
    return out;
  }

  Widget _buildVideoSurface() {
    final first = _entry;
    return RepaintBoundary(
      child: PlatformViewLink(
        key: ValueKey('video_surface_${widget.request.hashCode}'),
        viewType: AurexBridgeContracts.inlinePlayerViewType,
        surfaceFactory: (context, controller) => AndroidViewSurface(
          controller: controller as AndroidViewController,
          gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{},
          hitTestBehavior: PlatformViewHitTestBehavior.opaque,
        ),
        onCreatePlatformView: (params) {
          return PlatformViewsService.initSurfaceAndroidView(
            id: params.id,
            viewType: AurexBridgeContracts.inlinePlayerViewType,
            layoutDirection: TextDirection.ltr,
            creationParams: {
              'url': first.url,
              'fallbackPath': first.fallbackPath,
              'fileName': first.fileName,
              'audioUrl': first.audioUrl,
              'ua': first.ua,
              'referer': first.referer,
              'origin': first.origin,
              'cookie': first.cookie,
              'isHls': first.isHls,
              'isDash': first.isDash,
              'subtitleUrl': first.subtitleUrl,
              'startPosMs': (!first.isLocal || _cfg.resumePlayback) ? first.startPosMs : 0,
              'resumeKey': _isPrivate ? '' : first.resumeKey,
              'resumePlayback': _cfg.resumePlayback,
              'resizeMode': _toExoResizeMode(_aspectMode),
              'speed': _speed,
              'useSurfaceView': false,
              'allowPip': !widget.request.secure,
              'title': first.title,
            },
            creationParamsCodec: const StandardMessageCodec(),
            onFocus: () => params.onFocusChanged(true),
          )
            ..addOnPlatformViewCreatedListener((viewId) {
              params.onPlatformViewCreated(viewId);
              final ch = MethodChannel(AurexBridgeContracts.inlinePlayerChannel(viewId));
              ch.setMethodCallHandler((call) async {
                if (!mounted) return;
                final m = (call.arguments as Map?) ?? const {};
                if (call.method == 'onProgress') {
                  final isEnded = m['ended'] == true;
                  final nextPlaying = isEnded ? false : ((m['playing'] as bool?) ?? _playing);
                  final nextBuf = isEnded ? false : ((m['buffering'] as bool?) ?? false);
                  final rawPos = (m['positionMs'] as num?)?.toInt() ?? _positionMs;
                  final rawBuffered = (m['bufferedMs'] as num?)?.toInt() ?? _bufferedMs;
                  final d = (m['durationMs'] as num?)?.toInt() ?? 0;

                  if (d > 0) _durationMs = d;
                  final int nextPos;
                  final int nextBufMs;
                  final bool nextEnded;
                  final bool nextPlayState;
                  if (_qualitySwitching && _qualitySwitchLockPosMs >= 0) {
                    nextEnded = _ended;
                    nextPlayState = _playing;
                    if (!nextBuf && rawPos > 0 && (rawPos - _qualitySwitchLockPosMs).abs() <= 4000) {
                      nextPos = rawPos;
                    } else {
                      nextPos = _qualitySwitchLockPosMs;
                    }
                    nextBufMs = rawBuffered >= nextPos ? rawBuffered : (_bufferedMs >= nextPos ? _bufferedMs : nextPos);
                  } else {
                    nextEnded = isEnded;
                    nextPlayState = nextPlaying;
                    nextPos = rawPos;
                    nextBufMs = rawBuffered;
                  }

                  _positionMs = nextPos;
                  _bufferedMs = nextBufMs;
                  _emitProgress();

                  final needsFirstFrameClear =
                      !_firstFrameReady && (_positionMs > 0 || (!nextBuf && nextPlayState));
                  final stateChanged = nextEnded != _ended ||
                      nextPlayState != _playing ||
                      nextBuf != _buffering ||
                      needsFirstFrameClear;

                  if (stateChanged) {
                    setState(() {
                      _ended = nextEnded;
                      _playing = nextPlayState;
                      _buffering = nextBuf;
                      if (needsFirstFrameClear) {
                        _firstFrameReady = true;
                        _bridgeFrame = null;
                        _bridgeClearTimer?.cancel();
                      }
                    });
                  }
                  if (_firstFrameReady && !nextBuf && (_positionMs - _stallLastPosMs).abs() >= 250) {
                    _stallLastPosMs = _positionMs;
                    _cancelStallWatchdog();
                  } else if (nextPlayState && (nextBuf || !_firstFrameReady)) {
                    _armStallWatchdog();
                  } else if (!nextPlayState || nextEnded) {
                    _cancelStallWatchdog();
                  }
                  if (_playing && _sbSegments.isNotEmpty) {
                    _checkSponsorBlock(_positionMs);
                  }
                  if (isEnded && _cfg.autoPlayNext && _upNext != null) {
                    _loadQueueIndex(_queueIndex + 1);
                  }
                } else if (call.method == 'onFirstFrame') {
                  _cancelStallWatchdog();
                  if (!_entry.isLocal) {
                    unawaited(PlayerSyncEngine.instance.pauseOwnerNow());
                  }
                  _startupSpinnerTimer?.cancel();
                  _bridgeClearTimer?.cancel();
                  if (mounted && (!_firstFrameReady || _bridgeFrame != null || _qualitySwitching)) {
                    setState(() {
                      _endQualitySwitchGuard();
                      _buffering = false;
                      _firstFrameReady = true;
                      _bridgeFrame = null;
                    });
                  }
                } else if (call.method == 'onState') {
                  final playingNow = (m['playing'] as bool?) ?? _playing;
                  if (playingNow && !_entry.isLocal) {
                    unawaited(PlayerSyncEngine.instance.pauseOwnerNow());
                  }
                  if (!_qualitySwitching || playingNow) {
                    setState(() => _playing = playingNow);
                  }
                  if (playingNow && (_buffering || !_firstFrameReady)) {
                    _armStallWatchdog();
                  } else if (!playingNow) {
                    _cancelStallWatchdog();
                  }
                } else if (call.method == 'onVideoSize') {
                  final w = (m['width'] as num?)?.toInt() ?? 0;
                  final h = (m['height'] as num?)?.toInt() ?? 0;
                  if (w > 0 && h > 0 && (w != _videoWidth || h != _videoHeight)) {
                    final hadSize = _videoWidth > 0 && _videoHeight > 0;
                    final prevLandscape = _videoWidth >= _videoHeight;
                    final nextLandscape = w >= h;
                    _videoWidth = w;
                    _videoHeight = h;
                    if (!hadSize || prevLandscape != nextLandscape) {
                      unawaited(_applyRespectedOrientation(w, h));
                    }
                  }
                } else if (call.method == 'onTracks') {
                  final vRaw = ((m['videoTracks'] as List?) ?? const [])
                      .whereType<Map>()
                      .map(_PlayerTrackOpt.fromMap)
                      .toList();
                  final aRaw = ((m['audioTracks'] as List?) ?? const [])
                      .whereType<Map>()
                      .map(_PlayerTrackOpt.fromMap)
                      .toList();
                  final tRaw = ((m['subtitleTracks'] as List?) ?? const [])
                      .whereType<Map>()
                      .map(_PlayerTrackOpt.fromMap)
                      .toList();
                  setState(() {
                    _videoTracks = vRaw;
                    _audioTracks = aRaw;
                    _subtitleTracks = tRaw;
                    final aq = (m['activeQuality'] as String?) ?? '';
                    if (aq.isNotEmpty && _onlineVideoChoices.length <= 1) {
                      _activeQuality = aq;
                    }
                    final aa = (m['activeAudio'] as String?) ?? '';
                    if (aa.isNotEmpty && _onlineAudioTracks.length <= 1) _activeAudio = aa;
                  });
                } else if (call.method == 'onError') {
                  unawaited(_handlePlayerError(m));
                }
              });
              _ch = ch;
              _syncNativeSubtitleStyle();
              final pending = _pendingInitialChoice;
              if (pending != null) {
                _pendingInitialChoice = null;
                unawaited(_loadResolvedChoice(pending, _positionMs));
                _armStallWatchdog(force: true);
              }
            })
            ..create();
        },
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final accent = ctrl.accentColor;
    final isLandscape = MediaQuery.orientationOf(context) == Orientation.landscape;

    // Restore per-orientation saved aspect when orientation flips
    if (_lastLandscape != null && _lastLandscape != isLandscape) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        final saved = PlayerPrefsEngine.instance.config.aspectFor(isLandscape, privateMode: _isPrivate);
        if (saved != _aspectMode) {
          unawaited(_setAspect(saved));
        }
      });
    }
    _lastLandscape = isLandscape;

    final darkTheme = ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      colorSchemeSeed: accent,
      scaffoldBackgroundColor: const Color(0xFF04060B),
    );

    final insets = AurexPlayerInsets.of(context, isLandscape: isLandscape);
    final canDownload = !_entry.isLocal && (_curUrl.startsWith('http') || _entry.url.startsWith('http'));

    return Theme(
      data: darkTheme,
      child: PopScope(
        canPop: false,
        onPopInvokedWithResult: (didPop, _) {
          if (didPop) return;
          if (_hudKey.currentState?.handleBackPress() == true) return;
          unawaited(_exitPlayerCleanly());
        },
        child: Scaffold(
          backgroundColor: Colors.black,
          resizeToAvoidBottomInset: false,
          body: AnimatedBuilder(
            animation: _pipMorphCtrl,
            builder: (context, child) {
              final t = AurexMotion.easeExit.transform(_pipMorphCtrl.value);
              if (t <= 0.001) return child!;
              return Transform.scale(
                scale: 1.0 - 0.14 * t,
                alignment: Alignment.center,
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(24.0 * t),
                  child: child,
                ),
              );
            },
            child: lgw.GlassBackdropGroup(
              child: Stack(
                fit: StackFit.expand,
                children: [
                  _buildVideoSurface(),
                  if (_bridgeFrame != null && !_firstFrameReady && !_posterTimedOut)
                    IgnorePointer(
                      child: Image.memory(
                        _bridgeFrame!,
                        fit: BoxFit.contain,
                        cacheWidth: 1080,
                        gaplessPlayback: true,
                      ),
                    )
                  else if (_entry.isLocal && _localThumbPath != null)
                    IgnorePointer(
                      child: AnimatedOpacity(
                        opacity: (_firstFrameReady || _posterTimedOut) ? 0.0 : 1.0,
                        duration: const Duration(milliseconds: 140),
                        curve: Curves.easeOut,
                        child: Image.file(
                          File(_localThumbPath!),
                          fit: BoxFit.contain,
                          cacheWidth: 1080,
                          gaplessPlayback: true,
                          errorBuilder: (_, __, ___) => const SizedBox.shrink(),
                        ),
                      ),
                    )
                  else if (!_entry.isLocal && _entry.posterUrl.isNotEmpty)
                    IgnorePointer(
                      child: AnimatedOpacity(
                        opacity: (_firstFrameReady || _posterTimedOut) ? 0.0 : 1.0,
                        duration: const Duration(milliseconds: 160),
                        curve: Curves.easeOut,
                        child: () {
                          final memBytes = AurexImageCache.instance.peekRam(_entry.posterUrl);
                          if (memBytes != null && memBytes.isNotEmpty) {
                            return Image.memory(
                              memBytes,
                              fit: BoxFit.contain,
                              gaplessPlayback: true,
                            );
                          }
                          return Image.network(
                            _entry.posterUrl,
                            fit: BoxFit.contain,
                            cacheWidth: 1080,
                            gaplessPlayback: true,
                            errorBuilder: (_, __, ___) => const SizedBox.shrink(),
                          );
                        }(),
                      ),
                    ),
                  IgnorePointer(
                    ignoring: ctrl.isPipChromeHidden,
                    child: AnimatedOpacity(
                      duration: const Duration(milliseconds: 200),
                      curve: AurexMotion.easeApple,
                      opacity: ctrl.isPipChromeHidden ? 0.0 : 1.0,
                      child: AurexUnifiedPlayerHud(
                      key: _hudKey,
                      title: _entry.title,
                      playing: _ended ? false : _playing,
                      ended: _ended,
                      buffering: _ended
                          ? false
                          : (_resolvingStream || (_buffering && (_firstFrameReady || _startupSpinnerAllowed))),
                      positionMs: _positionMs,
                      bufferedMs: _bufferedMs,
                      durationMs: _durationMs,
                      progressListenable: _progressNotifier,
                      speed: _speed,
                      aspectMode: _aspectMode,
                      isLocal: _entry.isLocal,
                      secure: _isPrivate,
                      accent: accent,
                      config: _cfg,
                      sponsorSegments: ctrl.sponsorBlockEngine.showSeekbar ? _sbSegments : const [],
                      sponsorNotice: _sbNotice,
                      onSponsorNoticeAction: _handleSbNoticeAction,
                      onSponsorNoticeDismiss: _dismissSbNotice,
                      hasPrev: widget.request.queue.length > 1,
                      hasNext: _upNext != null,
                      onPrev: () => _queueIndex > 0 ? _loadQueueIndex(_queueIndex - 1) : _seekToMs(0),
                      onNext: _upNext != null ? () => _loadQueueIndex(_queueIndex + 1) : null,
                      onTogglePlay: _togglePlay,
                      onSeekToMs: _seekToMs,
                      onSeekByMs: _seekByMs,
                      onSetSpeed: _setSpeed,
                      onSetAspectMode: _setAspect,
                      onToggleOrientation: _toggleOrientation,
                      onClose: _exitPlayerCleanly,
                      onMinimizeToMiniPip: widget.request.secure ? null : _minimizeToMiniPip,
                      onEnterSystemPip: _enterSystemPip,
                      onDownload: canDownload ? _downloadCurrentVideo : null,
                      onZoomChanged: (z) => unawaited(_ch?.invokeMethod<void>('setZoom', {'zoom': z})),
                      activeQualityLabel: _qualityShortLabel(),
                      qualityOptions: _buildQualityOptions(),
                      onSelectQuality: (choice) {
                        if (choice.id.startsWith('online:')) {
                          final idx = int.tryParse(choice.id.substring(7)) ?? 0;
                          if (idx >= 0 && idx < _onlineVideoChoices.length) {
                            unawaited(_selectOnlineQuality(_onlineVideoChoices[idx]));
                          }
                        } else if (choice.id.startsWith('track:')) {
                          final idx = int.tryParse(choice.id.substring(6)) ?? -1;
                          unawaited(_selectVideoTrackByIndex(idx));
                        }
                      },
                      activeAudioLabel: _activeAudio,
                      audioOptions: _buildAudioOptions(),
                      onSelectAudio: (choice) {
                        if (choice.id.startsWith('online_audio:')) {
                          final idx = int.tryParse(choice.id.substring(13)) ?? -1;
                          final list = _onlineAudioTracks;
                          if (idx >= 0 && idx < list.length) {
                            unawaited(_selectOnlineAudioTrack(list[idx]));
                          }
                        } else {
                          final idx = int.tryParse(choice.id) ?? -1;
                          if (idx >= 0) unawaited(_selectAudioTrackByIndex(idx));
                        }
                      },
                      captionsOn: _captionsOn,
                      subtitleOptions: _buildSubtitleOptions(),
                      onSelectSubtitle: (choice) {
                        if (choice == null) {
                          setState(() {
                            _captionsOn = false;
                            _activeExtSubId = '';
                            _extSubCues = const [];
                          });
                          unawaited(_ch?.invokeMethod<void>('selectSubtitleTrack', {'groupIndex': -1, 'trackIndex': -1}));
                        } else if (choice.id.startsWith('native:')) {
                          final idx = int.tryParse(choice.id.substring(7)) ?? -1;
                          if (idx >= 0 && idx < _subtitleTracks.length) {
                            final chosen = _subtitleTracks[idx];
                            setState(() {
                              _captionsOn = true;
                              _activeExtSubId = '';
                              _extSubCues = const [];
                            });
                            unawaited(_ch?.invokeMethod<void>('selectSubtitleTrack', {
                              'groupIndex': chosen.groupIndex,
                              'trackIndex': chosen.trackIndex,
                            }));
                          }
                        } else if (choice.id.startsWith('ext:')) {
                          final idx = int.tryParse(choice.id.substring(4)) ?? -1;
                          if (idx >= 0 && idx < _extSubOptions.length) {
                            unawaited(_selectExternalSubtitle(_extSubOptions[idx]));
                          }
                        }
                      },
                      onPickSubtitleFile: _pickSubtitleFile,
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
                        _syncNativeSubtitleStyle();
                        unawaited(SubtitleEngine.saveStylePrefs(
                          sizeIdx: s,
                          colorIdx: c,
                          bgIdx: b,
                          posIdx: pos,
                          bold: bold,
                        ));
                      },
                      onSubtitleOffsetChanged: (ms) => setState(() => _subOffsetMs = ms),
                      subtitleOverlay: _buildSubtitleCueOverlay(landscape: isLandscape, bottomInset: insets.bottom),
                      errorText: _playerError,
                      recovering: _autoRecovering,
                      onRetry: _retryPlayback,
                      onOpenInBrowser: (!_entry.isLocal && _entry.pageUrl.startsWith('http'))
                          ? _openCurrentInBrowser
                          : null,
                      onControlsVisibleChanged: (v) {
                        setState(() => _controlsVisible = v);
                        if (!v && !_exiting && !widget.ctrl.isPipChromeHidden) {
                          unawaited(NativeBridge.setImmersiveSystemBars(true));
                        }
                      },
                    ),
                    ),
                  ),
                  Positioned.fill(
                    child: IgnorePointer(
                      ignoring: !_rotationCoverVisible,
                      child: AnimatedOpacity(
                        opacity: _rotationCoverVisible ? 1.0 : 0.0,
                        duration: _rotationCoverVisible
                            ? Duration.zero
                            : const Duration(milliseconds: 160),
                        curve: Curves.easeOut,
                        child: const ColoredBox(color: Colors.black),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
