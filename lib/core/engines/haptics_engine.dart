import 'dart:async';
import 'package:flutter/services.dart';
import '../native_bridge.dart';

/// Every mechanical haptic impulse in Aurex Browser matching Kotlin `Haptics.kt` (`Hx`).
enum Hx {
  scroll('scroll', false),
  boundary('boundary', true),
  press('press', false),
  tick('tick', false),
  tap('tap', false),
  pageSnap('page_snap', false),
  toggleOn('toggle_on', true),
  toggleOff('toggle_off', true),
  windowOpen('window_open', false),
  windowClose('window_close', false),
  back('back', false),
  hold('hold', true),
  dragStart('drag_start', false),
  dragEnd('drag_end', false),
  threshold('threshold', true),
  success('success', true),
  warn('warn', true),
  destructive('destructive', true),
  error('error', true);

  final String wireName;
  final bool highPriority;
  const Hx(this.wireName, this.highPriority);
}

/// Pure-Dart Haptics Coordinator with exact anti-collision & echo-suppression gate
/// matching Kotlin `Haptics.kt`, forwarding directly to the OS LRA motor.
class HapticsEngine {
  static bool enabled = true;
  /// 0 = Off, 1 = Light, 2 = Medium, 3 = Strong (default crisp tactile).
  static int intensity = 3;

  static int _lastAtMs = 0;
  static int _lastTapAtMs = 0;
  static int _lastBackAtMs = 0;
  static int _lastTickAtMs = 0;
  static int _lastHighAtMs = 0;

  static void configure({bool? isEnabled, int? level}) {
    if (isEnabled != null) enabled = isEnabled;
    if (level != null) intensity = level.clamp(0, 3);
    unawaited(NativeBridge.setHapticConfig(enabled: enabled, intensity: intensity));
  }

  static bool _gate(Hx kind) {
    final now = DateTime.now().millisecondsSinceEpoch;
    // Unified 90ms back/close dedupe: header back button + didPop() + PopScope never double-fire.
    if (kind == Hx.back || kind == Hx.windowClose) {
      if ((now - _lastBackAtMs) < 90) return false;
      if (kind == Hx.windowClose && (now - _lastTapAtMs) < 65) return false;
      _lastBackAtMs = now;
      _lastAtMs = now;
      return true;
    }
    // Suppress redundant WINDOW_OPEN echoes right after a button TAP
    if (kind == Hx.windowOpen && (now - _lastTapAtMs) < 65) {
      return false;
    }
    if (kind.highPriority) {
      if ((now - _lastHighAtMs) < 16) return false;
      _lastHighAtMs = now;
      _lastAtMs = now;
      return true;
    }
    if (kind == Hx.tick || kind == Hx.press || kind == Hx.scroll) {
      if ((now - _lastTickAtMs) < 12 || (now - _lastAtMs) < 12) return false;
      _lastTickAtMs = now;
      _lastAtMs = now;
      return true;
    }
    if ((now - _lastAtMs) < 20) return false;
    _lastAtMs = now;
    if (kind == Hx.tap) _lastTapAtMs = now;
    return true;
  }

  static void fire(Hx kind) {
    if (!enabled || intensity <= 0) return;
    if (!_gate(kind)) return;
    unawaited(
      NativeBridge.fireHaptic(kind.wireName).catchError((_) {
        _fallbackFlutterHaptic(kind);
      }),
    );
  }

  static void _fallbackFlutterHaptic(Hx kind) {
    switch (kind) {
      case Hx.scroll:
      case Hx.press:
      case Hx.tick:
      case Hx.toggleOff:
      case Hx.windowClose:
      case Hx.back:
        unawaited(HapticFeedback.selectionClick());
        break;
      case Hx.hold:
      case Hx.threshold:
      case Hx.destructive:
      case Hx.error:
      case Hx.warn:
        unawaited(HapticFeedback.heavyImpact());
        break;
      default:
        unawaited(HapticFeedback.lightImpact());
    }
  }
}
