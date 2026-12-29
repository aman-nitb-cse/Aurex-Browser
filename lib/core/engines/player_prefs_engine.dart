import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';

class PlayerConfig {
  final bool rememberSpeed;
  final bool rememberBrightness;
  final bool rememberVolume;
  final bool resumePlayback;
  final int doubleTapSeekSec;
  final double holdSpeed;
  final bool swipeGestures;
  final bool autoLandscape;
  final bool autoPlayNext;
  final double savedSpeed;
  final double savedPrivateSpeed;
  final double savedBrightness;
  final double savedVolume;
  final double savedPrivateBrightness;
  final double savedPrivateVolume;
  final int aspectLand;
  final int aspectPort;
  final int privateAspectLand;
  final int privateAspectPort;

  const PlayerConfig({
    this.rememberSpeed = true,
    this.rememberBrightness = true,
    this.rememberVolume = true,
    this.resumePlayback = true,
    this.doubleTapSeekSec = 10,
    this.holdSpeed = 2.0,
    this.swipeGestures = true,
    this.autoLandscape = true,
    this.autoPlayNext = true,
    this.savedSpeed = 1.0,
    this.savedPrivateSpeed = 1.0,
    this.savedBrightness = -1.0,
    this.savedVolume = -1.0,
    this.savedPrivateBrightness = -1.0,
    this.savedPrivateVolume = -1.0,
    this.aspectLand = 0,
    this.aspectPort = 0,
    this.privateAspectLand = 0,
    this.privateAspectPort = 0,
  });

  double speedFor(bool privateMode) => privateMode ? savedPrivateSpeed : savedSpeed;
  double brightnessFor(bool privateMode) => privateMode ? savedPrivateBrightness : savedBrightness;
  double volumeFor(bool privateMode) => privateMode ? savedPrivateVolume : savedVolume;
  int aspectFor(bool isLandscape, {bool privateMode = false}) => privateMode
      ? (isLandscape ? privateAspectLand : privateAspectPort)
      : (isLandscape ? aspectLand : aspectPort);

  PlayerConfig copyWith({
    bool? rememberSpeed,
    bool? rememberBrightness,
    bool? rememberVolume,
    bool? resumePlayback,
    int? doubleTapSeekSec,
    double? holdSpeed,
    bool? swipeGestures,
    bool? autoLandscape,
    bool? autoPlayNext,
    double? savedSpeed,
    double? savedPrivateSpeed,
    double? savedBrightness,
    double? savedVolume,
    double? savedPrivateBrightness,
    double? savedPrivateVolume,
    int? aspectLand,
    int? aspectPort,
    int? privateAspectLand,
    int? privateAspectPort,
  }) =>
      PlayerConfig(
        rememberSpeed: rememberSpeed ?? this.rememberSpeed,
        rememberBrightness: rememberBrightness ?? this.rememberBrightness,
        rememberVolume: rememberVolume ?? this.rememberVolume,
        resumePlayback: resumePlayback ?? this.resumePlayback,
        doubleTapSeekSec: doubleTapSeekSec ?? this.doubleTapSeekSec,
        holdSpeed: holdSpeed ?? this.holdSpeed,
        swipeGestures: swipeGestures ?? this.swipeGestures,
        autoLandscape: autoLandscape ?? this.autoLandscape,
        autoPlayNext: autoPlayNext ?? this.autoPlayNext,
        savedSpeed: savedSpeed ?? this.savedSpeed,
        savedPrivateSpeed: savedPrivateSpeed ?? this.savedPrivateSpeed,
        savedBrightness: savedBrightness ?? this.savedBrightness,
        savedVolume: savedVolume ?? this.savedVolume,
        savedPrivateBrightness: savedPrivateBrightness ?? this.savedPrivateBrightness,
        savedPrivateVolume: savedPrivateVolume ?? this.savedPrivateVolume,
        aspectLand: aspectLand ?? this.aspectLand,
        aspectPort: aspectPort ?? this.aspectPort,
        privateAspectLand: privateAspectLand ?? this.privateAspectLand,
        privateAspectPort: privateAspectPort ?? this.privateAspectPort,
      );
}

