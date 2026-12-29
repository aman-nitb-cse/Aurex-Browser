import 'dart:async';
import 'package:flutter/foundation.dart';
import '../native_bridge.dart';
import 'media_coordinator.dart';
import 'media_tools_engine.dart';

enum PipMode { none, localVideo, onlineVideo, systemPip }

class PipSnapshot {
  final PipMode mode;
  final int tabId;
  final String url;
  final String pageUrl;
  final String title;
  final String hostLabel;
  final bool playing;
  final bool audioOnly;
  final bool buffering;
  final bool hasNext;
  final bool isLocal;
  final bool isPrivate;
  final double aspectRatio;
  final int positionMs;
  final int durationMs;
  final int stashedSide;

  const PipSnapshot({
    this.mode = PipMode.none,
    this.tabId = -1,
    this.url = '',
    this.pageUrl = '',
    this.title = '',
    this.hostLabel = '',
    this.playing = false,
    this.audioOnly = false,
    this.buffering = false,
    this.hasNext = false,
    this.isLocal = false,
    this.isPrivate = false,
    this.aspectRatio = 16.0 / 9.0,
    this.positionMs = 0,
    this.durationMs = 0,
    this.stashedSide = 0,
  });

  static const idle = PipSnapshot();
  bool get active => mode != PipMode.none;

  PipSnapshot copyWith({
    PipMode? mode,
    int? tabId,
    String? url,
    String? pageUrl,
    String? title,
    String? hostLabel,
    bool? playing,
    bool? audioOnly,
    bool? buffering,
    bool? hasNext,
    bool? isLocal,
    bool? isPrivate,
    double? aspectRatio,
    int? positionMs,
    int? durationMs,
    int? stashedSide,
  }) =>
      PipSnapshot(
        mode: mode ?? this.mode,
        tabId: tabId ?? this.tabId,
        url: url ?? this.url,
        pageUrl: pageUrl ?? this.pageUrl,
        title: title ?? this.title,
        hostLabel: hostLabel ?? this.hostLabel,
        playing: playing ?? this.playing,
        audioOnly: audioOnly ?? this.audioOnly,
        buffering: buffering ?? this.buffering,
        hasNext: hasNext ?? this.hasNext,
        isLocal: isLocal ?? this.isLocal,
        isPrivate: isPrivate ?? this.isPrivate,
        aspectRatio: aspectRatio ?? this.aspectRatio,
        positionMs: positionMs ?? this.positionMs,
        durationMs: durationMs ?? this.durationMs,
        stashedSide: stashedSide ?? this.stashedSide,
      );
}

/// Unified root state machine for both External (Android System PiP) and
/// Internal (In-App floating PiP), enforcing all Aurex-browser-old rules:
///  - `effectiveAutoPip = backgroundPlay && autoPip`
///  - Stable playback guard (>= 1200ms for Internal auto Mini-PiP, >= 600ms for External)
///  - 4500ms trust window (`pipTrustUntilMs`) after PiP return/promotion
///  - 180ms tap debounce (`acceptTap`)
///  - Clamped aspect ratio (0.42..2.38, default 16:9)
class PipController extends ChangeNotifier {
  PipController._();
  static final PipController instance = PipController._();

  static const int tapGuardMs = 180;
  static const int internalStablePlayMs = 1500;
  static const int externalStablePlayMs = 800;
  static const int trustWindowMs = 4500;
  static const double minAspect = 0.42;
  static const double maxAspect = 2.38;

  PipSnapshot _snap = PipSnapshot.idle;
  int _lastTapMs = 0;
  String _lastTapAction = '';
  bool _expandingToFull = false;
  int _pipTrustUntilMs = 0;
  final Map<int, int> _videoStableSinceMs = <int, int>{};

  PipSnapshot get snapshot => _snap;
  bool get active => _snap.active;
  bool get expandingToFull => _expandingToFull;
  bool get inTrustWindow => DateTime.now().millisecondsSinceEpoch < _pipTrustUntilMs;

  static double safeAspectRatio(int width, int height) {
    if (width <= 16 || height <= 16) return 16.0 / 9.0;
    return (width / height).clamp(minAspect, maxAspect);
  }

  static bool hasNextHintForUrl(String url) {
    final u = url.toLowerCase();
    return u.contains('youtube.com/') ||
        u.contains('youtu.be/') ||
        u.contains('music.youtube.com/') ||
        u.contains('vimeo.com/') ||
        u.contains('dailymotion.com/');
  }

  void markTrustWindow([int durationMs = trustWindowMs]) {
    _pipTrustUntilMs = DateTime.now().millisecondsSinceEpoch + durationMs;
  }

