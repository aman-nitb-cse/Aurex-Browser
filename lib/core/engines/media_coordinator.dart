import 'package:flutter/foundation.dart';

/// Unified active media owner across Aurex Browser & Media Hub.
enum MediaOwner {
  none,
  browser,
  playerVideo,
  localVideoPip,
  audioEngine,
}

/// Pure-Dart port of Kotlin `MediaCoordinator.kt`:
/// Guarantees strictly ONE active playback source, ONE PiP window, and ONE active
/// media notification at any instant across Browser tabs, Floating Inline Mini-PiP,
/// Fullscreen Media3 Video Player, and Background Audio Player.
class MediaCoordinator extends ChangeNotifier {
  MediaCoordinator._();
  static final MediaCoordinator instance = MediaCoordinator._();

  MediaOwner _activeOwner = MediaOwner.none;
  int _activeBrowserTabId = -1;
  int _activeToken = 0;
  bool _inClaim = false;
  bool _cardSuppressed = false;

  void Function({required bool dismissCard})? onPauseAllBrowserMedia;
  void Function()? onCloseInlinePip;
  void Function()? onDismissFullscreenPlayer;
  void Function()? onStopAudioEngine;
  void Function()? onDismissMediaNotification;

  MediaOwner get activeOwner => _activeOwner;
  int get activeBrowserTabId => _activeBrowserTabId;
  int get activeToken => _activeToken;
  bool get cardSuppressed => _cardSuppressed;
  bool get hasActiveOwner => _activeOwner != MediaOwner.none;

  bool isOwner(MediaOwner owner, {int browserTabId = -1}) {
    if (_activeOwner != owner) return false;
    if (owner == MediaOwner.browser) {
      return browserTabId < 0 || _activeBrowserTabId == browserTabId;
    }
    return true;
  }

  String ownerLabel() => switch (_activeOwner) {
        MediaOwner.browser => 'Web playback',
        MediaOwner.playerVideo => _cardSuppressed ? 'Private Vault' : 'Media3 Player',
        MediaOwner.localVideoPip => 'Floating Mini-PiP',
        MediaOwner.audioEngine => 'Audio Player',
        MediaOwner.none => 'Idle',
      };

  int claim(
    MediaOwner owner, {
    int browserTabId = -1,
    bool keepInlinePip = false,
    bool isSameVideoHandoff = false,
    bool suppressCard = false,
  }) {
    if (_inClaim) return _activeToken;
    _inClaim = true;
    try {
      final prevOwner = _activeOwner;
      _activeOwner = owner;
      _activeBrowserTabId = owner == MediaOwner.browser ? browserTabId : -1;
      _cardSuppressed = suppressCard;
      final token = ++_activeToken;

      final dismissOldCard = !isSameVideoHandoff &&
          (owner == MediaOwner.audioEngine || suppressCard || prevOwner != owner);

      if (owner != MediaOwner.browser) {
        onPauseAllBrowserMedia?.call(dismissCard: dismissOldCard);
      }
      if (owner != MediaOwner.playerVideo && owner != MediaOwner.localVideoPip) {
        onDismissFullscreenPlayer?.call();
      }
      if (owner != MediaOwner.localVideoPip && !keepInlinePip) {
        onCloseInlinePip?.call();
      }
      if (owner != MediaOwner.audioEngine) {
        onStopAudioEngine?.call();
      }
      if (suppressCard ||
          (!isSameVideoHandoff &&
              prevOwner == MediaOwner.browser &&
              owner == MediaOwner.playerVideo)) {
        onDismissMediaNotification?.call();
      }
      notifyListeners();
      return token;
    } finally {
      _inClaim = false;
    }
  }

  void releaseIfOwner(MediaOwner owner, {int browserTabId = -1}) {
    if (_activeOwner != owner) return;
    if (owner == MediaOwner.browser &&
        browserTabId >= 0 &&
        _activeBrowserTabId != browserTabId) {
      return;
    }
    _activeOwner = MediaOwner.none;
    _activeBrowserTabId = -1;
    _cardSuppressed = false;
    notifyListeners();
  }

  void stopAll() {
    if (_inClaim) return;
    _inClaim = true;
    try {
      _activeOwner = MediaOwner.none;
      _activeBrowserTabId = -1;
      _cardSuppressed = false;
      _activeToken++;
      onPauseAllBrowserMedia?.call(dismissCard: true);
      onDismissFullscreenPlayer?.call();
      onCloseInlinePip?.call();
      onStopAudioEngine?.call();
      onDismissMediaNotification?.call();
      notifyListeners();
    } finally {
      _inClaim = false;
    }
  }
}
