import '../native_bridge.dart';

/// Pure-Dart Device Authentication Coordinator matching Kotlin `DeviceAuth.kt`.
/// Serializes overlapping biometric/PIN prompts and delegates solely to Android OS BiometricPrompt.
class DeviceAuthEngine {
  static bool _promptActive = false;
  static bool get promptActive => _promptActive;

  static Future<bool> verify({
    required String title,
    required String subtitle,
  }) async {
    if (_promptActive) return false;
    _promptActive = true;
    try {
      return await NativeBridge.verifyDeviceAuth(title: title, subtitle: subtitle);
    } finally {
      _promptActive = false;
    }
  }
}