  void recordTabVideoPlayback(int tabId, {required bool playingVideo}) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (playingVideo) {
      _videoStableSinceMs.putIfAbsent(tabId, () => now);
    } else {
      _videoStableSinceMs.remove(tabId);
    }
  }

  void prefillStablePlayback(int tabId) {
    _videoStableSinceMs[tabId] =
        DateTime.now().millisecondsSinceEpoch - internalStablePlayMs;
  }

  void clearTabPlayback(int tabId) {
    _videoStableSinceMs.remove(tabId);
  }

  /// Exact Aurex-browser-old `canAutoMiniPip` rule:
  ///  - Requires `effectiveAutoPip` (`backgroundPlay && autoPip`)
  ///  - Blocks incognito/private tabs, home tabs, split-screen, and existing System PiP
  ///  - Requires active playing video for >= 1200ms (or active 4.5s trust window)
  bool canAutoMiniPip({
    required bool effectiveAutoPip,
    required bool inSystemPip,
    required bool inInlineWebPlayer,
    required bool splitActive,
    required int tabId,
    required bool isHome,
    required bool isPrivate,
    required bool hasVideo,
    required bool playing,
    double durationSec = 0,
  }) {
    if (!effectiveAutoPip || inSystemPip || inInlineWebPlayer || splitActive) {
      return false;
    }
    if (isHome || isPrivate || !hasVideo || !playing) return false;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now < _pipTrustUntilMs) return true;
    final since = _videoStableSinceMs[tabId];
    if (since != null && (now - since) >= internalStablePlayMs) return true;
    // Allow faster handoff only on real long-form videos (>= 15s) once playing stably
    if (durationSec >= 15.0 && since != null && (now - since) >= externalStablePlayMs) {
      return true;
    }
    return false;
  }

  bool acceptTap(String action) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (action == _lastTapAction && (now - _lastTapMs) < tapGuardMs) return false;
    _lastTapAction = action;
    _lastTapMs = now;
    return true;
  }

  bool matchesUrl(String targetUrl) {
    if (!_snap.active || targetUrl.isEmpty) return false;
    final ytA = MediaToolsEngine.ytThumbIdOf(_snap.pageUrl.isNotEmpty ? _snap.pageUrl : _snap.url);
    final ytB = MediaToolsEngine.ytThumbIdOf(targetUrl);
    if (ytA != null && ytB != null) return ytA == ytB;
    final a = _snap.url.split('#').first.replaceFirst(RegExp(r'/+$'), '');
    final b = targetUrl.split('#').first.replaceFirst(RegExp(r'/+$'), '');
    return a == b;
  }

  void attachLocal({
    required String url,
    required String title,
    String pageUrl = '',
    String hostLabel = '',
    bool playing = true,
    bool hasNext = false,
    bool isLocal = true,
    bool isPrivate = false,
    int startPosMs = 0,
    int durationMs = 0,
    double aspectRatio = 16.0 / 9.0,
  }) {
    _expandingToFull = false;
    markTrustWindow();
    _snap = PipSnapshot(
      mode: PipMode.localVideo,
      url: url,
      pageUrl: pageUrl,
      title: title,
      hostLabel: hostLabel,
      playing: playing,
      hasNext: hasNext,
      isLocal: isLocal,
      isPrivate: isPrivate,
      positionMs: startPosMs,
      durationMs: durationMs,
      aspectRatio: aspectRatio.clamp(minAspect, maxAspect),
    );
    notifyListeners();
  }

  void attachOnline({
    required int tabId,
    required String url,
    required String title,
    required String hostLabel,
    bool playing = true,
    bool? hasNext,
    double aspectRatio = 16.0 / 9.0,
  }) {
    _expandingToFull = false;
    markTrustWindow();
    prefillStablePlayback(tabId);
    _snap = PipSnapshot(
      mode: PipMode.onlineVideo,
      tabId: tabId,
      url: url,
      pageUrl: url,
      title: title,
      hostLabel: hostLabel,
      playing: playing,
      hasNext: hasNext ?? hasNextHintForUrl(url),
      aspectRatio: aspectRatio.clamp(minAspect, maxAspect),
    );
    notifyListeners();
  }

  void updatePlayback({
    bool? playing,
    bool? buffering,
    bool? audioOnly,
    bool? hasNext,
    int? positionMs,
    int? durationMs,
    int? stashedSide,
  }) {
    if (!_snap.active) return;
    _snap = _snap.copyWith(
      playing: playing,
      buffering: buffering,
      audioOnly: audioOnly,
      hasNext: hasNext,
      positionMs: positionMs,
      durationMs: durationMs,
      stashedSide: stashedSide,
    );
    notifyListeners();
  }

  void markExpandingToFull(bool expanding) {
    _expandingToFull = expanding;
    notifyListeners();
  }

  Future<bool> enterSystemPip({required bool bgPlay, required bool autoPip}) async {
    if (_snap.isPrivate) return false;
    if (_snap.active) {
      final ytId = MediaToolsEngine.ytThumbIdOf(_snap.pageUrl.isNotEmpty ? _snap.pageUrl : _snap.url);
      final thumbUrl = (ytId != null && ytId.isNotEmpty)
          ? MediaToolsEngine.ytThumbCandidates(ytId).last
          : '';
      unawaited(NativeBridge.syncMediaPipState(
        playingVideo: _snap.playing && !_snap.audioOnly,
        autoPip: bgPlay && autoPip,
        bgNotif: bgPlay && _snap.playing,
        title: _snap.title,
        subtitle: _snap.hostLabel,
        playing: _snap.playing,
        thumbUrl: thumbUrl,
        hasNext: _snap.hasNext,
        isPrivate: _snap.isPrivate,
      ));
    }
    final ok = await NativeBridge.enterBrowserPip();
    if (ok && _snap.active) {
      _snap = _snap.copyWith(mode: PipMode.systemPip);
      notifyListeners();
    }
    return ok;
  }

  void close() {
    if (!_snap.active && !_expandingToFull) return;
    _snap = PipSnapshot.idle;
    _expandingToFull = false;
    MediaCoordinator.instance.releaseIfOwner(MediaOwner.localVideoPip);
    notifyListeners();
  }
}
