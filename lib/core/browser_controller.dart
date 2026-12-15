import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:uuid/uuid.dart';
import 'adblock_engine.dart';
import 'aurex_crypto.dart';
import 'browser_models.dart';
import 'chunked_downloader.dart';
import 'drive_sync.dart';
import 'favicon_cache.dart';
import 'native_bridge.dart';

abstract class TabWebCommands {
  Future<void> loadUrl(String url);
  Future<void> goBack();
  Future<void> goForward();
  Future<void> reload();
  Future<void> stopLoading();
  Future<void> setDesktopMode(bool desktop);
  Future<void> setForceDarkMode(bool enabled);
  Future<void> setElementZapper(bool enabled);
  Future<Uint8List?> captureScreenshot({bool fullPage = false});
  Future<FindResult> findInPage(String query);
  Future<FindResult> stepFind(int delta);
  Future<void> clearFind();
}

/// Core Aurex Browser State Controller — unified across Android & macOS.
class BrowserController extends ChangeNotifier {
  static const _kThemeMode = 'ab_theme_mode';
  static const _kBgGlow = 'ab_bg_glow';
  static const _kAdBlock = 'ab_adblock_on';
  static const _kForceDark = 'ab_force_dark_web';
  static const _kSearchEngine = 'ab_search_engine';
  static const _kTotalBlocked = 'ab_total_blocked';
  static const _kTabs = 'ab_tabs_v1';
  static const _kActiveTabId = 'ab_active_tab_id';
  static const _kBookmarks = 'ab_bookmarks_v1';
  static const _kHistory = 'ab_history_v1';
  static const _kWatchHistory = 'ab_watch_history_v1';
  static const _kDownloads = 'ab_downloads_v1';
  static const _kWallpaperPreset = 'ab_wallpaper_preset';
  static const _kWallpaperCustomB64 = 'ab_wallpaper_custom_b64';
  static const _kBuiltInPlayer = 'ab_builtin_player_on';
  static const _kCompactPill = 'ab_compact_pill';
  static const _kAutoHideToolbar = 'ab_autohide_toolbar';
  static const _kToolbarItems = 'ab_toolbar_items_v1';
  static const _kBackupFreq = 'ab_backup_freq';
  static const _kSyncEmail = 'ab_sync_email';
  static const _kSyncName = 'ab_sync_name';
  static const _kLastSyncMs = 'ab_last_sync_ms';
  static const _kNormalBrightness = 'ab_norm_bright';
  static const _kNormalVolume = 'ab_norm_vol';
  static const _kPrivateBrightness = 'ab_priv_bright';
  static const _kPrivateVolume = 'ab_priv_vol';

  final Uuid _uuid = const Uuid();
  final ChunkedDownloader downloader = ChunkedDownloader();
  final BrowserDriveSync drive = BrowserDriveSync();
  final Map<String, TabWebCommands> _webHandles = {};
  SharedPreferences? _sp;
  Timer? _syncDebounce;

  bool isInitialized = false;
  bool aurexVaultInstalled = false;

  int themeMode = AurexThemeModes.dark;
  double bgGlow = 1.0;
  bool adBlockEnabled = true;
  bool forceDarkWeb = false;
  bool builtInPlayerEnabled = true;
  bool compactNavPill = false;
  bool autoHideDesktopToolbar = true;
  List<ToolbarItemConfig> toolbarItems = ToolbarItemConfig.defaults();
  SearchEngine searchEngine = SearchEngine.google;
  StartWallpaperPreset wallpaperPreset = StartWallpaperPreset.daybreak;
  Uint8List? customWallpaperBytes;
  int totalAdsBlocked = 0;

  // Separate Normal vs Private video player brightness & volume
  double normalVideoBrightness = 0.65;
  double normalVideoVolume = 0.65;
  double privateVideoBrightness = 0.40;
  double privateVideoVolume = 0.35;

  // Google Drive AXB4 Backup & Restore
  BackupFrequency backupFrequency = BackupFrequency.live;
  String syncEmail = '';
  String syncDisplayName = '';
  int lastSyncedAtMs = 0;
  bool isSyncing = false;

  List<BrowserTab> tabs = [];
  String activeTabId = '';
  List<BookmarkItem> bookmarks = [];
  List<HistoryEntry> history = [];
  List<WatchHistoryItem> watchHistory = [];
  List<DownloadTask> downloads = [];

  Future<SharedPreferences> _prefs() async => _sp ??= await SharedPreferences.getInstance();

  bool get isDriveConnected => drive.isConnected;

  BrowserTab get activeTab {
    for (final t in tabs) {
      if (t.id == activeTabId) return t;
    }
    if (tabs.isNotEmpty) {
      activeTabId = tabs.first.id;
      return tabs.first;
    }
    final fallback = BrowserTab(id: _uuid.v4(), createdAtMs: DateTime.now().millisecondsSinceEpoch);
    tabs = [fallback];
    activeTabId = fallback.id;
    return fallback;
  }

  List<BrowserTab> get normalTabs => tabs.where((t) => !t.isPrivate).toList(growable: false);
  List<BrowserTab> get privateTabs => tabs.where((t) => t.isPrivate).toList(growable: false);

  List<BookmarkItem> get startPageShortcuts =>
      bookmarks.where((b) => b.showOnStartPage).toList(growable: false);

  List<String> get bookmarkFolders {
    final set = <String>{'All'};
    for (final b in bookmarks) {
      if (b.folder.trim().isNotEmpty) set.add(b.folder.trim());
    }
    return set.toList(growable: false);
  }