class PlayerPrefsEngine extends ChangeNotifier {
  PlayerPrefsEngine._();
  static final PlayerPrefsEngine instance = PlayerPrefsEngine._();

  static const List<int> seekOptions = [5, 10, 15, 30];
  static const List<double> holdSpeedOptions = [1.5, 2.0, 2.5, 3.0];

  static const _kRemSpeed = 'playerRemSpeed';
  static const _kRemBrightness = 'playerRemBrightness';
  static const _kRemVolume = 'playerRemVolume';
  static const _kResume = 'playerResumePos';
  static const _kSeekSec = 'playerSeekSec';
  static const _kHoldSpeed = 'playerHoldSpeed';
  static const _kSwipeGestures = 'playerSwipeGestures';
  static const _kAutoLandscape = 'autoLandscape';
  static const _kAutoNext = 'playerAutoNext';
  static const _kSavedSpeed = 'playerSavedSpeed';
  static const _kSavedPrivSpeed = 'playerSavedPrivateSpeed';
  static const _kSavedBrightness = 'playerSavedBrightness';
  static const _kSavedVolume = 'playerSavedVolume';
  static const _kSavedPrivBrightness = 'playerSavedPrivateBrightness';
  static const _kSavedPrivVolume = 'playerSavedPrivateVolume';
  static const _kAspectLand = 'playerAspectLand';
  static const _kAspectPort = 'playerAspectPort';
  static const _kPrivAspectLand = 'playerPrivateAspectLand';
  static const _kPrivAspectPort = 'playerPrivateAspectPort';

  PlayerConfig _cfg = const PlayerConfig();
  bool _loaded = false;
  SharedPreferences? _sp;

  Future<SharedPreferences> _prefs() async => _sp ??= await AurexPrefs.get();

  PlayerConfig get config => _cfg;

  Future<PlayerConfig> load([SharedPreferences? sp]) async {
    if (_loaded) return _cfg;
    return reload(sp);
  }

  Future<PlayerConfig> reload([SharedPreferences? sp]) async {
    final prefs = _sp = sp ?? _sp ?? await AurexPrefs.get();
    final rawSeek = prefs.getInt(_kSeekSec) ?? 10;
    final seek = seekOptions.contains(rawSeek) ? rawSeek : 10;
    _cfg = PlayerConfig(
      rememberSpeed: prefs.getBool(_kRemSpeed) ?? true,
      rememberBrightness: prefs.getBool(_kRemBrightness) ?? true,
      rememberVolume: prefs.getBool(_kRemVolume) ?? true,
      resumePlayback: prefs.getBool(_kResume) ?? true,
      doubleTapSeekSec: seek,
      holdSpeed: (prefs.getDouble(_kHoldSpeed) ?? 2.0).clamp(1.25, 4.0),
      swipeGestures: prefs.getBool(_kSwipeGestures) ?? true,
      autoLandscape: prefs.getBool(_kAutoLandscape) ?? true,
      autoPlayNext: prefs.getBool(_kAutoNext) ?? true,
      savedSpeed: (prefs.getDouble(_kSavedSpeed) ?? 1.0).clamp(0.25, 4.0),
      savedPrivateSpeed: (prefs.getDouble(_kSavedPrivSpeed) ?? 1.0).clamp(0.25, 4.0),
      savedBrightness: prefs.getDouble(_kSavedBrightness) ?? -1.0,
      savedVolume: prefs.getDouble(_kSavedVolume) ?? -1.0,
      savedPrivateBrightness: prefs.getDouble(_kSavedPrivBrightness) ?? -1.0,
      savedPrivateVolume: prefs.getDouble(_kSavedPrivVolume) ?? -1.0,
      aspectLand: (prefs.getInt(_kAspectLand) ?? 0).clamp(0, 2),
      aspectPort: (prefs.getInt(_kAspectPort) ?? 0).clamp(0, 2),
      privateAspectLand: (prefs.getInt(_kPrivAspectLand) ?? 0).clamp(0, 2),
      privateAspectPort: (prefs.getInt(_kPrivAspectPort) ?? 0).clamp(0, 2),
    );
    _loaded = true;
    notifyListeners();
    return _cfg;
  }

