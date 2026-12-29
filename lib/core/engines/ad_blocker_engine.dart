import 'host_policy.dart';
import 'privacy_engine.dart';

/// Block categories reported to Privacy Dashboard / per-tab counters.
enum BlockCategory { ad, tracker, badware, popup }

/// Lightweight Dart facade for URL tracking-parameter stripping.
///
/// Full network-level ad/tracker/badware/popup blocking runs natively in Kotlin
/// (`AurexAdBlocker` / `AdBlocker.kt` / `FilterEngine.kt` / `PopupGuard.kt`),
/// avoiding duplicate filter-list parsing and RAM usage in Dart.
class AdBlockerEngine {
  AdBlockerEngine._();

  /// Returns a cleaner URL without cross-site tracking query params, or null when unchanged.
  /// Delegates to [PrivacyUrlSanitizer] while respecting [HostPolicy].
  static String? stripTrackingParams(String url) {
    if (HostPolicy.isHandsOffHost(url)) return null;
    return PrivacyUrlSanitizer.stripTrackingParams(url);
  }
}
