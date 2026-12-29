import 'package:flutter/foundation.dart';
import '../native_bridge.dart';

/// Represents an installed Chrome WebExtension (MV2/MV3) or Userscript (.user.js).
class BrowserExtension {
  final String id;
  final String name;
  final String version;
  final String description;
  final int manifestVersion;
  final String kind; // 'mv3' | 'mv2' | 'userscript'
  final bool enabled;
  final bool pinned;
  final bool allowInIncognito;
  final String iconPath;
  final String popupPath;
  final bool hasPopup;
  final bool hasContentScripts;
  final bool hasBackground;
  final String optionsPage;
  final List<String> matches;
  final List<String> permissions;
  final List<String> pausedHosts;
  final int installedAtMs;
  final String badgeText;
  final String badgeColor;

  bool get hasOptionsPage => optionsPage.isNotEmpty;

  static String _normExtPath(String p) =>
      p.trim().replaceFirst(RegExp(r'^\.?/+'), '').toLowerCase();

  bool get hasDistinctOptionsPage =>
      optionsPage.isNotEmpty && _normExtPath(optionsPage) != _normExtPath(popupPath);

  const BrowserExtension({
    required this.id,
    required this.name,
    required this.version,
    required this.description,
    required this.manifestVersion,
    required this.kind,
    required this.enabled,
    required this.pinned,
    this.allowInIncognito = false,
    required this.iconPath,
    required this.popupPath,
    required this.hasPopup,
    required this.hasContentScripts,
    this.hasBackground = false,
    this.optionsPage = '',
    required this.matches,
    required this.permissions,
    required this.pausedHosts,
    required this.installedAtMs,
    this.badgeText = '',
    this.badgeColor = '',
  });

  factory BrowserExtension.fromMap(Map<String, dynamic> m, {String badgeText = '', String badgeColor = ''}) {
    List<String> strList(Object? raw) {
      if (raw is List) return raw.map((e) => e.toString()).where((s) => s.isNotEmpty).toList();
      return const [];
    }

    return BrowserExtension(
      id: (m['id'] ?? '').toString(),
      name: (m['name'] ?? 'Extension').toString(),
      version: (m['version'] ?? '1.0').toString(),
      description: (m['description'] ?? '').toString(),
      manifestVersion: (m['manifestVersion'] as num?)?.toInt() ?? 3,
      kind: (m['kind'] ?? 'mv3').toString(),
      enabled: (m['enabled'] as bool?) ?? true,
      pinned: (m['pinned'] as bool?) ?? true,
      allowInIncognito: (m['allowInIncognito'] as bool?) ?? false,
      iconPath: (m['iconPath'] ?? '').toString(),
      popupPath: (m['popupPath'] ?? '').toString(),
      hasPopup: (m['hasPopup'] as bool?) ?? false,
      hasContentScripts: (m['hasContentScripts'] as bool?) ?? false,
      hasBackground: (m['hasBackground'] as bool?) ?? false,
      optionsPage: (m['optionsPage'] ?? '').toString(),
      matches: strList(m['matches']),
      permissions: strList(m['permissions']),
      pausedHosts: strList(m['pausedHosts']),
      installedAtMs: (m['installedAtMs'] as num?)?.toInt() ?? 0,
      badgeText: badgeText,
      badgeColor: badgeColor,
    );
  }

  BrowserExtension copyWith({
    bool? enabled,
    bool? pinned,
    bool? allowInIncognito,
    List<String>? pausedHosts,
    String? badgeText,
    String? badgeColor,
  }) =>
      BrowserExtension(
        id: id,
        name: name,
        version: version,
        description: description,
        manifestVersion: manifestVersion,
        kind: kind,
        enabled: enabled ?? this.enabled,
        pinned: pinned ?? this.pinned,
        allowInIncognito: allowInIncognito ?? this.allowInIncognito,
        iconPath: iconPath,
        popupPath: popupPath,
        hasPopup: hasPopup,
        hasContentScripts: hasContentScripts,
        hasBackground: hasBackground,
        optionsPage: optionsPage,
        matches: matches,
        permissions: permissions,
        pausedHosts: pausedHosts ?? this.pausedHosts,
        installedAtMs: installedAtMs,
        badgeText: badgeText ?? this.badgeText,
        badgeColor: badgeColor ?? this.badgeColor,
      );

  String get kindLabel => switch (kind) {
        'userscript' => 'Userscript',
        'mv2' => 'MV2',
        _ => 'MV3',
      };

  bool isPausedOnHost(String host) {
    final clean = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (clean.isEmpty) return false;
    return pausedHosts.contains(clean);
  }

  /// True if this extension's content scripts match [url].
  bool matchesUrl(String url) {
    if (url.isEmpty || (!url.startsWith('http://') && !url.startsWith('https://'))) {
      return false;
    }
    if (matches.isEmpty) return false;
    for (final p in matches) {
      if (ExtensionMatchUtils.patternMatchesUrl(p, url)) return true;
    }
    return false;
  }

