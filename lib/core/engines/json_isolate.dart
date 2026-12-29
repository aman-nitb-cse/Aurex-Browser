import 'dart:convert';
import 'dart:isolate';

/// Threshold (16 KB) above which JSON decoding is offloaded to a background
/// isolate so 120 Hz UI frames never stutter on large API or backup payloads.
const int _kJsonIsolateThresholdBytes = 16 * 1024;

/// Decodes a JSON string, automatically offloading payloads >= 16 KB to
/// `Isolate.run` while decoding tiny payloads synchronously with zero
/// message-passing overhead.
Future<dynamic> decodeJsonAsync(String raw) {
  if (raw.length < _kJsonIsolateThresholdBytes) {
    return Future<dynamic>.sync(() => jsonDecode(raw));
  }
  return Isolate.run<dynamic>(() => jsonDecode(raw));
}