  Future<void> setRememberSpeed(bool on, {double? currentSpeed, bool privateMode = false}) async {
    final sp = await _prefs();
    await sp.setBool(_kRemSpeed, on);
    if (on && currentSpeed != null) {
      final v = currentSpeed.clamp(0.25, 4.0);
      await sp.setDouble(privateMode ? _kSavedPrivSpeed : _kSavedSpeed, v);
      _cfg = privateMode
          ? _cfg.copyWith(rememberSpeed: on, savedPrivateSpeed: v)
          : _cfg.copyWith(rememberSpeed: on, savedSpeed: v);
    } else if (!on) {
      await sp.remove(_kSavedSpeed);
      await sp.remove(_kSavedPrivSpeed);
      _cfg = _cfg.copyWith(rememberSpeed: false, savedSpeed: 1.0, savedPrivateSpeed: 1.0);
    } else {
      _cfg = _cfg.copyWith(rememberSpeed: on);
    }
    notifyListeners();
  }

  Future<void> setRememberBrightness(bool on, {double? currentBrightness, bool privateMode = false}) async {
    final sp = await _prefs();
    await sp.setBool(_kRemBrightness, on);
    if (on && currentBrightness != null && currentBrightness >= 0.0) {
      final v = currentBrightness.clamp(0.02, 1.0);
      await sp.setDouble(privateMode ? _kSavedPrivBrightness : _kSavedBrightness, v);
      _cfg = privateMode
          ? _cfg.copyWith(rememberBrightness: on, savedPrivateBrightness: v)
          : _cfg.copyWith(rememberBrightness: on, savedBrightness: v);
    } else if (!on) {
      await sp.remove(_kSavedBrightness);
      await sp.remove(_kSavedPrivBrightness);
      _cfg = _cfg.copyWith(rememberBrightness: false, savedBrightness: -1.0, savedPrivateBrightness: -1.0);
    } else {
      _cfg = _cfg.copyWith(rememberBrightness: on);
    }
    notifyListeners();
  }

  Future<void> setRememberVolume(bool on, {double? currentVolume, bool privateMode = false}) async {
    final sp = await _prefs();
    await sp.setBool(_kRemVolume, on);
    if (on && currentVolume != null && currentVolume >= 0.0) {
      final v = currentVolume.clamp(0.0, 1.0);
      await sp.setDouble(privateMode ? _kSavedPrivVolume : _kSavedVolume, v);
      _cfg = privateMode
          ? _cfg.copyWith(rememberVolume: on, savedPrivateVolume: v)
          : _cfg.copyWith(rememberVolume: on, savedVolume: v);
    } else if (!on) {
      await sp.remove(_kSavedVolume);
      await sp.remove(_kSavedPrivVolume);
      _cfg = _cfg.copyWith(rememberVolume: false, savedVolume: -1.0, savedPrivateVolume: -1.0);
    } else {
      _cfg = _cfg.copyWith(rememberVolume: on);
    }
    notifyListeners();
  }

  Future<void> setResumePlayback(bool on) async {
    final sp = await _prefs();
    await sp.setBool(_kResume, on);
    _cfg = _cfg.copyWith(resumePlayback: on);
    notifyListeners();
  }

  Future<void> setDoubleTapSeekSec(int sec) async {
    final safe = seekOptions.contains(sec) ? sec : 10;
    final sp = await _prefs();
    await sp.setInt(_kSeekSec, safe);
    _cfg = _cfg.copyWith(doubleTapSeekSec: safe);
    notifyListeners();
  }

  Future<void> setHoldSpeed(double speed) async {
    final safe = speed.clamp(1.25, 4.0);
    final sp = await _prefs();
    await sp.setDouble(_kHoldSpeed, safe);
    _cfg = _cfg.copyWith(holdSpeed: safe);
    notifyListeners();
  }