  bool get runsOnAllSites => matches.any(
        (m) =>
            m == '<all_urls>' ||
            m == '*' ||
            m.startsWith('*://*/*') ||
            m.startsWith('http*://*/*') ||
            m.startsWith('https://*/*') ||
            m.startsWith('http://*/*'),
      );
}

class ExtensionMatchUtils {
  ExtensionMatchUtils._();

  static final RegExp _chromeIdRe = RegExp(r'^[a-p]{32}$');
  static final RegExp _storeUrlIdRe = RegExp(r'(?:detail/(?:[^/]+/)?|id=)([a-p]{32})', caseSensitive: false);

  static String? extractChromeExtensionId(String raw) {
    final s = raw.trim();
    if (_chromeIdRe.hasMatch(s)) return s;
    final m = _storeUrlIdRe.firstMatch(s);
    return m?.group(1)?.toLowerCase();
  }

  static bool isChromeWebStoreDetailUrl(String url) {
    final low = url.trim().toLowerCase();
    if (!low.contains('chromewebstore.google.com') && !low.contains('chrome.google.com/webstore')) {
      return false;
    }
    return extractChromeExtensionId(url) != null;
  }

  static final Map<String, RegExp> _patternCache = {};

  static bool patternMatchesUrl(String pattern, String url) {
    final p = pattern.trim();
    if (p.isEmpty) return false;
    if (p == '<all_urls>' || p == '*') {
      return url.startsWith('http://') || url.startsWith('https://');
    }
    var re = _patternCache[p];
    if (re == null) {
      final buf = StringBuffer('^');
      var i = 0;
      while (i < p.length) {
        final ch = p[i];
        if (ch == '*') {
          if (i + 1 < p.length && p[i + 1] == '.' && p.substring(0, i).endsWith('://')) {
            buf.write(r'(?:[^/]+\.)?');
            i += 2;
            continue;
          }
          buf.write('.*');
        } else {
          if (r'\.^$|?+()[]{}'.contains(ch)) buf.write(r'\');
          buf.write(ch);
        }
        i++;
      }
      buf.write(r'$');
      try {
        re = RegExp(buf.toString(), caseSensitive: false);
        if (_patternCache.length > 256) _patternCache.clear();
        _patternCache[p] = re;
      } catch (_) {
        return false;
      }
    }
    return re.hasMatch(url);
  }
}

/// Manages installed browser extensions, pinned toolbar items, and live badges.
class ExtensionController extends ChangeNotifier {
  final List<BrowserExtension> _items = [];
  final Map<String, String> _badges = {};
  final Map<String, String> _badgeColors = {};
  bool _loaded = false;
  bool _installing = false;

  List<BrowserExtension> get items => List.unmodifiable(_items);
  List<BrowserExtension> get enabledItems => _items.where((e) => e.enabled).toList(growable: false);
  List<BrowserExtension> get pinnedItems => _items.where((e) => e.enabled && e.pinned).toList(growable: false);
  int get pinnedCount => _items.where((e) => e.pinned).length;

  /// Comfortable single-row pinned extension limit above the toolbar for [screenWidth],
  /// leaving safe clearance for the right-side Media FAB on video pages.
  static int maxPinnedForWidth(double screenWidth) {
    final avail = (screenWidth - 146.0).clamp(120.0, 420.0);
    return ((avail - 14.0 + 8.0) ~/ 38.0).clamp(3, 8);
  }
  bool get isLoaded => _loaded;
  bool get isInstalling => _installing;

  List<BrowserExtension> matchingForUrl(String url) =>
      _items.where((e) => e.enabled && e.matchesUrl(url)).toList(growable: false);

  Future<void> load() async {
    final raw = await NativeBridge.extList();
    _items
      ..clear()
      ..addAll(raw.map((m) {
        final id = (m['id'] ?? '').toString();
        return BrowserExtension.fromMap(
          m,
          badgeText: _badges[id] ?? '',
          badgeColor: _badgeColors[id] ?? '',
        );
      }));
    _loaded = true;
    notifyListeners();
  }

  void setBadge(String extId, {String? text, String? color}) {
    if (text != null) _badges[extId] = text.trim();
    if (color != null) _badgeColors[extId] = color.trim();
    final idx = _items.indexWhere((e) => e.id == extId);
    if (idx >= 0) {
      _items[idx] = _items[idx].copyWith(
        badgeText: text != null ? text.trim() : null,
        badgeColor: color != null ? color.trim() : null,
      );
      notifyListeners();
    }
  }

  void setBadgeText(String extId, String text) => setBadge(extId, text: text);

  Future<bool> toggle(String id, bool enabled) async {
    final idx = _items.indexWhere((e) => e.id == id);
    final prev = idx >= 0 ? _items[idx].enabled : null;
    if (idx >= 0 && prev != enabled) {
      _items[idx] = _items[idx].copyWith(enabled: enabled);
      notifyListeners();
    }
    final ok = await NativeBridge.extToggle(id, enabled);
    if (!ok && idx >= 0 && prev != null) {
      final curIdx = _items.indexWhere((e) => e.id == id);
      if (curIdx >= 0) {
        _items[curIdx] = _items[curIdx].copyWith(enabled: prev);
        notifyListeners();
      }
    }
    return ok;
  }