  bool isBookmarked(String url) {
    final norm = url.trim().toLowerCase();
    if (norm.isEmpty) return false;
    return bookmarks.any((b) => b.url.trim().toLowerCase() == norm);
  }

  void attachWebHandle(String tabId, TabWebCommands handle) {
    _webHandles[tabId] = handle;
  }

  void detachWebHandle(String tabId) {
    _webHandles.remove(tabId);
  }

  Future<void> init() async {
    final sp = await _prefs();
    themeMode = sp.getInt(_kThemeMode) ?? AurexThemeModes.dark;
    bgGlow = (sp.getDouble(_kBgGlow) ?? 1.0).clamp(0.0, 1.0);
    adBlockEnabled = sp.getBool(_kAdBlock) ?? true;
    forceDarkWeb = sp.getBool(_kForceDark) ?? false;
    builtInPlayerEnabled = sp.getBool(_kBuiltInPlayer) ?? true;
    compactNavPill = sp.getBool(_kCompactPill) ?? false;
    autoHideDesktopToolbar = sp.getBool(_kAutoHideToolbar) ?? true;
    final tbRaw = sp.getString(_kToolbarItems);
    if (tbRaw != null && tbRaw.isNotEmpty) {
      try {
        final parsed = (jsonDecode(tbRaw) as List)
            .whereType<Map>()
            .map((m) => ToolbarItemConfig.fromJson(Map<String, dynamic>.from(m)))
            .whereType<ToolbarItemConfig>()
            .toList();
        if (parsed.isNotEmpty) {
          toolbarItems = ToolbarItemConfig.normalize(parsed);
        }
      } catch (_) {}
    }
    searchEngine = SearchEngine.fromName(sp.getString(_kSearchEngine));
    wallpaperPreset = StartWallpaperPreset.fromName(sp.getString(_kWallpaperPreset));
    totalAdsBlocked = sp.getInt(_kTotalBlocked) ?? 0;

    normalVideoBrightness = (sp.getDouble(_kNormalBrightness) ?? 0.65).clamp(0.05, 1.0);
    normalVideoVolume = (sp.getDouble(_kNormalVolume) ?? 0.65).clamp(0.0, 1.0);
    privateVideoBrightness = (sp.getDouble(_kPrivateBrightness) ?? 0.40).clamp(0.05, 1.0);
    privateVideoVolume = (sp.getDouble(_kPrivateVolume) ?? 0.35).clamp(0.0, 1.0);

    backupFrequency = BackupFrequency.fromName(sp.getString(_kBackupFreq));
    syncEmail = sp.getString(_kSyncEmail) ?? '';
    syncDisplayName = sp.getString(_kSyncName) ?? '';
    lastSyncedAtMs = sp.getInt(_kLastSyncMs) ?? 0;

    final wpB64 = sp.getString(_kWallpaperCustomB64);
    if (wpB64 != null && wpB64.isNotEmpty) {
      try {
        customWallpaperBytes = base64Decode(wpB64);
      } catch (_) {}
    }

    // Load bookmarks (seed clean defaults on first run)
    final bmRaw = sp.getString(_kBookmarks);
    if (bmRaw != null && bmRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(bmRaw) as List).whereType<Map>();
        bookmarks = list.map((m) => BookmarkItem.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    } else {
      final now = DateTime.now().millisecondsSinceEpoch;
      bookmarks = [
        BookmarkItem(id: _uuid.v4(), title: 'Google', url: 'https://www.google.com', folder: 'Quick Access', showOnStartPage: true, createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'YouTube', url: 'https://www.youtube.com', folder: 'Quick Access', showOnStartPage: true, createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'GitHub', url: 'https://github.com', folder: 'Dev', showOnStartPage: true, createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'Wikipedia', url: 'https://www.wikipedia.org', folder: 'Quick Access', showOnStartPage: true, createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'Reddit', url: 'https://www.reddit.com', folder: 'Quick Access', showOnStartPage: true, createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'ChatGPT', url: 'https://chatgpt.com', folder: 'AI', showOnStartPage: true, createdAtMs: now),
      ];
    }

    final histRaw = sp.getString(_kHistory);
    if (histRaw != null && histRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(histRaw) as List).whereType<Map>();
        history = list.map((m) => HistoryEntry.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    final whRaw = sp.getString(_kWatchHistory);
    if (whRaw != null && whRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(whRaw) as List).whereType<Map>();
        watchHistory = list.map((m) => WatchHistoryItem.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    final dlRaw = sp.getString(_kDownloads);
    if (dlRaw != null && dlRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(dlRaw) as List).whereType<Map>();
        downloads = list.map((m) => DownloadTask.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Restore saved normal tabs
    final tabsRaw = sp.getString(_kTabs);
    if (tabsRaw != null && tabsRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(tabsRaw) as List).whereType<Map>();
        tabs = list
            .map((m) => BrowserTab.fromPersistJson(Map<String, dynamic>.from(m)))
            .where((t) => t.id.isNotEmpty)
            .toList();
      } catch (_) {}
    }
    if (tabs.isEmpty) {
      tabs = [BrowserTab(id: _uuid.v4(), createdAtMs: DateTime.now().millisecondsSinceEpoch)];
    }
    final savedActive = sp.getString(_kActiveTabId) ?? '';
    activeTabId = tabs.any((t) => t.id == savedActive) ? savedActive : tabs.first.id;

    // Handle Android VIEW / Home-Screen Web-App shortcut launches
    NativeBridge.setIncomingUrlHandler((url, webAppMode) {
      openNewTab(url: url, webAppMode: webAppMode);
    });
    final initial = await NativeBridge.consumeInitialLaunch();
    if (initial.url != null && initial.url!.isNotEmpty) {
      openNewTab(url: initial.url!, webAppMode: initial.webAppMode);
    }

    isInitialized = true;
    notifyListeners();

    unawaited(FaviconCache.instance.preloadDisk());
    unawaited(NativeBridge.isAurexVaultInstalled().then((ok) {
      if (aurexVaultInstalled != ok) {
        aurexVaultInstalled = ok;
        notifyListeners();
      }
    }));

    unawaited(_initDriveBackground());
  }

  Future<void> _initDriveBackground() async {
    if (syncEmail.isNotEmpty) {
      await drive.restoreCachedSession(syncEmail);
    }
    if (drive.isConnected) {
      final active = drive.activeEmail;
      if (active != null && active.isNotEmpty) {
        syncEmail = active;
      }
      notifyListeners();
      if (backupFrequency != BackupFrequency.manual) {
        final now = DateTime.now().millisecondsSinceEpoch;
        final due = backupFrequency == BackupFrequency.live ||
            (backupFrequency == BackupFrequency.daily && now - lastSyncedAtMs > 86400000) ||
            (backupFrequency == BackupFrequency.weekly && now - lastSyncedAtMs > 604800000);
        if (due) {
          unawaited(restoreFromDrive(force: false));
        }
      }
    }
  }

  String resolveOmnibarInput(String raw) {
    final s = raw.trim();
    if (s.isEmpty) return '';
    if (RegExp(r'^[a-zA-Z][a-zA-Z0-9+.-]*://').hasMatch(s)) return s;
    final hasSpace = s.contains(' ');
    final looksLikeHost = !hasSpace &&
        (s.startsWith('localhost') ||
            RegExp(r'^\d{1,3}(\.\d{1,3}){3}(:\d+)?(/.*)?$').hasMatch(s) ||
            (s.contains('.') && !s.startsWith('.') && !s.endsWith('.')));
    if (looksLikeHost) {
      return s.startsWith('localhost') ? 'http://$s' : 'https://$s';
    }
    return '${searchEngine.queryPrefix}${Uri.encodeQueryComponent(s)}';
  }

  // ── Tabs & Navigation ───────────────────────────────────────────────────────
  BrowserTab openNewTab({
    String url = '',
    bool isPrivate = false,
    bool webAppMode = false,
    bool switchTo = true,
  }) {
    final resolved = url.trim().isEmpty ? '' : resolveOmnibarInput(url);
    final tab = BrowserTab(
      id: _uuid.v4(),
      url: resolved,
      title: resolved.isEmpty ? (isPrivate ? 'Private Tab' : 'Start Page') : resolved,
      isPrivate: isPrivate,
      webAppMode: webAppMode,
      createdAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    tabs = [...tabs, tab];
    if (switchTo) activeTabId = tab.id;
    notifyListeners();
    if (!isPrivate) unawaited(_persistTabs());
    return tab;
  }

  void selectTab(String tabId) {
    if (activeTabId == tabId) return;
    if (!tabs.any((t) => t.id == tabId)) return;
    activeTabId = tabId;
    notifyListeners();
    unawaited(_persistTabs());
  }

  bool switchAdjacentTab(int delta) {
    final list = activeTab.isPrivate ? privateTabs : normalTabs;
    if (list.length <= 1) return false;
    final curIdx = list.indexWhere((t) => t.id == activeTabId);
    if (curIdx < 0) return false;
    final nextIdx = (curIdx + delta).clamp(0, list.length - 1);
    if (nextIdx == curIdx) return false;
    selectTab(list[nextIdx].id);
    return true;
  }

  void selectTabByNumber(int oneBased) {
    final list = activeTab.isPrivate ? privateTabs : normalTabs;
    if (list.isEmpty) return;
    final idx = oneBased >= 9 ? list.length - 1 : (oneBased - 1).clamp(0, list.length - 1);
    selectTab(list[idx].id);
  }

  void togglePrivateModeView() {
    if (activeTab.isPrivate) {
      if (normalTabs.isNotEmpty) {
        selectTab(normalTabs.last.id);
      } else {
        openNewTab(isPrivate: false);
      }
    } else {
      if (privateTabs.isNotEmpty) {
        selectTab(privateTabs.last.id);
      } else {
        openNewTab(isPrivate: true);
      }
    }
  }

  void closeTab(String tabId) {
    final idx = tabs.indexWhere((t) => t.id == tabId);
    if (idx < 0) return;
    final wasPrivate = tabs[idx].isPrivate;
    _webHandles.remove(tabId);

    final next = List<BrowserTab>.from(tabs)..removeAt(idx);
    if (next.isEmpty) {
      final fresh = BrowserTab(
        id: _uuid.v4(),
        isPrivate: false,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      );
      tabs = [fresh];
      activeTabId = fresh.id;
    } else {
      tabs = next;
      if (activeTabId == tabId) {
        final sameKind = tabs.where((t) => t.isPrivate == wasPrivate).toList();
        if (sameKind.isNotEmpty) {
          activeTabId = sameKind.last.id;
        } else {
          activeTabId = tabs.last.id;
        }
      }
    }
    notifyListeners();
    unawaited(_persistTabs());
  }

  void closeAllTabs({required bool privateOnly}) {
    for (final t in tabs) {
      if (t.isPrivate == privateOnly) {
        _webHandles.remove(t.id);
      }
    }
    final remaining = tabs.where((t) => t.isPrivate != privateOnly).toList();
    if (remaining.isEmpty) {
      final fresh = BrowserTab(id: _uuid.v4(), createdAtMs: DateTime.now().millisecondsSinceEpoch);
      tabs = [fresh];
      activeTabId = fresh.id;
    } else {
      tabs = remaining;
      if (!tabs.any((t) => t.id == activeTabId)) {
        activeTabId = tabs.last.id;
      }
    }
    notifyListeners();
    unawaited(_persistTabs());
  }

  void navigateActive(String rawInput) {
    final url = resolveOmnibarInput(rawInput);
    if (url.isEmpty) return;
    final cur = activeTab;
    final wasStart = cur.isStartPage;
    _updateTab(cur.id, (t) => t.copyWith(url: url, isLoading: true, progress: 0.08, media: const []));
    if (!wasStart) {
      unawaited(_webHandles[cur.id]?.loadUrl(url));
    }
    if (!cur.isPrivate) unawaited(_persistTabs());
  }

  void goHomeActive() {
    final cur = activeTab;
    _updateTab(
      cur.id,
      (t) => t.copyWith(
        url: '',
        title: t.isPrivate ? 'Private Tab' : 'Start Page',
        isLoading: false,
        progress: 0,
        canGoBack: false,
        canGoForward: false,
        elementZapperActive: false,
        webAppMode: false,
        media: const [],
      ),
    );
    if (!cur.isPrivate) unawaited(_persistTabs());
  }

  Future<bool> goBackActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    if (cur.canGoBack) {
      await _webHandles[cur.id]?.goBack();
      return true;
    }
    goHomeActive();
    return true;
  }

  Future<void> goForwardActive() async {
    final cur = activeTab;
    if (!cur.isStartPage && cur.canGoForward) {
      await _webHandles[cur.id]?.goForward();
    }
  }

  Future<void> reloadOrStopActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    if (cur.isLoading) {
      await _webHandles[cur.id]?.stopLoading();
    } else {
      await _webHandles[cur.id]?.reload();
    }
  }

