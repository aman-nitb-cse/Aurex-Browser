import 'dart:async';
import 'dart:io';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Lightweight async file store for large JSON/text blobs (session, history,
/// bookmarks, filter list caches) so [SharedPreferences] stays tiny (<15 KB)
/// and never stalls the UI isolate with multi-megabyte XML rewrites.
class AurexBlobStore {
  AurexBlobStore._();

  static Directory? _dir;
  static Future<Directory>? _dirInit;
  static final Map<String, Future<void>> _writeChains = {};

  static String _safeName(String key) =>
      key.replaceAll(RegExp(r'[^a-zA-Z0-9._-]'), '_');

  static Future<Directory> _ensureDir() {
    final existing = _dir;
    if (existing != null) return Future<Directory>.value(existing);
    final pending = _dirInit;
    if (pending != null) return pending;
    final fut = () async {
      final base = await getApplicationSupportDirectory();
      final d = Directory('${base.path}/aurex_store');
      if (!await d.exists()) {
        await d.create(recursive: true);
      }
      _dir = d;
      _dirInit = null;
      return d;
    }();
    _dirInit = fut;
    return fut;
  }

  /// Reads [key] from disk. If not yet on disk and [legacyPrefs] contains [key],
  /// returns the legacy value and migrates it to disk (removing the bloated key
  /// from [SharedPreferences]).
  static Future<String?> readString(
    String key, {
    SharedPreferences? legacyPrefs,
  }) async {
    try {
      final dir = await _ensureDir();
      final file = File('${dir.path}/${_safeName(key)}.dat');
      if (await file.exists()) {
        return await file.readAsString();
      }
    } catch (_) {}

    if (legacyPrefs != null) {
      final legacy = legacyPrefs.getString(key);
      if (legacy != null && legacy.isNotEmpty) {
        unawaited(
          writeString(key, legacy).then((_) async {
            try {
              await legacyPrefs.remove(key);
            } catch (_) {}
          }),
        );
        return legacy;
      }
    }
    return null;
  }

  /// Atomically writes [value] to disk for [key], serialized per key so
  /// rapid debounced saves never race or corrupt the file.
  static Future<void> writeString(String key, String value) {
    final prev = _writeChains[key] ?? Future<void>.value();
    final next = prev.catchError((_) {}).then((_) async {
      try {
        final dir = await _ensureDir();
        final safe = _safeName(key);
        final target = File('${dir.path}/$safe.dat');
        final tmp = File('${dir.path}/$safe.tmp');
        await tmp.writeAsString(value, flush: false);
        await tmp.rename(target.path);
      } catch (_) {}
    });
    _writeChains[key] = next;
    next.whenComplete(() {
      if (identical(_writeChains[key], next)) {
        _writeChains.remove(key);
      }
    });
    return next;
  }

  /// Deletes [key] from disk and optionally removes any legacy [SharedPreferences] entry.
  static Future<void> remove(
    String key, {
    SharedPreferences? legacyPrefs,
  }) async {
    final prev = _writeChains[key];
    if (prev != null) {
      try {
        await prev;
      } catch (_) {}
    }
    try {
      final dir = await _ensureDir();
      final file = File('${dir.path}/${_safeName(key)}.dat');
      if (await file.exists()) {
        await file.delete();
      }
    } catch (_) {}
    if (legacyPrefs != null) {
      try {
        await legacyPrefs.remove(key);
      } catch (_) {}
    }
  }
}
