import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';

class NewTabModes {
  static const int startPage = 0;
  static const int searchReady = 1;
  static const int customUrl = 2;

  static String labelOf(int mode) => switch (mode) {
        searchReady => 'Address bar ready',
        customUrl => 'Custom homepage',
        _ => 'Start page',
      };
}

class SiteDesktopPrefs {
  static const String _prefKey = 'siteDesktopMap_v1';
  static const int _maxEntries = 64;

  static final Map<String, bool> _map = <String, bool>{};
  static final ValueNotifier<int> version = ValueNotifier<int>(0);
  static bool _loaded = false;

  static String hostKey(String? urlOrHost) {
    final raw = (urlOrHost ?? '').trim();
    if (raw.isEmpty) return '';
    String h = raw;
    if (raw.contains('://')) {
      try { h = Uri.parse(raw).host; } catch (_) { h = raw; }
    }
    h = h.toLowerCase();
    if (h.startsWith('www.')) h = h.substring(4);
    if (h.startsWith('m.')) h = h.substring(2);
    if (h.startsWith('mobile.')) h = h.substring(7);
    return h;
  }

  static Future<void> load([SharedPreferences? sp]) async {
    if (_loaded) return;
    _loaded = true;
    final prefs = sp ?? await AurexPrefs.get();
    final raw = prefs.getString(_prefKey);
    if (raw != null && raw.isNotEmpty) {
      try {
        final decoded = jsonDecode(raw);
        if (decoded is Map) {
          _map.clear();
          decoded.forEach((k, v) { if (k is String && k.isNotEmpty && v is bool) _map[k] = v; });
        }
      } catch (_) {}
    }
    for (final h in prefs.getStringList('siteDesktopOn') ?? const <String>[]) {
      final k = hostKey(h);
      if (k.isNotEmpty) _map.putIfAbsent(k, () => true);
    }
    for (final h in prefs.getStringList('siteDesktopOff') ?? const <String>[]) {
      final k = hostKey(h);
      if (k.isNotEmpty) _map.putIfAbsent(k, () => false);
    }
    version.value++;
  }

  static bool? get(String? urlOrHost) {
    final k = hostKey(urlOrHost);
    return k.isEmpty ? null : _map[k];
  }

  static bool effectiveDesktop(String? urlOrHost, {required bool globalDesktop}) => get(urlOrHost) ?? globalDesktop;
  static List<MapEntry<String, bool>> allEntries() => _map.entries.toList(growable: false);
  static Map<String, bool> exportMap() => Map<String, bool>.from(_map);

  static Future<void> importMap(Map<dynamic, dynamic> raw) async {
    _map.clear();
    raw.forEach((k, v) {
      if (k is String && v is bool) {
        final clean = hostKey(k);
        if (clean.isNotEmpty && _map.length < _maxEntries) _map[clean] = v;
      }
    });
    version.value++;
    await (await AurexPrefs.get()).setString(_prefKey, jsonEncode(_map));
  }

  static Future<void> set(String? urlOrHost, bool? desktop) async {
    final k = hostKey(urlOrHost);
    if (k.isEmpty) return;
    if (desktop == null) {
      _map.remove(k);
    } else {
      _map.remove(k);
      _map[k] = desktop;
      while (_map.length > _maxEntries) _map.remove(_map.keys.first);
    }
    version.value++;
    await (await AurexPrefs.get()).setString(_prefKey, jsonEncode(_map));
  }

  static Future<void> reloadFromPrefs() async { _loaded = false; await load(); }
  static Future<void> clearAll() async {
    _map.clear();
    version.value++;
    await (await AurexPrefs.get()).remove(_prefKey);
  }
}