  Future<bool> setPinned(String id, bool pinned, {int? maxPinned}) async {
    if (pinned && maxPinned != null) {
      final otherPinned = _items.where((e) => e.pinned && e.id != id).length;
      if (otherPinned >= maxPinned) return false;
    }
    final ok = await NativeBridge.extSetPinned(id, pinned);
    if (ok) {
      final idx = _items.indexWhere((e) => e.id == id);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(pinned: pinned);
        notifyListeners();
      }
    }
    return ok;
  }

  Future<bool> setSitePaused(String id, String host, bool paused) async {
    final clean = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (clean.isEmpty) return false;
    final ok = await NativeBridge.extSetSitePaused(id, clean, paused);
    if (ok) {
      final idx = _items.indexWhere((e) => e.id == id);
      if (idx >= 0) {
        final next = Set<String>.from(_items[idx].pausedHosts);
        if (paused) {
          next.add(clean);
        } else {
          next.remove(clean);
        }
        _items[idx] = _items[idx].copyWith(pausedHosts: next.toList());
        notifyListeners();
      }
    }
    return ok;
  }

  Future<bool> remove(String id) async {
    final ok = await NativeBridge.extRemove(id);
    if (ok) {
      _items.removeWhere((e) => e.id == id);
      _badges.remove(id);
      _badgeColors.remove(id);
      notifyListeners();
    }
    return ok;
  }

  bool isInstalled(String id) => _items.any((e) => e.id == id);

  BrowserExtension? findById(String id) {
    for (final e in _items) {
      if (e.id == id) return e;
    }
    return null;
  }

  Future<bool> setAllowInIncognito(String id, bool allow) async {
    final ok = await NativeBridge.extSetAllowInIncognito(id, allow);
    if (ok) {
      final idx = _items.indexWhere((e) => e.id == id);
      if (idx >= 0) {
        _items[idx] = _items[idx].copyWith(allowInIncognito: allow);
        notifyListeners();
      }
    }
    return ok;
  }

  Future<Map<String, dynamic>> installFromStore(String input) async {
    _installing = true;
    notifyListeners();
    try {
      final res = await NativeBridge.extInstallFromStore(input.trim());
      if (res['ok'] == true) {
        await load();
      }
      return res;
    } finally {
      _installing = false;
      notifyListeners();
    }
  }

  Future<Map<String, dynamic>> installFromCrxUrl(String url, {String suggestedName = ''}) async {
    _installing = true;
    notifyListeners();
    try {
      final res = await NativeBridge.extInstallFromCrxUrl(url.trim(), suggestedName: suggestedName);
      if (res['ok'] == true) {
        await load();
      }
      return res;
    } finally {
      _installing = false;
      notifyListeners();
    }
  }

  Future<Map<String, dynamic>> updateAllStoreExtensions() async {
    _installing = true;
    notifyListeners();
    try {
      final res = await NativeBridge.extUpdateAll();
      await load();
      return res;
    } finally {
      _installing = false;
      notifyListeners();
    }
  }

  Future<Map<String, dynamic>> pickAndInstallFile() async {
    _installing = true;
    notifyListeners();
    try {
      final res = await NativeBridge.extPickAndInstallFile();
      if (res['ok'] == true) {
        await load();
      }
      return res;
    } finally {
      _installing = false;
      notifyListeners();
    }
  }

  Future<bool> reloadBackground(String id) => NativeBridge.extReloadBackground(id);

  Future<bool> clearStorage(String id) => NativeBridge.extClearStorage(id);

  Future<Map<String, dynamic>> updateOne(String id) async {
    _installing = true;
    notifyListeners();
    try {
      final res = await NativeBridge.extUpdateOne(id);
      if (res['ok'] == true) {
        await load();
      }
      return res;
    } finally {
      _installing = false;
      notifyListeners();
    }
  }

  Future<bool> reorder(List<String> orderedIds) async {
    final ok = await NativeBridge.extReorder(orderedIds);
    if (ok) {
      await load();
    }
    return ok;
  }

  Future<List<Map<String, dynamic>>> getLogs(String id) => NativeBridge.extGetLogs(id);

  Future<bool> clearLogs(String id) => NativeBridge.extClearLogs(id);

  Future<List<Map<String, dynamic>>> listContextMenus({String context = 'all'}) =>
      NativeBridge.extListContextMenus(context: context);

  Future<bool> triggerContextMenu({
    required String extId,
    required String menuId,
    String linkUrl = '',
    String srcUrl = '',
    String pageUrl = '',
    String selectionText = '',
  }) =>
      NativeBridge.extTriggerContextMenu(
        extId: extId,
        menuId: menuId,
        linkUrl: linkUrl,
        srcUrl: srcUrl,
        pageUrl: pageUrl,
        selectionText: selectionText,
      );
}