  Future<void> setSwipeGestures(bool on) async {
    final sp = await _prefs();
    await sp.setBool(_kSwipeGestures, on);
    _cfg = _cfg.copyWith(swipeGestures: on);
    notifyListeners();
  }

  Future<void> setAutoLandscape(bool on) async {
    final sp = await _prefs();
    await sp.setBool(_kAutoLandscape, on);
    _cfg = _cfg.copyWith(autoLandscape: on);
    notifyListeners();
  }

  Future<void> setAutoPlayNext(bool on) async {
    final sp = await _prefs();
    await sp.setBool(_kAutoNext, on);
    _cfg = _cfg.copyWith(autoPlayNext: on);
    notifyListeners();
  }

  Future<void> saveSpeedIfEnabled(double speed, {bool privateMode = false}) async {
    if (!_cfg.rememberSpeed) return;
    final safe = speed.clamp(0.25, 4.0);
    _cfg = privateMode
        ? _cfg.copyWith(savedPrivateSpeed: safe)
        : _cfg.copyWith(savedSpeed: safe);
    final sp = await _prefs();
    await sp.setDouble(privateMode ? _kSavedPrivSpeed : _kSavedSpeed, safe);
  }

  Future<void> saveBrightnessIfEnabled(double brightness, {bool privateMode = false}) async {
    if (!_cfg.rememberBrightness || brightness < 0.0) return;
    final safe = brightness.clamp(0.02, 1.0);
    _cfg = privateMode
        ? _cfg.copyWith(savedPrivateBrightness: safe)
        : _cfg.copyWith(savedBrightness: safe);
    final sp = await _prefs();
    await sp.setDouble(privateMode ? _kSavedPrivBrightness : _kSavedBrightness, safe);
  }

  Future<void> saveVolumeIfEnabled(double volume, {bool privateMode = false}) async {
    if (!_cfg.rememberVolume || volume < 0.0) return;
    final safe = volume.clamp(0.0, 1.0);
    _cfg = privateMode
        ? _cfg.copyWith(savedPrivateVolume: safe)
        : _cfg.copyWith(savedVolume: safe);
    final sp = await _prefs();
    await sp.setDouble(privateMode ? _kSavedPrivVolume : _kSavedVolume, safe);
  }

  Future<void> saveAspect(int mode, {required bool isLandscape, bool privateMode = false}) async {
    final safe = mode.clamp(0, 2);
    if (privateMode) {
      _cfg = isLandscape
          ? _cfg.copyWith(privateAspectLand: safe)
          : _cfg.copyWith(privateAspectPort: safe);
      final sp = await _prefs();
      await sp.setInt(isLandscape ? _kPrivAspectLand : _kPrivAspectPort, safe);
    } else {
      _cfg = isLandscape ? _cfg.copyWith(aspectLand: safe) : _cfg.copyWith(aspectPort: safe);
      final sp = await _prefs();
      await sp.setInt(isLandscape ? _kAspectLand : _kAspectPort, safe);
    }
    notifyListeners();
  }

  Future<void> reset() async {
    final sp = await _prefs();
    for (final k in [
      _kRemSpeed, _kRemBrightness, _kRemVolume, _kResume, _kSeekSec,
      _kHoldSpeed, _kSwipeGestures, _kAutoLandscape, _kAutoNext,
      _kSavedSpeed, _kSavedPrivSpeed, _kSavedBrightness, _kSavedVolume,
      _kSavedPrivBrightness, _kSavedPrivVolume,
      _kAspectLand, _kAspectPort, _kPrivAspectLand, _kPrivAspectPort,
    ]) {
      await sp.remove(k);
    }
    _cfg = const PlayerConfig();
    notifyListeners();
  }

  static String holdSpeedLabel(double v) {
    if ((v - v.roundToDouble()).abs() < 0.02) return '${v.round()}×';
    final s = v.toStringAsFixed(2);
    return '${s.endsWith('0') ? s.substring(0, s.length - 1) : s}×';
  }
}
