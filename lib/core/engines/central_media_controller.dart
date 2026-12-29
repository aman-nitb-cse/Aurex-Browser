import 'package:flutter/foundation.dart';
import '../native_bridge.dart';

enum CentralMediaSource { none, web, webApp, audio, exoVideo, tts }

@immutable
class CentralMediaSnapshot {
  final CentralMediaSource source;
  final String sourceId;
  final int tabViewId;
  final String title;
  final String artist;
  final String artworkUrl;
  final bool isPlaying;
  final int positionMs;
  final int durationMs;
  final double rate;
  final bool canNext;
  final bool canPrev;
  final bool isVideo;
  final bool isPrivate;
  final int rev;

  const CentralMediaSnapshot({
    this.source = CentralMediaSource.none,
    this.sourceId = '',
    this.tabViewId = -1,
    this.title = '',
    this.artist = '',
    this.artworkUrl = '',
    this.isPlaying = false,
    this.positionMs = -1,
    this.durationMs = -1,
    this.rate = 1.0,
    this.canNext = true,
    this.canPrev = true,
    this.isVideo = false,
    this.isPrivate = false,
    this.rev = 0,
  });

  static const CentralMediaSnapshot empty = CentralMediaSnapshot();

  bool get isActive => source != CentralMediaSource.none;
  bool get isWeb => source == CentralMediaSource.web;
  bool get isAudio => source == CentralMediaSource.audio;
  bool get isExoVideo => source == CentralMediaSource.exoVideo;
  bool get isTts => source == CentralMediaSource.tts;

  double get positionSec => positionMs >= 0 ? positionMs / 1000.0 : 0.0;
  double get durationSec => durationMs > 0 ? durationMs / 1000.0 : 0.0;

  static CentralMediaSource _parseSource(String? raw) {
    switch ((raw ?? '').toUpperCase()) {
      case 'WEB':
        return CentralMediaSource.web;
      case 'WEB_APP':
        return CentralMediaSource.webApp;
      case 'AUDIO':
        return CentralMediaSource.audio;
      case 'EXO_VIDEO':
        return CentralMediaSource.exoVideo;
      case 'TTS':
        return CentralMediaSource.tts;
      default:
        return CentralMediaSource.none;
    }
  }

  factory CentralMediaSnapshot.fromNativeMap(Map<dynamic, dynamic> map) {
    return CentralMediaSnapshot(
      source: _parseSource(map['sourceType']?.toString()),
      sourceId: map['sourceId']?.toString() ?? '',
      tabViewId: (map['tabViewId'] as num?)?.toInt() ?? -1,
      title: map['title']?.toString() ?? '',
      artist: map['artist']?.toString() ?? '',
      artworkUrl: map['artworkUrl']?.toString() ?? '',
      isPlaying: map['isPlaying'] == true,
      positionMs: (map['positionMs'] as num?)?.toInt() ?? -1,
      durationMs: (map['durationMs'] as num?)?.toInt() ?? -1,
      rate: ((map['rate'] as num?)?.toDouble() ?? 1.0).clamp(0.25, 3.0),
      canNext: map['canNext'] != false,
      canPrev: map['canPrev'] != false,
      isVideo: map['isVideo'] == true,
      isPrivate: map['isPrivate'] == true,
      rev: (map['rev'] as num?)?.toInt() ?? 0,
    );
  }
}

/// Single Flutter-side reactive store mirroring Native [AurexCentralMediaHub].
///
/// Never maintains competing optimistic timers — all transport commands route
/// straight to [AurexCentralMediaHub], which immediately publishes the updated
/// monotonic [CentralMediaSnapshot] back over `onCentralMediaState`.
class CentralMediaController {
  final ValueNotifier<CentralMediaSnapshot> snapshot =
      ValueNotifier<CentralMediaSnapshot>(CentralMediaSnapshot.empty);

  CentralMediaSnapshot get current => snapshot.value;

  bool _samePayload(CentralMediaSnapshot a, CentralMediaSnapshot b) {
    return a.source == b.source &&
        a.sourceId == b.sourceId &&
        a.tabViewId == b.tabViewId &&
        a.title == b.title &&
        a.artist == b.artist &&
        a.artworkUrl == b.artworkUrl &&
        a.isPlaying == b.isPlaying &&
        a.durationMs == b.durationMs &&
        (a.positionMs - b.positionMs).abs() < 1500 &&
        a.canNext == b.canNext &&
        a.canPrev == b.canPrev &&
        a.isVideo == b.isVideo &&
        a.isPrivate == b.isPrivate;
  }

  void applyNativeSnapshot(Map<dynamic, dynamic> raw) {
    final next = CentralMediaSnapshot.fromNativeMap(raw);
    final cur = snapshot.value;
    // Monotonic revision guard: never apply an out-of-order stale frame
    if (next.rev > 0 && cur.rev > 0 && next.rev < cur.rev) return;
    if (_samePayload(cur, next)) return;
    snapshot.value = next;
  }

  Future<void> refreshFromNative() async {
    final map = await NativeBridge.centralMediaGetState();
    if (map != null) applyNativeSnapshot(map);
  }

  Future<void> play() => NativeBridge.centralMediaAction('play');
  Future<void> pause() => NativeBridge.centralMediaAction('pause');
  Future<void> toggle() => NativeBridge.centralMediaAction('toggle');
  Future<void> next() => NativeBridge.centralMediaAction('next');
  Future<void> prev() => NativeBridge.centralMediaAction('prev');
  Future<void> stop() => NativeBridge.centralMediaAction('stop');
  Future<void> seekToMs(int posMs) => NativeBridge.centralMediaSeek(posMs);

  void dispose() {
    snapshot.dispose();
  }
}