  Future<void> toggleDesktopModeActive() async {
    final cur = activeTab;
    final next = !cur.desktopMode;
    _updateTab(cur.id, (t) => t.copyWith(desktopMode: next));
    await _webHandles[cur.id]?.setDesktopMode(next);
    if (!cur.isPrivate) unawaited(_persistTabs());
  }

  Future<void> toggleElementZapperActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final next = !cur.elementZapperActive;
    _updateTab(cur.id, (t) => t.copyWith(elementZapperActive: next));
    await _webHandles[cur.id]?.setElementZapper(next);
  }

  void toggleWebAppModeActive() {
    final cur = activeTab;
    if (cur.isStartPage) return;
    _updateTab(cur.id, (t) => t.copyWith(webAppMode: !t.webAppMode));
  }

  Future<FindResult> findInPageActive(String query) async {
    final cur = activeTab;
    if (cur.isStartPage) return const FindResult();
    return await _webHandles[cur.id]?.findInPage(query) ?? const FindResult();
  }

  Future<FindResult> stepFindActive(int delta) async {
    final cur = activeTab;
    if (cur.isStartPage) return const FindResult();
    return await _webHandles[cur.id]?.stepFind(delta) ?? const FindResult();
  }

  Future<void> clearFindActive() async {
    final cur = activeTab;
    if (!cur.isStartPage) {
      await _webHandles[cur.id]?.clearFind();
    }
  }

  Future<bool> openAurexVault() => NativeBridge.openAurexVault();

  Future<String?> captureActiveScreenshot({required bool fullPage}) async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final bytes = await _webHandles[cur.id]?.captureScreenshot(fullPage: fullPage);
    if (bytes == null || bytes.isEmpty) return null;
    final slug = (cur.host.isNotEmpty ? cur.host : 'page').replaceAll(RegExp(r'[^a-z0-9]'), '_');
    final name = 'aurex_${fullPage ? 'full' : 'shot'}_${slug}_${DateTime.now().millisecondsSinceEpoch}.png';
    return NativeBridge.saveFileBytes(fileName: name, bytes: bytes, mime: 'image/png');
  }

  // ── Web Engine Callbacks ────────────────────────────────────────────────────
  void onTabStateUpdate(
    String tabId, {
    String? url,
    String? title,
    bool? isLoading,
    double? progress,
    bool? canGoBack,
    bool? canGoForward,
  }) {
    _updateTab(
      tabId,
      (t) => t.copyWith(
        url: url ?? t.url,
        title: (title != null && title.trim().isNotEmpty) ? title.trim() : t.title,
        isLoading: isLoading ?? t.isLoading,
        progress: progress ?? t.progress,
        canGoBack: canGoBack ?? t.canGoBack,
        canGoForward: canGoForward ?? t.canGoForward,
      ),
    );
  }

  void recordAdBlocked(String tabId) {
    totalAdsBlocked++;
    _updateTab(tabId, (t) => t.copyWith(blockedCount: t.blockedCount + 1));
    if (totalAdsBlocked % 5 == 0) {
      unawaited(_prefs().then((sp) => sp.setInt(_kTotalBlocked, totalAdsBlocked)));
    }
  }

  void recordSniffedMedia(String tabId, SniffedMedia media) {
    _updateTab(tabId, (t) {
      if (t.media.any((m) => m.url == media.url)) return t;
      return t.copyWith(media: [media, ...t.media].take(25).toList(growable: false));
    });
  }

  void recordVisit(String tabId, String url, String title) {
    final tabMatch = tabs.where((t) => t.id == tabId).toList();
    if (tabMatch.isEmpty || tabMatch.first.isPrivate) return;
    if (!url.startsWith('http://') && !url.startsWith('https://')) return;

    final cleanTitle = title.trim().isNotEmpty ? title.trim() : (Uri.tryParse(url)?.host ?? url);
    final now = DateTime.now().millisecondsSinceEpoch;
    final filtered = history.where((h) => h.url != url).toList();
    history = [
      HistoryEntry(id: _uuid.v4(), title: cleanTitle, url: url, visitedAtMs: now),
      ...filtered,
    ].take(250).toList();
    notifyListeners();
    unawaited(_persistHistory());
    unawaited(_persistTabs());
    _scheduleAutoSync();
  }

  // ── Watch History & Video Controls (Normal vs Private separated) ────────────
  Future<void> recordWatchProgress({
    required String url,
    required String title,
    required String kind,
    required double positionSec,
    required double durationSec,
    required bool isPrivate,
  }) async {
    if (isPrivate || url.trim().isEmpty) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final item = WatchHistoryItem(
      id: _uuid.v4(),
      url: url,
      title: title.isNotEmpty ? title : 'Video',
      kind: kind,
      positionSec: positionSec,
      durationSec: durationSec,
      updatedAtMs: now,
    );
    watchHistory = [item, ...watchHistory.where((w) => w.url != url)].take(80).toList();
    notifyListeners();
    await _persistWatchHistory();
    _scheduleAutoSync();
  }

  Future<void> clearWatchHistory() async {
    watchHistory = [];
    notifyListeners();
    await _persistWatchHistory();
    _scheduleAutoSync();
  }

  Future<void> saveVideoControls({
    required bool isPrivate,
    required double brightness,
    required double volume,
  }) async {
    final sp = await _prefs();
    if (isPrivate) {
      privateVideoBrightness = brightness.clamp(0.05, 1.0);
      privateVideoVolume = volume.clamp(0.0, 1.0);
      await sp.setDouble(_kPrivateBrightness, privateVideoBrightness);
      await sp.setDouble(_kPrivateVolume, privateVideoVolume);
    } else {
      normalVideoBrightness = brightness.clamp(0.05, 1.0);
      normalVideoVolume = volume.clamp(0.0, 1.0);
      await sp.setDouble(_kNormalBrightness, normalVideoBrightness);
      await sp.setDouble(_kNormalVolume, normalVideoVolume);
    }
  }

  void _updateTab(String tabId, BrowserTab Function(BrowserTab) mutate) {
    final idx = tabs.indexWhere((t) => t.id == tabId);
    if (idx < 0) return;
    final updated = mutate(tabs[idx]);
    if (identical(updated, tabs[idx])) return;
    tabs = List<BrowserTab>.from(tabs)..[idx] = updated;
    notifyListeners();
  }

  // ── Bookmarks (Folders, Multi-Select, Reorder) ──────────────────────────────
  Future<void> toggleBookmarkForActive({String folder = 'General'}) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final norm = cur.url.trim().toLowerCase();
    final idx = bookmarks.indexWhere((b) => b.url.trim().toLowerCase() == norm);
    if (idx >= 0) {
      bookmarks = List<BookmarkItem>.from(bookmarks)..removeAt(idx);
    } else {
      bookmarks = [
        BookmarkItem(
          id: _uuid.v4(),
          title: cur.title.isNotEmpty ? cur.title : cur.host,
          url: cur.url,
          folder: folder,
          showOnStartPage: false,
          createdAtMs: DateTime.now().millisecondsSinceEpoch,
        ),
        ...bookmarks,
      ];
    }
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> upsertBookmark(BookmarkItem item) async {
    final idx = bookmarks.indexWhere((b) => b.id == item.id);
    if (idx >= 0) {
      bookmarks = List<BookmarkItem>.from(bookmarks)..[idx] = item;
    } else {
      bookmarks = [item, ...bookmarks];
    }
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> deleteBookmark(String id) async {
    bookmarks = bookmarks.where((b) => b.id != id).toList();
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> deleteBookmarksBatch(Set<String> ids) async {
    if (ids.isEmpty) return;
    bookmarks = bookmarks.where((b) => !ids.contains(b.id)).toList();
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> moveBookmarksToFolder(Set<String> ids, String folder) async {
    final f = folder.trim().isEmpty ? 'General' : folder.trim();
    bookmarks = bookmarks
        .map((b) => ids.contains(b.id) ? b.copyWith(folder: f) : b)
        .toList();
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> reorderBookmarks(int oldIndex, int newIndex) async {
    if (oldIndex < 0 || oldIndex >= bookmarks.length) return;
    if (newIndex > oldIndex) newIndex -= 1;
    newIndex = newIndex.clamp(0, bookmarks.length - 1);
    final list = List<BookmarkItem>.from(bookmarks);
    final item = list.removeAt(oldIndex);
    list.insert(newIndex, item);
    bookmarks = list;
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> removeHistoryEntry(String id) async {
    history = history.where((h) => h.id != id).toList();
    notifyListeners();
    await _persistHistory();
  }

  Future<void> clearHistory() async {
    history = [];
    notifyListeners();
    await _persistHistory();
  }

  // ── Multi-Part Chunked Downloads (<1GB=4, 1-5GB=16, >5GB=32) ────────────────
  Future<DownloadTask> startDownload(String url, {String? suggestedName, int contentLength = -1}) async {
    final dirPath = await downloader.resolveDownloadsDir();
    final safeName = ChunkedDownloader.inferFileName(url, suggestedName);
    final sep = dirPath.endsWith('/') || dirPath.endsWith('\\') ? '' : '/';
    final savePath = '$dirPath$sep$safeName';

    final task = DownloadTask(
      id: _uuid.v4(),
      url: url,
      fileName: safeName,
      savePath: savePath,
      totalBytes: contentLength,
      chunks: DownloadTask.computeChunksForSize(contentLength),
      status: DownloadStatus.queued,
      createdAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    downloads = [task, ...downloads];
    notifyListeners();
    unawaited(_persistDownloads());

    unawaited(downloader.start(
      task: task,
      onUpdate: (updated) {
        final idx = downloads.indexWhere((d) => d.id == updated.id);
        if (idx >= 0) {
          downloads = List<DownloadTask>.from(downloads)..[idx] = updated;
          notifyListeners();
          if (updated.status == DownloadStatus.completed ||
              updated.status == DownloadStatus.failed ||
              updated.status == DownloadStatus.paused) {
            unawaited(_persistDownloads());
          }
        }
      },
    ));
    return task;
  }

  void pauseDownload(String id) => downloader.pause(id);

  void resumeDownload(String id) {
    final idx = downloads.indexWhere((d) => d.id == id);
    if (idx < 0) return;
    final task = downloads[idx];
    unawaited(downloader.start(
      task: task,
      onUpdate: (updated) {
        final i = downloads.indexWhere((d) => d.id == updated.id);
        if (i >= 0) {
          downloads = List<DownloadTask>.from(downloads)..[i] = updated;
          notifyListeners();
          if (updated.status == DownloadStatus.completed ||
              updated.status == DownloadStatus.failed ||
              updated.status == DownloadStatus.paused) {
            unawaited(_persistDownloads());
          }
        }
      },
    ));
  }

  void cancelDownload(String id) {
    downloader.cancel(id);
    downloads = downloads.where((d) => d.id != id).toList();
    notifyListeners();
    unawaited(_persistDownloads());
  }

  // ── Google Drive AXB4 Encrypted Backup & Restore ────────────────────────────
  Map<String, dynamic> _buildBackupSnapshot() => {
        'v': 4,
        'ts': DateTime.now().millisecondsSinceEpoch,
        'prefs': {
          'themeMode': themeMode,
          'bgGlow': bgGlow,
          'adBlockEnabled': adBlockEnabled,
          'forceDarkWeb': forceDarkWeb,
          'builtInPlayerEnabled': builtInPlayerEnabled,
          'compactNavPill': compactNavPill,
          'autoHideDesktopToolbar': autoHideDesktopToolbar,
          'toolbarItems': toolbarItems.map((e) => e.toJson()).toList(growable: false),
          'searchEngine': searchEngine.name,
          'wallpaperPreset': wallpaperPreset.name,
        },
        'bookmarks': bookmarks.map((b) => b.toJson()).toList(growable: false),
        'history': history.take(150).map((h) => h.toJson()).toList(growable: false),
        'watchHistory': watchHistory.take(80).map((w) => w.toJson()).toList(growable: false),
      };

  Future<void> _applyRestoredSnapshot(Map<String, dynamic> snap) async {
    final prefsMap = snap['prefs'];
    if (prefsMap is Map) {
      themeMode = (prefsMap['themeMode'] as num?)?.toInt() ?? themeMode;
      bgGlow = (prefsMap['bgGlow'] as num?)?.toDouble().clamp(0.0, 1.0) ?? bgGlow;
      adBlockEnabled = (prefsMap['adBlockEnabled'] as bool?) ?? adBlockEnabled;
      forceDarkWeb = (prefsMap['forceDarkWeb'] as bool?) ?? forceDarkWeb;
      builtInPlayerEnabled = (prefsMap['builtInPlayerEnabled'] as bool?) ?? builtInPlayerEnabled;
      compactNavPill = (prefsMap['compactNavPill'] as bool?) ?? compactNavPill;
      autoHideDesktopToolbar = (prefsMap['autoHideDesktopToolbar'] as bool?) ?? autoHideDesktopToolbar;
      final rawTb = (prefsMap['toolbarItems'] as List?)?.whereType<Map>().toList() ?? const [];
      if (rawTb.isNotEmpty) {
        final parsed = rawTb
            .map((m) => ToolbarItemConfig.fromJson(Map<String, dynamic>.from(m)))
            .whereType<ToolbarItemConfig>()
            .toList();
        if (parsed.isNotEmpty) {
          toolbarItems = ToolbarItemConfig.normalize(parsed);
        }
      }
      if (prefsMap['searchEngine'] is String) {
        searchEngine = SearchEngine.fromName(prefsMap['searchEngine'] as String);
      }
      final sp = await _prefs();
      await sp.setInt(_kThemeMode, themeMode);
      await sp.setDouble(_kBgGlow, bgGlow);
      await sp.setBool(_kAdBlock, adBlockEnabled);
      await sp.setBool(_kForceDark, forceDarkWeb);
      await sp.setBool(_kBuiltInPlayer, builtInPlayerEnabled);
      await sp.setBool(_kCompactPill, compactNavPill);
      await sp.setBool(_kAutoHideToolbar, autoHideDesktopToolbar);
      await sp.setString(_kToolbarItems, encodeJsonList(toolbarItems, (e) => e.toJson()));
      await sp.setString(_kSearchEngine, searchEngine.name);
    }

    final rawBms = (snap['bookmarks'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawBms.isNotEmpty) {
      final byUrl = <String, BookmarkItem>{};
      for (final b in bookmarks) {
        byUrl[b.url.toLowerCase()] = b;
      }
      for (final m in rawBms) {
        final b = BookmarkItem.fromJson(Map<String, dynamic>.from(m));
        if (b.url.isNotEmpty) byUrl[b.url.toLowerCase()] = b;
      }
      bookmarks = byUrl.values.toList();
      await _persistBookmarks();
    }

    final rawHist = (snap['history'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawHist.isNotEmpty) {
      final byUrl = <String, HistoryEntry>{};
      for (final h in history) {
        byUrl[h.url] = h;
      }
      for (final m in rawHist) {
        final h = HistoryEntry.fromJson(Map<String, dynamic>.from(m));
        if (h.url.isNotEmpty) byUrl[h.url] = h;
      }
      history = byUrl.values.toList()..sort((a, b) => b.visitedAtMs.compareTo(a.visitedAtMs));
      history = history.take(250).toList();
      await _persistHistory();
    }

    final rawWh = (snap['watchHistory'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawWh.isNotEmpty) {
      final byUrl = <String, WatchHistoryItem>{};
      for (final w in watchHistory) {
        byUrl[w.url] = w;
      }
      for (final m in rawWh) {
        final w = WatchHistoryItem.fromJson(Map<String, dynamic>.from(m));
        if (w.url.isNotEmpty) byUrl[w.url] = w;
      }
      watchHistory = byUrl.values.toList()..sort((a, b) => b.updatedAtMs.compareTo(a.updatedAtMs));
      await _persistWatchHistory();
    }
    notifyListeners();
  }

  void _scheduleAutoSync() {
    if (!drive.isConnected || backupFrequency != BackupFrequency.live) return;
    _syncDebounce?.cancel();
    _syncDebounce = Timer(const Duration(seconds: 5), () {
      unawaited(backupToDrive());
    });
  }

  Future<bool> connectGoogleDrive() async {
    final acc = await drive.signInInteractive();
    if (acc != null) {
      syncEmail = acc.email;
      syncDisplayName = acc.displayName ?? '';
      final sp = await _prefs();
      await sp.setString(_kSyncEmail, syncEmail);
      await sp.setString(_kSyncName, syncDisplayName);
      notifyListeners();
      return true;
    }
    return false;
  }

  Future<void> disconnectGoogleDrive() async {
    await drive.signOut();
    syncEmail = '';
    syncDisplayName = '';
    final sp = await _prefs();
    await sp.remove(_kSyncEmail);
    await sp.remove(_kSyncName);
    notifyListeners();
  }

  Future<bool> backupToDrive() async {
    if (!drive.isConnected || isSyncing) return false;
    isSyncing = true;
    notifyListeners();
    try {
      final authed = await drive.ensureAuthorizedInteractive();
      if (!authed) return false;
      final email = drive.activeEmail ?? syncEmail;
      final key = await AurexCrypto.deriveAccountKey(email);
      final plain = Uint8List.fromList(utf8.encode(jsonEncode(_buildBackupSnapshot())));
      final blob = await AurexCrypto.seal(plainBytes: plain, masterKey: key);
      final ok = await drive.uploadBlob(blob);
      if (ok) {
        lastSyncedAtMs = DateTime.now().millisecondsSinceEpoch;
        final sp = await _prefs();
        await sp.setInt(_kLastSyncMs, lastSyncedAtMs);
      }
      return ok;
    } finally {
      isSyncing = false;
      notifyListeners();
    }
  }

  Future<bool> restoreFromDrive({bool force = true}) async {
    if (!drive.isConnected || isSyncing) return false;
    isSyncing = true;
    notifyListeners();
    try {
      final blob = await drive.downloadIfChanged(force: force);
      if (blob == null) return false;
      final email = drive.activeEmail ?? syncEmail;
      final key = await AurexCrypto.deriveAccountKey(email);
      final plain = await AurexCrypto.open(blob: blob, masterKey: key);
      if (plain == null) return false;
      final decoded = jsonDecode(utf8.decode(plain));
      if (decoded is! Map) return false;
      final snap = Map<String, dynamic>.from(decoded);
      final remoteTs = (snap['ts'] as num?)?.toInt() ?? 0;
      if (!force && remoteTs <= lastSyncedAtMs) return false;
      await _applyRestoredSnapshot(snap);
      lastSyncedAtMs = DateTime.now().millisecondsSinceEpoch;
      final sp = await _prefs();
      await sp.setInt(_kLastSyncMs, lastSyncedAtMs);
      return true;
    } finally {
      isSyncing = false;
      notifyListeners();
    }
  }

  Future<bool> deleteCloudBackup() async {
    if (!drive.isConnected) return false;
    final ok = await drive.deleteCloudBackup();
    if (ok) {
      lastSyncedAtMs = 0;
      final sp = await _prefs();
      await sp.remove(_kLastSyncMs);
      notifyListeners();
    }
    return ok;
  }

  Future<Uint8List> exportLocalAxb4Backup() async {
    final seed = syncEmail.isNotEmpty ? syncEmail : 'local';
    final key = await AurexCrypto.deriveAccountKey(seed);
    final jsonBytes = Uint8List.fromList(utf8.encode(jsonEncode(_buildBackupSnapshot())));
    return AurexCrypto.seal(plainBytes: jsonBytes, masterKey: key, isLocalExport: true);
  }

  Future<bool> importLocalAxb4Backup(Uint8List blob) async {
    final seeds = <String>[
      if (syncEmail.isNotEmpty) syncEmail,
      'local',
      'aurex-local-device-backup',
    ];
    for (final s in seeds) {
      final key = await AurexCrypto.deriveAccountKey(s);
      final plain = await AurexCrypto.open(blob: blob, masterKey: key);
      if (plain != null) {
        final snap = jsonDecode(utf8.decode(plain));
        if (snap is Map) {
          await _applyRestoredSnapshot(Map<String, dynamic>.from(snap));
          return true;
        }
      }
    }
    return false;
  }

  // ── Preferences ─────────────────────────────────────────────────────────────
  Future<void> setThemeMode(int mode) async {
    if (themeMode == mode) return;
    themeMode = mode;
    notifyListeners();
    final sp = await _prefs();
    await sp.setInt(_kThemeMode, mode);
    _scheduleAutoSync();
  }

  Future<void> setBgGlow(double value) async {
    final c = value.clamp(0.0, 1.0);
    if ((bgGlow - c).abs() < 0.005) return;
    bgGlow = c;
    notifyListeners();
    final sp = await _prefs();
    await sp.setDouble(_kBgGlow, c);
  }

  Future<void> setAdBlockEnabled(bool on) async {
    adBlockEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kAdBlock, on);
  }

  Future<void> setForceDarkWeb(bool on) async {
    forceDarkWeb = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kForceDark, on);
    for (final h in _webHandles.values) {
      unawaited(h.setForceDarkMode(on));
    }
  }

  Future<void> setBuiltInPlayerEnabled(bool on) async {
    builtInPlayerEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kBuiltInPlayer, on);
  }

  Future<void> setCompactNavPill(bool on) async {
    compactNavPill = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kCompactPill, on);
  }

  Future<void> setAutoHideDesktopToolbar(bool on) async {
    autoHideDesktopToolbar = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kAutoHideToolbar, on);
    _scheduleAutoSync();
  }

  Future<void> toggleToolbarItem(ToolbarAction action) async {
    if (action.locked) return;
    toolbarItems = toolbarItems
        .map((it) => it.action == action ? it.copyWith(visible: !it.visible) : it)
        .toList(growable: false);
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kToolbarItems, encodeJsonList(toolbarItems, (e) => e.toJson()));
    _scheduleAutoSync();
  }

  Future<void> reorderToolbarItems(int oldIndex, int newIndex) async {
    if (oldIndex < 0 || oldIndex >= toolbarItems.length) return;
    if (newIndex > oldIndex) newIndex -= 1;
    newIndex = newIndex.clamp(0, toolbarItems.length - 1);
    final list = List<ToolbarItemConfig>.from(toolbarItems);
    final moved = list.removeAt(oldIndex);
    list.insert(newIndex, moved);
    toolbarItems = list;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kToolbarItems, encodeJsonList(toolbarItems, (e) => e.toJson()));
    _scheduleAutoSync();
  }

  Future<void> resetToolbarDefaults() async {
    toolbarItems = ToolbarItemConfig.defaults();
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kToolbarItems, encodeJsonList(toolbarItems, (e) => e.toJson()));
    _scheduleAutoSync();
  }

  Future<void> setBackupFrequency(BackupFrequency freq) async {
    backupFrequency = freq;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kBackupFreq, freq.name);
  }

  Future<void> setWallpaperPreset(StartWallpaperPreset preset) async {
    wallpaperPreset = preset;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kWallpaperPreset, preset.name);
  }

  Future<void> setCustomWallpaper(Uint8List bytes) async {
    customWallpaperBytes = bytes;
    wallpaperPreset = StartWallpaperPreset.custom;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kWallpaperPreset, StartWallpaperPreset.custom.name);
    if (bytes.length <= 2 * 1024 * 1024) {
      await sp.setString(_kWallpaperCustomB64, base64Encode(bytes));
    }
  }

  Future<void> setSearchEngine(SearchEngine engine) async {
    searchEngine = engine;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kSearchEngine, engine.name);
  }

  bool shouldBlockNetworkRequest(String url, String tabId) {
    if (!adBlockEnabled) return false;
    if (AdBlockEngine.shouldBlockUrl(url)) {
      recordAdBlocked(tabId);
      return true;
    }
    return false;
  }

  // ── Persistence ─────────────────────────────────────────────────────────────
  Future<void> _persistTabs() async {
    final sp = await _prefs();
    final normal = tabs.where((t) => !t.isPrivate).toList(growable: false);
    await sp.setString(_kTabs, encodeJsonList(normal, (t) => t.toPersistJson()));
    await sp.setString(_kActiveTabId, activeTabId);
  }

  Future<void> _persistBookmarks() async {
    final sp = await _prefs();
    await sp.setString(_kBookmarks, encodeJsonList(bookmarks, (b) => b.toJson()));
  }

  Future<void> _persistHistory() async {
    final sp = await _prefs();
    await sp.setString(_kHistory, encodeJsonList(history, (h) => h.toJson()));
  }

  Future<void> _persistWatchHistory() async {
    final sp = await _prefs();
    await sp.setString(_kWatchHistory, encodeJsonList(watchHistory, (w) => w.toJson()));
  }

  Future<void> _persistDownloads() async {
    final sp = await _prefs();
    await sp.setString(_kDownloads, encodeJsonList(downloads, (d) => d.toJson()));
  }
}
