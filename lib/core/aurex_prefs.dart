import 'package:shared_preferences/shared_preferences.dart';

/// Process-wide cached [SharedPreferences] singleton so startup and engines
/// avoid repeating async platform-channel lookups across 70+ call sites.
class AurexPrefs {
  static SharedPreferences? _instance;
  static Future<SharedPreferences>? _inflight;

  /// Synchronous access once [init] has completed.
  static SharedPreferences? get sync => _instance;

  /// Pre-warms and caches the singleton once at app boot.
  static Future<SharedPreferences> init() => get();

  /// Returns the cached instance immediately if ready, or awaits a single
  /// deduplicated [SharedPreferences.getInstance] call.
  static Future<SharedPreferences> get() {
    final existing = _instance;
    if (existing != null) return Future<SharedPreferences>.value(existing);
    final pending = _inflight;
    if (pending != null) return pending;
    final fut = SharedPreferences.getInstance().then((sp) {
      _instance = sp;
      _inflight = null;
      return sp;
    });
    _inflight = fut;
    return fut;
  }
}
